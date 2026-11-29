package com.abodenestly.sync

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

/** PANT-02: the `pantry_item` writes on a real Room file. `quantity` never reaches the outbox (SPEC §5, §6.2). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryItemWriteTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val now = Instant.parse("2026-11-28T08:00:00Z")

    @After
    fun closeDatabase() = runBlocking { registry.close() }

    private val rice = PantryItemFields("  Rice ", "kg", "l1", "2026-11-28", "2026-12-03", "Basmati")

    private suspend fun queued() = registry.outboxForTesting().filter { it.tableName == "pantry_item" }

    private fun data(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `PANT-02 pantry_item is pushable now`() {
        assertTrue("pantry_item" in PUSHABLE_TABLES)
        assertEquals(setOf("quantity"), NEVER_SENT["pantry_item"])
    }

    @Test
    fun `PANT-02 AC5 createPantryItem queues one upsert without a quantity key and with auto_add true, and the local row reads 1`() = runBlocking<Unit> {
        registry.open(household)

        val id = registry.createPantryItem(household, rice, now, "n1")

        assertEquals("n1", id)
        val queued = queued().single()
        assertEquals("upsert", queued.op)
        assertEquals("n1", queued.rowId)
        val sent = data(queued.data)
        assertFalse(sent.toString(), sent.containsKey("quantity"))
        assertEquals("true", sent["auto_add"]!!.jsonPrimitive.content)
        assertEquals("Rice", sent["name"]!!.jsonPrimitive.content)
        assertEquals("l1", sent["location_id"]!!.jsonPrimitive.content)
        assertEquals("2026-11-28", sent["added_at"]!!.jsonPrimitive.content)
        assertEquals("2026-12-03", sent["expires_at"]!!.jsonPrimitive.content)
        assertEquals("Basmati", sent["note"]!!.jsonPrimitive.content)
        // The server owns these.
        for (key in listOf("id", "household_id", "created_at", "updated_at", "sync_seq", "name_key")) assertFalse(key, sent.containsKey(key))
        val local = registry.pantryItemRows(household).first().single()
        assertEquals(PantryItemRecord("n1", "Rice", "l1", 1.0, "kg", "2026-11-28", "2026-12-03", "Basmati"), local)
    }

    @Test
    fun `PANT-02 a patch or an upsert that names quantity still queues without it`() = runBlocking<Unit> {
        registry.open(household)
        registry.createPantryItem(household, rice, now, "n1")

        registry.patch(household, "pantry_item", "n1", buildJsonObject { put("quantity", JsonPrimitive(5)); put("note", JsonPrimitive("x")) }, now)
        registry.upsert(household, "pantry_item", buildJsonObject { put("id", JsonPrimitive("n2")); put("name", JsonPrimitive("Tea")); put("quantity", JsonPrimitive(9)) }, now)

        val sent = queued().map { data(it.data) }
        assertEquals(3, sent.size)
        assertTrue(sent.none { it.containsKey("quantity") })
        assertEquals(setOf("note"), sent[1].keys)
    }

    @Test
    fun `PANT-02 AC4 updatePantryItem queues only the changed columns, and an empty set writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        registry.createPantryItem(household, rice, now, "n1")

        assertFalse(registry.updatePantryItem(household, "n1", JsonObject(emptyMap()), now))
        assertEquals(1, queued().size)

        assertTrue(registry.updatePantryItem(household, "n1", buildJsonObject { put("expires_at", JsonPrimitive("2026-12-10")) }, now))

        assertEquals(setOf("expires_at"), data(queued().last().data).keys)
        assertEquals("2026-12-10", registry.pantryItemRows(household).first().single().expiresAt)
        assertEquals("Basmati", registry.pantryItemRows(household).first().single().note)
    }

    @Test
    fun `PANT-02 AC3 deletePantryItem soft-deletes locally and queues the discarded movement and a delete`() = runBlocking<Unit> {
        registry.open(household)
        registry.createPantryItem(household, rice, now, "n1")

        registry.deletePantryItem(household, "n1", now)

        assertTrue(registry.pantryItemRows(household).first().isEmpty())
        // The new item reads 1, so what is left goes out as `discarded` first (PANT-03).
        assertEquals(listOf("upsert", "delta", "delete"), queued().map { it.op })
    }

    @Test
    fun `PANT-02 a delete for another household throws and touches nothing`() = runBlocking<Unit> {
        registry.open(household)
        registry.createPantryItem(household, rice, now, "n1")

        assertThrows(DatabaseNotOpenException::class.java) { runBlocking { registry.deletePantryItem(uuid(2), "n1", now) } }

        assertEquals(1, registry.pantryItemRows(household).first().size)
        assertEquals(1, queued().size)
    }

    @Test
    fun `PANT-02 a queued pantry_item upsert is in the next push batch`() = runBlocking<Unit> {
        registry.open(household)
        registry.createPantryItem(household, rice, now, "n1")

        val batch = registry.pendingBatch(household, 10)

        assertEquals(listOf("pantry_item"), batch.map { it.tableName })
    }

    @Test
    fun `PANT-02 a pulled row brings the server's quantity and columns, and a row without quantity reads 1`() = runBlocking<Unit> {
        registry.open(household)
        val page = SyncPullPage(
            cursor = 3,
            changes = mapOf(
                "pantry_item" to listOf(
                    buildJsonObject {
                        put("id", JsonPrimitive("p1")); put("name", JsonPrimitive("Milk")); put("quantity", JsonPrimitive(2.5))
                        put("location_id", JsonPrimitive("l1")); put("expires_at", JsonPrimitive("2026-12-01")); put("added_at", JsonPrimitive("2026-11-20"))
                    },
                    buildJsonObject { put("id", JsonPrimitive("p2")); put("name", JsonPrimitive("Salt")) },
                ),
            ),
        )
        registry.applyPull(household, page)

        val rows = registry.pantryItemRows(household).first().associateBy { it.id }
        assertEquals(2.5, rows["p1"]!!.quantity, 0.0)
        assertEquals("l1", rows["p1"]!!.locationId)
        assertEquals("2026-12-01", rows["p1"]!!.expiresAt)
        assertEquals(1.0, rows["p2"]!!.quantity, 0.0)
        assertNull(rows["p2"]!!.locationId)
    }
}

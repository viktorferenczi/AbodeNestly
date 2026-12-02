package com.abodenestly.sync

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

/** PANT-08: the `category` writes and reads on a real Room file, and the item's `category_id` in the outbox. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CategoryWriteTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val now = Instant.parse("2026-12-01T08:00:00Z")

    @After
    fun closeDatabase() = runBlocking { registry.close() }

    private suspend fun queued(table: String) = registry.outboxForTesting().filter { it.tableName == table }

    private fun data(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `PANT-08 category is pushable and writable now`() {
        assertTrue("category" in PUSHABLE_TABLES)
        assertTrue("category" in WRITABLE_TABLES)
    }

    @Test
    fun `PANT-08 AC4 createCategory stores the row and queues one upsert with name and shelf days only from the client`() = runBlocking<Unit> {
        registry.open(household)

        val id = registry.createCategory(household, "  Leftovers ", 3, now, "n1")

        assertEquals("n1", id)
        val queued = queued("category").single()
        assertEquals("upsert", queued.op)
        assertEquals("n1", queued.rowId)
        val sent = data(queued.data)
        assertEquals("Leftovers", sent["name"]!!.jsonPrimitive.content)
        assertEquals("3", sent["default_shelf_days"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, sent["deleted_at"])
        // The server owns these.
        for (key in listOf("id", "household_id", "created_at", "updated_at", "sync_seq")) assertFalse(key, sent.containsKey(key))
        assertEquals(listOf(CategoryRecord("n1", "Leftovers", 3, false)), registry.categoryRows(household).first())
    }

    @Test
    fun `PANT-08 a category with no shelf life stores and queues a null`() = runBlocking<Unit> {
        registry.open(household)

        registry.createCategory(household, "Odds", null, now, "n1")

        assertEquals(JsonNull, data(queued("category").single().data)["default_shelf_days"])
        assertEquals(CategoryRecord("n1", "Odds", null, false), registry.categoryRows(household).first().single())
    }

    @Test
    fun `PANT-08 updateCategory queues only the changed columns, and an empty set writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        registry.createCategory(household, "Leftovers", 3, now, "n1")

        assertFalse(registry.updateCategory(household, "n1", JsonObject(emptyMap()), now))
        assertEquals(1, queued("category").size)

        assertTrue(registry.updateCategory(household, "n1", buildJsonObject { put("default_shelf_days", JsonPrimitive(5)) }, now))
        assertEquals(setOf("default_shelf_days"), data(queued("category").last().data).keys)

        assertTrue(registry.updateCategory(household, "n1", buildJsonObject { put("default_shelf_days", JsonNull); put("name", JsonPrimitive("Odds")) }, now))
        assertEquals(setOf("default_shelf_days", "name"), data(queued("category").last().data).keys)
        assertEquals(CategoryRecord("n1", "Odds", null, false), registry.categoryRows(household).first().single())
    }

    @Test
    fun `PANT-08 deleteCategory soft-deletes locally, keeps the row flagged for D2 and queues a delete`() = runBlocking<Unit> {
        registry.open(household)
        registry.createCategory(household, "Leftovers", 3, now, "n1")

        registry.deleteCategory(household, "n1", now)

        assertEquals(CategoryRecord("n1", "Leftovers", 3, true), registry.categoryRows(household).first().single())
        assertEquals(listOf("upsert", "delete"), queued("category").map { it.op })
    }

    @Test
    fun `PANT-08 a category write for another household throws and touches nothing`() = runBlocking<Unit> {
        registry.open(household)

        try {
            registry.createCategory(uuid(2), "Leftovers", 3, now, "n1")
            throw AssertionError("expected DatabaseNotOpenException")
        } catch (_: DatabaseNotOpenException) {
            // expected
        }

        assertTrue(registry.categoryRows(household).first().isEmpty())
        assertEquals(0, queued("category").size)
    }

    @Test
    fun `PANT-08 a pulled category page is stored with its shelf days and a tombstone is flagged`() = runBlocking<Unit> {
        registry.open(household)
        val page = SyncPullPage(
            cursor = 4,
            changes = mapOf(
                "category" to listOf(
                    buildJsonObject {
                        put("id", JsonPrimitive("c1"))
                        put("household_id", JsonPrimitive(household.toString()))
                        put("name", JsonPrimitive("Dairy"))
                        put("default_shelf_days", JsonPrimitive(7))
                        put("deleted_at", JsonNull)
                        put("sync_seq", JsonPrimitive(3))
                    },
                    buildJsonObject {
                        put("id", JsonPrimitive("c2"))
                        put("household_id", JsonPrimitive(household.toString()))
                        put("name", JsonPrimitive("Other"))
                        put("default_shelf_days", JsonNull)
                        put("deleted_at", JsonPrimitive("2026-12-01T09:00:00.000000+00:00"))
                        put("sync_seq", JsonPrimitive(4))
                    },
                ),
            ),
        )

        assertTrue(registry.applyPull(household, page))

        assertEquals(
            setOf(CategoryRecord("c1", "Dairy", 7, false), CategoryRecord("c2", "Other", null, true)),
            registry.categoryRows(household).first().toSet(),
        )
        assertEquals(4L, registry.readCursor())
    }

    @Test
    fun `PANT-08 a pulled category does not overwrite one with a queued change of its own`() = runBlocking<Unit> {
        registry.open(household)
        registry.createCategory(household, "Leftovers", 3, now, "n1")
        val page = SyncPullPage(
            cursor = 2,
            changes = mapOf("category" to listOf(buildJsonObject {
                put("id", JsonPrimitive("n1"))
                put("name", JsonPrimitive("Server name"))
            })),
        )

        registry.applyPull(household, page)

        assertEquals("Leftovers", registry.categoryRows(household).first().single().name)
    }

    @Test
    fun `PANT-08 an item created with a category queues category_id and an edit queues it as a changed column`() = runBlocking<Unit> {
        registry.open(household)
        val fields = PantryItemFields("Milk", "l", null, "2026-12-01", null, null, categoryId = "c1")

        registry.createPantryItem(household, fields, now, "p1")

        assertEquals("c1", data(queued("pantry_item").single().data)["category_id"]!!.jsonPrimitive.content)
        assertEquals("c1", registry.pantryItemRows(household).first().single().categoryId)

        assertTrue(registry.updatePantryItem(household, "p1", buildJsonObject { put("category_id", JsonNull) }, now))

        assertEquals(setOf("category_id"), data(queued("pantry_item").last().data).keys)
        assertEquals(null, registry.pantryItemRows(household).first().single().categoryId)
    }
}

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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

/** PANT-05: `finishPantryItem` on a real Room file. What is left is queued as `used` or `discarded` first, then the delete. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryFinishTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val now = Instant.parse("2026-11-29T08:00:00Z")

    @After
    fun closeDatabase() = runBlocking { registry.close() }

    private suspend fun queued() = registry.outboxForTesting().filter { it.tableName == "pantry_item" }

    private fun data(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    /** A live item whose local quantity is [quantity]; only its creating upsert is in the outbox. */
    private suspend fun item(quantity: Double, id: String = "n1") {
        registry.createPantryItem(household, PantryItemFields("Milk", "l", null, "2026-11-28", null, null), now, id)
        registry.patch(household, "pantry_item", id, buildJsonObject { put("quantity", JsonPrimitive(quantity)) }, now, localOnly = true)
    }

    @Test
    fun `PANT-05 AC3 finishing with used queues used minus the quantity and then the delete in order`() = runBlocking<Unit> {
        registry.open(household)
        item(2.0)

        registry.finishPantryItem(household, "n1", "used", now)

        assertEquals(listOf("upsert", "delta", "delete"), queued().map { it.op })
        val sent = data(queued().single { it.op == "delta" }.data)
        assertEquals(-2.0, sent["delta"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals("used", sent["reason"]!!.jsonPrimitive.content)
        assertTrue(registry.pantryItemRows(household).first().isEmpty())
    }

    @Test
    fun `PANT-05 AC4 finishing with discarded queues discarded minus the quantity and then the delete in order`() = runBlocking<Unit> {
        registry.open(household)
        item(1.5)

        registry.finishPantryItem(household, "n1", "discarded", now)

        assertEquals(listOf("upsert", "delta", "delete"), queued().map { it.op })
        val sent = data(queued().single { it.op == "delta" }.data)
        assertEquals(-1.5, sent["delta"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals("discarded", sent["reason"]!!.jsonPrimitive.content)
    }

    @Test
    fun `PANT-05 finishing at 0 or less queues no movement but still queues the delete`() = runBlocking<Unit> {
        registry.open(household)
        item(0.0, "n1")
        item(-1.0, "n2")

        registry.finishPantryItem(household, "n1", "used", now)
        registry.finishPantryItem(household, "n2", "discarded", now)

        assertEquals(listOf("upsert", "upsert", "delete", "delete"), queued().map { it.op })
    }

    @Test
    fun `PANT-05 a finish for another household throws and touches nothing`() = runBlocking<Unit> {
        registry.open(household)
        item(2.0)

        assertThrows(DatabaseNotOpenException::class.java) { runBlocking { registry.finishPantryItem(uuid(2), "n1", "used", now) } }

        assertEquals(listOf("upsert"), queued().map { it.op })
        assertEquals(1, registry.pantryItemRows(household).first().size)
    }

    @Test
    fun `PANT-05 a reason other than used or discarded is refused`() = runBlocking<Unit> {
        registry.open(household)
        item(2.0)

        assertThrows(IllegalArgumentException::class.java) { runBlocking { registry.finishPantryItem(household, "n1", "added", now) } }

        assertEquals(listOf("upsert"), queued().map { it.op })
    }
}

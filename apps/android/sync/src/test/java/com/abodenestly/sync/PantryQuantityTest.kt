package com.abodenestly.sync

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * PANT-03: the quantity movements on a real Room file. Minus reads and queues in one transaction, a delete queues
 * `discarded` before the `delete`, and the local quantity moves with every queued delta. `quantity` itself is never queued.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryQuantityTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val now = Instant.parse("2026-11-29T08:00:00Z")

    @After
    fun closeDatabase() = runBlocking { registry.close() }

    private suspend fun queued() = registry.outboxForTesting().filter { it.tableName == "pantry_item" }

    private suspend fun deltas() = queued().filter { it.op == "delta" }.map { Json.parseToJsonElement(it.data).jsonObject }

    private suspend fun quantity(id: String = "n1") = registry.pantryItemRows(household).first().single { it.id == id }.quantity

    /** A live item (the household must be open) whose local quantity is [quantity], with only the creating upsert in the outbox. */
    private suspend fun item(quantity: Double, id: String = "n1") {
        registry.createPantryItem(household, PantryItemFields("Milk", "l", null, "2026-11-28", null, null), now, id)
        registry.patch(household, "pantry_item", id, buildJsonObject { put("quantity", JsonPrimitive(quantity)) }, now, localOnly = true)
    }

    private fun JsonObject.delta() = getValue("delta").jsonPrimitive.content.toDouble()

    private fun JsonObject.reason() = getValue("reason").jsonPrimitive.content

    @Test
    fun `PANT-03 AC2 consume at 2 queues minus 1 used and leaves 1`() = runBlocking<Unit> {
        registry.open(household)
        item(2.0)

        assertTrue(registry.consumePantryItem(household, "n1", now))

        val sent = deltas().single()
        assertEquals(-1.0, sent.delta(), 0.0)
        assertEquals("used", sent.reason())
        assertEquals("quantity", sent.getValue("field").jsonPrimitive.content)
        assertEquals(1.0, quantity(), 0.0)
    }

    @Test
    fun `PANT-03 AC3 add queues plus 1 added and the local quantity rises`() = runBlocking<Unit> {
        registry.open(household)
        item(2.0)

        registry.addPantryItem(household, "n1", now)

        val sent = deltas().single()
        assertEquals(1.0, sent.delta(), 0.0)
        assertEquals("added", sent.reason())
        assertEquals(3.0, quantity(), 0.0)
    }

    @Test
    fun `PANT-03 consume at 0 point 5 queues minus 0 point 5 and at 0 returns false and writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        item(0.5)

        assertTrue(registry.consumePantryItem(household, "n1", now))
        assertEquals(-0.5, deltas().single().delta(), 0.0)
        assertEquals(0.0, quantity(), 0.0)

        assertFalse(registry.consumePantryItem(household, "n1", now))
        assertEquals(1, deltas().size)
        assertEquals(0.0, quantity(), 0.0)
    }

    @Test
    fun `PANT-03 consume of a negative quantity or a missing row writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        item(-2.0)

        assertFalse(registry.consumePantryItem(household, "n1", now))
        assertFalse(registry.consumePantryItem(household, "missing", now))

        assertTrue(deltas().isEmpty())
        assertEquals(-2.0, quantity(), 0.0)
    }

    @Test
    fun `PANT-03 two concurrent consumes at 1 write one outbox row`() = runBlocking<Unit> {
        registry.open(household)
        item(1.0)

        val results = (1..2).map { async(Dispatchers.Default) { registry.consumePantryItem(household, "n1", now) } }.awaitAll()

        assertEquals(1, results.count { it })
        assertEquals(1, deltas().size)
        assertEquals(0.0, quantity(), 0.0)
    }

    @Test
    fun `PANT-03 rounding 1 point 3 consumed twice queues minus 1 then minus 0 point 3 and leaves 0`() = runBlocking<Unit> {
        registry.open(household)
        item(1.3)

        assertTrue(registry.consumePantryItem(household, "n1", now))
        assertEquals(0.3, quantity(), 0.0)
        assertTrue(registry.consumePantryItem(household, "n1", now))

        assertEquals(listOf(-1.0, -0.3), deltas().map { it.delta() })
        assertEquals(0.0, quantity(), 0.0)
    }

    @Test
    fun `PANT-03 delta rounds the queued value and the local quantity to 3 decimals`() = runBlocking<Unit> {
        registry.open(household)
        item(0.1)

        registry.delta(household, "n1", 0.2, "added", now)

        assertEquals(0.2, deltas().single().delta(), 0.0)
        assertEquals(0.3, quantity(), 0.0)
    }

    @Test
    fun `PANT-03 deleting an item with 2 left queues discarded minus 2 and then the delete in order`() = runBlocking<Unit> {
        registry.open(household)
        item(2.0)

        registry.deletePantryItem(household, "n1", now)

        assertEquals(listOf("upsert", "delta", "delete"), queued().map { it.op })
        val sent = deltas().single()
        assertEquals(-2.0, sent.delta(), 0.0)
        assertEquals("discarded", sent.reason())
        assertTrue(registry.pantryItemRows(household).first().isEmpty())
    }

    @Test
    fun `PANT-03 deleting an item at 0 or less queues no discarded movement`() = runBlocking<Unit> {
        registry.open(household)
        item(0.0, "n1")
        item(-1.0, "n2")

        registry.deletePantryItem(household, "n1", now)
        registry.deletePantryItem(household, "n2", now)

        assertEquals(listOf("upsert", "upsert", "delete", "delete"), queued().map { it.op })
    }

    @Test
    fun `PANT-03 no queued data names quantity`() = runBlocking<Unit> {
        registry.open(household)
        item(3.0)

        registry.consumePantryItem(household, "n1", now)
        registry.addPantryItem(household, "n1", now)
        registry.deletePantryItem(household, "n1", now)

        queued().forEach { assertFalse(it.data, it.data.contains("\"quantity\":")) }
        deltas().forEach { assertEquals(setOf("field", "delta", "reason"), it.keys) }
    }

    @Test
    fun `PANT-03 a consume for another household throws and touches nothing`() = runBlocking<Unit> {
        registry.open(household)
        item(2.0)

        assertThrows(DatabaseNotOpenException::class.java) { runBlocking { registry.consumePantryItem(uuid(2), "n1", now) } }

        assertTrue(deltas().isEmpty())
        assertEquals(2.0, quantity(), 0.0)
    }

    @Test
    fun `PANT-03 a NULL quantity counts as 1 for minus and for delete`() = runBlocking<Unit> {
        registry.open(household)
        item(1.0, "n1")
        item(1.0, "n2")
        for (id in listOf("n1", "n2")) registry.patch(household, "pantry_item", id, buildJsonObject { put("quantity", JsonNull) }, now, localOnly = true)

        assertTrue(registry.consumePantryItem(household, "n1", now))
        registry.deletePantryItem(household, "n2", now)

        val sent = queued().filter { it.op == "delta" }.map { it.rowId to Json.parseToJsonElement(it.data).jsonObject }
        assertEquals(listOf("n1", "n2"), sent.map { it.first })
        assertEquals(listOf(-1.0, -1.0), sent.map { it.second.delta() })
        assertEquals(listOf("used", "discarded"), sent.map { it.second.reason() })
        assertEquals(0.0, quantity("n1"), 0.0)
    }
}

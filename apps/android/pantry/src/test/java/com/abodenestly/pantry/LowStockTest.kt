package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.PantryItemFields
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.ui.QuantityText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

/** PANT-04 logic: the pure rules (same tables as web and iOS) and the threshold and auto-add writes on a real Room file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LowStockTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-28T08:00:00Z")
    private val today = LocalDate.of(2026, 11, 28)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun row(quantity: Double, threshold: Double?, autoAdd: Boolean = true) =
        PantryItemRecord("p1", "Milk", "l1", quantity, "l", "2026-11-20", null, null, threshold, autoAdd)

    private fun outbox() = runBlocking { registry.outboxForTesting().filter { it.tableName == "pantry_item" } }

    private fun data(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun viewModel(kicks: AtomicInteger = AtomicInteger()): PantryViewModel {
        val ids = AtomicInteger()
        return PantryViewModel(
            household, registry, kick = { kicks.incrementAndGet() }, isOnline = MutableStateFlow(true),
            now = { now }, newId = { "n${ids.incrementAndGet()}" }, delayer = { CompletableDeferred<Unit>().await() }, today = { today }, scope = scope,
        )
    }

    private suspend fun PantryViewModel.ready(): PantryViewModel {
        scope.launch { state.collect { } }
        awaitUntil { state.value.loaded && state.value.rows.size == 3 }
        return this
    }

    // --- pure logic ---

    @Test
    fun `PANT-04 parseThreshold reads blank as none, 0 as a value, a comma as the decimal mark, and rejects the rest`() {
        assertEquals(QuantityText.Parse.Blank, PantryItems.parseThreshold(""))
        assertEquals(QuantityText.Parse.Blank, PantryItems.parseThreshold("   "))
        assertEquals(QuantityText.Parse.Valid(0.0), PantryItems.parseThreshold("0"))
        assertEquals(QuantityText.Parse.Valid(1.0), PantryItems.parseThreshold("1"))
        assertEquals(QuantityText.Parse.Valid(0.5), PantryItems.parseThreshold("0,5"))
        assertEquals(QuantityText.Parse.Valid(2.25), PantryItems.parseThreshold(" 2.25 "))
        listOf("abc", "-1", "1.2345", "1,2,3", "1e3", ".5").forEach { text ->
            assertEquals(text, QuantityText.Parse.Invalid, PantryItems.parseThreshold(text))
        }
    }

    @Test
    fun `PANT-04 validateThreshold flags only text that is not a number`() {
        assertNull(PantryItems.validateThreshold(""))
        assertNull(PantryItems.validateThreshold("0"))
        assertNull(PantryItems.validateThreshold("1,5"))
        assertEquals(ThresholdProblem.NotANumber, PantryItems.validateThreshold("abc"))
        assertEquals("Enter a number, or leave it empty", ThresholdProblem.NotANumber.message)
    }

    @Test
    fun `PANT-04 QuantityText with zero allowed steps from 0 and clears on a second minus, and without it nothing changes`() {
        assertEquals("1", QuantityText.step("", 1, allowZero = true))
        assertEquals("1", QuantityText.step("0", 1, allowZero = true))
        assertEquals("0", QuantityText.step("1", -1, allowZero = true))
        assertEquals("", QuantityText.step("0", -1, allowZero = true))
        assertEquals("", QuantityText.step("", -1, allowZero = true))
        assertEquals("0", QuantityText.step("0,5", -1, allowZero = true))
        assertEquals("abc", QuantityText.step("abc", 1, allowZero = true))
        // Shopping's quantity is unchanged: 0 is not a quantity, and a minus from 1 clears.
        assertEquals(QuantityText.Parse.Invalid, QuantityText.parse("0"))
        assertEquals("1", QuantityText.step("", 1))
        assertEquals("", QuantityText.step("1", -1))
        assertEquals("1.5", QuantityText.step("2.5", -1))
        assertEquals("0", QuantityText.format(0.0))
    }

    @Test
    fun `PANT-04 isLow is at or under the threshold and never without one`() {
        assertTrue(PantryItems.isLow(row(1.0, 1.0)))
        assertTrue(PantryItems.isLow(row(0.5, 1.0)))
        assertFalse(PantryItems.isLow(row(1.5, 1.0)))
        assertTrue(PantryItems.isLow(row(0.0, 0.0)))
        assertFalse(PantryItems.isLow(row(1.0, 0.0)))
        assertFalse(PantryItems.isLow(row(0.0, null)))
    }

    @Test
    fun `PANT-04 lowBanner names the list only with shopping on and auto-add on, and is absent when not low`() {
        assertEquals("Below threshold — on the Groceries list", PantryItems.lowBanner(row(1.0, 2.0), shoppingOn = true))
        assertEquals("Below threshold", PantryItems.lowBanner(row(1.0, 2.0, autoAdd = false), shoppingOn = true))
        assertEquals("Below threshold", PantryItems.lowBanner(row(1.0, 2.0), shoppingOn = false))
        assertNull(PantryItems.lowBanner(row(3.0, 2.0), shoppingOn = true))
        assertNull(PantryItems.lowBanner(row(0.0, null), shoppingOn = true))
    }

    @Test
    fun `PANT-04 draftFor shows the stored threshold and auto-add, and fields reads them back`() {
        val draft = PantryItems.draftFor(row(1.0, 0.5, autoAdd = false), null, today)
        assertEquals("0.5", draft.lowThreshold)
        assertFalse(draft.autoAdd)
        assertEquals("", PantryItems.draftFor(row(1.0, null), null, today).lowThreshold)
        val fields = PantryItems.fields(draft.copy(lowThreshold = "1,5"), emptyList(), today)
        assertEquals(1.5, fields.lowThreshold!!, 0.0)
        assertFalse(fields.autoAdd)
        assertNull(PantryItems.fields(draft.copy(lowThreshold = " "), emptyList(), today).lowThreshold)
    }

    @Test
    fun `PANT-04 changes holds low_threshold and auto_add only when they differ`() {
        val before = row(2.0, 1.0)
        val same = PantryItemFields("Milk", "l", "l1", "2026-11-20", null, null, 1.0, true)
        assertTrue(PantryItems.changes(before, same).isEmpty())
        assertEquals(JsonObject(mapOf("low_threshold" to JsonNull)), PantryItems.changes(before, same.copy(lowThreshold = null)))
        assertEquals(JsonObject(mapOf("auto_add" to JsonPrimitive(false))), PantryItems.changes(before, same.copy(autoAdd = false)))
    }

    // --- writes ---

    @Test
    fun `PANT-04 AC1 a threshold of 1 is saved as exactly low_threshold 1, with no quantity`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l")
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready()
        awaitUntil { vm.state.value.items.size == 1 }
        val before = vm.state.value.items.single()

        assertTrue(vm.saveItem(before, PantryItems.draftFor(before, null, today).copy(lowThreshold = "1")))

        assertEquals(1, kicks.get())
        val sent = data(outbox().single().data)
        assertEquals(setOf("low_threshold"), sent.keys)
        assertEquals(1.0, sent["low_threshold"]!!.jsonPrimitive.content.toDouble(), 0.0)
        awaitUntil { vm.state.value.items.single().lowThreshold == 1.0 }
    }

    @Test
    fun `PANT-04 AC2 turning auto-add off is saved as exactly auto_add false`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", lowThreshold = 1.0, autoAdd = true)
        val vm = viewModel().ready()
        awaitUntil { vm.state.value.items.size == 1 }
        val before = vm.state.value.items.single()

        assertTrue(vm.saveItem(before, PantryItems.draftFor(before, null, today).copy(autoAdd = false)))

        val sent = data(outbox().single().data)
        assertEquals(setOf("auto_add"), sent.keys)
        assertEquals("false", sent["auto_add"]!!.jsonPrimitive.content)
        assertFalse(sent.containsKey("quantity"))
    }

    @Test
    fun `PANT-04 clearing the threshold sends null, and an unchanged save writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", lowThreshold = 2.0, autoAdd = false)
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready()
        awaitUntil { vm.state.value.items.size == 1 }
        val before = vm.state.value.items.single()
        val same = PantryItems.draftFor(before, null, today)

        assertTrue(vm.saveItem(before, same))
        assertEquals(0, outbox().size)
        assertEquals(0, kicks.get())

        assertTrue(vm.saveItem(before, same.copy(lowThreshold = "")))
        val sent = data(outbox().single().data)
        assertEquals(setOf("low_threshold"), sent.keys)
        assertEquals(JsonNull, sent["low_threshold"])
    }

    @Test
    fun `PANT-04 creating an item carries the threshold and the auto-add switch from the form`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val vm = viewModel().ready()

        assertEquals("n1", vm.createItem(ItemDraft(name = "Peas", locationId = "l2", addedAt = "2026-11-28", lowThreshold = "2", autoAdd = false)))

        val sent = data(outbox().single().data)
        assertEquals(2.0, sent["low_threshold"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals("false", sent["auto_add"]!!.jsonPrimitive.content)
        assertFalse(sent.containsKey("quantity"))
        awaitUntil { vm.state.value.items.single().lowThreshold == 2.0 }
    }

    @Test
    fun `PANT-04 creating an item without a threshold sends a null threshold and the default auto-add`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val vm = viewModel().ready()

        vm.createItem(ItemDraft(name = "Peas", locationId = "l2", addedAt = "2026-11-28"))

        val sent = data(outbox().single().data)
        assertEquals(JsonNull, sent["low_threshold"])
        assertEquals("true", sent["auto_add"]!!.jsonPrimitive.content)
    }

    @Test
    fun `PANT-04 saving or creating with a threshold that is not a number writes nothing and keeps the stored threshold`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", lowThreshold = 2.0, autoAdd = false)
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready()
        awaitUntil { vm.state.value.items.size == 1 }
        val before = vm.state.value.items.single()
        val same = PantryItems.draftFor(before, null, today)

        for (bad in listOf("abc", "-1")) {
            assertFalse(vm.saveItem(before, same.copy(lowThreshold = bad, note = "changed")))
            assertNull(vm.createItem(ItemDraft(name = "Peas", locationId = "l2", addedAt = "2026-11-28", lowThreshold = bad)))
        }

        assertEquals(0, outbox().size)
        assertEquals(0, kicks.get())
        assertEquals(2.0, vm.state.value.items.single().lowThreshold!!, 0.0)
        assertEquals(1, vm.state.value.items.size)
    }
}

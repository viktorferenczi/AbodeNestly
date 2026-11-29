package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.sync.DatabaseNotOpenException
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.PantryItemFields
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.sync.deletePantryItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** PANT-02 logic: the pure rules (same tables as web and iOS), and the item writes and the view model on a real Room file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryItemsTest {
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

    private fun item(id: String, name: String, location: String? = null, expires: String? = null) =
        PantryItemRecord(id, name, location, 1.0, null, "2026-11-20", expires, null)

    private fun place(id: String, name: String, kind: LocationKind) = LocationRow(id, name, kind)

    private val places = listOf(place("l1", "Fridge", LocationKind.FRIDGE), place("l2", "Freezer", LocationKind.FREEZER), place("l3", "Pantry", LocationKind.PANTRY))

    // --- pure logic ---

    @Test
    fun `PANT-02 expiryState is expired before today, soon from today to 7 days ahead, and nothing after or without a date`() {
        val table = listOf(
            "2026-11-27" to ExpiryState.Expired,
            "2026-11-28" to ExpiryState.Soon,
            "2026-12-05" to ExpiryState.Soon,
            "2026-12-06" to null,
            "2027-01-01" to null,
            "not a date" to null,
        )
        for ((date, expected) in table) assertEquals(date, expected, PantryItems.expiryState(date, today))
        assertNull(PantryItems.expiryState(null, today))
    }

    @Test
    fun `PANT-02 expiryCaption says it in words with a fixed locale`() {
        val table = listOf(
            "2026-12-03" to "Expires 3 Dec · soon",
            "2026-11-28" to "Expires 28 Nov · soon",
            "2026-12-05" to "Expires 5 Dec · soon",
            "2026-12-06" to "Expires 6 Dec",
            "2026-11-27" to "Expired 27 Nov",
            "2026-12-01" to "Expires 1 Dec · soon",
        )
        for ((date, expected) in table) assertEquals(date, expected, PantryItems.expiryCaption(date, today, Locale.UK))
        assertNull(PantryItems.expiryCaption(null, today, Locale.UK))
        assertNull(PantryItems.expiryCaption("garbage", today, Locale.UK))
    }

    @Test
    fun `PANT-02 quantityLabel shows the number and the unit`() {
        assertEquals("1", PantryItems.quantityLabel(1.0, null, Locale.UK))
        assertEquals("1", PantryItems.quantityLabel(1.0, "  ", Locale.UK))
        assertEquals("2 kg", PantryItems.quantityLabel(2.0, "kg", Locale.UK))
        assertEquals("0.25 l", PantryItems.quantityLabel(0.25, " l ", Locale.UK))
    }

    @Test
    fun `PANT-02 validate refuses a blank name only`() {
        assertEquals(ItemProblem.Empty, PantryItems.validate(""))
        assertEquals(ItemProblem.Empty, PantryItems.validate("  \n "))
        assertNull(PantryItems.validate(" Rice "))
        assertEquals("Enter a name", ItemProblem.Empty.message)
    }

    @Test
    fun `PANT-02 rows groups by place in D1 order, sorts names ignoring case, and trails No location under All only`() {
        val items = listOf(
            item("1", "rice", "l3"), item("2", "Beans", "l3"), item("3", "Peas", "l2"), item("4", "Milk", "l1"),
            item("5", "Orphan", "gone"), item("6", "Loose", null), item("7", "apple", "l3"),
        )

        val all = PantryItems.rows(items, places.shuffled(), null)

        assertEquals(listOf("l1", "l2", "l3", null), all.map { it.id })
        assertEquals(listOf("Fridge", "Freezer", "Pantry", "No location"), all.map { it.name })
        assertEquals(listOf("apple", "Beans", "rice"), all[2].items.map { it.name })
        assertEquals(listOf("Loose", "Orphan"), all[3].items.map { it.name })

        val freezer = PantryItems.rows(items, places, "l2")
        assertEquals(listOf("l2"), freezer.map { it.id })
        assertEquals(listOf("Peas"), freezer.single().items.map { it.name })
        // A place with nothing is still one (empty) group, which is how D1 knows to say filtered-empty.
        assertTrue(PantryItems.rows(listOf(item("4", "Milk", "l1")), places, "l2").single().items.isEmpty())
        // Under All, empty places are left out and an empty list has no groups.
        assertEquals(listOf("l1"), PantryItems.rows(listOf(item("4", "Milk", "l1")), places, null).map { it.id })
        assertTrue(PantryItems.rows(emptyList(), places, null).isEmpty())
    }

    @Test
    fun `PANT-02 filtered-empty reads Nothing in the place yet`() {
        assertEquals("Nothing in Freezer yet", PantryItems.filteredEmptyTitle("Freezer"))
    }

    @Test
    fun `PANT-02 fields trims, turns blanks into null, drops a place that is gone and defaults the added date`() {
        val draft = ItemDraft(name = "  Rice ", unit = " kg ", locationId = "gone", addedAt = "", expiresAt = "", note = "  ")

        assertEquals(PantryItemFields("Rice", "kg", null, "2026-11-28", null, null), PantryItems.fields(draft, places, today))
        assertEquals("l2", PantryItems.fields(draft.copy(locationId = "l2", expiresAt = "2026-12-03", note = " hi "), places, today).locationId)
        assertEquals("2026-12-03", PantryItems.fields(draft.copy(expiresAt = "2026-12-03"), places, today).expiresAt)
    }

    @Test
    fun `PANT-02 draftFor starts a new item in the given place added today, and an edit from the row`() {
        assertEquals(ItemDraft(locationId = "l1", addedAt = "2026-11-28"), PantryItems.draftFor(null, "l1", today))
        val row = PantryItemRecord("p1", "Milk", "l2", 2.0, "l", "", "2026-12-01", "Semi")
        assertEquals(ItemDraft("Milk", "l", "l2", "2026-11-28", "2026-12-01", "Semi"), PantryItems.draftFor(row, "l1", today))
    }

    @Test
    fun `PANT-02 changes holds only the columns that differ, and nothing for an unchanged save`() {
        val before = PantryItemRecord("p1", "Milk", "l1", 2.0, "l", "2026-11-20", "2026-12-01", "Semi")
        val same = PantryItemFields("Milk", "l", "l1", "2026-11-20", "2026-12-01", "Semi")

        assertTrue(PantryItems.changes(before, same).isEmpty())
        val changed = PantryItems.changes(before, same.copy(name = "Oat milk", unit = null, locationId = null, expiresAt = null, note = "x", addedAt = "2026-11-21"))
        assertEquals(
            JsonObject(
                mapOf(
                    "name" to JsonPrimitive("Oat milk"), "unit" to JsonNull, "location_id" to JsonNull, "added_at" to JsonPrimitive("2026-11-21"),
                    "expires_at" to JsonNull, "note" to JsonPrimitive("x"),
                ),
            ),
            changed,
        )
        // Quantity is never a column of a save.
        assertFalse(changed.containsKey("quantity"))
    }

    // --- the view model ---

    private fun outbox() = runBlocking { registry.outboxForTesting().filter { it.tableName == "pantry_item" } }

    private fun data(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun viewModel(
        kicks: AtomicInteger = AtomicInteger(),
        gate: CompletableDeferred<Unit>? = null,
        undo: CompletableDeferred<Unit> = CompletableDeferred(),
        householdId: java.util.UUID = household,
    ): PantryViewModel {
        val ids = AtomicInteger()
        return PantryViewModel(
            householdId, registry, kick = { kicks.incrementAndGet(); gate?.await() }, isOnline = MutableStateFlow(true),
            now = { now }, newId = { "n${ids.incrementAndGet()}" }, delayer = { undo.await() }, today = { today }, scope = scope,
        )
    }

    /** The state is shared while someone collects it, as the screens do; this stands in for them. */
    private suspend fun PantryViewModel.ready(rows: Int = 3): PantryViewModel {
        scope.launch { state.collect { } }
        awaitUntil { state.value.loaded && state.value.rows.size == rows }
        return this
    }

    @Test
    fun `PANT-02 AC1 createItem writes one local row and one outbox upsert, kicks, and the item shows in its place with the count`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready()

        val id = vm.createItem(ItemDraft(name = "  Peas ", locationId = "l2", addedAt = "2026-11-28", expiresAt = "2026-12-03"))

        assertEquals("n1", id)
        assertEquals(1, kicks.get())
        val queued = outbox().single()
        assertEquals("upsert", queued.op)
        assertEquals("n1", queued.rowId)
        val sent = data(queued.data)
        // AC5: the server owns quantity, so the push never names it; auto_add is the schema default.
        assertFalse(sent.containsKey("quantity"))
        assertEquals("true", sent["auto_add"]!!.jsonPrimitive.content)
        assertEquals("Peas", sent["name"]!!.jsonPrimitive.content)
        assertEquals("l2", sent["location_id"]!!.jsonPrimitive.content)
        assertEquals("2026-12-03", sent["expires_at"]!!.jsonPrimitive.content)
        awaitUntil { vm.state.value.items.map { it.name } == listOf("Peas") }
        awaitUntil { vm.state.value.rows.first { it.id == "l2" }.items == 1 }
        assertEquals(listOf(0, 1, 0), vm.state.value.rows.map { it.items })
        assertEquals(1.0, vm.state.value.items.single().quantity, 0.0)
    }

    @Test
    fun `PANT-02 createItem refuses a blank name and writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready()

        assertNull(vm.createItem(ItemDraft(name = "   ", locationId = "l1")))

        assertEquals(0, outbox().size)
        assertEquals(0, kicks.get())
    }

    @Test
    fun `PANT-02 a location that is not offered is stored as no location`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val vm = viewModel().ready()

        vm.createItem(ItemDraft(name = "Peas", locationId = "gone"))

        assertEquals(JsonNull, data(outbox().single().data)["location_id"])
    }

    @Test
    fun `PANT-02 a second save while the first write is running does nothing`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val gate = CompletableDeferred<Unit>()
        val kicks = AtomicInteger()
        val vm = viewModel(kicks, gate).ready()

        val first = async { vm.createItem(ItemDraft(name = "Peas", locationId = "l1")) }
        // The first write is stored and is now inside kick, so it is still running.
        awaitUntil { kicks.get() == 1 }
        assertNull(vm.createItem(ItemDraft(name = "Beans", locationId = "l1")))
        gate.complete(Unit)

        assertEquals("n1", first.await())
        delay(100)
        assertEquals(1, outbox().size)
        // The guard is released: the next save goes through.
        assertEquals("n2", vm.createItem(ItemDraft(name = "Beans", locationId = "l1")))
    }

    @Test
    fun `PANT-02 AC4 saveItem queues only the changed columns, and an unchanged save writes nothing and does not kick`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l", expiresAt = "2026-12-01")
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready()
        awaitUntil { vm.state.value.items.size == 1 }
        val before = vm.state.value.items.single()
        val same = PantryItems.draftFor(before, null, today)

        assertTrue(vm.saveItem(before, same))

        assertEquals(0, outbox().size)
        assertEquals(0, kicks.get())

        assertTrue(vm.saveItem(before, same.copy(name = " Oat milk ", note = "x")))

        assertEquals(1, kicks.get())
        val sent = data(outbox().single().data)
        assertEquals(setOf("name", "note"), sent.keys)
        assertEquals("Oat milk", sent["name"]!!.jsonPrimitive.content)
        awaitUntil { vm.state.value.items.single().name == "Oat milk" }
        assertEquals("l", vm.state.value.items.single().unit)
    }

    @Test
    fun `PANT-02 saveItem refuses a blank name`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        val vm = viewModel().ready()
        awaitUntil { vm.state.value.items.size == 1 }

        assertFalse(vm.saveItem(vm.state.value.items.single(), ItemDraft(name = " ")))

        assertEquals(0, outbox().size)
    }

    @Test
    fun `PANT-02 openNew starts in the selected place, or the first place under All`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val vm = viewModel().ready()

        vm.openNew(null)
        assertEquals(ItemSheetState.New("l1"), vm.state.value.sheet)
        vm.openNew("l3")
        assertEquals(ItemSheetState.New("l3"), vm.state.value.sheet)
        vm.closeSheet()
        assertNull(vm.state.value.sheet)
    }

    @Test
    fun `PANT-02 the edit sheet keeps the row it opened with, and closes when a pull soft-deletes the item`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        val vm = viewModel().ready()
        awaitUntil { vm.state.value.items.size == 1 }
        val opened = vm.state.value.items.single()
        vm.open(opened)

        // A pull changes the unit while the sheet is open: the snapshot does not follow it.
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "g")
        awaitUntil { vm.state.value.items.single().unit == "g" }
        assertEquals(ItemSheetState.Edit(opened), vm.state.value.sheet)

        seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "g", deletedAt = "2026-11-28T09:00:00.000Z")
        awaitUntil { vm.state.value.sheet == null }
    }

    @Test
    fun `PANT-02 AC3 a delete hides the row at once, undo inside the window writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        val undo = CompletableDeferred<Unit>()
        val kicks = AtomicInteger()
        val vm = viewModel(kicks, undo = undo).ready()
        awaitUntil { vm.state.value.items.size == 1 }
        vm.open(vm.state.value.items.single())

        vm.delete(vm.state.value.items.single())

        assertNull(vm.state.value.sheet)
        awaitUntil { vm.state.value.items.isEmpty() && vm.state.value.pending.size == 1 }
        assertEquals("Deleted Milk", vm.state.value.pending.single().message)
        assertEquals(0, vm.state.value.rows.first().items)

        vm.undo("p1")

        awaitUntil { vm.state.value.items.size == 1 && vm.state.value.pending.isEmpty() }
        undo.complete(Unit)
        delay(100)
        assertEquals(0, outbox().size)
        assertEquals(0, kicks.get())
    }

    @Test
    fun `PANT-02 AC3 the window ending soft-deletes the item once, queues one delete and kicks`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        val undo = CompletableDeferred<Unit>()
        val kicks = AtomicInteger()
        val vm = viewModel(kicks, undo = undo).ready()
        awaitUntil { vm.state.value.items.size == 1 }

        vm.delete(vm.state.value.items.single())
        awaitUntil { vm.state.value.pending.size == 1 }
        undo.complete(Unit)

        // What is left (the default 1) is queued as `discarded` first, then the delete.
        awaitUntil { outbox().size == 2 && vm.state.value.pending.isEmpty() }
        assertEquals(listOf("delta", "delete"), outbox().map { it.op })
        assertEquals(listOf("p1", "p1"), outbox().map { it.rowId })
        assertEquals(1, kicks.get())
        assertTrue(vm.state.value.items.isEmpty())
        // Undo after the write has nothing to cancel.
        vm.undo("p1")
        delay(100)
        assertEquals(1, outbox().size)
    }

    @Test
    fun `PANT-02 a committed delete never shows the row again, and stops hiding it once the read has dropped it`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        val undo = CompletableDeferred<Unit>()
        val vm = viewModel(undo = undo).ready()
        awaitUntil { vm.state.value.items.size == 1 }
        val seen = java.util.Collections.synchronizedList(mutableListOf<PantryUiState>())
        scope.launch { vm.state.collect { seen.add(it) } }

        vm.delete(vm.state.value.items.single())
        awaitUntil { vm.state.value.pending.size == 1 }
        seen.clear()
        undo.complete(Unit)
        awaitUntil { outbox().size == 1 && vm.state.value.pending.isEmpty() }
        delay(200)

        // Not one state between the commit and the read dropping the row listed it again.
        assertTrue(seen.none { s -> s.items.any { it.id == "p1" } })
        assertTrue(vm.state.value.items.isEmpty())

        // Settling was cleared once the read dropped the row: the same id coming back from a pull shows again.
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        awaitUntil { vm.state.value.items.size == 1 }
    }

    @Test
    fun `PANT-02 flush writes a waiting delete once, and the timer finishing later does not write it again`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        val undo = CompletableDeferred<Unit>()
        val vm = viewModel(undo = undo).ready()
        awaitUntil { vm.state.value.items.size == 1 }
        vm.delete(vm.state.value.items.single())
        awaitUntil { vm.state.value.pending.size == 1 }

        vm.flush()
        vm.flush()
        undo.complete(Unit)

        awaitUntil { outbox().size == 2 && vm.state.value.pending.isEmpty() }
        delay(100)
        assertEquals(listOf("delta", "delete"), outbox().map { it.op })
    }

    @Test
    fun `PANT-02 an error on the timer path is swallowed and the item comes back`() = runBlocking<Unit> {
        // The registry has household 1 open; the view model belongs to 2, as after a switch.
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        val undo = CompletableDeferred<Unit>()
        val kicks = AtomicInteger()
        val other = uuid(2)
        val vm = viewModel(kicks, undo = undo, householdId = other)
        scope.launch { vm.state.collect { } }

        vm.delete(item("p1", "Milk", "l1"))
        awaitUntil { vm.state.value.pending.size == 1 }
        undo.complete(Unit)

        awaitUntil { vm.state.value.pending.isEmpty() }
        delay(100)
        assertEquals(0, kicks.get())
        assertEquals(0, outbox().size)
        // The open household's row is untouched.
        assertEquals(1, registry.pantryItemRows(household).first().size)
    }

    @Test
    fun `PANT-02 a delete scoped to another household throws and touches nothing`() = runBlocking<Unit> {
        registry.open(household)
        seedItem(registry, hid, "p1", "Milk")

        var thrown = false
        try {
            registry.deletePantryItem(uuid(2), "p1", now)
        } catch (_: DatabaseNotOpenException) {
            thrown = true
        }

        assertTrue(thrown)
        assertEquals(1, registry.pantryItemRows(household).first().size)
        assertEquals(0, outbox().size)
    }

    @Test
    fun `PANT-02 a delete still inside its window is committed to its household when the flush runs before the switch`() = runBlocking<Unit> {
        val other = uuid(2)
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        val flushes = com.abodenestly.ui.PendingFlushes()
        val vm = viewModel().ready()
        flushes.pantry = { vm.flushNow() }
        awaitUntil { vm.state.value.items.size == 1 }
        vm.delete(vm.state.value.items.single())
        awaitUntil { vm.state.value.pending.size == 1 }

        // What the app shell does: await the flush, then open the next household.
        flushes.run()
        // flushNow returns only after the local write: no polling needed.
        assertEquals(listOf("delta", "delete"), outbox().map { it.op })
        registry.open(other)

        assertEquals(0, outbox().size)
        assertTrue(vm.state.value.pending.isEmpty())
        registry.open(household)
        assertEquals(listOf("delta", "delete"), outbox().map { it.op })
        assertTrue(registry.pantryItemRows(household).first().isEmpty())
    }

    @Test
    fun `PANT-02 cancelling the caller during a flush still writes every waiting delete`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        seedItem(registry, hid, "p2", "Eggs", locationId = "l1")
        val vm = viewModel().ready()
        awaitUntil { vm.state.value.items.size == 2 }
        vm.state.value.items.forEach { vm.delete(it) }
        awaitUntil { vm.state.value.pending.size == 2 }

        val flushing = scope.launch { vm.flushNow() }
        flushing.cancel()
        flushing.join()
        awaitUntil { vm.state.value.pending.isEmpty() }

        assertEquals(listOf("delta", "delete", "delta", "delete"), outbox().map { it.op })
        assertTrue(registry.pantryItemRows(household).first().isEmpty())
    }
}

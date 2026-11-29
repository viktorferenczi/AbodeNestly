package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.PantryItemRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/**
 * PANT-06 search and filter: the pure matching rule (same table as web `PantryFilter.test.tsx` and iOS `PantryFilterTests`),
 * and the view model's debounce on a real Room file. The 150 ms wait is held by the test, so nothing waits in real time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryFilterTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-29T08:00:00Z")
    private val today = LocalDate.of(2026, 11, 29)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        try {
            scope.cancel()
        } finally {
            registry.close()
        }
    }

    private fun item(id: String, name: String, location: String? = null, expires: String? = null) =
        PantryItemRecord(id, name, location, 1.0, null, "2026-11-20", expires, null)

    private fun place(id: String, name: String, kind: LocationKind) = LocationRow(id, name, kind)

    private val places = listOf(place("l1", "Fridge", LocationKind.FRIDGE), place("l2", "Freezer", LocationKind.FREEZER), place("l3", "Pantry", LocationKind.PANTRY))

    private fun names(items: List<PantryItemRecord>) = items.map { it.name }

    // --- pure logic ---

    @Test
    fun `PANT-06 AC1 filter matches the trimmed query as a substring of the name, ignoring case and accents`() {
        val items = listOf(item("1", "Milk"), item("2", "Oat MILK"), item("3", "Crème fraîche"), item("4", "Rice"))

        assertEquals(listOf("Milk", "Oat MILK"), names(PantryItems.filter(items, "milk")))
        assertEquals(listOf("Milk", "Oat MILK"), names(PantryItems.filter(items, "  MiLk \n")))
        assertEquals(listOf("Oat MILK"), names(PantryItems.filter(items, "t mi")))
        // Accents fold on both sides.
        assertEquals(listOf("Crème fraîche"), names(PantryItems.filter(items, "creme")))
        assertEquals(listOf("Crème fraîche"), names(PantryItems.filter(items, "FRAICHE")))
        assertEquals(listOf("Crème fraîche"), names(PantryItems.filter(items, "crème")))
        assertTrue(PantryItems.filter(items, "zzz").isEmpty())
    }

    @Test
    fun `PANT-06 AC1 an empty or blank query keeps everything, in order`() {
        val items = listOf(item("1", "Milk"), item("2", "Rice"))
        assertEquals(items, PantryItems.filter(items, ""))
        assertEquals(items, PantryItems.filter(items, "   "))
        assertTrue(PantryItems.filter(emptyList(), "milk").isEmpty())
    }

    @Test
    fun `PANT-06 AC2 the location filter drops the other places, with or without a search`() {
        val items = listOf(item("1", "Milk", "l1"), item("2", "Oat milk", "l2"), item("3", "Rice", "l3"), item("4", "Milkshake", "l1"))

        val fridge = PantryItems.rows(PantryItems.filter(items, ""), places, "l1")
        assertEquals(listOf("l1"), fridge.map { it.id })
        assertEquals(listOf("Milk", "Milkshake"), names(fridge.single().items))

        // Combined: the chip and the text both apply.
        val combined = PantryItems.rows(PantryItems.filter(items, "shake"), places, "l1")
        assertEquals(listOf("Milkshake"), names(combined.single().items))
        assertTrue(PantryItems.rows(PantryItems.filter(items, "rice"), places, "l1").single().items.isEmpty())

        // Under All, a place with no match leaves out its group.
        val all = PantryItems.rows(PantryItems.filter(items, "milk"), places, null)
        assertEquals(listOf("l1", "l2"), all.map { it.id })
    }

    @Test
    fun `PANT-06 the no-match copy quotes the trimmed query and the hint says to try another name or place`() {
        assertEquals("No items match \"milk\"", PantryItems.noMatchTitle("milk"))
        assertEquals("Try another name or place.", PantryItems.NO_MATCH_HINT)
        assertEquals(150L, PantryItems.SEARCH_DEBOUNCE_MS)
    }

    // --- the view model ---

    /** Each wait the view model starts is one gate, so a test decides which debounce finishes. */
    private val gates = CopyOnWriteArrayList<CompletableDeferred<Unit>>()

    private fun viewModel(): PantryViewModel = PantryViewModel(
        household, registry, kick = { }, isOnline = MutableStateFlow(true),
        now = { now }, delayer = { CompletableDeferred<Unit>().await() }, today = { today },
        searchDelayer = { ms ->
            assertEquals(150L, ms)
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
        },
        scope = scope,
    )

    private suspend fun PantryViewModel.ready(items: Int): PantryViewModel {
        scope.launch { state.collect { } }
        awaitUntil { state.value.loaded && state.value.items.size == items }
        return this
    }

    private fun seedThree() {
        runBlocking { registry.open(household) }
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", expiresAt = "2026-11-30")
        seedItem(registry, hid, "p2", "Rice", locationId = "l3", expiresAt = "2026-11-30")
        seedItem(registry, hid, "p3", "Oat milk", locationId = "l2")
    }

    @Test
    fun `PANT-06 AC1 query does not change before the debounce, then it filters`() = runBlocking<Unit> {
        seedThree()
        val vm = viewModel().ready(3)

        vm.setSearch("  milk ")
        // The field shows what was typed at once; the filter waits.
        assertEquals("  milk ", vm.searchText.value)
        assertEquals("", vm.state.value.query)
        assertEquals(1, gates.size)

        gates.single().complete(Unit)
        awaitUntil { vm.state.value.query == "milk" }
        assertEquals(listOf("Milk", "Oat milk"), names(PantryItems.filter(vm.state.value.items, vm.state.value.query)).sorted())
    }

    @Test
    fun `PANT-06 typing again before the debounce ends starts the wait over`() = runBlocking<Unit> {
        seedThree()
        val vm = viewModel().ready(3)

        vm.setSearch("mi")
        vm.setSearch("milk")
        assertEquals(2, gates.size)
        // The first wait was cancelled: finishing it applies nothing.
        gates[0].complete(Unit)
        assertEquals("", vm.state.value.query)
        gates[1].complete(Unit)
        awaitUntil { vm.state.value.query == "milk" }
    }

    @Test
    fun `PANT-06 clearing the text applies at once, without waiting`() = runBlocking<Unit> {
        seedThree()
        val vm = viewModel().ready(3)
        vm.setSearch("milk")
        gates.single().complete(Unit)
        awaitUntil { vm.state.value.query == "milk" }

        vm.setSearch("")
        assertEquals("", vm.searchText.value)
        awaitUntil { vm.state.value.query == "" }
        // A blank text is cleared the same way, and starts no wait.
        vm.setSearch("milk")
        assertEquals(2, gates.size)
        vm.setSearch("   ")
        awaitUntil { vm.state.value.query == "" }
        gates[1].complete(Unit)
        assertEquals("", vm.state.value.query)
        assertEquals(2, gates.size)
    }

    @Test
    fun `PANT-06 an open stepper closes when the search hides its row and stays when it does not`() = runBlocking<Unit> {
        seedThree()
        val vm = viewModel().ready(3)

        vm.toggleAdjust("p2")
        assertEquals("p2", vm.adjusting.value)
        // "ric" still matches Rice, so its stepper stays open.
        vm.setSearch("ric")
        gates.last().complete(Unit)
        awaitUntil { vm.state.value.query == "ric" }
        assertEquals("p2", vm.adjusting.value)

        vm.setSearch("milk")
        gates.last().complete(Unit)
        awaitUntil { vm.state.value.query == "milk" }
        awaitUntil { vm.adjusting.value == null }
        assertNull(vm.adjusting.value)
    }

    @Test
    fun `PANT-06 Eat soon is not filtered by the search`() = runBlocking<Unit> {
        seedThree()
        val vm = viewModel().ready(3)

        vm.setSearch("oat")
        gates.single().complete(Unit)
        awaitUntil { vm.state.value.query == "oat" }

        // Milk and Rice both expire tomorrow and neither matches "oat": D3 still lists both.
        val soon = PantryItems.eatSoonGroups(vm.state.value.items, vm.state.value.today)
        assertEquals(listOf("p1", "p2"), soon.single().items.map { it.id }.sorted())
    }
}

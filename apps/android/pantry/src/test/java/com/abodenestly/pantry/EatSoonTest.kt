package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.PantryItemRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

/** PANT-05 logic: the grouping rules (same tables as web and iOS), and finishing an item through the view model on a real Room file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EatSoonTest {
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

    private fun item(id: String, name: String, expires: String?) = PantryItemRecord(id, name, "l1", 1.0, null, "2026-11-20", expires, null)

    private fun groups(vararg items: PantryItemRecord) = PantryItems.eatSoonGroups(items.toList(), today).map { it.key to it.items.map { row -> row.id } }

    // --- pure logic ---

    @Test
    fun `PANT-05 AC1 an item expiring tomorrow is listed under Tomorrow`() {
        assertEquals(listOf(EatSoonKey.Tomorrow to listOf("a")), groups(item("a", "Milk", "2026-11-29")))
        assertEquals("Tomorrow", PantryItems.eatSoonGroups(listOf(item("a", "Milk", "2026-11-29")), today).single().title)
    }

    @Test
    fun `PANT-05 AC2 day 7 is listed under This week and day 8 is not listed`() {
        assertEquals(listOf(EatSoonKey.Week to listOf("d7")), groups(item("d7", "Yoghurt", "2026-12-05")))
        assertEquals(emptyList<Pair<EatSoonKey, List<String>>>(), groups(item("d8", "Cheese", "2026-12-06")))
        assertEquals(listOf(EatSoonKey.Week to listOf("d2")), groups(item("d2", "Eggs", "2026-11-30")))
        assertEquals("This week", PantryItems.eatSoonGroups(listOf(item("d7", "Yoghurt", "2026-12-05")), today).single().title)
    }

    @Test
    fun `PANT-05 an expired item and one expiring today are both under Today`() {
        assertEquals(
            listOf(EatSoonKey.Today to listOf("old", "now")),
            groups(item("now", "Bread", "2026-11-28"), item("old", "Ham", "2026-11-01")),
        )
        assertEquals("Today", PantryItems.eatSoonGroups(listOf(item("now", "Bread", "2026-11-28")), today).single().title)
    }

    @Test
    fun `PANT-05 an item with no expiry or an unreadable one is never listed`() {
        assertEquals(emptyList<Pair<EatSoonKey, List<String>>>(), groups(item("a", "Salt", null), item("b", "Pepper", "soon"), item("c", "Sugar", "")))
    }

    @Test
    fun `PANT-05 rows are sorted by expiry and then by name ignoring case, and empty groups are left out`() {
        val result = groups(
            item("1", "banana", "2026-12-01"),
            item("2", "Apple", "2026-12-01"),
            item("3", "Cherry", "2026-11-30"),
            item("4", "Yoghurt", "2026-11-29"),
            item("5", "avocado", "2026-11-29"),
        )
        assertEquals(
            listOf(EatSoonKey.Tomorrow to listOf("5", "4"), EatSoonKey.Week to listOf("3", "2", "1")),
            result,
        )
    }

    // --- the view model ---

    private fun outbox() = runBlocking { registry.outboxForTesting().filter { it.tableName == "pantry_item" } }

    private fun viewModel(kicks: AtomicInteger = AtomicInteger(), undo: CompletableDeferred<Unit> = CompletableDeferred()) = PantryViewModel(
        household, registry, kick = { kicks.incrementAndGet() }, isOnline = MutableStateFlow(true),
        now = { now }, delayer = { undo.await() }, today = { today }, scope = scope,
    )

    private suspend fun PantryViewModel.ready(): PantryViewModel {
        scope.launch { state.collect { } }
        awaitUntil { state.value.loaded && state.value.rows.size == 3 }
        return this
    }

    @Test
    fun `PANT-05 AC3 finishing as Used hides the row, and after the window queues a used movement and then the delete`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", quantity = 2.0, expiresAt = "2026-11-29")
        val undo = CompletableDeferred<Unit>()
        val kicks = AtomicInteger()
        val vm = viewModel(kicks, undo).ready()
        awaitUntil { vm.state.value.items.size == 1 }

        vm.finish(vm.state.value.items.single(), FinishReason.Used)

        awaitUntil { vm.state.value.items.isEmpty() && vm.state.value.pending.size == 1 }
        assertEquals("Used Milk", vm.state.value.pending.single().message)
        undo.complete(Unit)
        awaitUntil { outbox().size == 2 && vm.state.value.pending.isEmpty() }
        assertEquals(listOf("delta", "delete"), outbox().map { it.op })
        val sent = Json.parseToJsonElement(outbox().first().data).jsonObject
        assertEquals("used", sent["reason"]!!.jsonPrimitive.content)
        assertEquals(-2.0, sent["delta"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(1, kicks.get())
    }

    @Test
    fun `PANT-05 AC4 finishing as Discarded queues a discarded movement and then the delete`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", expiresAt = "2026-11-29")
        val undo = CompletableDeferred<Unit>()
        val vm = viewModel(undo = undo).ready()
        awaitUntil { vm.state.value.items.size == 1 }

        vm.finish(vm.state.value.items.single(), FinishReason.Discarded)
        awaitUntil { vm.state.value.pending.size == 1 }
        assertEquals("Discarded Milk", vm.state.value.pending.single().message)
        undo.complete(Unit)

        awaitUntil { outbox().size == 2 && vm.state.value.pending.isEmpty() }
        assertEquals(listOf("delta", "delete"), outbox().map { it.op })
        assertEquals("discarded", Json.parseToJsonElement(outbox().first().data).jsonObject["reason"]!!.jsonPrimitive.content)
    }

    @Test
    fun `PANT-05 undo inside the window writes nothing and the row comes back`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", expiresAt = "2026-11-29")
        val undo = CompletableDeferred<Unit>()
        val kicks = AtomicInteger()
        val vm = viewModel(kicks, undo).ready()
        awaitUntil { vm.state.value.items.size == 1 }

        vm.finish(vm.state.value.items.single(), FinishReason.Used)
        awaitUntil { vm.state.value.pending.size == 1 }
        vm.undo("p1")

        awaitUntil { vm.state.value.items.size == 1 && vm.state.value.pending.isEmpty() }
        undo.complete(Unit)
        delay(100)
        assertEquals(0, outbox().size)
        assertEquals(0, kicks.get())
    }

    @Test
    fun `PANT-05 flushNow writes the waiting finishes with their own reasons`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", expiresAt = "2026-11-29")
        seedItem(registry, hid, "p2", "Ham", locationId = "l1", expiresAt = "2026-11-30")
        val vm = viewModel().ready()
        awaitUntil { vm.state.value.items.size == 2 }
        val milk = vm.state.value.items.single { it.id == "p1" }
        val ham = vm.state.value.items.single { it.id == "p2" }

        vm.finish(milk, FinishReason.Used)
        vm.finish(ham, FinishReason.Discarded)
        awaitUntil { vm.state.value.pending.size == 2 }
        vm.flushNow()

        awaitUntil { outbox().size == 4 && vm.state.value.pending.isEmpty() }
        val reasons = outbox().filter { it.op == "delta" }.associate { it.rowId to Json.parseToJsonElement(it.data).jsonObject["reason"]!!.jsonPrimitive.content }
        assertEquals(mapOf("p1" to "used", "p2" to "discarded"), reasons)
        assertEquals(2, outbox().count { it.op == "delete" })
        assertTrue(vm.state.value.items.isEmpty())
    }

    @Test
    fun `PANT-05 D1 delete still says Deleted and queues discarded`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        val undo = CompletableDeferred<Unit>()
        val vm = viewModel(undo = undo).ready()
        awaitUntil { vm.state.value.items.size == 1 }

        vm.delete(vm.state.value.items.single())
        awaitUntil { vm.state.value.pending.size == 1 }
        assertEquals("Deleted Milk", vm.state.value.pending.single().message)
        assertEquals(FinishReason.Deleted, vm.state.value.pending.single().reason)
        undo.complete(Unit)

        awaitUntil { outbox().size == 2 && vm.state.value.pending.isEmpty() }
        assertEquals("discarded", Json.parseToJsonElement(outbox().first().data).jsonObject["reason"]!!.jsonPrimitive.content)
    }
}

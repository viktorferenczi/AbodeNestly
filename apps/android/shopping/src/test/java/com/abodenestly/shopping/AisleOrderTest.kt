package com.abodenestly.shopping

import android.content.Context
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.sync.AisleOrder
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ItemNameRow
import com.abodenestly.sync.ListItemEntity
import com.abodenestly.sync.ListItemRecord
import com.abodenestly.sync.StoreEntity
import com.abodenestly.sync.StoreItemOrderEntity
import com.abodenestly.sync.StoreOrderRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

private fun item(name: String, created: String, id: String = name) =
    ListItemRecord(id = id, listId = "l1", name = name, nameKey = name.lowercase(), checked = false, deletedAt = null, createdAt = created)

private fun order(store: String, key: String, position: Double) = StoreOrderRecord(store, key, position, 1)

/** SHOP-06 logic: the pure rules (same tables as web and iOS), then C5 and the list sort on a real Room file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AisleOrderTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val store = uuid(5).toString()
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    // --- pure logic ---

    @Test
    fun `SHOP-06 AC1 learned items sort by ascending position`() {
        val milk = item("Milk", "2026-11-01T10:00:00.000Z")
        val eggs = item("Eggs", "2026-11-01T10:01:00.000Z")
        val orders = listOf(order("s1", "milk", 2.0), order("s1", "eggs", 1.0))
        assertEquals(listOf("Eggs", "Milk"), AisleOrder.sort(listOf(milk, eggs), orders, "s1").map { it.name })
    }

    @Test
    fun `SHOP-06 AC2 an item with no row goes after the learned ones, oldest first`() {
        val a = item("Apples", "2026-11-01T10:00:00.000Z")
        val b = item("Bread", "2026-11-01T10:01:00.000Z")
        val c = item("Cheese", "2026-11-01T10:02:00.000Z")
        val orders = listOf(order("s1", "cheese", 5.0))
        assertEquals(listOf("Cheese", "Apples", "Bread"), AisleOrder.sort(listOf(a, b, c), orders, "s1").map { it.name })
    }

    @Test
    fun `SHOP-06 AC3 a list without a store is oldest first and ignores positions`() {
        val a = item("Apples", "2026-11-01T10:00:00.000Z")
        val b = item("Bread", "2026-11-01T10:01:00.000Z")
        assertEquals(listOf("Apples", "Bread"), AisleOrder.sort(listOf(b, a), listOf(order("s1", "bread", 0.0)), null).map { it.name })
    }

    @Test
    fun `SHOP-06 another store's rows do not count and a name matches by its key`() {
        val milk = item("  MILK ", "2026-11-01T10:00:00.000Z")
        val eggs = item("Eggs", "2026-11-01T10:01:00.000Z")
        val orders = listOf(order("other", "eggs", 0.0), order("s1", "milk", 3.0))
        assertEquals(listOf("  MILK ", "Eggs"), AisleOrder.sort(listOf(eggs, milk), orders, "s1").map { it.name })
    }

    @Test
    fun `SHOP-06 equal positions keep oldest first`() {
        val a = item("A", "2026-11-01T10:00:00.000Z")
        val b = item("B", "2026-11-01T10:01:00.000Z")
        val orders = listOf(order("s1", "a", 1.0), order("s1", "b", 1.0))
        assertEquals(listOf("A", "B"), AisleOrder.sort(listOf(b, a), orders, "s1").map { it.name })
    }

    @Test
    fun `SHOP-06 moveTarget refuses no-ops and out-of-range moves`() {
        assertNull(AisleOrder.moveTarget(1, 1, 3))
        assertNull(AisleOrder.moveTarget(0, 3, 3))
        assertNull(AisleOrder.moveTarget(-1, 0, 3))
        assertEquals(2, AisleOrder.moveTarget(0, 2, 3))
    }

    @Test
    fun `SHOP-06 names show the latest spelling of a key`() {
        val names = AisleOrder.names(listOf(ItemNameRow("Milk", "2026-11-02T10:00:00.000Z"), ItemNameRow("milk", "2026-11-01T10:00:00.000Z")))
        assertEquals("Milk", names["milk"])
    }

    private fun rows(vararg positions: Double) = positions.mapIndexed { i, p -> StoreOrderRecord("s1", "k$i", p, 1) }

    /** The keys in walking order once the plan's writes are applied. */
    private fun landed(input: List<StoreOrderRecord>, from: Int, to: Int): List<String> {
        val position = input.associate { it.nameKey to it.meanPosition }.toMutableMap()
        for (write in AisleOrder.planMove(input, from, to)) position[write.nameKey] = write.position
        return input.map { it.nameKey }.sortedWith(compareBy({ position[it]!! }, { it }))
    }

    @Test
    fun `SHOP-06 planMove puts the row between its new neighbours with one write`() {
        assertEquals(listOf(1.5), AisleOrder.planMove(rows(0.0, 1.0, 2.0), 0, 1).map { it.position })
        assertEquals(listOf(31.0), AisleOrder.planMove(rows(10.0, 20.0, 30.0), 0, 2).map { it.position })
        assertEquals(listOf(9.0), AisleOrder.planMove(rows(10.0, 20.0, 30.0), 2, 0).map { it.position })
    }

    @Test
    fun `SHOP-06 planMove lands at the target index over gaps, ties and fractions`() {
        val layouts = listOf(
            doubleArrayOf(0.0, 1.0, 2.0, 3.0), doubleArrayOf(10.0, 20.0, 30.0, 40.0),
            doubleArrayOf(1.0, 1.0, 1.0, 1.0), doubleArrayOf(0.0, 0.5, 0.75, 3.0),
        )
        for (layout in layouts) {
            val input = rows(*layout)
            for (from in input.indices) for (to in input.indices) {
                if (from == to) continue
                val expected = input.map { it.nameKey }.filter { it != "k$from" }.toMutableList().also { it.add(to, "k$from") }
                assertEquals("${layout.toList()} $from->$to", expected, landed(input, from, to))
            }
        }
    }

    @Test
    fun `SHOP-06 planMove renumbers the rows whose position is not their index when the neighbours tie`() {
        val plan = AisleOrder.planMove(rows(1.0, 1.0, 1.0), 0, 1)
        assertEquals(listOf("k1", "k2"), plan.map { it.nameKey })
        assertEquals(listOf(0.0, 2.0), plan.map { it.position })
    }

    // --- the list and C5 on Room ---

    private fun seedStore() = runBlocking { registry.withSearchDao { it.upsertStore(StoreEntity(store, hid, "Test Market")) } }

    private fun seedItem(id: String, name: String, created: String) = runBlocking {
        registry.withSearchDao { it.upsertListItem(ListItemEntity(id, hid, "l1", name, nameKey = name.lowercase(), createdAt = created)) }
    }

    private fun seedOrders(vararg positions: Pair<String, Double>) = runBlocking {
        registry.withSearchDao { dao -> positions.forEach { (key, p) -> dao.upsertStoreItemOrder(StoreItemOrderEntity(store, key, hid, p, 2)) } }
    }

    private fun listModel() = ListDetailViewModel(
        household, "l1", uuid(7), registry, kick = { }, isOnline = MutableStateFlow(true), now = { now }, scope = scope,
    )

    private fun detailModel(api: FakeApiService? = FakeApiService(), online: Boolean = true) =
        StoreDetailViewModel(household, store, registry, api, MutableStateFlow(online), scope = scope)

    private suspend fun StoreDetailViewModel.ready(rows: Int): StoreDetailViewModel {
        awaitUntil { state.value.loaded && state.value.rows.size == rows }
        return this
    }

    @Test
    fun `SHOP-06 AC1 the open list follows the learned order of its store and AC3 plain order returns without one`() = runBlocking<Unit> {
        registry.open(household)
        seedStore()
        createList(registry, household, "Groceries", store, now, "l1")
        seedItem("i1", "Milk", "2026-11-01T10:00:00.000Z")
        seedItem("i2", "Eggs", "2026-11-01T10:01:00.000Z")
        seedItem("i3", "Zucchini", "2026-11-01T10:02:00.000Z")
        val vm = listModel()
        awaitUntil { vm.state.value.loaded && vm.state.value.detail.items.size == 3 }
        assertEquals(listOf("Milk", "Eggs", "Zucchini"), vm.state.value.unchecked.map { it.name })

        seedOrders("eggs" to 1.0, "milk" to 2.0)
        awaitUntil { vm.state.value.orders.size == 2 }
        assertEquals(listOf("Eggs", "Milk", "Zucchini"), vm.state.value.unchecked.map { it.name })

        vm.onEvent(ListDetailEvent.SetStore(null))
        awaitUntil { vm.state.value.currentStoreId == null }
        assertEquals(listOf("Milk", "Eggs", "Zucchini"), vm.state.value.unchecked.map { it.name })
    }

    @Test
    fun `SHOP-06 AC4 the rows come first stop first, with the names as typed`() = runBlocking<Unit> {
        registry.open(household)
        seedStore()
        createList(registry, household, "Groceries", store, now, "l1")
        seedItem("i1", "Oat Milk", "2026-11-01T10:00:00.000Z")
        seedOrders("bread" to 3.0, "oat milk" to 1.0)
        val vm = detailModel().ready(2)
        assertEquals(listOf("Oat Milk", "bread"), vm.state.value.rows.map { it.name })
    }

    @Test
    fun `SHOP-06 AC4 a move writes a position between the new neighbours with 5 samples, to the server and then locally`() = runBlocking<Unit> {
        registry.open(household)
        seedStore()
        seedOrders("eggs" to 0.0, "milk" to 1.0, "bread" to 2.0)
        val api = FakeApiService()
        val vm = detailModel(api).ready(3)

        assertTrue(vm.move(0, 1))

        val call = api.calls.filterIsInstance<FakeApiService.Call.UpsertStoreItemOrder>().single()
        assertEquals("eggs", call.nameKey)
        assertEquals(1.5, call.meanPosition, 0.0)
        assertEquals(5, call.samples)
        awaitUntil { vm.state.value.rows.map { it.nameKey } == listOf("milk", "eggs", "bread") }
        assertFalse(vm.state.value.writeFailed)
    }

    @Test
    fun `SHOP-06 a refused write changes nothing locally and shows the failure`() = runBlocking<Unit> {
        registry.open(household)
        seedStore()
        seedOrders("eggs" to 0.0, "milk" to 1.0)
        val api = FakeApiService().apply { storeItemOrderResult = ApiResult.Failure(ApiFailure.Network) }
        val vm = detailModel(api).ready(2)

        assertFalse(vm.move(0, 1))

        assertTrue(vm.state.value.writeFailed)
        assertEquals(listOf("eggs", "milk"), vm.state.value.rows.map { it.nameKey })
        assertEquals(listOf(0.0, 1.0), registry.storeOrdersOf(household, store).sortedBy { it.meanPosition }.map { it.meanPosition })
    }

    @Test
    fun `SHOP-06 a move to the same place or off the end writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        seedStore()
        seedOrders("eggs" to 0.0, "milk" to 1.0)
        val api = FakeApiService()
        val vm = detailModel(api).ready(2)
        assertFalse(vm.move(1, 1))
        assertFalse(vm.move(0, 2))
        assertTrue(api.calls.isEmpty())
    }

    @Test
    fun `SHOP-06 AC5 reset forgets the store's rows locally after the server accepted`() = runBlocking<Unit> {
        registry.open(household)
        seedStore()
        seedOrders("eggs" to 0.0, "milk" to 1.0)
        val api = FakeApiService()
        val vm = detailModel(api).ready(2)
        vm.askReset()
        assertTrue(vm.state.value.confirmingReset)

        assertTrue(vm.resetLearning())

        assertFalse(vm.state.value.confirmingReset)
        assertEquals(1, api.calls.filterIsInstance<FakeApiService.Call.DeleteStoreItemOrders>().size)
        awaitUntil { vm.state.value.rows.isEmpty() }
        assertTrue(registry.observeStores(household).first().all { it.learned == 0 })
    }

    @Test
    fun `SHOP-06 a refused reset keeps the rows`() = runBlocking<Unit> {
        registry.open(household)
        seedStore()
        seedOrders("eggs" to 0.0, "milk" to 1.0)
        val api = FakeApiService().apply { storeItemOrderResult = ApiResult.Failure(ApiFailure.Network) }
        val vm = detailModel(api).ready(2)
        assertFalse(vm.resetLearning())
        assertTrue(vm.state.value.writeFailed)
        assertEquals(2, vm.state.value.rows.size)
    }
}

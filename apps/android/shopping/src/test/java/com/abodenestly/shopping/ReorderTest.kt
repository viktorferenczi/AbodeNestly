package com.abodenestly.shopping

import android.content.Context
import com.abodenestly.sync.AisleOrder
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ItemPosition
import com.abodenestly.sync.ListItemRecord
import com.abodenestly.sync.StoreOrderRecord
import com.abodenestly.sync.queuedOrders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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

/** SHOP-07 unit tests: AC2 `manual_position` equals the drop index, AC3 the store order is taught (queued) when the list has a store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReorderTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val store = uuid(5).toString()
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun item(id: String, name: String, position: Int? = null, at: Int = 0) =
        ListItemRecord(id, "l1", name, name.lowercase(), false, null, "2026-11-01T10:0$at:00.000Z", manualPosition = position)

    private fun viewModel() = ListDetailViewModel(household, "l1", uuid(7), registry, kick = { }, isOnline = MutableStateFlow(false), now = { now }, scope = scope)

    @Test
    fun `AC2 reorderPlan gives every row its index and writes only the rows that changed`() {
        val rows = listOf(item("a", "A", at = 0), item("b", "B", at = 1), item("c", "C", at = 2))
        assertEquals(listOf(ItemPosition("c", 0), ItemPosition("a", 1), ItemPosition("b", 2)), AisleOrder.reorderPlan(rows, 2, 0))
        // Already positioned rows are not rewritten: only a and b swap.
        val placed = listOf(item("a", "A", 0), item("b", "B", 1), item("c", "C", 2))
        assertEquals(listOf(ItemPosition("b", 0), ItemPosition("a", 1)), AisleOrder.reorderPlan(placed, 1, 0))
        assertTrue(AisleOrder.reorderPlan(rows, 1, 1).isEmpty())
        assertTrue(AisleOrder.reorderPlan(rows, 0, 3).isEmpty())
    }

    @Test
    fun `dragged rows sort before the learned order and the rest, with and without a store`() {
        val rows = listOf(item("a", "A", at = 0), item("b", "B", position = 1, at = 1), item("c", "C", position = 0, at = 2))
        val orders = listOf(StoreOrderRecord(store, "a", 0.0, 2))
        assertEquals(listOf("c", "b", "a"), AisleOrder.sort(rows, orders, store).map { it.id })
        assertEquals(listOf("c", "b", "a"), AisleOrder.sort(rows, emptyList(), null).map { it.id })
    }

    @Test
    fun `AC2 a drop stores manual_position at the drop index as outbox upserts`() = runBlocking<Unit> {
        seedReorder(registry, household, store, now = now)
        val vm = viewModel()
        awaitUntil { vm.state.value.loaded && vm.state.value.detail.items.size == 3 }
        assertEquals(listOf("Milk", "Eggs", "Bread"), vm.state.value.unchecked.map { it.name })

        vm.onEvent(ListDetailEvent.Drop(2, 0))
        awaitUntil { vm.state.value.unchecked.map { it.name } == listOf("Bread", "Milk", "Eggs") }
        assertEquals(listOf(0, 1, 2), vm.state.value.unchecked.map { it.manualPosition })
        val mutations = registry.outboxForTesting().filter { it.tableName == "list_item" }
        assertEquals(3, mutations.size)
        val written = mutations.map { it.rowId to (Json.parseToJsonElement(it.data) as JsonObject)["manual_position"]!!.jsonPrimitive.content }
        assertEquals(setOf("i2" to "0", "i0" to "1", "i1" to "2"), written.toSet())
    }

    @Test
    fun `AC3 with a store the drop queues one teach at the drop index with 5 samples, and without a store none`() = runBlocking<Unit> {
        seedReorder(registry, household, store, now = now)
        val vm = viewModel()
        awaitUntil { vm.state.value.loaded && vm.state.value.detail.items.size == 3 && vm.state.value.currentStoreId != null }
        vm.onEvent(ListDetailEvent.Drop(2, 0))
        awaitUntil { registry.queuedOrders(household).isNotEmpty() }
        val queued = registry.queuedOrders(household).single()
        assertEquals(store, queued.storeId)
        assertEquals("bread", queued.nameKey)
        assertEquals(0.0, queued.meanPosition, 0.0)
        assertEquals(5, queued.samples)
        // The local learned row is replaced at once, so the screen reads it offline.
        awaitUntil { vm.state.value.orders.any { it.nameKey == "bread" && it.meanPosition == 0.0 && it.samples == 5 } }
    }

    @Test
    fun `AC3 a list without a store teaches nothing`() = runBlocking<Unit> {
        seedReorder(registry, household, store, withStore = false, now = now)
        val vm = viewModel()
        awaitUntil { vm.state.value.loaded && vm.state.value.detail.items.size == 3 }
        vm.onEvent(ListDetailEvent.Drop(0, 1))
        awaitUntil { registry.outboxForTesting().any { it.tableName == "list_item" } }
        assertTrue(registry.queuedOrders(household).isEmpty())
    }
}

package com.abodenestly.shopping

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ListItemEntity
import com.abodenestly.sync.PantryItemEntity
import com.abodenestly.sync.restockDelta
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** PANT-15: Yes on "Restock pantry?" queues one restocked delta and moves the local quantity; No writes nothing (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestockTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = CompletableDeferred<Unit>()
    private val kicks = AtomicInteger()

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun viewModel(quantity: Double?, stock: Double = 3.0, deleted: Boolean = false): ListDetailViewModel {
        runBlocking {
            registry.open(household)
            createList(registry, household, "Groceries", null, now, "l1")
            registry.withSearchDao {
                it.upsertPantryItem(PantryItemEntity("p1", hid, "Eggs", if (deleted) "2026-11-02T00:00:00.000Z" else null, quantity = stock))
                it.upsertListItem(
                    ListItemEntity(
                        "i1", hid, "l1", "Eggs", nameKey = "eggs", checked = false, quantity = quantity, source = "pantry",
                        pantryItemId = "p1", createdAt = "2026-11-01T00:00:00.000Z",
                    ),
                )
            }
        }
        val vm = ListDetailViewModel(
            household, "l1", uuid(7), registry, kick = { kicks.incrementAndGet() }, isOnline = MutableStateFlow(false),
            delayer = { gate.await() }, now = { now }, newId = { "n1" }, scope = scope,
        )
        vm.setPantryOn(true)
        waitUntil { vm.state.value.loaded && vm.state.value.detail.items.isNotEmpty() }
        return vm
    }

    private fun waitUntil(condition: () -> Boolean) = runBlocking {
        withTimeout(15_000) { while (!condition()) delay(10) }
    }

    private fun deltas() = runBlocking { registry.outboxForTesting().filter { it.tableName == "pantry_item" && it.op == "delta" } }

    private fun quantity() = runBlocking { registry.pantryQuantityForTesting(household, "p1") }

    @Test
    fun `PANT-15: the delta is the list quantity, or 1 when it is empty`() {
        assertEquals(2.0, restockDelta(2.0), 0.0)
        assertEquals(1.0, restockDelta(null), 0.0)
        assertEquals(1.0, restockDelta(0.0), 0.0)
    }

    @Test
    fun `PANT-15: AC1 Yes queues a restocked delta of the list quantity, moves the local quantity and kicks sync`() {
        val vm = viewModel(quantity = 2.0)
        vm.onEvent(ListDetailEvent.Check("i1"))
        vm.onEvent(ListDetailEvent.RestockAnswer(true))
        waitUntil { deltas().isNotEmpty() && kicks.get() > 0 }
        val delta = deltas().single()
        assertEquals("p1", delta.rowId)
        assertTrue(delta.data.contains("\"restocked\"") && delta.data.contains("2"))
        assertEquals(5.0, quantity()!!, 0.0)
    }

    @Test
    fun `PANT-15: AC2 and AC4 an empty quantity restocks 1, offline`() {
        val vm = viewModel(quantity = null)
        vm.onEvent(ListDetailEvent.Check("i1"))
        vm.onEvent(ListDetailEvent.RestockAnswer(true))
        waitUntil { deltas().isNotEmpty() }
        assertEquals(4.0, quantity()!!, 0.0)
    }

    @Test
    fun `PANT-15: AC3 No queues no movement`() {
        val vm = viewModel(quantity = 2.0)
        vm.onEvent(ListDetailEvent.Check("i1"))
        vm.onEvent(ListDetailEvent.RestockAnswer(false))
        runBlocking { delay(300) }
        assertTrue(deltas().isEmpty())
        assertEquals(3.0, quantity()!!, 0.0)
        assertNull(vm.state.value.restock)
    }

    @Test
    fun `PANT-15: a deleted pantry item is not restocked`() {
        val vm = viewModel(quantity = 2.0, deleted = true)
        vm.onEvent(ListDetailEvent.Check("i1"))
        vm.onEvent(ListDetailEvent.RestockAnswer(true))
        runBlocking { delay(300) }
        assertTrue(deltas().isEmpty())
    }
}

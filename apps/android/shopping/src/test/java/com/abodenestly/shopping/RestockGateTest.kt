package com.abodenestly.shopping

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ListItemEntity
import com.abodenestly.sync.PantryItemEntity
import com.abodenestly.sync.restockDelta
import java.time.Instant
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** X2: "Restock pantry?" is offered, and a movement written, only while the pantry module is on and the line came from the pantry. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestockGateTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = CompletableDeferred<Unit>()

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun viewModel(pantryOn: Boolean, source: String = "pantry", quantity: Double? = 2.0): ListDetailViewModel {
        runBlocking {
            registry.open(household)
            createList(registry, household, "Groceries", null, now, "l1")
            registry.withSearchDao {
                it.upsertPantryItem(PantryItemEntity("p1", hid, "Eggs", null, quantity = 3.0))
                it.upsertListItem(
                    ListItemEntity(
                        "i1", hid, "l1", "Eggs", nameKey = "eggs", checked = false, quantity = quantity, source = source,
                        pantryItemId = "p1", createdAt = "2026-11-01T00:00:00.000Z",
                    ),
                )
            }
        }
        val vm = ListDetailViewModel(
            household, "l1", uuid(7), registry, kick = { }, isOnline = MutableStateFlow(true),
            delayer = { gate.await() }, now = { now }, newId = { "n1" }, scope = scope,
        )
        vm.setPantryOn(pantryOn)
        waitUntil { vm.state.value.loaded && vm.state.value.detail.items.isNotEmpty() }
        return vm
    }

    private fun waitUntil(condition: () -> Boolean) = runBlocking { withTimeout(15_000) { while (!condition()) delay(10) } }

    private fun movements() = runBlocking { registry.outboxForTesting().filter { it.tableName == "pantry_item" && it.op == "delta" } }

    private fun quantity() = runBlocking { registry.pantryQuantityForTesting(household, "p1") }

    @Test
    fun `X2 AC1 both modules on and a pantry source: the prompt appears and Yes queues the list quantity, or 1`() {
        val vm = viewModel(pantryOn = true)
        vm.onEvent(ListDetailEvent.Check("i1"))
        assertNotNull(vm.state.value.restock)
        vm.onEvent(ListDetailEvent.RestockAnswer(true))
        waitUntil { movements().isNotEmpty() }
        assertEquals(5.0, quantity()!!, 0.0)
        assertEquals(1.0, restockDelta(null), 0.0)
    }

    @Test
    fun `X2 AC2 only shopping on, checking off shows no prompt`() {
        val vm = viewModel(pantryOn = false)
        vm.onEvent(ListDetailEvent.Check("i1"))
        assertNull(vm.state.value.restock)
    }

    @Test
    fun `X2 AC3 pantry off with the pantry-sourced row still local, no prompt and no movement`() {
        val vm = viewModel(pantryOn = false)
        vm.onEvent(ListDetailEvent.Check("i1"))
        vm.onEvent(ListDetailEvent.RestockAnswer(true))
        runBlocking { delay(300) }
        assertTrue(movements().isEmpty())
        assertEquals(3.0, quantity()!!, 0.0)
    }

    @Test
    fun `X2 AC3 the module switched off while the prompt is open, Yes writes nothing`() {
        val vm = viewModel(pantryOn = true)
        vm.onEvent(ListDetailEvent.Check("i1"))
        assertNotNull(vm.state.value.restock)
        vm.setPantryOn(false)
        vm.onEvent(ListDetailEvent.RestockAnswer(true))
        runBlocking { delay(300) }
        assertTrue(movements().isEmpty())
        assertEquals(3.0, quantity()!!, 0.0)
    }

    @Test
    fun `X2 AC4 a manual line with both modules on, no prompt and no movement`() {
        val vm = viewModel(pantryOn = true, source = "manual")
        vm.onEvent(ListDetailEvent.Check("i1"))
        assertNull(vm.state.value.restock)
        runBlocking { delay(300) }
        assertTrue(movements().isEmpty())
    }
}

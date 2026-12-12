package com.abodenestly.shopping

import android.content.Context
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.queuedOrders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * TESTING §6 for SHOP-07 (AC4): the network is down (the fake throws as `HttpApiService` does), a drop stores both writes
 * (the `manual_position` outbox upserts and the queued teach); once the network is back the teach is sent and the queue is empty.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReorderOfflineTest {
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

    @Test
    fun `AC4 offline a drop queues both writes and nothing is lost, back online the teach goes out once`() = runBlocking<Unit> {
        seedReorder(registry, household, store, now = now)
        val api = FakeApiService().apply { storeItemOrderResult = ApiResult.Failure(ApiFailure.Network) }
        val online = MutableStateFlow(false)
        val vm = ListDetailViewModel(household, "l1", uuid(7), registry, kick = { }, isOnline = online, now = { now }, scope = scope, api = api)
        awaitUntil { vm.state.value.loaded && vm.state.value.detail.items.size == 3 && vm.state.value.currentStoreId != null }

        vm.onEvent(ListDetailEvent.Drop(2, 0))
        awaitUntil { vm.state.value.unchecked.map { it.name } == listOf("Bread", "Milk", "Eggs") }
        assertEquals(3, registry.outboxForTesting().count { it.tableName == "list_item" })
        assertEquals(1, registry.queuedOrders(household).size)

        // The write was tried and refused: still queued.
        awaitUntil { api.calls.isNotEmpty() }
        assertEquals(1, registry.queuedOrders(household).size)

        // Back online: the recording fake accepts, and reconnecting drains the queue.
        api.storeItemOrderResult = ApiResult.Success(Unit)
        online.value = true
        awaitUntil { registry.queuedOrders(household).isEmpty() }
        val last = api.calls.filterIsInstance<FakeApiService.Call.UpsertStoreItemOrder>().last()
        assertEquals("bread", last.nameKey)
        assertEquals(0.0, last.meanPosition, 0.0)
        assertEquals(5, last.samples)
        assertEquals(store, last.storeId.toString())
    }
}

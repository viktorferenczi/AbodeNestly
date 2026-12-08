package com.abodenestly.shopping

import android.content.Context
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ListItemEntity
import com.abodenestly.sync.StoreEntity
import com.abodenestly.sync.StoreItemOrderEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * TESTING §6 for SHOP-06, the same steps as web `SHOP-06-aisle.offline.spec.ts`: with the network down the learned order still sorts
 * the list (it reads the local table) and a move is refused with nothing changed; once the network is back the same move goes through.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AisleOrderOfflineTest {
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

    @Test
    fun `SHOP-06 offline the list still sorts by the learned order and a move changes nothing, online it goes through`() = runBlocking<Unit> {
        registry.open(household)
        registry.withSearchDao { dao ->
            dao.upsertStore(StoreEntity(store, hid, "Test Market"))
            dao.upsertListItem(ListItemEntity("i1", hid, "l1", "Milk", nameKey = "milk", createdAt = "2026-11-01T10:00:00.000Z"))
            dao.upsertListItem(ListItemEntity("i2", hid, "l1", "Eggs", nameKey = "eggs", createdAt = "2026-11-01T10:01:00.000Z"))
            dao.upsertStoreItemOrder(StoreItemOrderEntity(store, "eggs", hid, 0.0, 2))
            dao.upsertStoreItemOrder(StoreItemOrderEntity(store, "milk", hid, 1.0, 2))
        }
        createList(registry, household, "Groceries", store, now, "l1")
        val list = ListDetailViewModel(household, "l1", uuid(7), registry, kick = { }, isOnline = MutableStateFlow(false), now = { now }, scope = scope)
        awaitUntil { list.state.value.loaded && list.state.value.orders.size == 2 && list.state.value.detail.items.size == 2 }
        assertEquals(listOf("Eggs", "Milk"), list.state.value.unchecked.map { it.name })

        val api = FakeApiService().apply { storeItemOrderResult = ApiResult.Failure(ApiFailure.Network) }
        val detail = StoreDetailViewModel(household, store, registry, api, MutableStateFlow(false), scope = scope)
        awaitUntil { detail.state.value.rows.size == 2 }
        assertFalse(detail.move(1, 0))
        assertTrue(detail.state.value.writeFailed)
        assertEquals(listOf("Eggs", "Milk"), list.state.value.unchecked.map { it.name })

        api.storeItemOrderResult = ApiResult.Success(Unit)
        assertTrue(detail.move(1, 0))
        awaitUntil { list.state.value.unchecked.map { it.name } == listOf("Milk", "Eggs") }
        assertEquals(2, api.calls.size)
    }
}

package com.abodenestly.shopping

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ListItemEntity
import com.abodenestly.sync.LiveSyncEngine
import com.abodenestly.sync.PantryItemEntity
import com.abodenestly.sync.SyncFailure
import com.abodenestly.sync.SyncPhase
import com.abodenestly.sync.SyncPullPage
import com.abodenestly.sync.SyncPushBody
import com.abodenestly.sync.SyncPushResult
import com.abodenestly.sync.SyncResult
import com.abodenestly.sync.SyncTransport
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The network refuses (as `HttpApiService` reports an `IOException`), or accepts every mutation; it records what was pushed. */
private class GateTransport : SyncTransport {
    @Volatile var offline = true
    val pushed = CopyOnWriteArrayList<SyncPushBody>()

    override suspend fun push(body: SyncPushBody): SyncResult<SyncPushResult> {
        if (offline) return SyncResult.Failure(SyncFailure.Network)
        pushed += body
        return SyncResult.Success(SyncPushResult(applied = body.mutations.map { it.id }))
    }

    override suspend fun pull(householdId: String, since: Long, limit: Int): SyncResult<SyncPullPage> =
        if (offline) SyncResult.Failure(SyncFailure.Network) else SyncResult.Success(SyncPullPage(cursor = since + 1, changes = emptyMap()))

    override suspend fun refreshSession() = Unit
}

/** TESTING §6 for X2: a restock accepted while offline is queued with the local quantity moved, and pushed once the network returns. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestockGateOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun waitUntil(condition: () -> Boolean) = runBlocking { withTimeout(15_000) { while (!condition()) delay(10) } }

    @Test
    fun `X2 a restock accepted offline is queued, then pushed once the network returns`() = runBlocking<Unit> {
        registry.open(household)
        createList(registry, household, "Groceries", null, now, "l1")
        registry.withSearchDao {
            it.upsertPantryItem(PantryItemEntity("p1", hid, "Eggs", null, quantity = 3.0))
            it.upsertListItem(
                ListItemEntity(
                    "i1", hid, "l1", "Eggs", nameKey = "eggs", checked = false, quantity = 2.0, source = "pantry",
                    pantryItemId = "p1", createdAt = "2026-11-01T00:00:00.000Z",
                ),
            )
        }
        val transport = GateTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = ListDetailViewModel(
            household, "l1", uuid(7), registry, kick = { engine.run() }, isOnline = MutableStateFlow(false),
            delayer = { CompletableDeferred<Unit>().await() }, now = { now }, newId = { "n1" }, scope = scope,
        )
        vm.setPantryOn(true)
        waitUntil { vm.state.value.loaded && vm.state.value.detail.items.isNotEmpty() }

        vm.onEvent(ListDetailEvent.Check("i1"))
        vm.onEvent(ListDetailEvent.RestockAnswer(true))
        waitUntil { engine.phase.value == SyncPhase.Offline }
        val queued = registry.outboxForTesting().filter { it.tableName == "pantry_item" && it.op == "delta" }
        assertEquals(1, queued.size)
        assertEquals(5.0, registry.pantryQuantityForTesting(household, "p1")!!, 0.0)

        transport.offline = false
        engine.run()
        val delta = transport.pushed.flatMap { it.mutations }.single { it.table == "pantry_item" && it.op == "delta" }
        assertEquals("p1", delta.rowId)
        assertTrue(delta.data.toString().contains("restocked"))
        assertTrue(registry.outboxForTesting().none { it.tableName == "pantry_item" })
        assertEquals(SyncPhase.Idle, engine.phase.value)
    }
}

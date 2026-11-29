package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LiveSyncEngine
import com.abodenestly.sync.SyncFailure
import com.abodenestly.sync.SyncPhase
import com.abodenestly.sync.SyncPullPage
import com.abodenestly.sync.SyncPushBody
import com.abodenestly.sync.SyncPushResult
import com.abodenestly.sync.SyncResult
import com.abodenestly.sync.SyncTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/** What the network does: refuses (as `HttpApiService` reports an `IOException`) or accepts everything. */
private class EatSoonTransport : SyncTransport {
    @Volatile var offline = true
    val pushes = CopyOnWriteArrayList<SyncPushBody>()

    override suspend fun push(body: SyncPushBody): SyncResult<SyncPushResult> {
        pushes += body
        return if (offline) SyncResult.Failure(SyncFailure.Network) else SyncResult.Success(SyncPushResult(applied = body.mutations.map { it.id }))
    }

    override suspend fun pull(householdId: String, since: Long, limit: Int): SyncResult<SyncPullPage> =
        if (offline) SyncResult.Failure(SyncFailure.Network) else SyncResult.Success(SyncPullPage(cursor = since))

    override suspend fun refreshSession() = Unit
}

/**
 * TESTING §6 for PANT-05 (AC6): fail the network, check the groups still render from the local rows, finish an item with
 * Used, then switch to a recording fake and sync. Rows are seeded as a pull brings them, so they are not in the outbox.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EatSoonOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-29T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        try {
            scope.cancel()
        } finally {
            registry.close()
        }
    }

    @Test
    fun `PANT-05 AC6 offline the groups render, Used queues used then the delete, and the next sync pushes them in order`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l", quantity = 2.0, expiresAt = "2026-11-30")
        seedItem(registry, hid, "p2", "Rice", locationId = "l1", expiresAt = "2026-12-20")
        val transport = EatSoonTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val release = CompletableDeferred<Unit>()
        val vm = PantryViewModel(
            household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(false),
            now = { now }, delayer = { release.await() }, today = { LocalDate.of(2026, 11, 29) }, scope = scope,
        )
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.items.size == 2 }

        // Offline, the groups come from the local rows alone.
        val groups = PantryItems.eatSoonGroups(vm.state.value.items, vm.state.value.today)
        assertEquals(listOf(EatSoonKey.Tomorrow to listOf("p1")), groups.map { it.key to it.items.map { row -> row.id } })

        vm.finish(vm.state.value.items.single { it.id == "p1" }, FinishReason.Used)
        awaitUntil { vm.state.value.pending.size == 1 }
        release.complete(Unit)

        // The kick failed on the network, and the queued writes are kept, in order.
        awaitUntil { registry.outboxForTesting().count { it.tableName == "pantry_item" } == 2 && vm.state.value.pending.isEmpty() }
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        val queued = registry.outboxForTesting().filter { it.tableName == "pantry_item" }
        assertEquals(listOf("delta", "delete"), queued.map { it.op })
        assertEquals(listOf("p1", "p1"), queued.map { it.rowId })

        // Back online: the recording fake accepts everything.
        transport.offline = false
        engine.run()
        val sent = transport.pushes.last().mutations.filter { it.table == "pantry_item" }
        assertEquals(listOf("delta", "delete"), sent.map { it.op })
        val delta = sent.single { it.op == "delta" }
        assertEquals("used", delta.data!!["reason"]!!.jsonPrimitive.content)
        assertEquals(-2.0, delta.data!!["delta"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertFalse(sent.any { it.data?.containsKey("quantity") == true })
        assertEquals(0, registry.outboxForTesting().size)
        assertEquals(SyncPhase.Idle, engine.phase.value)
    }
}

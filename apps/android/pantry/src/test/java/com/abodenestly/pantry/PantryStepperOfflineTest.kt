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
private class StepperTransport : SyncTransport {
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

/** TESTING §6 for PANT-03 (AC4): fail the network, tap plus and minus, then switch to a recording fake and sync. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryStepperOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-29T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun viewModel(engine: LiveSyncEngine) = PantryViewModel(
        household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(false),
        now = { now }, delayer = { CompletableDeferred<Unit>().await() }, today = { LocalDate.of(2026, 11, 29) }, scope = scope,
    )

    @Test
    fun `PANT-03 AC4 plus and minus offline change the quantity at once, queue the deltas, and the next sync pushes them in order`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l", quantity = 2.0)
        val transport = StepperTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = viewModel(engine)
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.items.size == 1 }

        vm.addOne("p1")
        awaitUntil { vm.state.value.items.single().quantity == 3.0 }
        vm.consumeOne("p1")
        awaitUntil { vm.state.value.items.single().quantity == 2.0 }
        vm.consumeOne("p1")
        awaitUntil { vm.state.value.items.single().quantity == 1.0 }

        // kick() failed on the network, and the queued writes are kept.
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        assertEquals(listOf("delta", "delta", "delta"), registry.outboxForTesting().filter { it.tableName == "pantry_item" }.map { it.op })

        // Back online: the recording fake accepts everything.
        transport.offline = false
        engine.run()
        val sent = transport.pushes.last().mutations.filter { it.table == "pantry_item" }
        assertEquals(listOf("delta", "delta", "delta"), sent.map { it.op })
        assertEquals(listOf("added", "used", "used"), sent.map { it.data!!["reason"]!!.jsonPrimitive.content })
        assertEquals(listOf(1.0, -1.0, -1.0), sent.map { it.data!!["delta"]!!.jsonPrimitive.content.toDouble() })
        assertFalse(sent.any { it.data!!.containsKey("quantity") })
        assertEquals(0, registry.outboxForTesting().size)
        assertEquals(SyncPhase.Idle, engine.phase.value)
    }
}

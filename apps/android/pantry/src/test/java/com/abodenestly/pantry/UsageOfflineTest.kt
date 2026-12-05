package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LiveSyncEngine
import com.abodenestly.sync.SyncFailure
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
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

/** Serves three pulled movements once, then the network is gone (a push or pull fails as an `IOException` does). */
private class UsageTransport(private val household: String) : SyncTransport {
    @Volatile var offline = false
    private val created = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()

    private fun movement(id: String, delta: Double, reason: String, at: String): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("household_id", JsonPrimitive(household))
        put("pantry_item_id", JsonPrimitive("p1"))
        put("delta", JsonPrimitive(delta))
        put("reason", JsonPrimitive(reason))
        put("created_at", JsonPrimitive(at))
        put("sync_seq", JsonPrimitive(1))
    }

    // As the server does: the mutation id becomes the movement id.
    override suspend fun push(body: SyncPushBody): SyncResult<SyncPushResult> {
        if (offline) return SyncResult.Failure(SyncFailure.Network)
        body.mutations.filter { it.op == "delta" }.forEach { m ->
            created += buildJsonObject {
                put("id", JsonPrimitive(m.id))
                put("household_id", JsonPrimitive(household))
                put("pantry_item_id", JsonPrimitive(m.rowId))
                put("delta", m.data!!.getValue("delta"))
                put("reason", m.data!!.getValue("reason"))
                put("created_at", JsonPrimitive("2026-12-04T08:00:00.000Z"))
                put("sync_seq", JsonPrimitive(2))
            }
        }
        return SyncResult.Success(SyncPushResult(applied = body.mutations.map { it.id }))
    }

    override suspend fun pull(householdId: String, since: Long, limit: Int): SyncResult<SyncPullPage> =
        if (offline) SyncResult.Failure(SyncFailure.Network)
        else SyncResult.Success(
            SyncPullPage(
                cursor = since + 1,
                changes = mapOf(
                    "pantry_movement" to listOf(
                        movement("m1", 6.0, "added", "2026-11-06T08:00:00.000Z"),
                        movement("m2", -2.0, "used", "2026-11-20T08:00:00.000Z"),
                        movement("m3", -2.0, "used", "2026-12-01T08:00:00.000Z"),
                    ) + created.toList(),
                ),
            ),
        )

    override suspend fun refreshSession() = Unit
}

/** TESTING §6 for PANT-11 (AC4): movements pulled earlier, the network gone, and the figures still compute from the local rows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UsageOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-04T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    @Test
    fun `PANT-11 AC4 offline the usage still computes from the local movements, and a queued use counts too`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l", quantity = 4.0)
        val transport = UsageTransport(hid)
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        engine.run()
        transport.offline = true

        val vm = PantryViewModel(
            household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(false),
            now = { now }, delayer = { CompletableDeferred<Unit>().await() }, today = { LocalDate.of(2026, 12, 4) }, scope = scope,
        )
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.items.size == 1 }
        val pulled = vm.usageMovements.first { it != null && it.size == 3 }.orEmpty()
        val before = Usage.model(vm.state.value.items, pulled, vm.clockNow())
        assertTrue(before.populated)
        // 4 used over 4 weeks (first movement 28 days ago).
        assertEquals(1.0, before.rows.single().perWeek, 0.0)
        assertEquals(LocalDate.of(2026, 11, 6), before.rows.single().lastRestocked)

        // A use queued while offline shows at once: the network failure keeps the delta, and Usage reads the outbox too.
        vm.consumeOne("p1")
        awaitUntil { registry.outboxForTesting().any { it.op == "delta" } }
        val queued = vm.usageMovements.first { it != null && it.size == 4 }.orEmpty()
        assertEquals(1.25, Usage.model(vm.state.value.items, queued, vm.clockNow()).rows.single().perWeek, 0.0)

        // Back online: the server hands the change back under the same id, so it counts once, not twice.
        transport.offline = false
        engine.run()
        awaitUntil { registry.outboxForTesting().none { it.op == "delta" } }
        val synced = vm.usageMovements.first { it != null && it.size == 4 && it.count { m -> m.id == queued.first { q -> q.delta == -1.0 }.id } == 1 }.orEmpty()
        assertEquals(4, synced.size)
        assertEquals(1.25, Usage.model(vm.state.value.items, synced, vm.clockNow()).rows.single().perWeek, 0.0)
    }
}

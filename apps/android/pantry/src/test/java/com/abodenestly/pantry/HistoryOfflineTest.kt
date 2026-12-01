package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LiveSyncEngine
import com.abodenestly.sync.PantryHistorySource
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the network does: refuses (as `HttpApiService` reports an `IOException`), or accepts every mutation and then, as the
 * server does, pulls back one movement per `delta` with the mutation id as its id.
 */
private class HistoryTransport(private val household: String, private val actor: String, private val at: String) : SyncTransport {
    @Volatile var offline = true
    private val created = CopyOnWriteArrayList<JsonObject>()

    override suspend fun push(body: SyncPushBody): SyncResult<SyncPushResult> {
        if (offline) return SyncResult.Failure(SyncFailure.Network)
        body.mutations.filter { it.op == "delta" }.forEach { m ->
            created += buildJsonObject {
                put("id", JsonPrimitive(m.id))
                put("household_id", JsonPrimitive(household))
                put("pantry_item_id", JsonPrimitive(m.rowId))
                put("delta", m.data!!.getValue("delta"))
                put("reason", m.data!!.getValue("reason"))
                put("actor_id", JsonPrimitive(actor))
                put("created_at", JsonPrimitive(at))
                put("sync_seq", JsonPrimitive(10))
            }
        }
        return SyncResult.Success(SyncPushResult(applied = body.mutations.map { it.id }))
    }

    override suspend fun pull(householdId: String, since: Long, limit: Int): SyncResult<SyncPullPage> =
        if (offline) SyncResult.Failure(SyncFailure.Network)
        else SyncResult.Success(SyncPullPage(cursor = since + 1, changes = if (created.isEmpty()) emptyMap() else mapOf("pantry_movement" to created.toList())))

    override suspend fun refreshSession() = Unit
}

/** TESTING §6 for PANT-07 (AC3): a delta queued while offline shows in the history, and shows once when the server hands it back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HistoryOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val me = uuid(5)
    private val now = Instant.parse("2026-11-29T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun rows(source: PantryHistorySource) = PantryHistory.rows(source.pulled, source.queued, me, mapOf(me to "Me"))

    @Test
    fun `PANT-07 AC3 a minus queued offline shows as a waiting Used row and shows once after the sync`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l", quantity = 2.0)
        val transport = HistoryTransport(hid, me.toString(), "2026-11-29T08:00:00.000Z")
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = PantryViewModel(
            household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(false),
            now = { now }, delayer = { CompletableDeferred<Unit>().await() }, today = { LocalDate.of(2026, 11, 29) }, scope = scope,
        )
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.items.size == 1 }
        val seen = CopyOnWriteArrayList<PantryHistorySource>()
        scope.launch { vm.history("p1").collect { seen += it } }
        awaitUntil { seen.isNotEmpty() }
        assertEquals(emptyList<HistoryRow>(), rows(seen.last()))

        vm.consumeOne("p1")
        // kick() failed on the network, and the delta is kept.
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        awaitUntil { seen.last().queued.size == 1 }
        val waiting = rows(seen.last()).single()
        assertEquals(HistoryRow(waiting.id, now, -1.0, "used", "You", pending = true), waiting)
        assertEquals(waiting.id, registry.outboxForTesting().single { it.op == "delta" }.id)

        // Back online: the server keeps the mutation id as the movement id, so the waiting row becomes the pulled one.
        transport.offline = false
        engine.run()
        awaitUntil { seen.last().queued.isEmpty() && seen.last().pulled.size == 1 }
        val synced = rows(seen.last()).single()
        assertEquals(HistoryRow(waiting.id, Instant.parse("2026-11-29T08:00:00Z"), -1.0, "used", "You", pending = false), synced)
        assertEquals(SyncPhase.Idle, engine.phase.value)
    }
}

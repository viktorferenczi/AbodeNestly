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
private class ItemsTransport : SyncTransport {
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

/** TESTING §6 for PANT-02 (AC4): fail the network, add and edit an item, then switch to a recording fake and sync. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryItemOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-28T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun viewModel(engine: LiveSyncEngine) = PantryViewModel(
        household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(false),
        now = { now }, newId = { "n1" }, delayer = { CompletableDeferred<Unit>().await() }, today = { LocalDate.of(2026, 11, 28) }, scope = scope,
    )

    @Test
    fun `PANT-02 AC4 an item added offline shows at once with one outbox upsert, and the next sync pushes exactly it without a quantity`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val transport = ItemsTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = viewModel(engine)
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.rows.size == 3 }
        assertFalse(vm.state.value.online)

        val id = vm.createItem(ItemDraft(name = "Peas", locationId = "l2", addedAt = "2026-11-28", expiresAt = "2026-12-03"))

        assertEquals("n1", id)
        awaitUntil { vm.state.value.items.map { it.name } == listOf("Peas") }
        // kick() failed on the network, and the queued write is kept.
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        assertEquals(1, registry.outboxForTesting().count { it.tableName == "pantry_item" })

        // Back online: the recording fake accepts everything.
        transport.offline = false
        engine.run()
        val mutation = transport.pushes.last().mutations.single { it.table == "pantry_item" }
        assertEquals("upsert", mutation.op)
        assertEquals("n1", mutation.rowId)
        assertEquals("Peas", mutation.data!!["name"]!!.jsonPrimitive.content)
        assertEquals("l2", mutation.data!!["location_id"]!!.jsonPrimitive.content)
        assertEquals("2026-12-03", mutation.data!!["expires_at"]!!.jsonPrimitive.content)
        assertEquals("true", mutation.data!!["auto_add"]!!.jsonPrimitive.content)
        assertFalse(mutation.data!!.containsKey("quantity"))
        assertEquals(0, registry.outboxForTesting().size)
        assertEquals(SyncPhase.Idle, engine.phase.value)
    }

    @Test
    fun `PANT-02 AC4 an edit made offline is kept when the push fails, and goes out as a changed-columns patch once back online`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l")
        val transport = ItemsTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = viewModel(engine)
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.items.size == 1 }
        val before = vm.state.value.items.single()

        assertEquals(true, vm.saveItem(before, PantryItems.draftFor(before, null, LocalDate.of(2026, 11, 28)).copy(name = "Oat milk", expiresAt = "2026-12-10")))

        awaitUntil { vm.state.value.items.single().name == "Oat milk" }
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        assertEquals(1, registry.outboxForTesting().count { it.tableName == "pantry_item" })

        transport.offline = false
        engine.run()
        val mutation = transport.pushes.last().mutations.single { it.table == "pantry_item" }
        assertEquals("p1", mutation.rowId)
        assertEquals(setOf("name", "expires_at"), mutation.data!!.keys)
        assertEquals(0, registry.outboxForTesting().size)
    }
}

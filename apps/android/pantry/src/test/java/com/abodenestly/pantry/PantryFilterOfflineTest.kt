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
import java.util.concurrent.CopyOnWriteArrayList

/** A network that refuses everything, as `HttpApiService` reports an `IOException`. */
private class FilterOfflineTransport : SyncTransport {
    val pushes = CopyOnWriteArrayList<SyncPushBody>()

    override suspend fun push(body: SyncPushBody): SyncResult<SyncPushResult> {
        pushes += body
        return SyncResult.Failure(SyncFailure.Network)
    }

    override suspend fun pull(householdId: String, since: Long, limit: Int): SyncResult<SyncPullPage> = SyncResult.Failure(SyncFailure.Network)

    override suspend fun refreshSession() = Unit
}

/**
 * TESTING §6 for PANT-06 (AC4): fail the network, then search. The filter reads only the local rows, including one added
 * while offline. Rows are seeded as a pull brings them, so only the added item is in the outbox.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryFilterOfflineTest {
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
    fun `PANT-06 AC4 offline the search still filters the local rows, including one added while offline`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        seedItem(registry, hid, "p2", "Rice", locationId = "l3")
        val transport = FilterOfflineTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = PantryViewModel(
            household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(false),
            now = { now }, newId = { "n1" }, delayer = { CompletableDeferred<Unit>().await() }, today = { LocalDate.of(2026, 11, 29) },
            searchDelayer = { }, scope = scope,
        )
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.items.size == 2 }
        assertEquals(false, vm.state.value.online)

        // An item added offline is local and queued; the kick finds no network.
        val added = vm.createItem(ItemDraft(name = "Oat milk", locationId = "l1", addedAt = "2026-11-29"))
        assertEquals("n1", added)
        awaitUntil { vm.state.value.items.size == 3 }
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        assertEquals(1, registry.outboxForTesting().count { it.tableName == "pantry_item" })

        vm.setSearch("MILK")
        awaitUntil { vm.state.value.query == "MILK" }
        val shown = PantryItems.filter(vm.state.value.items, vm.state.value.query)
        assertEquals(listOf("Milk", "Oat milk"), shown.map { it.name }.sorted())
        assertTrue(vm.state.value.items.any { it.name == "Rice" })

        // Searching writes and pushes nothing, and the queued item is still waiting.
        assertEquals(1, registry.outboxForTesting().count { it.tableName == "pantry_item" })
        assertEquals(SyncPhase.Offline, engine.phase.value)
    }
}

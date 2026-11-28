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
import java.util.concurrent.CopyOnWriteArrayList

/** What the network does: refuses (as `HttpApiService` reports an `IOException`) or accepts everything. */
private class LocationsTransport : SyncTransport {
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

/** TESTING §6 for PANT-01 (AC4): fail the network, add a location, then switch to a recording fake and sync. The offline note on both screens is in `LocationsComposeTest`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocationsOfflineTest {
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

    @Test
    fun `PANT-01 AC4 a location added offline shows at once with one outbox upsert, and the next sync pushes exactly it`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val transport = LocationsTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = PantryViewModel(
            household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(false),
            now = { now }, newId = { "n1" }, scope = scope,
        )
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.rows.size == 3 }
        assertFalse(vm.state.value.online)

        val id = vm.add("Garage shelf", LocationKind.OTHER)

        assertEquals("n1", id)
        awaitUntil { vm.state.value.rows.map { it.name } == listOf("Fridge", "Freezer", "Pantry", "Garage shelf") }
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        assertEquals(1, registry.outboxForTesting().count { it.tableName == "location" })

        // Back online: the recording fake accepts everything.
        transport.offline = false
        engine.run()
        val mutation = transport.pushes.last().mutations.single { it.table == "location" }
        assertEquals("upsert", mutation.op)
        assertEquals("n1", mutation.rowId)
        assertEquals("Garage shelf", mutation.data!!["name"]!!.jsonPrimitive.content)
        assertEquals("other", mutation.data!!["kind"]!!.jsonPrimitive.content)
        assertEquals(0, registry.outboxForTesting().size)
        assertEquals(SyncPhase.Idle, engine.phase.value)
    }

    @Test
    fun `PANT-01 AC4 a rename made offline is kept when the push fails, and goes out as a name-only patch once back online`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val transport = LocationsTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = PantryViewModel(
            household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(false),
            now = { now }, newId = { "n1" }, scope = scope,
        )
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.rows.size == 3 }

        assertEquals(true, vm.rename("l1", "Big fridge"))

        awaitUntil { vm.state.value.rows.first().name == "Big fridge" }
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        assertEquals(1, registry.outboxForTesting().count { it.tableName == "location" })

        transport.offline = false
        engine.run()
        val mutation = transport.pushes.last().mutations.single { it.table == "location" }
        assertEquals("l1", mutation.rowId)
        assertEquals(setOf("name"), mutation.data!!.keys)
        assertEquals(0, registry.outboxForTesting().size)
    }
}

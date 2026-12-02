package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.core.api.ProductLookupResult
import com.abodenestly.scanner.BarcodeLookupDrainer
import com.abodenestly.scanner.BarcodeStore
import com.abodenestly.scanner.DrainRequest
import com.abodenestly.scanner.PendingLookup
import com.abodenestly.scanner.ScannerPhase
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** What the network does: refuses (as `HttpApiService` reports an `IOException`) or accepts everything. */
private class ScanTransport : SyncTransport {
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
 * TESTING §6 for PANT-09 (AC3): the lookup fails with an `IOException`, a code is entered manually and the pantry item
 * shows with the code as its name; then the API returns the product, a sync runs, the drain renames the item and the push
 * carries the `pantry_item` patch with `name` and `barcode`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryBarcodeOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-02T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    @Test
    fun `PANT-09 AC3 a code entered while the lookup cannot reach the API is added by its code, then renamed by the drain and pushed`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val transport = ScanTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val store = BarcodeStore.inMemory()
        val api = FakeApiService()
        val reachable = AtomicBoolean(false)
        // The fake API throws IOException until the network is back, then answers like the server.
        val lookup: suspend (String) -> ProductLookupResult = { code ->
            if (!reachable.get()) throw IOException("no route to host")
            api.product(code)
        }
        val vm = PantryViewModel(
            household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(true),
            now = { now }, newId = { "i1" }, today = { LocalDate.of(2026, 12, 2) }, scope = scope,
        )
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.rows.size == 3 }
        val model = vm.makeScanner({ null }, FakeScannerDevice(), lookup, store, scope)

        // Manual entry: the lookup throws, so the code is the name and the lookup waits.
        model.setCode("3017620422003")
        model.submitCode()

        assertEquals(ScannerPhase.Queued("3017620422003"), model.state.value.phase)
        awaitUntil { vm.state.value.items.map { it.name } == listOf("3017620422003") }
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        assertEquals(1, registry.outboxForTesting().count { it.tableName == "pantry_item" })
        assertEquals(listOf(PendingLookup(hid, "i1", "3017620422003", "pantry_item")), store.pending())

        // Back online: the add goes out as the code-named row, with no barcode.
        transport.offline = false
        reachable.set(true)
        api.productResult = ProductLookupResult.Found(nutella())
        engine.run()
        val added = transport.pushes.last().mutations.single { it.table == "pantry_item" }
        assertEquals("3017620422003", added.data!!["name"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, added.data!!["barcode"])
        assertEquals(0, registry.outboxForTesting().size)

        // The drain after that sync run finds the product, renames the item and asks for another sync.
        BarcodeLookupDrainer().drain(DrainRequest(registry, household, lookup, { true }, store, onRenamed = { engine.run() }))

        assertEquals(listOf(FakeApiService.Call.Product("3017620422003")), api.calls.filterIsInstance<FakeApiService.Call.Product>())
        awaitUntil { vm.state.value.items.map { it.name } == listOf("Nutella") }
        val patch = transport.pushes.last().mutations.single()
        assertEquals("pantry_item", patch.table)
        assertEquals("upsert", patch.op)
        assertEquals("i1", patch.rowId)
        assertEquals("Nutella", patch.data!!["name"]!!.jsonPrimitive.content)
        assertEquals("3017620422003", patch.data!!["barcode"]!!.jsonPrimitive.content)
        assertNull(patch.data!!["name_key"])
        assertEquals(0, store.pending().size)
        assertEquals(0, registry.outboxForTesting().size)
        assertEquals(SyncPhase.Idle, engine.phase.value)
    }
}

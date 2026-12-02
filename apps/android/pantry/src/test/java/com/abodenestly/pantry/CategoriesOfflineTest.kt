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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/** What the network does: refuses (as `HttpApiService` reports an `IOException`) or accepts everything. */
private class CategoriesTransport : SyncTransport {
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
 * TESTING §6 for PANT-08 (AC4): fail the network, add and use a category, then switch to a recording fake and sync. Suggest and
 * the picker read the local rows only, so they need no network (their states are in `CategoriesComposeTest`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CategoriesOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun viewModel(engine: LiveSyncEngine, ids: MutableList<String>) = PantryViewModel(
        household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(false),
        now = { now }, newId = { ids.removeAt(0) }, today = { LocalDate.of(2026, 12, 1) }, scope = scope,
    )

    @Test
    fun `PANT-08 AC4 a category added offline shows at once with one outbox upsert, and the next sync pushes exactly it`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedCategories(registry, hid)
        val transport = CategoriesTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = viewModel(engine, mutableListOf("n1"))
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.categories.size == 10 }
        assertFalse(vm.state.value.online)
        assertTrue(vm.state.value.categoriesDefaultsOnly)

        val id = vm.addCategory("Leftovers", 3)

        assertEquals("n1", id)
        awaitUntil { Categories.rows(vm.state.value.categories).any { it.name == "Leftovers" && it.defaultShelfDays == 3 } }
        assertFalse(vm.state.value.categoriesDefaultsOnly)
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        assertEquals(1, registry.outboxForTesting().count { it.tableName == "category" })

        // Back online: the recording fake accepts everything.
        transport.offline = false
        engine.run()
        val mutation = transport.pushes.last().mutations.single { it.table == "category" }
        assertEquals("upsert", mutation.op)
        assertEquals("n1", mutation.rowId)
        assertEquals("Leftovers", mutation.data!!["name"]!!.jsonPrimitive.content)
        assertEquals("3", mutation.data!!["default_shelf_days"]!!.jsonPrimitive.content)
        assertEquals(0, registry.outboxForTesting().size)
        assertEquals(SyncPhase.Idle, engine.phase.value)
    }

    @Test
    fun `PANT-08 AC4 an edit and a delete made offline queue changed columns only, and go out in order once back online`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedCategories(registry, hid)
        val transport = CategoriesTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = viewModel(engine, mutableListOf())
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.categories.size == 10 }

        assertTrue(vm.saveCategory("c1", "Dairy", 10))
        assertTrue(vm.removeCategory("c2"))

        awaitUntil { Categories.rows(vm.state.value.categories).size == 9 }
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        assertEquals(listOf("upsert", "delete"), registry.outboxForTesting().filter { it.tableName == "category" }.map { it.op })

        transport.offline = false
        engine.run()
        val mutations = transport.pushes.last().mutations.filter { it.table == "category" }
        assertEquals(listOf("c1", "c2"), mutations.map { it.rowId })
        assertEquals(setOf("default_shelf_days"), mutations.first().data!!.keys)
        assertEquals(0, registry.outboxForTesting().size)
    }

    @Test
    fun `PANT-08 AC4 an item saved offline with a category queues category_id and expires_at, and the next sync pushes them`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedCategories(registry, hid)
        val transport = CategoriesTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = viewModel(engine, mutableListOf("p1"))
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.categories.size == 10 }
        // What Suggest would put in: Added plus Dairy's 7 days.
        val expires = Categories.suggestExpiry(LocalDate.of(2026, 12, 1), Categories.shelfDays("c1", vm.state.value.categories))!!.toString()
        assertEquals("2026-12-08", expires)

        val id = vm.createItem(ItemDraft(name = "Yoghurt", locationId = "l1", addedAt = "2026-12-01", expiresAt = expires, categoryId = "c1"))

        assertEquals("p1", id)
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        awaitUntil { vm.state.value.items.singleOrNull()?.categoryId == "c1" }
        assertEquals(1, registry.outboxForTesting().count { it.tableName == "pantry_item" })

        transport.offline = false
        engine.run()
        val mutation = transport.pushes.last().mutations.single { it.table == "pantry_item" }
        assertEquals("c1", mutation.data!!["category_id"]!!.jsonPrimitive.content)
        assertEquals("2026-12-08", mutation.data!!["expires_at"]!!.jsonPrimitive.content)
        assertFalse(mutation.data!!.containsKey("quantity"))
        assertEquals(0, registry.outboxForTesting().size)
    }

    @Test
    fun `PANT-08 shelf days outside 1 to 3650 are refused by the view model and queue nothing`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedCategories(registry, hid)
        val engine = LiveSyncEngine(CategoriesTransport(), registry, isOnline = { true }, scope = scope)
        val vm = viewModel(engine, mutableListOf("n1", "n2", "n3", "n4"))
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.categories.size == 10 }

        assertEquals(null, vm.addCategory("Zero", 0))
        assertEquals(null, vm.addCategory("Too long", 3651))
        assertFalse(vm.saveCategory("c1", "Dairy", 0))
        assertFalse(vm.saveCategory("c1", "Dairy", 3651))

        assertEquals(0, registry.outboxForTesting().count { it.tableName == "category" })
        assertEquals(10, vm.state.value.categories.size)
    }

    @Test
    fun `PANT-08 no shelf life and 3650 days are accepted by the view model`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedCategories(registry, hid)
        val engine = LiveSyncEngine(CategoriesTransport(), registry, isOnline = { true }, scope = scope)
        val vm = viewModel(engine, mutableListOf("n1", "n2"))
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.categories.size == 10 }

        assertEquals("n1", vm.addCategory("Open ended", null))
        assertEquals("n2", vm.addCategory("Long keeper", 3650))
        assertTrue(vm.saveCategory("c1", "Dairy", 3650))

        awaitUntil { Categories.rows(vm.state.value.categories).any { it.name == "Long keeper" && it.defaultShelfDays == 3650 } }
        assertEquals(3, registry.outboxForTesting().count { it.tableName == "category" })
    }
}

package com.abodenestly.shopping

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ListItemEntity
import com.abodenestly.sync.LiveSyncEngine
import com.abodenestly.sync.MaintTaskEntity
import com.abodenestly.sync.SyncFailure
import com.abodenestly.sync.SyncPhase
import com.abodenestly.sync.SyncPullPage
import com.abodenestly.sync.SyncPushBody
import com.abodenestly.sync.SyncPushResult
import com.abodenestly.sync.SyncResult
import com.abodenestly.sync.SyncTransport
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The network refuses every call, as `HttpApiService` reports an `IOException`. */
private class DownTransport : SyncTransport {
    override suspend fun push(body: SyncPushBody): SyncResult<SyncPushResult> = SyncResult.Failure(SyncFailure.Network)

    override suspend fun pull(householdId: String, since: Long, limit: Int): SyncResult<SyncPullPage> = SyncResult.Failure(SyncFailure.Network)

    override suspend fun refreshSession() = Unit
}

/**
 * TESTING §6 for SHOP-17 (AC4): every sync call fails with a network error and the engine is kicked; the badge still reads the
 * local `maint_task` row, and a rename written locally shows at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskBadgeOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    @Test
    fun `SHOP-17 offline the badge still names the task from the local rows`() = runBlocking<Unit> {
        registry.open(household)
        createList(registry, household, "Groceries", null, now, "l1")
        registry.withSearchDao { dao ->
            dao.upsertMaintTask(MaintTaskEntity("t1", hid, "Boiler service"))
            dao.upsertListItem(
                ListItemEntity("i1", hid, "l1", "Filter", nameKey = "filter", checked = false, createdAt = "2026-11-01T00:00:00.001Z", source = "maintenance", maintTaskId = "t1"),
            )
        }
        val engine = LiveSyncEngine(DownTransport(), registry, isOnline = { true }, scope = scope)
        val vm = ListDetailViewModel(household, "l1", uuid(7), registry, kick = { engine.run() }, isOnline = MutableStateFlow(true), now = { now }, scope = scope)
        awaitUntil { vm.state.value.loaded && vm.state.value.detail.items.size == 1 }

        engine.run()
        awaitUntil { engine.phase.value == SyncPhase.Offline }

        val row = vm.state.value.unchecked.single()
        assertEquals("for: Boiler service", vm.state.value.taskBadge(row))

        // A rename that arrived with an earlier pull is already local: the badge follows it with no network.
        registry.withSearchDao { it.upsertMaintTask(MaintTaskEntity("t1", hid, "Boiler check")) }
        awaitUntil { vm.state.value.taskBadge(vm.state.value.unchecked.single()) == "for: Boiler check" }
    }
}

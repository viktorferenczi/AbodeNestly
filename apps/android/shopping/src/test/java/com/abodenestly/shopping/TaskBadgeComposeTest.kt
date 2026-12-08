package com.abodenestly.shopping

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertTextEquals
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ListItemEntity
import com.abodenestly.sync.ListItemRecord
import com.abodenestly.sync.MaintTaskEntity
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

/** SHOP-17: the "for: <task>" badge on maintenance-sourced rows, on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class TaskBadgeComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = CompletableDeferred<Unit>()
    private lateinit var vm: ListDetailViewModel

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun seedItem(id: String, name: String, source: String, taskId: String?) = runBlocking {
        registry.withSearchDao {
            it.upsertListItem(
                ListItemEntity(
                    id, hid, "l1", name, nameKey = name.lowercase(), checked = false,
                    createdAt = "2026-11-01T00:00:00.00${id.last()}Z", source = source, maintTaskId = taskId,
                ),
            )
        }
    }

    private fun show(online: Boolean = true, pantryOn: Boolean = true, taskDeleted: Boolean = false) {
        runBlocking {
            registry.open(household)
            createList(registry, household, "Groceries", null, now, "l1")
            registry.withSearchDao {
                it.upsertMaintTask(MaintTaskEntity("t1", hid, "Boiler service", deletedAt = if (taskDeleted) "2026-11-20T00:00:00.000Z" else null))
            }
        }
        seedItem("i1", "Filter", "maintenance", "t1")
        seedItem("i2", "Bread", "manual", null)
        seedItem("i3", "Mystery", "maintenance", "gone")
        vm = ListDetailViewModel(
            household, "l1", uuid(7), registry, kick = { }, isOnline = MutableStateFlow(online),
            delayer = { gate.await() }, now = { now }, newId = { "n1" }, scope = scope,
        )
        vm.setPantryOn(pantryOn)
        rule.setContent { AbodeTheme { ListDetailScreenHost(vm, onBack = {}) { _, _, _, _, _, _, _ -> } } }
        rule.waitForIdle()
    }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    @Test
    fun `SHOP-17 AC1 the maintenance row names its task and a manual row has no badge`() {
        show()
        await("list.row.Filter.task")
        rule.onNodeWithTag("list.row.Filter.task", useUnmergedTree = true).assertTextEquals("for: Boiler service")
        await("list.row.Bread")
        assertFalse(exists("list.row.Bread.task"))
    }

    @Test
    fun `SHOP-17 AC2 a renamed task shows its new title`() {
        show()
        await("list.row.Filter.task")
        runBlocking { registry.withSearchDao { it.upsertMaintTask(MaintTaskEntity("t1", hid, "Boiler check")) } }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithTag("list.row.Filter.task", useUnmergedTree = true).fetchSemanticsNodes()
                .any { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "for: Boiler check" } == true }
        }
        rule.onNodeWithTag("list.row.Filter.task", useUnmergedTree = true).assertTextEquals("for: Boiler check")
    }

    @Test
    fun `SHOP-17 AC4 the badge shows offline, from the local rows`() {
        show(online = false)
        await("list.row.Filter.task")
    }

    @Test
    fun `SHOP-17 AC5 the badge ignores the module switches`() {
        show(pantryOn = false)
        await("list.row.Filter.task")
    }

    @Test
    fun `SHOP-17 a soft-deleted task still names the job and an unknown task shows no badge`() {
        show(taskDeleted = true)
        await("list.row.Filter.task")
        await("list.row.Mystery")
        assertFalse(exists("list.row.Mystery.task"))
    }

    @Test
    fun `SHOP-17 the rules read the source and the task title`() {
        fun row(source: String?, task: String?) = ListItemRecord("i", "l", "Filter", null, false, null, null, source = source, maintTaskId = task)
        val titles = mapOf("t1" to "Boiler service")
        assertEquals("for: Boiler service", TaskBadge.badge(row("maintenance", "t1"), titles))
        assertNull(TaskBadge.badge(row("manual", "t1"), titles))
        assertNull(TaskBadge.badge(row("maintenance", null), titles))
        assertNull(TaskBadge.badge(row("maintenance", "gone"), titles))
        assertNull(TaskBadge.badge(row("maintenance", "t1"), mapOf("t1" to "")))
    }
}

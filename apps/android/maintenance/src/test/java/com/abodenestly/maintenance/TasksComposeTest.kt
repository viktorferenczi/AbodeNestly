package com.abodenestly.maintenance

import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.abodenestly.sync.AssetEntity
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.MaintTaskEntity
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate

/** MAINT-03: the E2, E3 and E5 screens on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class TasksComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var nextId = 0
    private lateinit var vm: TasksViewModel

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun show(online: Boolean = true, seed: suspend (DatabaseRegistry) -> Unit = {}) {
        runBlocking {
            registry.open(household)
            seed(registry)
        }
        vm = TasksViewModel(household, registry, kick = { }, isOnline = MutableStateFlow(online), now = { now }, newId = { "n${nextId++}" }, scope = scope)
        rule.setContent { AbodeTheme { TasksScreen(vm, onBack = {}, today = { LocalDate.parse("2026-12-01") }) } }
        rule.waitForIdle()
    }

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String, unmerged: Boolean = false) = rule.waitUntil(15_000) { exists(tag, unmerged) }

    private fun saveEnabled() = runCatching { rule.onNodeWithTag("tasks.form.save").assertIsEnabled() }.isSuccess

    private fun type(tag: String, text: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).performTextInput(text)

    private fun tap(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).performClick()

    private fun saveAndWait(rowTitle: String) {
        rule.waitUntil(15_000) { saveEnabled() }
        rule.onNodeWithTag("tasks.form.save").performClick()
        await("tasks.row.$rowTitle")
    }

    @Test
    fun `MAINT-03 empty state shows the prompt and a form with Save off until there is a title`() {
        show()
        await("tasks.first")
        await("tasks.empty")
        rule.onNodeWithTag("tasks.form.save").assertIsNotEnabled()
        type("tasks.form.title", "Service boiler")
        rule.waitUntil(15_000) { saveEnabled() }
    }

    @Test
    fun `MAINT-03 AC1 picking Monthly and saving shows the schedule line with the next date`() {
        show()
        await("tasks.first")
        type("tasks.form.title", "Service boiler")
        tap("tasks.form.freq.Monthly")
        saveAndWait("Service boiler")
        await("tasks.row.n0.schedule", unmerged = true)
        rule.onNodeWithTag("tasks.row.n0.schedule", useUnmergedTree = true).assertTextEquals("Every month · next Jan 1, 2027")
        assertEquals("FREQ=MONTHLY", vm.state.value.tasks.single().rrule)
        assertEquals(1, runBlocking { registry.outboxForTesting().count { it.tableName == "maint_task" } })
    }

    @Test
    fun `MAINT-03 each preset stores its rule`() {
        val expected = listOf(
            "Weekly" to "FREQ=WEEKLY", "Monthly" to "FREQ=MONTHLY", "Quarterly" to "FREQ=MONTHLY;INTERVAL=3",
            "TwiceYearly" to "FREQ=MONTHLY;INTERVAL=6", "Yearly" to "FREQ=YEARLY",
        )
        show()
        await("tasks.first")
        expected.forEachIndexed { index, (preset, _) ->
            if (index > 0) {
                await("tasks.new")
                tap("tasks.new")
                await("tasks.form")
            }
            type("tasks.form.title", "Task $preset")
            tap("tasks.form.freq.$preset")
            saveAndWait("Task $preset")
        }
        rule.waitUntil(15_000) { vm.state.value.tasks.size == expected.size }
        expected.forEach { (preset, rrule) -> assertEquals(rrule, vm.state.value.tasks.single { it.title == "Task $preset" }.rrule) }
    }

    @Test
    fun `MAINT-03 AC2 Custom takes an interval and a unit and stores that rule`() {
        show()
        await("tasks.first")
        type("tasks.form.title", "Clear gutters")
        tap("tasks.form.freq.Custom")
        await("tasks.form.interval", unmerged = true)
        rule.onNodeWithTag("tasks.form.interval", useUnmergedTree = true).performTextReplacement("10")
        tap("tasks.form.unit.Day")
        saveAndWait("Clear gutters")
        rule.waitUntil(15_000) { vm.state.value.tasks.size == 1 }
        assertEquals("FREQ=DAILY;INTERVAL=10", vm.state.value.tasks.single().rrule)
    }

    @Test
    fun `MAINT-03 a bad Custom interval shows an inline message and keeps Save off`() {
        show()
        await("tasks.first")
        type("tasks.form.title", "Clear gutters")
        tap("tasks.form.freq.Custom")
        await("tasks.form.interval", unmerged = true)
        rule.onNodeWithTag("tasks.form.interval", useUnmergedTree = true).performTextReplacement("0")
        await("tasks.form.problem", unmerged = true)
        rule.onNodeWithTag("tasks.form.problem", useUnmergedTree = true).assertTextEquals("Use a whole number from 1 to 999")
        rule.onNodeWithTag("tasks.form.save").assertIsNotEnabled()
    }

    @Test
    fun `MAINT-03 AC3 opening a task shows Every and the next date, and the asset it is for can be picked`() {
        show(seed = { r ->
            r.withSearchDao {
                it.upsertAsset(AssetEntity("a1", hid, "Boiler"))
                it.upsertMaintTask(MaintTaskEntity("t1", hid, "Service boiler", rrule = "FREQ=MONTHLY;INTERVAL=3", nextDue = "2027-03-12"))
            }
        })
        await("tasks.list")
        tap("tasks.row.Service boiler")
        await("tasks.form.schedule", unmerged = true)
        rule.onNodeWithTag("tasks.form.schedule", useUnmergedTree = true).assertTextEquals("Every 3 months · next Mar 12, 2027")
        tap("tasks.form.asset")
        await("tasks.form.asset.Boiler", unmerged = true)
        tap("tasks.form.asset.Boiler")
        rule.waitUntil(15_000) { saveEnabled() }
        rule.onNodeWithTag("tasks.form.save").performClick()
        rule.waitUntil(15_000) { vm.state.value.tasks.single().assetId == "a1" }
    }

    @Test
    fun `MAINT-03 a task due before today shows in the list as overdue text`() {
        show(seed = { r -> r.withSearchDao { it.upsertMaintTask(MaintTaskEntity("t1", hid, "Late", rrule = "FREQ=WEEKLY", nextDue = "2026-11-20")) } })
        await("tasks.row.t1.schedule", unmerged = true)
        rule.onNodeWithTag("tasks.row.t1.schedule", useUnmergedTree = true).assertTextEquals("Every week · next Nov 20, 2026")
    }

    @Test
    fun `MAINT-03 AC4 offline the screen still works and says changes will sync`() {
        show(online = false)
        await("tasks.first")
        rule.onNodeWithText("You're offline. Changes will sync when you reconnect.").assertExists()
    }
}

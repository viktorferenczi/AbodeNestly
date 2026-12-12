package com.abodenestly.maintenance

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.abodenestly.sync.AssetRecord
import com.abodenestly.sync.TaskRecord
import com.abodenestly.ui.AbodeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** MAINT-07: the E1 dashboard states (TESTING §7). The sections come from local tasks, so the offline state is the same layout with the banner. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class DashboardComposeTest {
    @get:Rule val rule = createComposeRule()

    private val today = LocalDate.parse("2026-12-12")

    private fun show(ui: TasksUiState, onOpenTask: (String) -> Unit = {}, onOpenAssets: () -> Unit = {}, onOpenTasks: () -> Unit = {}) {
        rule.setContent { AbodeTheme { MaintenanceHome(ui, onOpenTask = onOpenTask, onOpenAssets = onOpenAssets, onOpenTasks = onOpenTasks, today = { today }) } }
        rule.waitForIdle()
    }

    private fun exists(tag: String, unmerged: Boolean = true) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private val populated = TasksUiState(
        tasks = listOf(
            TaskRecord("late", "Service boiler", rrule = "FREQ=MONTHLY", nextDue = "2026-12-01"),
            TaskRecord("soon", "Clean gutters", nextDue = "2026-12-20"),
            TaskRecord("later", "Check roof", rrule = "FREQ=YEARLY", nextDue = "2027-06-01"),
        ),
        assets = listOf(AssetRecord("a1", "Boiler")),
        loaded = true,
    )

    @Test
    fun `MAINT-07 AC1 AC2 populated shows Overdue, Due this month and Upcoming with their tasks`() {
        show(populated)
        rule.onNodeWithTag("dashboard.section.Overdue", useUnmergedTree = true).assertTextEquals("Overdue (1)")
        rule.onNodeWithTag("dashboard.section.Due this month", useUnmergedTree = true).assertTextEquals("Due this month (1)")
        rule.onNodeWithTag("dashboard.section.Upcoming", useUnmergedTree = true).assertTextEquals("Upcoming (1)")
        rule.onNodeWithTag("dashboard.row.late.schedule", useUnmergedTree = true).assertTextEquals("Every month · next Dec 1, 2026")
        assertEquals(false, exists("dashboard.nothingDue"))
    }

    @Test
    fun `MAINT-07 tapping a task opens it`() {
        var opened: String? = null
        show(populated, onOpenTask = { opened = it })
        rule.onNodeWithTag("dashboard.row.soon", useUnmergedTree = true).performClick()
        assertEquals("soon", opened)
    }

    @Test
    fun `MAINT-07 AC3 tasks with nothing late or due this month show the nothing-due state`() {
        show(TasksUiState(tasks = listOf(TaskRecord("later", "Check roof", nextDue = "2027-06-01")), loaded = true))
        assertEquals(true, exists("dashboard.nothingDue"))
        assertEquals(false, exists("dashboard.section.Overdue"))
        assertEquals(true, exists("dashboard.section.Upcoming"))
    }

    @Test
    fun `MAINT-07 AC4 no tasks and no assets shows Add your first asset or task`() {
        var assets = 0
        var tasks = 0
        show(TasksUiState(loaded = true), onOpenAssets = { assets++ }, onOpenTasks = { tasks++ })
        assertEquals(true, exists("dashboard.empty"))
        rule.onNodeWithTag("dashboard.addAsset", useUnmergedTree = true).performClick()
        rule.onNodeWithTag("dashboard.addTask", useUnmergedTree = true).performClick()
        assertEquals(listOf(1, 1), listOf(assets, tasks))
    }

    @Test
    fun `MAINT-07 AC5 offline the sections render from the local tasks and the banner shows`() {
        show(populated.copy(online = false))
        rule.onNodeWithText("You're offline. Changes will sync when you reconnect.").assertExists()
        assertEquals(true, exists("dashboard.section.Overdue"))
    }

    @Test
    fun `MAINT-07 before the first read nothing but the links shows`() {
        show(TasksUiState(loaded = false))
        assertEquals(false, exists("dashboard.empty"))
        assertEquals(true, exists("maintenance.house"))
    }
}

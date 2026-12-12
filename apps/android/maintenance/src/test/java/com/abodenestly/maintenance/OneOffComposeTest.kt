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
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate

/** MAINT-04: the one-off choice on the task form (DESIGN E5, E3) on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class OneOffComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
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
        vm = TasksViewModel(household, registry, kick = { }, isOnline = MutableStateFlow(online), now = { now }, newId = { "n0" }, scope = scope)
        rule.setContent { AbodeTheme { TasksScreen(vm, onBack = {}, today = { LocalDate.parse("2026-12-01") }) } }
        rule.waitForIdle()
    }

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String, unmerged: Boolean = false) = rule.waitUntil(15_000) { exists(tag, unmerged) }

    private fun saveEnabled() = runCatching { rule.onNodeWithTag("tasks.form.save").assertIsEnabled() }.isSuccess

    private fun type(tag: String, text: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).performTextInput(text)

    @Test
    fun `MAINT-04 choosing One-off needs a day, and then saves with no rule`() {
        show()
        await("tasks.first")
        type("tasks.form.title", "Replace smoke alarm")
        rule.onNodeWithTag("tasks.form.freq.OneOff", useUnmergedTree = true).performClick()
        await("tasks.form.problem", unmerged = true)
        rule.onNodeWithTag("tasks.form.problem", useUnmergedTree = true).assertTextEquals("Pick the day it is due")
        rule.onNodeWithTag("tasks.form.save").assertIsNotEnabled()
        type("tasks.form.nextDue", "2027-02-10")
        rule.waitUntil(15_000) { saveEnabled() }
        rule.onNodeWithTag("tasks.form.save").performClick()
        await("tasks.row.n0.schedule", unmerged = true)
        rule.onNodeWithTag("tasks.row.n0.schedule", useUnmergedTree = true).assertTextEquals("One-off · due Feb 10, 2027")
        rule.waitUntil(15_000) { vm.state.value.tasks.size == 1 }
        assertNull(vm.state.value.tasks.single().rrule)
        assertEquals("2027-02-10", vm.state.value.tasks.single().nextDue)
    }

    @Test
    fun `MAINT-04 AC2 opening a one-off shows the one-off state with no repeating line`() {
        show(seed = { r -> r.withSearchDao { it.upsertMaintTask(MaintTaskEntity("t1", hid, "Replace smoke alarm", nextDue = "2027-02-10")) } })
        await("tasks.list")
        rule.onNodeWithTag("tasks.row.Replace smoke alarm", useUnmergedTree = true).performClick()
        await("tasks.form.schedule", unmerged = true)
        rule.onNodeWithTag("tasks.form.schedule", useUnmergedTree = true).assertTextEquals("One-off · due Feb 10, 2027")
        assertEquals(false, exists("tasks.form.interval", unmerged = true))
        rule.onNodeWithTag("tasks.form.freq.OneOff", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `MAINT-04 AC4 offline the one-off can still be created`() {
        show(online = false)
        await("tasks.first")
        rule.onNodeWithText("You're offline. Changes will sync when you reconnect.").assertExists()
        type("tasks.form.title", "Replace smoke alarm")
        rule.onNodeWithTag("tasks.form.freq.OneOff", useUnmergedTree = true).performClick()
        type("tasks.form.nextDue", "2027-02-10")
        rule.waitUntil(15_000) { saveEnabled() }
        rule.onNodeWithTag("tasks.form.save").performClick()
        rule.waitUntil(15_000) { runBlocking { registry.outboxForTesting().count { it.tableName == "maint_task" } } == 1 }
    }
}

package com.abodenestly.maintenance

import android.content.Context
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.DoneTaskResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.sync.ContractorEntity
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.MaintTaskEntity
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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

/** MAINT-05: the E4 mark-done sheet on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class MarkDoneComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val me = uuid(7)
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val api = FakeApiService()
    private var nextId = 0
    private lateinit var vm: TasksViewModel

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun show(online: Boolean) {
        runBlocking {
            registry.open(household)
            registry.withSearchDao {
                it.upsertMaintTask(MaintTaskEntity("t1", hid, "Service boiler", rrule = "FREQ=MONTHLY;INTERVAL=3", nextDue = "2026-12-01"))
                it.upsertContractor(ContractorEntity("c1", hid, "Pat the plumber"))
            }
        }
        vm = TasksViewModel(
            household, registry, kick = { }, isOnline = MutableStateFlow(online), api = api, meId = me,
            now = { now }, newId = { "log-${nextId++}" }, scope = scope,
        )
        rule.setContent { AbodeTheme { TasksScreen(vm, onBack = {}, today = { LocalDate.parse("2026-12-01") }, initialEditing = "t1") } }
        rule.waitForIdle()
        await("tasks.markDone")
    }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun tap(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).performClick()

    private fun openSheet() {
        tap("tasks.markDone")
        await("markDone.sheet")
    }

    @Test
    fun `MAINT-05 AC1 the sheet opens with today, who is me, and Save on`() {
        show(online = true)
        openSheet()
        rule.onNodeWithTag("markDone.date", useUnmergedTree = true).assertTextContains("2026-12-01")
        rule.onNodeWithTag("markDone.who", useUnmergedTree = true).assertTextEquals("By: you")
        rule.onNodeWithTag("markDone.save", useUnmergedTree = true).assertIsEnabled()
    }

    @Test
    fun `MAINT-05 a bad date or cost shows the problem and turns Save off`() {
        show(online = true)
        openSheet()
        rule.onNodeWithTag("markDone.cost", useUnmergedTree = true).performTextInput("12.345")
        await("markDone.problem")
        rule.onNodeWithTag("markDone.save", useUnmergedTree = true).assertIsNotEnabled()
        rule.onNodeWithTag("markDone.cost", useUnmergedTree = true).performTextReplacement("12.5")
        rule.waitUntil(15_000) { !exists("markDone.problem") }
        rule.onNodeWithTag("markDone.save", useUnmergedTree = true).assertIsEnabled()
    }

    @Test
    fun `MAINT-05 AC2 online Save sends the form and shows the next due the server rolled`() {
        api.doneTaskResult = ApiResult.Success(DoneTaskResult(
            log = buildJsonObject {
                put("id", JsonPrimitive("srv-log")); put("household_id", JsonPrimitive(hid)); put("task_id", JsonPrimitive("t1"))
                put("done_at", JsonPrimitive("2026-12-01")); put("sync_seq", JsonPrimitive(9))
            },
            task = buildJsonObject {
                put("id", JsonPrimitive("t1")); put("household_id", JsonPrimitive(hid)); put("title", JsonPrimitive("Service boiler"))
                put("rrule", JsonPrimitive("FREQ=MONTHLY;INTERVAL=3")); put("next_due", JsonPrimitive("2027-03-01")); put("sync_seq", JsonPrimitive(10))
            },
        ))
        show(online = true)
        openSheet()
        rule.onNodeWithTag("markDone.cost", useUnmergedTree = true).performTextInput("45")
        tap("markDone.save")
        await("markDone.result")
        rule.onNodeWithTag("markDone.result", useUnmergedTree = true).assertTextEquals("Marked done.")
        rule.onNodeWithTag("markDone.nextDue", useUnmergedTree = true).assertTextEquals("Every 3 months · next Mar 1, 2027")
        val call = api.calls.single() as FakeApiService.Call.DoneTask
        assertEquals("t1", call.taskId)
        assertEquals("45", (call.body["cost"] as JsonPrimitive).content)
        tap("markDone.finish")
        await("tasks.list")
    }

    @Test
    fun `MAINT-05 AC3 offline Save says it is queued and shows the date rolled on the device`() {
        show(online = false)
        openSheet()
        tap("markDone.save")
        await("markDone.result")
        rule.onNodeWithTag("markDone.result", useUnmergedTree = true).assertTextEquals("Saved on this device. It will sync when you reconnect.")
        rule.onNodeWithTag("markDone.nextDue", useUnmergedTree = true).assertTextEquals("Every 3 months · next Mar 1, 2027")
        assertEquals(listOf("maint_log", "maint_task"), runBlocking { registry.outboxForTesting().map { it.tableName } })
        assertEquals(0, api.calls.size)
    }

    @Test
    fun `MAINT-05 a refusal shows an error and keeps the sheet open`() {
        api.doneTaskResult = ApiResult.Failure(ApiFailure.NotFound)
        show(online = true)
        openSheet()
        tap("markDone.save")
        await("markDone.error")
        rule.onNodeWithTag("markDone.save", useUnmergedTree = true).assertIsEnabled()
    }

    @Test
    fun `MAINT-05 Cancel returns to the task form`() {
        show(online = true)
        openSheet()
        tap("markDone.cancel")
        await("tasks.form")
    }

    @Test
    fun `MAINT-05 AC5 while the request is in flight Save reads Saving and is off, then the sheet finishes`() {
        api.hold()
        api.doneTaskResult = ApiResult.Failure(ApiFailure.Network)
        show(online = true)
        openSheet()
        tap("markDone.save")
        rule.waitUntil(15_000) { api.calls.isNotEmpty() }
        rule.waitForIdle()
        rule.onNodeWithTag("markDone.save", useUnmergedTree = true).assertIsNotEnabled()
        rule.onNodeWithText("Saving…", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("markDone.cancel", useUnmergedTree = true).assertIsNotEnabled()
        api.release()
        await("markDone.result")
        rule.onNodeWithTag("markDone.result", useUnmergedTree = true).assertTextEquals("Saved on this device. It will sync when you reconnect.")
    }
}

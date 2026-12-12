package com.abodenestly.maintenance

import android.content.Context
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.DoneTaskResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.sync.ContractorEntity
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LogRecord
import com.abodenestly.sync.MaintTaskEntity
import com.abodenestly.sync.TaskRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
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

/** MAINT-05: the mark-done rules and the view model on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MarkDoneTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val me = uuid(7)
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val today = LocalDate.parse("2026-12-01")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val api = FakeApiService()
    private var nextId = 0

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private val boiler = TaskRecord("t1", "Service boiler", assetId = "a1", rrule = "FREQ=MONTHLY;INTERVAL=3", nextDue = "2026-12-01")

    private fun model(online: Boolean, withApi: Boolean = true): TasksViewModel = runBlocking {
        registry.open(household)
        registry.withSearchDao {
            it.upsertMaintTask(MaintTaskEntity("t1", hid, "Service boiler", assetId = "a1", rrule = boiler.rrule, nextDue = boiler.nextDue))
            it.upsertContractor(ContractorEntity("c1", hid, "Pat the plumber"))
        }
        TasksViewModel(
            household, registry, kick = { }, isOnline = MutableStateFlow(online), api = if (withApi) api else null, meId = me,
            now = { now }, newId = { "log-${nextId++}" }, scope = scope,
        )
    }

    private val form = DoneForm(doneAt = "2026-12-01", doneBy = me.toString(), contractorId = "c1", cost = "45,5", notes = " Bled the radiators ")

    @Test
    fun `MAINT-05 AC1 the date defaults to today and who is the signed-in member`() {
        val initial = MarkDone.initial(today, me)
        assertEquals(DoneForm(doneAt = "2026-12-01", doneBy = me.toString()), initial)
        assertEquals(DoneForm(doneAt = "2026-12-01"), MarkDone.initial(today, null))
        assertTrue(MarkDone.problems(initial).isEmpty())
        assertEquals(initial, model(online = true).initialDone())
    }

    @Test
    fun `MAINT-05 the date must be a real day and the cost a plain amount`() {
        assertEquals(listOf(DoneProblem.BadDate), MarkDone.problems(form.copy(doneAt = "2026-02-30")))
        assertEquals(listOf(DoneProblem.BadDate), MarkDone.problems(form.copy(doneAt = "")))
        assertEquals(listOf(DoneProblem.BadCost), MarkDone.problems(form.copy(cost = "12.345")))
        assertEquals(listOf(DoneProblem.BadCost), MarkDone.problems(form.copy(cost = "-3")))
        assertEquals(listOf(DoneProblem.BadCost), MarkDone.problems(form.copy(cost = "1e3")))
        assertEquals(listOf(DoneProblem.BadDate, DoneProblem.BadCost), MarkDone.problems(form.copy(doneAt = "x", cost = "y")))
        listOf("", "  ", "45", "45.5", "45,50", "0.99").forEach { assertTrue(it, MarkDone.problems(form.copy(cost = it)).isEmpty()) }
    }

    @Test
    fun `MAINT-05 the request carries the day, who, the contractor, the cost as a number and trimmed notes`() {
        val body = MarkDone.input(form)
        assertEquals("2026-12-01", body["done_at"]!!.jsonPrimitive.content)
        assertEquals(me.toString(), body["done_by"]!!.jsonPrimitive.content)
        assertEquals("c1", body["contractor_id"]!!.jsonPrimitive.content)
        assertEquals("45.5", body["cost"]!!.jsonPrimitive.content)
        assertTrue(!body["cost"]!!.jsonPrimitive.isString)
        assertEquals("Bled the radiators", body["notes"]!!.jsonPrimitive.content)
        // Empty optionals are left out, so the server uses the caller and stores no cost.
        assertEquals(setOf("done_at"), MarkDone.input(DoneForm(doneAt = "2026-12-01")).keys)
    }

    @Test
    fun `MAINT-05 AC2 online the server's log and rolled task are stored and nothing is queued`() = runBlocking<Unit> {
        api.doneTaskResult = ApiResult.Success(DoneTaskResult(
            log = buildJsonObject {
                put("id", JsonPrimitive("srv-log"))
                put("household_id", JsonPrimitive(hid))
                put("task_id", JsonPrimitive("t1"))
                put("asset_id", JsonPrimitive("a1"))
                put("done_at", JsonPrimitive("2026-12-01"))
                put("done_by", JsonPrimitive(me.toString()))
                put("cost", JsonPrimitive(45.5))
                put("sync_seq", JsonPrimitive(9))
            },
            task = buildJsonObject {
                put("id", JsonPrimitive("t1"))
                put("household_id", JsonPrimitive(hid))
                put("title", JsonPrimitive("Service boiler"))
                put("rrule", JsonPrimitive("FREQ=MONTHLY;INTERVAL=3"))
                put("next_due", JsonPrimitive("2027-03-01"))
                put("sync_seq", JsonPrimitive(10))
            },
        ))
        val vm = model(online = true)
        assertEquals(DoneOutcome.Saved("2027-03-01"), vm.markDone(boiler, form))
        val call = api.calls.single() as FakeApiService.Call.DoneTask
        assertEquals("t1", call.taskId)
        assertEquals("45.5", call.body["cost"]!!.jsonPrimitive.content)
        assertEquals(LogRecord("srv-log", "t1", "a1", "2026-12-01", me.toString(), null, "45.5", null), registry.observeLogs(household).first().single())
        awaitUntil { vm.state.value.tasks.single().nextDue == "2027-03-01" }
        assertEquals(emptyList<String>(), registry.outboxForTesting().map { it.tableName })
    }

    @Test
    fun `MAINT-05 AC3 offline the log is queued and the next due is rolled on the device`() = runBlocking<Unit> {
        val vm = model(online = false)
        assertEquals(DoneOutcome.Queued("2027-03-01"), vm.markDone(boiler, form))
        assertTrue(api.calls.isEmpty())
        val log = registry.observeLogs(household).first().single()
        assertEquals(LogRecord("log-0", "t1", "a1", "2026-12-01", me.toString(), "c1", "45.5", "Bled the radiators"), log)
        awaitUntil { vm.state.value.tasks.single().nextDue == "2027-03-01" }
        val queued = registry.outboxForTesting()
        // The log goes first, so the server has it before the task's new date.
        assertEquals(listOf("maint_log", "maint_task"), queued.map { it.tableName })
        val data = Json.parseToJsonElement(queued.first().data).jsonObject
        assertEquals(setOf("task_id", "asset_id", "done_at", "done_by", "contractor_id", "cost", "notes", "deleted_at"), data.keys)
        assertEquals("45.5", data["cost"]!!.jsonPrimitive.content)
        assertEquals("2027-03-01", Json.parseToJsonElement(queued.last().data).jsonObject["next_due"]!!.jsonPrimitive.content)
    }

    @Test
    fun `MAINT-05 a network failure online falls back to the queued path`() = runBlocking<Unit> {
        api.doneTaskResult = ApiResult.Failure(ApiFailure.Network)
        val vm = model(online = true)
        assertEquals(DoneOutcome.Queued("2027-03-01"), vm.markDone(boiler, form))
        assertEquals(1, api.calls.size)
        assertEquals(listOf("maint_log", "maint_task"), registry.outboxForTesting().map { it.tableName })
    }

    @Test
    fun `MAINT-05 without an api client the completion is queued`() = runBlocking<Unit> {
        val vm = model(online = true, withApi = false)
        assertEquals(DoneOutcome.Queued("2027-03-01"), vm.markDone(boiler, form))
        assertEquals(listOf("maint_log", "maint_task"), registry.outboxForTesting().map { it.tableName })
    }

    @Test
    fun `MAINT-05 other refusals write nothing`() = runBlocking<Unit> {
        listOf(ApiFailure.Validation, ApiFailure.NotFound, ApiFailure.Forbidden, ApiFailure.ModuleDisabled, ApiFailure.Unknown).forEach { failure ->
            api.doneTaskResult = ApiResult.Failure(failure)
            val vm = model(online = true)
            assertEquals(failure.toString(), DoneOutcome.Failed, vm.markDone(boiler, form))
        }
        assertEquals(emptyList<LogRecord>(), registry.observeLogs(household).first())
        assertEquals(emptyList<String>(), registry.outboxForTesting().map { it.tableName })
    }

    @Test
    fun `MAINT-05 a one-off keeps its date, so only the log is queued`() = runBlocking<Unit> {
        val vm = model(online = false)
        val oneOff = TaskRecord("t1", "Replace smoke alarm", rrule = null, nextDue = "2026-12-01")
        assertEquals(DoneOutcome.Queued("2026-12-01"), vm.markDone(oneOff, form))
        assertEquals(listOf("maint_log"), registry.outboxForTesting().map { it.tableName })
    }

    @Test
    fun `MAINT-05 an invalid form writes nothing and asks nothing`() = runBlocking<Unit> {
        val vm = model(online = true)
        assertEquals(DoneOutcome.Invalid(listOf(DoneProblem.BadCost)), vm.markDone(boiler, form.copy(cost = "abc")))
        assertTrue(api.calls.isEmpty())
        assertEquals(emptyList<String>(), registry.outboxForTesting().map { it.tableName })
    }
}

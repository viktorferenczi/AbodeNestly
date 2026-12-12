package com.abodenestly.maintenance

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.TaskRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate

/** MAINT-04 rules and the view model on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OneOffTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val today = LocalDate.parse("2026-12-01")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun model(): TasksViewModel = runBlocking {
        registry.open(household)
        TasksViewModel(household, registry, kick = { }, isOnline = MutableStateFlow(false), now = { now }, newId = { "t-one" }, scope = scope)
    }

    private val oneOff = TaskForm(title = "Replace smoke alarm", frequency = TaskFrequency.OneOff, nextDue = "2027-02-10")

    @Test
    fun `MAINT-04 AC1 a one-off has no rule and its next due is the day chosen`() {
        assertTrue(Tasks.problems(oneOff).isEmpty())
        assertNull(Tasks.recurrence(oneOff))
        val fields = Tasks.fields(oneOff, today)
        assertTrue(fields["rrule"] is JsonNull)
        assertEquals("2027-02-10", fields["next_due"]!!.jsonPrimitive.content)
    }

    @Test
    fun `MAINT-04 a one-off needs its day, and the day must be a date`() {
        assertEquals(listOf(TaskProblem.NeedsDate), Tasks.problems(oneOff.copy(nextDue = "")))
        assertEquals(listOf(TaskProblem.BadDate), Tasks.problems(oneOff.copy(nextDue = "soon")))
        // The Custom interval is not read for a one-off.
        assertTrue(Tasks.problems(oneOff.copy(customInterval = "0")).isEmpty())
    }

    @Test
    fun `MAINT-04 AC2 a task with no rule opens as a one-off and its line has no repeat`() {
        val task = TaskRecord("t1", "Replace smoke alarm", rrule = null, nextDue = "2027-02-10")
        val form = TaskForm.of(task)
        assertEquals(TaskFrequency.OneOff, form.frequency)
        assertEquals("2027-02-10", form.nextDue)
        assertEquals("One-off · due Feb 10, 2027", Tasks.schedule(task.rrule, task.nextDue))
        assertFalse(Tasks.schedule(task.rrule, task.nextDue).contains("Every"))
    }

    @Test
    fun `MAINT-04 AC3 finishing a one-off does not move its next due, and a recurring one rolls`() {
        assertEquals(LocalDate.parse("2027-02-10"), Tasks.rollNextDue(null, "2027-02-10", LocalDate.parse("2027-02-12")))
        assertNull(Tasks.rollNextDue(null, null, today))
        assertEquals(LocalDate.parse("2027-04-01"), Tasks.rollNextDue("FREQ=MONTHLY;INTERVAL=3", "2027-01-01", LocalDate.parse("2027-01-02")))
        // Finished late: the next date after both the due day and the done day.
        assertEquals(LocalDate.parse("2027-05-01"), Tasks.rollNextDue("FREQ=MONTHLY", "2027-01-01", LocalDate.parse("2027-04-15")))
        // A month without the 31st is skipped, as RFC 5545 does.
        assertEquals(LocalDate.parse("2027-03-31"), Tasks.rollNextDue("FREQ=MONTHLY", "2027-01-31", LocalDate.parse("2027-01-31")))
        assertNull(Tasks.rollNextDue("FREQ=HOURLY", "2027-01-01", today))
    }

    @Test
    fun `MAINT-04 AC4 offline a one-off is stored with a null rule and queues one upsert`() = runBlocking<Unit> {
        val vm = model()
        assertTrue(vm.save(null, oneOff))
        awaitUntil { vm.state.value.tasks.size == 1 }
        assertEquals(TaskRecord("t-one", "Replace smoke alarm", null, null, null, "2027-02-10"), vm.state.value.tasks.single())
        val queued = registry.outboxForTesting().filter { it.tableName == "maint_task" }
        assertEquals(1, queued.size)
        val data = Json.parseToJsonElement(queued.single().data).jsonObject
        assertTrue(data["rrule"] is JsonNull)
        assertEquals("2027-02-10", data["next_due"]!!.jsonPrimitive.content)
    }
}

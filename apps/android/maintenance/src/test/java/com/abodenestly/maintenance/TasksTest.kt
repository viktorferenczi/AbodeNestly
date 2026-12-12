package com.abodenestly.maintenance

import android.content.Context
import com.abodenestly.sync.AssetEntity
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.MaintTaskEntity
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
import java.util.concurrent.atomic.AtomicInteger

/** MAINT-03 rules and the view model on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TasksTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val today = LocalDate.parse("2026-12-01")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val kicks = AtomicInteger()

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun model(online: Boolean = true, id: String = "t-new"): TasksViewModel = runBlocking {
        registry.open(household)
        TasksViewModel(household, registry, kick = { kicks.incrementAndGet() }, isOnline = MutableStateFlow(online), now = { now }, newId = { id }, scope = scope)
    }

    @Test
    fun `MAINT-03 a title is required and a Custom interval is a whole number from 1 to 999`() {
        assertEquals(listOf(TaskProblem.EmptyTitle), Tasks.problems(TaskForm()))
        assertTrue(Tasks.problems(TaskForm(title = "Boiler")).isEmpty())
        val custom = TaskForm(title = "Boiler", frequency = TaskFrequency.Custom)
        assertTrue(Tasks.problems(custom.copy(customInterval = "999")).isEmpty())
        listOf("0", "1000", "-2", "x", "").forEach { assertEquals(it, listOf(TaskProblem.BadInterval), Tasks.problems(custom.copy(customInterval = it))) }
        assertEquals(listOf(TaskProblem.BadDate), Tasks.problems(TaskForm(title = "Boiler", nextDue = "12/31/2026")))
    }

    @Test
    fun `MAINT-03 AC2 the custom interval and unit become the RRULE`() {
        fun rule(interval: String, unit: RecurrenceUnit) = Tasks.recurrence(TaskForm(frequency = TaskFrequency.Custom, customInterval = interval, customUnit = unit))?.rrule
        assertEquals("FREQ=MONTHLY;INTERVAL=3", rule("3", RecurrenceUnit.Month))
        assertEquals("FREQ=DAILY;INTERVAL=10", rule(" 10 ", RecurrenceUnit.Day))
        assertEquals("FREQ=WEEKLY", rule("1", RecurrenceUnit.Week))
        assertEquals("FREQ=YEARLY;INTERVAL=2", rule("2", RecurrenceUnit.Year))
        assertNull(rule("0", RecurrenceUnit.Day))
    }

    @Test
    fun `MAINT-03 the presets map to their rules and back`() {
        assertEquals(
            listOf("FREQ=WEEKLY", "FREQ=MONTHLY", "FREQ=MONTHLY;INTERVAL=3", "FREQ=MONTHLY;INTERVAL=6", "FREQ=YEARLY"),
            TaskFrequency.entries.filter { it != TaskFrequency.Custom }.map { it.preset!!.rrule },
        )
        assertEquals(TaskFrequency.Quarterly, TaskFrequency.matching(Recurrence(RecurrenceUnit.Month, 3)))
        assertEquals(TaskFrequency.Custom, TaskFrequency.matching(Recurrence(RecurrenceUnit.Day, 10)))
    }

    @Test
    fun `MAINT-03 an RRULE is parsed for FREQ and INTERVAL and anything else is ignored or refused`() {
        assertEquals(Recurrence(RecurrenceUnit.Month, 3), Recurrence.parse("FREQ=MONTHLY;INTERVAL=3"))
        assertEquals(Recurrence(RecurrenceUnit.Week), Recurrence.parse("FREQ=WEEKLY;BYDAY=MO"))
        assertNull(Recurrence.parse("FREQ=HOURLY"))
        assertNull(Recurrence.parse("INTERVAL=2"))
        assertNull(Recurrence.parse("FREQ=DAILY;INTERVAL=0"))
        assertNull(Recurrence.parse("garbage"))
        assertEquals(Recurrence(RecurrenceUnit.Month, 2), Recurrence.parse("FREQ=MONTHLY;INTERVAL=2;"))
    }

    @Test
    fun `MAINT-03 AC1 the first due is one step after today, or the day typed, and a month end clamps`() {
        assertEquals(LocalDate.parse("2027-01-01"), Tasks.firstDue(TaskForm(title = "x", frequency = TaskFrequency.Monthly), today))
        assertEquals(LocalDate.parse("2026-12-08"), Tasks.firstDue(TaskForm(title = "x", frequency = TaskFrequency.Weekly), today))
        assertEquals(LocalDate.parse("2027-02-10"), Tasks.firstDue(TaskForm(title = "x", nextDue = "2027-02-10"), today))
        assertEquals(LocalDate.parse("2027-02-28"), Recurrence(RecurrenceUnit.Month).advance(LocalDate.parse("2027-01-31")))
    }

    @Test
    fun `MAINT-03 AC3 the schedule line says Every and the next date`() {
        assertEquals("Every 3 months · next Mar 12, 2027", Tasks.schedule("FREQ=MONTHLY;INTERVAL=3", "2027-03-12"))
        assertEquals("Every week · next Jan 5, 2027", Tasks.schedule("FREQ=WEEKLY", "2027-01-05"))
        assertEquals("One-off · due Jan 5, 2027", Tasks.schedule(null, "2027-01-05"))
        assertEquals("One-off", Tasks.schedule(null, null))
        assertEquals("Repeats · next Jan 5, 2027", Tasks.schedule("FREQ=HOURLY", "2027-01-05"))
        assertEquals("Every month", Tasks.schedule("FREQ=MONTHLY", null))
    }

    @Test
    fun `MAINT-03 the fields trim, null the empty ones and carry the rule and the first due`() {
        val all = Tasks.fields(TaskForm(" Service boiler ", " Annual ", "a1", TaskFrequency.Quarterly), today)
        assertEquals("Service boiler", all["title"]!!.jsonPrimitive.content)
        assertEquals("Annual", all["description"]!!.jsonPrimitive.content)
        assertEquals("a1", all["asset_id"]!!.jsonPrimitive.content)
        assertEquals("FREQ=MONTHLY;INTERVAL=3", all["rrule"]!!.jsonPrimitive.content)
        assertEquals("2027-03-01", all["next_due"]!!.jsonPrimitive.content)
        val bare = Tasks.fields(TaskForm(title = "x"), today)
        assertTrue(bare["description"] is JsonNull)
        assertTrue(bare["asset_id"] is JsonNull)
    }

    @Test
    fun `MAINT-03 the edit form reopens an existing rule and falls back for an unreadable one`() {
        val form = TaskForm.of(TaskRecord("t1", "Gutters", "Clear", "a1", "FREQ=DAILY;INTERVAL=10", "2027-01-01"))
        assertEquals(listOf(TaskFrequency.Custom, "10", RecurrenceUnit.Day, "a1", "2027-01-01"), listOf(form.frequency, form.customInterval, form.customUnit, form.assetId, form.nextDue))
        assertEquals(TaskFrequency.Yearly, TaskForm.of(TaskRecord("t2", "Roof", rrule = "FREQ=YEARLY")).frequency)
        assertEquals(TaskFrequency.Monthly, TaskForm.of(TaskRecord("t3", "Odd", rrule = "FREQ=HOURLY")).frequency)
    }

    @Test
    fun `MAINT-03 overdue is a next due before today`() {
        assertTrue(Tasks.isOverdue("2026-11-30", today))
        assertFalse(Tasks.isOverdue("2026-12-01", today))
        assertFalse(Tasks.isOverdue(null, today))
    }

    @Test
    fun `MAINT-03 AC4 offline a new task is stored with its rule and next date and queues exactly one upsert`() = runBlocking<Unit> {
        val vm = model(online = false)
        assertFalse(vm.state.value.online)
        assertTrue(vm.save(null, TaskForm(title = "Service boiler", frequency = TaskFrequency.Monthly)))
        awaitUntil { vm.state.value.tasks.size == 1 }
        assertEquals(TaskRecord("t-new", "Service boiler", null, null, "FREQ=MONTHLY", "2027-01-01"), vm.state.value.tasks.single())
        val queued = registry.outboxForTesting().filter { it.tableName == "maint_task" }
        assertEquals(1, queued.size)
        assertEquals("upsert", queued.single().op)
        assertEquals("t-new", queued.single().rowId)
        val data = Json.parseToJsonElement(queued.single().data).jsonObject
        assertEquals("FREQ=MONTHLY", data["rrule"]!!.jsonPrimitive.content)
        assertEquals("2027-01-01", data["next_due"]!!.jsonPrimitive.content)
        assertEquals(1, kicks.get())
    }

    @Test
    fun `MAINT-03 an edit queues one upsert of the five editable fields only`() = runBlocking<Unit> {
        registry.open(household)
        registry.withSearchDao { it.upsertMaintTask(MaintTaskEntity("t1", hid, "Old", rrule = "FREQ=WEEKLY", nextDue = "2026-12-08")) }
        val vm = model()
        awaitUntil { vm.state.value.tasks.size == 1 }
        assertTrue(vm.save("t1", TaskForm(title = "New", frequency = TaskFrequency.Yearly, nextDue = "2027-06-01")))
        awaitUntil { vm.state.value.tasks.single().title == "New" }
        val data = Json.parseToJsonElement(registry.outboxForTesting().single { it.tableName == "maint_task" }.data).jsonObject
        assertEquals(setOf("title", "description", "asset_id", "rrule", "next_due"), data.keys)
        assertEquals("FREQ=YEARLY", data["rrule"]!!.jsonPrimitive.content)
    }

    @Test
    fun `MAINT-03 tasks are listed soonest due first with undated last, and the asset picker lists assets`() = runBlocking<Unit> {
        registry.open(household)
        registry.withSearchDao {
            it.upsertMaintTask(MaintTaskEntity("t1", hid, "Later", nextDue = "2027-05-01"))
            it.upsertMaintTask(MaintTaskEntity("t2", hid, "Undated"))
            it.upsertMaintTask(MaintTaskEntity("t3", hid, "Sooner", nextDue = "2027-01-01"))
            it.upsertAsset(AssetEntity("a1", hid, "Boiler"))
        }
        val vm = model()
        awaitUntil { vm.state.value.tasks.size == 3 && vm.state.value.assets.size == 1 }
        assertEquals(listOf("Sooner", "Later", "Undated"), vm.state.value.tasks.map { it.title })
    }

    @Test
    fun `MAINT-03 a form with a problem writes nothing`() = runBlocking<Unit> {
        val vm = model()
        assertFalse(vm.save(null, TaskForm(title = " ")))
        assertFalse(vm.save(null, TaskForm(title = "x", frequency = TaskFrequency.Custom, customInterval = "0")))
        assertTrue(registry.outboxForTesting().isEmpty())
    }
}

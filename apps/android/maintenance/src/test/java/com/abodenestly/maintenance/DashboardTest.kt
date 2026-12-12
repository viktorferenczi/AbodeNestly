package com.abodenestly.maintenance

import com.abodenestly.sync.TaskRecord
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** MAINT-07 rules (TESTING §7). */
class DashboardTest {
    private val today = LocalDate.parse("2026-12-12")

    private fun task(id: String, due: String?) = TaskRecord(id, "Task $id", nextDue = due)

    private fun ids(tasks: List<TaskRecord>) = tasks.map { it.id }

    @Test
    fun `MAINT-07 AC1 a next due before today is overdue, soonest first`() {
        val s = Dashboard.sections(listOf(task("b", "2026-12-11"), task("a", "2026-11-02"), task("today", "2026-12-12")), today)
        assertEquals(listOf("a", "b"), ids(s.overdue))
        assertEquals(listOf("today"), ids(s.thisMonth))
    }

    @Test
    fun `MAINT-07 AC2 the rest of the month is due this month and later is upcoming`() {
        val s = Dashboard.sections(
            listOf(task("end", "2026-12-31"), task("mid", "2026-12-20"), task("next", "2027-01-01"), task("sameMonthNextYear", "2027-12-12")),
            today,
        )
        assertEquals(listOf("mid", "end"), ids(s.thisMonth))
        assertEquals(listOf("next", "sameMonthNextYear"), ids(s.upcoming))
        assertEquals(emptyList<String>(), ids(s.overdue))
    }

    @Test
    fun `MAINT-07 a task without a readable date is in no section`() {
        val s = Dashboard.sections(listOf(task("none", null), task("bad", "soon")), today)
        assertEquals(Triple(0, 0, 0), Triple(s.overdue.size, s.thisMonth.size, s.upcoming.size))
    }

    @Test
    fun `MAINT-07 AC3 AC4 the state is empty, nothing due or populated`() {
        val none = Dashboard.sections(emptyList(), today)
        assertEquals(DashboardState.Empty, Dashboard.state(none, 0, 0))
        assertEquals(DashboardState.NothingDue, Dashboard.state(none, 0, 2))
        val later = Dashboard.sections(listOf(task("n", "2027-03-01")), today)
        assertEquals(DashboardState.NothingDue, Dashboard.state(later, 1, 0))
        val due = Dashboard.sections(listOf(task("d", "2026-12-20")), today)
        assertEquals(DashboardState.Populated, Dashboard.state(due, 1, 0))
        val late = Dashboard.sections(listOf(task("l", "2026-01-01")), today)
        assertEquals(DashboardState.Populated, Dashboard.state(late, 1, 0))
    }
}

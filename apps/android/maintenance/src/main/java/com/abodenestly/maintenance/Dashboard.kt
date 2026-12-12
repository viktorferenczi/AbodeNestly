package com.abodenestly.maintenance

import com.abodenestly.sync.TaskRecord
import java.time.LocalDate

/** The E1 sections, each soonest due first. */
data class DashboardSections(val overdue: List<TaskRecord>, val thisMonth: List<TaskRecord>, val upcoming: List<TaskRecord>)

/** What E1 shows: no tasks and no assets, tasks with nothing late or due this month, or the sections. */
enum class DashboardState { Empty, NothingDue, Populated }

/** DESIGN E1 logic, kept apart from the screen so it is table-testable. Twins: iOS `Dashboard`, web `Dashboard.ts`. */
object Dashboard {
    private fun day(text: String?): LocalDate? = text?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    /**
     * Overdue means `next_due` before [today]; due this month is today and the rest of the current month; upcoming is everything
     * later. A task with no date is in none of them (it is still on the task list).
     */
    fun sections(tasks: List<TaskRecord>, today: LocalDate): DashboardSections {
        val dated = tasks.mapNotNull { task -> day(task.nextDue)?.let { it to task } }.sortedBy { it.first }
        val overdue = dated.filter { it.first.isBefore(today) }.map { it.second }
        val rest = dated.filter { !it.first.isBefore(today) }
        val thisMonth = rest.filter { it.first.year == today.year && it.first.month == today.month }.map { it.second }
        val upcoming = rest.filter { !(it.first.year == today.year && it.first.month == today.month) }.map { it.second }
        return DashboardSections(overdue, thisMonth, upcoming)
    }

    fun state(sections: DashboardSections, taskCount: Int, assetCount: Int): DashboardState = when {
        taskCount == 0 && assetCount == 0 -> DashboardState.Empty
        sections.overdue.isEmpty() && sections.thisMonth.isEmpty() -> DashboardState.NothingDue
        else -> DashboardState.Populated
    }
}

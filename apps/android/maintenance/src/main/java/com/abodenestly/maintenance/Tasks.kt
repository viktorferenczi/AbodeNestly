package com.abodenestly.maintenance

import com.abodenestly.sync.TaskRecord
import com.abodenestly.sync.syncStamp
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.UUID

/** What the task form holds, as typed. [nextDue] is `YYYY-MM-DD` or empty (the rule then picks it). [customInterval] is only read for [TaskFrequency.Custom]. */
data class TaskForm(
    val title: String = "",
    val description: String = "",
    val assetId: String? = null,
    val frequency: TaskFrequency = TaskFrequency.Monthly,
    val customInterval: String = "1",
    val customUnit: RecurrenceUnit = RecurrenceUnit.Month,
    val nextDue: String = "",
) {
    companion object {
        /** An existing task for the edit form. A one-off or an RRULE this app cannot read opens as the default repeat. */
        fun of(task: TaskRecord): TaskForm {
            val recurrence = task.rrule?.let(Recurrence::parse)
            return TaskForm(
                title = task.title, description = task.description.orEmpty(), assetId = task.assetId,
                frequency = if (task.rrule == null) TaskFrequency.OneOff else recurrence?.let(TaskFrequency::matching) ?: TaskFrequency.Monthly,
                customInterval = (recurrence?.interval ?: 1).toString(), customUnit = recurrence?.unit ?: RecurrenceUnit.Month,
                nextDue = task.nextDue.orEmpty(),
            )
        }
    }
}

/** Why a task cannot be saved. */
enum class TaskProblem(val message: String) {
    EmptyTitle("Give the task a title"),
    BadInterval("Use a whole number from 1 to ${Recurrence.MAX_INTERVAL}"),
    BadDate("Use a date like 2026-12-31"),
    NeedsDate("Pick the day it is due"),
}

/** DESIGN E2, E3 and E5 logic, kept apart from the screen so it is table-testable. Twins: iOS `Tasks`, web `Tasks.ts`. */
object Tasks {
    private val shown = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    private fun day(text: String): LocalDate? = try {
        LocalDate.parse(text.trim())
    } catch (_: DateTimeParseException) {
        null
    }

    /** The rule the form describes; null for a one-off, or while a Custom interval is not a valid number. */
    fun recurrence(form: TaskForm): Recurrence? {
        if (form.frequency == TaskFrequency.OneOff) return null
        form.frequency.preset?.let { return it }
        val value = form.customInterval.trim().toIntOrNull()?.takeIf { it in 1..Recurrence.MAX_INTERVAL } ?: return null
        return Recurrence(form.customUnit, value)
    }

    /** The title is required, a Custom interval is a whole number, a due date is ISO, and a one-off has its day. */
    fun problems(form: TaskForm): List<TaskProblem> {
        val found = mutableListOf<TaskProblem>()
        if (form.title.isBlank()) found += TaskProblem.EmptyTitle
        val oneOff = form.frequency == TaskFrequency.OneOff
        if (!oneOff && recurrence(form) == null) found += TaskProblem.BadInterval
        if (form.nextDue.isNotBlank() && day(form.nextDue) == null) found += TaskProblem.BadDate
        if (oneOff && form.nextDue.isBlank()) found += TaskProblem.NeedsDate
        return found
    }

    /** The first due day: the one typed, else one step after [today]. A one-off has only the day typed. */
    fun firstDue(form: TaskForm, today: LocalDate): LocalDate? =
        day(form.nextDue) ?: recurrence(form)?.advance(today)

    /**
     * The due date a task has once it is finished on [doneAt] (MAINT-04 AC3, used by mark done in MAINT-05). A one-off keeps its
     * date. A recurring task moves to the first date of its series, anchored on its current due date (or [doneAt] without one),
     * that is after both; a month that lacks the day is skipped, as RFC 5545 does. A rule this app cannot read gives null
     * ("unknown, wait for the server"). The server rolls it for real (MAINT-05-api).
     */
    fun rollNextDue(rrule: String?, nextDue: String?, doneAt: LocalDate): LocalDate? {
        if (rrule == null) return nextDue?.let(::day)
        val rule = Recurrence.parse(rrule) ?: return null
        val anchor = nextDue?.let(::day) ?: doneAt
        val after = maxOf(anchor, doneAt)
        for (k in 1..20_000) {
            val next = occurrence(anchor, rule, k) ?: continue
            if (next.isAfter(after)) return next
        }
        return null
    }

    private fun occurrence(anchor: LocalDate, rule: Recurrence, k: Int): LocalDate? {
        val n = k.toLong() * rule.interval
        return when (rule.unit) {
            RecurrenceUnit.Day -> anchor.plusDays(n)
            RecurrenceUnit.Week -> anchor.plusWeeks(n)
            RecurrenceUnit.Month -> anchor.plusMonths(n).takeIf { it.dayOfMonth == anchor.dayOfMonth }
            RecurrenceUnit.Year -> anchor.plusYears(n).takeIf { it.dayOfMonth == anchor.dayOfMonth && it.month == anchor.month }
        }
    }

    private fun textOrNull(text: String) = text.trim().takeIf { it.isNotEmpty() }?.let(::JsonPrimitive) ?: JsonNull

    /** The editable columns, for a patch and for the new row. Needs a valid form ([problems] is empty). */
    fun fields(form: TaskForm, today: LocalDate): JsonObject = buildJsonObject {
        put("title", JsonPrimitive(form.title.trim()))
        put("description", textOrNull(form.description))
        put("asset_id", form.assetId?.let(::JsonPrimitive) ?: JsonNull)
        put("rrule", recurrence(form)?.let { JsonPrimitive(it.rrule) } ?: JsonNull)
        put("next_due", firstDue(form, today)?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
    }

    /** The `maint_task` row for a new task; the server owns `updated_at` and `sync_seq`, so the local row carries placeholders until the next pull replaces it. */
    fun row(id: String, householdId: UUID, form: TaskForm, today: LocalDate, now: Instant): JsonObject {
        val stamp = syncStamp(now)
        return buildJsonObject {
            put("id", JsonPrimitive(id))
            put("household_id", JsonPrimitive(householdId.toString()))
            fields(form, today).forEach { (key, value) -> put(key, value) }
            put("deleted_at", JsonNull)
            put("created_at", JsonPrimitive(stamp))
            put("updated_at", JsonPrimitive(stamp))
            put("sync_seq", JsonPrimitive(0))
        }
    }

    /**
     * "Every 3 months · next Mar 12, 2027" (DESIGN E3). A task with no rule is "One-off · due …"; a rule this app cannot read
     * is "Repeats". Always says when it is next due, from the local row.
     */
    fun schedule(rrule: String?, nextDue: String?): String {
        val dueText = nextDue?.let(::day)?.format(shown)
        if (rrule == null) return dueText?.let { "One-off · due $it" } ?: "One-off"
        val head = Recurrence.parse(rrule)?.label ?: "Repeats"
        return dueText?.let { "$head · next $it" } ?: head
    }

    /** Due before [today]. */
    fun isOverdue(nextDue: String?, today: LocalDate): Boolean = nextDue?.let(::day)?.isBefore(today) ?: false
}

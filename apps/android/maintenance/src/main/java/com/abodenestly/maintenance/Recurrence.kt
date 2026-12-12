package com.abodenestly.maintenance

import java.time.LocalDate

/** The unit of a repeat: the RFC 5545 `FREQ` values a task can use. */
enum class RecurrenceUnit(val freq: String, val noun: String) {
    Day("DAILY", "day"),
    Week("WEEKLY", "week"),
    Month("MONTHLY", "month"),
    Year("YEARLY", "year"),
    ;

    companion object {
        fun ofFreq(freq: String): RecurrenceUnit? = entries.firstOrNull { it.freq == freq.uppercase() }
    }
}

/**
 * "Every [interval] [unit]s", the part of an RRULE the picker edits (DESIGN RRulePicker). The server rolls `next_due` with the
 * `rrule` library; this is its local twin for the schedule line and the first due date, so it only needs `FREQ` and `INTERVAL`.
 * Twins: iOS `Recurrence`, web `Recurrence.ts`.
 */
data class Recurrence(val unit: RecurrenceUnit, val interval: Int = 1) {
    /** `FREQ=MONTHLY;INTERVAL=3`; the interval is left out when it is 1. */
    val rrule: String get() = if (interval == 1) "FREQ=${unit.freq}" else "FREQ=${unit.freq};INTERVAL=$interval"

    /** "Every month", "Every 3 months". */
    val label: String get() = if (interval == 1) "Every ${unit.noun}" else "Every $interval ${unit.noun}s"

    /** One step after [date]. A month-end clamps to the shorter month, as the `rrule` library does not roll over either. */
    fun advance(date: LocalDate): LocalDate = when (unit) {
        RecurrenceUnit.Day -> date.plusDays(interval.toLong())
        RecurrenceUnit.Week -> date.plusWeeks(interval.toLong())
        RecurrenceUnit.Month -> date.plusMonths(interval.toLong())
        RecurrenceUnit.Year -> date.plusYears(interval.toLong())
    }

    companion object {
        const val MAX_INTERVAL = 999

        /**
         * Parses an RRULE value. Parts other than `FREQ` and `INTERVAL` (a `BYDAY` from another client) are ignored for the
         * schedule line; an unsupported or missing `FREQ`, or a bad interval, gives null.
         */
        fun parse(rrule: String): Recurrence? {
            var unit: RecurrenceUnit? = null
            var interval = 1
            for (part in rrule.split(';').filter { it.isNotEmpty() }) {
                val pair = part.split('=', limit = 2)
                if (pair.size != 2) return null
                when (pair[0].uppercase()) {
                    "FREQ" -> unit = RecurrenceUnit.ofFreq(pair[1])
                    "INTERVAL" -> interval = pair[1].toIntOrNull()?.takeIf { it in 1..MAX_INTERVAL } ?: return null
                }
            }
            return unit?.let { Recurrence(it, interval) }
        }
    }
}

/** The choices of the RRulePicker; [Custom] takes an interval and a unit, and [OneOff] is a task with no rule and one date (MAINT-04). */
enum class TaskFrequency(val title: String, val preset: Recurrence?) {
    Weekly("Weekly", Recurrence(RecurrenceUnit.Week)),
    Monthly("Monthly", Recurrence(RecurrenceUnit.Month)),
    Quarterly("Every 3 months", Recurrence(RecurrenceUnit.Month, 3)),
    TwiceYearly("Twice a year", Recurrence(RecurrenceUnit.Month, 6)),
    Yearly("Yearly", Recurrence(RecurrenceUnit.Year)),
    OneOff("One-off", null),
    Custom("Custom", null),
    ;

    companion object {
        /** The preset whose rule is [recurrence], else Custom. */
        fun matching(recurrence: Recurrence): TaskFrequency = entries.firstOrNull { it.preset == recurrence } ?: Custom
    }
}

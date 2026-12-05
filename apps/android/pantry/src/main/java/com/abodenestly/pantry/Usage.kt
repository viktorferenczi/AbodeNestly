package com.abodenestly.pantry

import com.abodenestly.sync.NameKey
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.sync.UsageMovement
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One D5 row: what `GET /pantry/usage` returns for an item (`UsageStat`) plus [bars], eight weekly totals, oldest first. */
data class UsageRow(
    val nameKey: String,
    val name: String,
    val unit: String?,
    val perWeek: Double,
    /** The UTC calendar date of the newest `added` or `restocked` movement, like the server's; null when there is none. */
    val lastRestocked: LocalDate?,
    val bars: List<Double>,
)

/** D5's two states; [rows] is empty unless [populated]. */
data class UsageModel(val populated: Boolean, val rows: List<UsageRow> = emptyList())

/**
 * DESIGN D5 (PANT-11), computed on the device from the local movements. Same rule as the server (`api/_lib/usage.ts`) and
 * web `Usage.ts`: consumption is `used` movements with a negative delta over the last 8 weeks, averaged over the item's own
 * history but over at least one week and at most those 8. Twins: web `usageModel`, iOS `UsageModel`.
 */
object Usage {
    const val BAR_WEEKS = 8

    /** Less movement history than this is not enough to call a rate (D5 `insufficient-data`). */
    const val MIN_HISTORY_DAYS = 14

    private val DAY: Duration = Duration.ofDays(1)
    private const val DAY_SECONDS = 86_400.0

    /** Items of the same name (any unit) are one row, like the server's `name_key` grouping. */
    fun model(items: List<PantryItemRecord>, movements: List<UsageMovement>, now: Instant): UsageModel {
        val live = movements.filter { !it.date.isAfter(now) }
        val earliest = live.minOfOrNull { it.date } ?: return UsageModel(false)
        if (Duration.between(earliest, now).seconds / DAY_SECONDS < MIN_HISTORY_DAYS) return UsageModel(false)

        class Group(val name: String, var unit: String?, val ids: MutableSet<String> = HashSet())
        val groups = LinkedHashMap<String, Group>()
        for (item in items) {
            val g = groups.getOrPut(NameKey.make(item.name)) { Group(item.name, item.unit) }
            // Like the server's `min(unit)`: a null unit never hides a real one.
            if (g.unit == null && item.unit != null) g.unit = item.unit
            g.ids += item.id
        }
        if (groups.isEmpty()) return UsageModel(false)

        val weekMs = 7 * DAY.toMillis()
        val nowMs = now.toEpochMilli()
        val windowStart = nowMs - BAR_WEEKS * weekMs
        val rows = groups.map { (key, g) ->
            val bars = DoubleArray(BAR_WEEKS)
            var consumed = 0.0
            var first = Long.MAX_VALUE
            var restocked = Long.MIN_VALUE
            for (m in live) {
                if (m.itemId !in g.ids) continue
                val at = m.date.toEpochMilli()
                first = min(first, at)
                if (m.delta > 0 && (m.reason == "added" || m.reason == "restocked")) restocked = max(restocked, at)
                if (m.reason == "used" && m.delta < 0 && at >= windowStart) {
                    consumed += -m.delta
                    bars[min(BAR_WEEKS - 1, ((at - windowStart) / weekMs).toInt())] += -m.delta
                }
            }
            val weeks = if (first == Long.MAX_VALUE) 1.0 else min(BAR_WEEKS.toDouble(), max(1.0, (nowMs - first).toDouble() / weekMs))
            UsageRow(
                key, g.name, g.unit, Math.round(consumed / weeks * 100) / 100.0,
                if (restocked == Long.MIN_VALUE) null else Instant.ofEpochMilli(restocked).atOffset(ZoneOffset.UTC).toLocalDate(),
                bars.map { Math.round(it * 1000) / 1000.0 },
            )
        }.sortedWith(compareByDescending<UsageRow> { it.perWeek }.thenBy { it.nameKey })
        return UsageModel(true, rows)
    }

    /** Bar heights as a percent of the row's busiest week, so a quiet item is not drawn flat next to a busy one. */
    fun barPercents(bars: List<Double>): List<Int> {
        val top = bars.maxOrNull()?.takeIf { it > 0 } ?: return bars.map { 0 }
        return bars.map { (it / top * 100).roundToInt() }
    }

    /** "2.5 pcs / week", at most 2 decimals. */
    fun perWeekLabel(perWeek: Double, unit: String?, locale: Locale = Locale.getDefault()): String {
        val number = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }.format(perWeek)
        val name = unit?.trim().orEmpty()
        return if (name.isEmpty()) "$number / week" else "$number $name / week"
    }

    /** "Last restocked 30 Nov", or "Never restocked". */
    fun restockedLabel(date: LocalDate?, locale: Locale = Locale.getDefault()): String =
        if (date == null) "Never restocked" else "Last restocked " + DateTimeFormatter.ofPattern("d MMM", locale).format(date)

    /** The bars as one sentence for TalkBack, e.g. "Used per week over the last 8 weeks, oldest first: 0, 1, 2, ...". */
    fun barsDescription(bars: List<Double>, locale: Locale = Locale.getDefault()): String {
        val format = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 3 }
        return "Used per week over the last $BAR_WEEKS weeks, oldest first: " + bars.joinToString(", ") { format.format(it) }
    }
}

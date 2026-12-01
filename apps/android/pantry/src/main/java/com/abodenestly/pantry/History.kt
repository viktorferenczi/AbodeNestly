package com.abodenestly.pantry

import com.abodenestly.core.api.MemberRow
import com.abodenestly.core.members.MembersViewModel
import com.abodenestly.sync.PantryMovementRecord
import com.abodenestly.sync.QueuedDeltaRecord
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** One line of D2's History (PANT-07). Twin: iOS `HistoryRow`, web `HistoryRow`. */
data class HistoryRow(
    val id: String,
    val date: Instant,
    val delta: Double,
    /** The movement reason as the server stores it: `added`, `used`, `restocked`, `discarded` or `adjusted`. */
    val reason: String,
    /** "You", a member's name, or "Member" when the actor is unknown. */
    val who: String,
    /** Queued here and not yet pulled back from the server. */
    val pending: Boolean,
)

/**
 * What the sheet's History section shows for one item: [rows] newest first, the item's [unit] and the [locale] and [zone]
 * the dates and numbers are said in. A null state means the first read has not come back, so "No history yet" does not flash.
 */
data class HistoryState(
    val rows: List<HistoryRow>,
    val unit: String? = null,
    val locale: Locale = Locale.getDefault(),
    val zone: ZoneId = ZoneId.systemDefault(),
)

/** Who is who in History: the signed-in member and the household's names, from the members cache. */
data class PantryPeople(val meId: UUID? = null, val names: Map<UUID, String> = emptyMap()) {
    companion object {
        /** The names of the cached members, said as the Members screen says them ("Member" for a hidden profile). */
        fun of(meId: UUID?, rows: List<MemberRow>?): PantryPeople =
            PantryPeople(meId, rows.orEmpty().associate { it.id to MembersViewModel.displayName(it) })
    }
}

/** D2's History, kept apart from the sheet so it is table-testable. Twins: web `History.ts`, iOS `PantryItems.historyRows`. */
object PantryHistory {
    /** DESIGN D2 History: how many rows one page shows. */
    const val HISTORY_PAGE = 20

    /** "Added", "Used", "Restocked", "Discarded" or "Adjusted"; an unknown reason is shown capitalized. */
    fun reasonWord(reason: String): String = when (reason) {
        "added" -> "Added"
        "used" -> "Used"
        "restocked" -> "Restocked"
        "discarded" -> "Discarded"
        "adjusted" -> "Adjusted"
        else -> reason.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }

    /** "+2 pcs", "−0.5 kg": a real minus sign, at most 3 decimals like the stepper. */
    fun deltaLabel(delta: Double, unit: String?, locale: Locale = Locale.getDefault()): String {
        val magnitude = Math.round(Math.abs(delta) * 1000.0) / 1000.0
        val number = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 3 }.format(magnitude)
        val sign = if (delta < 0) "−" else "+"
        val name = unit?.trim().orEmpty()
        return if (name.isEmpty()) "$sign$number" else "$sign$number $name"
    }

    /** "29 Nov, 14:05" style date and time, in [locale] and [zone]. */
    fun whenText(date: Instant, locale: Locale = Locale.getDefault(), zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofPattern("d MMM, HH:mm", locale).withZone(zone).format(date)

    /**
     * "Used, −1 pcs, You, 29 Nov, 14:05", with ", waiting to sync" for a queued row: the row read as one sentence for TalkBack.
     */
    fun summary(row: HistoryRow, state: HistoryState): String =
        (listOf(reasonWord(row.reason), deltaLabel(row.delta, state.unit, state.locale), row.who, whenText(row.date, state.locale, state.zone)) +
            (if (row.pending) listOf("waiting to sync") else emptyList())).joinToString(", ")

    /**
     * The item's usage history, newest first. A pulled movement replaces a queued change with the same id (the server keeps
     * the mutation id as the movement id), so a change that just synced shows once. Dates compare as instants, not text; ties
     * go to the higher `sync_seq` (queued rows count as newest), then to the higher id. A queued change is the signed-in
     * member's own. Who is "You" for [meId], else the cached name, else "Member".
     */
    fun rows(
        pulled: List<PantryMovementRecord>,
        queued: List<QueuedDeltaRecord>,
        meId: UUID? = null,
        names: Map<UUID, String> = emptyMap(),
    ): List<HistoryRow> {
        val byId = LinkedHashMap<String, Pair<HistoryRow, Long>>()
        for (change in queued) {
            byId[change.id] = HistoryRow(change.id, change.date, change.delta, change.reason, "You", pending = true) to Long.MAX_VALUE
        }
        for (movement in pulled) {
            val actor = movement.actorId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            val who = when {
                actor != null && actor == meId -> "You"
                else -> actor?.let { names[it] } ?: "Member"
            }
            byId[movement.id] = HistoryRow(movement.id, movement.date, movement.delta, movement.reason, who, pending = false) to movement.syncSeq
        }
        return byId.values
            .sortedWith(compareByDescending<Pair<HistoryRow, Long>> { it.first.date }.thenByDescending { it.second }.thenByDescending { it.first.id })
            .map { it.first }
    }
}

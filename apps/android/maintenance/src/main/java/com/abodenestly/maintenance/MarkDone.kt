package com.abodenestly.maintenance

import com.abodenestly.sync.TaskRecord
import com.abodenestly.sync.canonicalPrice
import com.abodenestly.sync.syncStamp
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

/** What the mark-done sheet holds, as typed (DESIGN E4). [doneAt] is `YYYY-MM-DD`; [cost] is money text; [doneBy] is the member's id, null when unknown. */
data class DoneForm(
    val doneAt: String = "",
    val doneBy: String? = null,
    val contractorId: String? = null,
    val cost: String = "",
    val notes: String = "",
)

/** Why a completion cannot be saved. */
enum class DoneProblem(val message: String) {
    BadDate("Use a date like 2026-12-31"),
    BadCost("Use an amount like 45 or 45.50"),
}

/** How a mark-done ended. [nextDue] is the task's due date afterwards (`YYYY-MM-DD`), null when unknown or none. */
sealed interface DoneOutcome {
    /** The server stored it (online) and answered with the rolled date. */
    data class Saved(val nextDue: String?) : DoneOutcome

    /** Stored on this device and queued (offline, or the network failed); [nextDue] was rolled locally. */
    data class Queued(val nextDue: String?) : DoneOutcome

    /** The form has [problems]; nothing was written. */
    data class Invalid(val problems: List<DoneProblem>) : DoneOutcome

    /** The server refused it (validation, not found, forbidden, module off) or the write failed; nothing was written. */
    data object Failed : DoneOutcome
}

/** DESIGN E4 logic, kept apart from the screen so it is table-testable. Twins: iOS `MarkDone`, web `MarkDone.ts`. */
object MarkDone {
    private val cost = Regex("^\\d+([.,]\\d{1,2})?$")

    private fun day(text: String): LocalDate? = try {
        LocalDate.parse(text.trim())
    } catch (_: DateTimeParseException) {
        null
    }

    /** AC1: the date is today and "who" is the person using the app. */
    fun initial(today: LocalDate, meId: UUID?): DoneForm = DoneForm(doneAt = today.toString(), doneBy = meId?.toString())

    /** The date is a real day; the cost, when typed, is a plain amount with at most two decimals. */
    fun problems(form: DoneForm): List<DoneProblem> = buildList {
        if (day(form.doneAt) == null) add(DoneProblem.BadDate)
        if (form.cost.isNotBlank() && !cost.matches(form.cost.trim())) add(DoneProblem.BadCost)
    }

    /** The typed cost as a number in its canonical form, null when empty. Needs a valid form. */
    fun costOf(form: DoneForm): BigDecimal? =
        form.cost.trim().takeIf { it.isNotEmpty() }?.replace(',', '.')?.toBigDecimalOrNull()?.let(::canonicalPrice)

    private fun textOrNull(text: String) = text.trim().takeIf { it.isNotEmpty() }?.let(::JsonPrimitive) ?: JsonNull

    /** The `POST /tasks/{id}/done` body. A missing `done_by` means the caller; empty optional fields are left out. Needs a valid form. */
    fun input(form: DoneForm): JsonObject = buildJsonObject {
        put("done_at", JsonPrimitive(form.doneAt.trim()))
        form.doneBy?.let { put("done_by", JsonPrimitive(it)) }
        form.contractorId?.let { put("contractor_id", JsonPrimitive(it)) }
        costOf(form)?.let { put("cost", JsonPrimitive(it)) }
        form.notes.trim().takeIf { it.isNotEmpty() }?.let { put("notes", JsonPrimitive(it)) }
    }

    /** The `maint_log` row stored locally and queued when the completion is made offline. The server owns the timestamps, so the row carries placeholders until a pull replaces it. */
    fun row(id: String, householdId: UUID, task: TaskRecord, form: DoneForm, now: Instant): JsonObject {
        val stamp = syncStamp(now)
        return buildJsonObject {
            put("id", JsonPrimitive(id))
            put("household_id", JsonPrimitive(householdId.toString()))
            put("task_id", JsonPrimitive(task.id))
            put("asset_id", task.assetId?.let(::JsonPrimitive) ?: JsonNull)
            put("done_at", JsonPrimitive(form.doneAt.trim()))
            put("done_by", form.doneBy?.let(::JsonPrimitive) ?: JsonNull)
            put("contractor_id", form.contractorId?.let(::JsonPrimitive) ?: JsonNull)
            put("cost", costOf(form)?.let { JsonPrimitive(it) } ?: JsonNull)
            put("notes", textOrNull(form.notes))
            put("deleted_at", JsonNull)
            put("created_at", JsonPrimitive(stamp))
            put("updated_at", JsonPrimitive(stamp))
            put("sync_seq", JsonPrimitive(0))
        }
    }

    /** The due date the task has after this completion, rolled on this device ([Tasks.rollNextDue]); null when it cannot be known here. Needs a valid form. */
    fun rolled(task: TaskRecord, form: DoneForm): LocalDate? = Tasks.rollNextDue(task.rrule, task.nextDue, LocalDate.parse(form.doneAt.trim()))
}

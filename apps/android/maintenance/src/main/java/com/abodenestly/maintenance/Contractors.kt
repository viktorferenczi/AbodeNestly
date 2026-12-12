package com.abodenestly.maintenance

import com.abodenestly.sync.ContractorRecord
import com.abodenestly.sync.syncStamp
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

/** What the contractor form holds, as typed. */
data class ContractorForm(val name: String = "", val trade: String = "", val phone: String = "", val email: String = "", val notes: String = "") {
    companion object {
        fun of(row: ContractorRecord) = ContractorForm(row.name, row.trade.orEmpty(), row.phone.orEmpty(), row.email.orEmpty(), row.notes.orEmpty())
    }
}

/** Why a contractor cannot be saved. */
enum class ContractorProblem(val message: String) {
    EmptyName("Give the contractor a name"),
    BadEmail("Use an email like name@example.com"),
}

/** DESIGN E13 logic, kept apart from the screen so it is table-testable. Twins: iOS `Contractors`, web `Contractors.ts`. */
object Contractors {
    /** The name is required; an email, when given, has one "@" with text on both sides and no spaces. */
    fun problems(form: ContractorForm): List<ContractorProblem> {
        val found = mutableListOf<ContractorProblem>()
        if (form.name.isBlank()) found += ContractorProblem.EmptyName
        val email = form.email.trim()
        if (email.isNotEmpty() && !isEmail(email)) found += ContractorProblem.BadEmail
        return found
    }

    fun isEmail(text: String): Boolean {
        val parts = text.split('@')
        return parts.size == 2 && parts[0].isNotEmpty() && parts[1].isNotEmpty() && text.none { it.isWhitespace() }
    }

    private fun textOrNull(text: String) = text.trim().takeIf { it.isNotEmpty() }?.let(::JsonPrimitive) ?: JsonNull

    /** The five editable columns, for a patch and for the new row. */
    fun fields(form: ContractorForm): JsonObject = buildJsonObject {
        put("name", JsonPrimitive(form.name.trim()))
        put("trade", textOrNull(form.trade))
        put("phone", textOrNull(form.phone))
        put("email", textOrNull(form.email))
        put("notes", textOrNull(form.notes))
    }

    /** The `contractor` row for a new contractor; the server owns `updated_at` and `sync_seq`, so the local row carries placeholders until the next pull replaces it. */
    fun row(id: String, householdId: UUID, form: ContractorForm, now: Instant): JsonObject {
        val stamp = syncStamp(now)
        return buildJsonObject {
            put("id", JsonPrimitive(id))
            put("household_id", JsonPrimitive(householdId.toString()))
            fields(form).forEach { (key, value) -> put(key, value) }
            put("deleted_at", JsonNull)
            put("created_at", JsonPrimitive(stamp))
            put("updated_at", JsonPrimitive(stamp))
            put("sync_seq", JsonPrimitive(0))
        }
    }

    /** `tel:+3612345678` for a phone as typed: digits, and a leading "+" kept; null when there are no digits. */
    fun dialUri(phone: String?): String? {
        val trimmed = phone?.trim() ?: return null
        val digits = trimmed.filter { it in '0'..'9' }
        if (digits.isEmpty()) return null
        return "tel:" + (if (trimmed.startsWith("+")) "+" else "") + digits
    }

    /** `mailto:name@example.com`; null when it is not an email. */
    fun mailUri(email: String?): String? = email?.trim()?.takeIf(::isEmail)?.let { "mailto:$it" }

    /** "Plumber": the trade, nothing when it is not set. */
    fun subtitle(row: ContractorRecord): String? = row.trade?.trim()?.takeIf { it.isNotEmpty() }
}

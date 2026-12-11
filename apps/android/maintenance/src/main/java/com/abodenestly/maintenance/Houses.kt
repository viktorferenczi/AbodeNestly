package com.abodenestly.maintenance

import com.abodenestly.sync.HouseRecord
import com.abodenestly.sync.syncStamp
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

/** What the house form holds, as typed. */
data class HouseForm(val name: String = "", val address: String = "", val buildYear: String = "", val notes: String = "") {
    companion object {
        fun of(house: HouseRecord) = HouseForm(house.name, house.address.orEmpty(), house.buildYear?.toString().orEmpty(), house.notes.orEmpty())
    }
}

/** Why a house cannot be saved. */
enum class HouseProblem(val message: String) {
    EmptyName("Give the house a name"),
    BadYear("Use a four-digit year"),
}

/** DESIGN E12 logic, kept apart from the screen so it is table-testable. Twins: iOS `Houses`, web `House.ts`. */
object Houses {
    /** The name is required; a build year, when given, is four digits (1000 to 9999, as the database check). */
    fun problems(form: HouseForm): List<HouseProblem> {
        val found = mutableListOf<HouseProblem>()
        if (form.name.isBlank()) found += HouseProblem.EmptyName
        val year = form.buildYear.trim()
        if (year.isNotEmpty() && !(year.length == 4 && year.all { it in '0'..'9' } && year.toInt() >= 1000)) found += HouseProblem.BadYear
        return found
    }

    private fun textOrNull(text: String) = text.trim().takeIf { it.isNotEmpty() }?.let(::JsonPrimitive) ?: JsonNull

    /** The four editable columns, for a patch and for the new row. */
    fun fields(form: HouseForm): JsonObject = buildJsonObject {
        put("name", JsonPrimitive(form.name.trim()))
        put("address", textOrNull(form.address))
        put("build_year", form.buildYear.trim().toIntOrNull()?.let(::JsonPrimitive) ?: JsonNull)
        put("notes", textOrNull(form.notes))
    }

    /** The `house` row for a new house; the server owns `updated_at` and `sync_seq`, so the local row carries placeholders until the next pull replaces it. */
    fun row(id: String, householdId: UUID, form: HouseForm, now: Instant): JsonObject {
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

    /** "1 Main St · built 1987"; null when neither is set. */
    fun detail(house: HouseRecord): String? =
        listOfNotNull(house.address?.takeIf { it.isNotBlank() }, house.buildYear?.let { "built $it" }).joinToString(" · ").ifEmpty { null }
}

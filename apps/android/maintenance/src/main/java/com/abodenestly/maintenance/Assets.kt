package com.abodenestly.maintenance

import com.abodenestly.sync.AssetRecord
import com.abodenestly.sync.canonicalPrice
import com.abodenestly.sync.priceText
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
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What the asset form holds, as typed. Dates are `YYYY-MM-DD`; the price is decimal text. */
data class AssetForm(
    val name: String = "",
    val kind: String = "",
    val brand: String = "",
    val model: String = "",
    val serial: String = "",
    val room: String = "",
    val purchaseDate: String = "",
    val price: String = "",
    val warrantyUntil: String = "",
    val notes: String = "",
) {
    companion object {
        fun of(asset: AssetRecord) = AssetForm(
            asset.name, asset.kind.orEmpty(), asset.brand.orEmpty(), asset.model.orEmpty(), asset.serial.orEmpty(),
            asset.room.orEmpty(), asset.purchaseDate.orEmpty(), asset.purchasePrice.orEmpty(), asset.warrantyUntil.orEmpty(), asset.notes.orEmpty(),
        )
    }
}

/** Why an asset cannot be saved. */
enum class AssetProblem(val message: String) {
    EmptyName("Give the asset a name"),
    BadPrice("Use a price like 1200.50"),
    BadDate("Use a date like 2026-12-31"),
}

/** How a warranty stands today. */
enum class WarrantyState { None, Active, Expiring, Expired }

/** A warranty's state and the caption shown under the asset. */
data class WarrantyStatus(val state: WarrantyState, val caption: String?)

/** An asset list section: one room, or "No room". */
data class AssetGroup(val room: String, val assets: List<AssetRecord>)

/** DESIGN E8 and E11 logic, kept apart from the screen so it is table-testable. Twin: iOS `Assets`. */
object Assets {
    const val NO_ROOM = "No room"

    /** A warranty ending within this many days is "expiring" and shown in the warning colour. */
    const val EXPIRING_DAYS = 30L

    private fun date(text: String): LocalDate? = try {
        LocalDate.parse(text.trim())
    } catch (_: DateTimeParseException) {
        null
    }

    /** A non-negative decimal; "," is accepted as the decimal mark. Null when it is not a price. */
    fun parsePrice(text: String): BigDecimal? {
        val value = text.trim().replace(',', '.')
        if (!Regex("""\d+(\.\d+)?""").matches(value)) return null
        return BigDecimal(value)
    }

    fun problems(form: AssetForm): List<AssetProblem> {
        val found = mutableListOf<AssetProblem>()
        if (form.name.isBlank()) found += AssetProblem.EmptyName
        if (form.price.isNotBlank() && parsePrice(form.price) == null) found += AssetProblem.BadPrice
        if (listOf(form.purchaseDate, form.warrantyUntil).any { it.isNotBlank() && date(it) == null }) found += AssetProblem.BadDate
        return found
    }

    private fun textOrNull(text: String) = text.trim().takeIf { it.isNotEmpty() }?.let(::JsonPrimitive) ?: JsonNull

    /** The editable columns, for a patch and for the new row. The price goes as an exact JSON number. */
    fun fields(form: AssetForm): JsonObject = buildJsonObject {
        put("name", JsonPrimitive(form.name.trim()))
        put("kind", textOrNull(form.kind))
        put("brand", textOrNull(form.brand))
        put("model", textOrNull(form.model))
        put("serial", textOrNull(form.serial))
        put("room", textOrNull(form.room))
        put("purchase_date", textOrNull(form.purchaseDate))
        put("purchase_price", parsePrice(form.price)?.let { JsonPrimitive(canonicalPrice(it)) } ?: JsonNull)
        put("warranty_until", textOrNull(form.warrantyUntil))
        put("notes", textOrNull(form.notes))
    }

    /** The `asset` row for a new asset; the server owns `qr_code`, `updated_at` and `sync_seq`. */
    fun row(id: String, householdId: UUID, form: AssetForm, now: Instant): JsonObject {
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

    /** None / active / expiring (ends within [EXPIRING_DAYS]) / expired, with the caption under the row. */
    fun warranty(asset: AssetRecord, today: LocalDate): WarrantyStatus {
        val until = asset.warrantyUntil?.let(::date) ?: return WarrantyStatus(WarrantyState.None, null)
        val days = ChronoUnit.DAYS.between(today, until)
        return when {
            days < 0 -> WarrantyStatus(WarrantyState.Expired, "Warranty ended $until")
            days <= EXPIRING_DAYS -> WarrantyStatus(WarrantyState.Expiring, "Warranty ends $until")
            else -> WarrantyStatus(WarrantyState.Active, "Warranty until $until")
        }
    }

    /** "boiler · Vaillant ecoTEC"; null when none of the three is set. */
    fun subtitle(asset: AssetRecord): String? {
        val make = listOfNotNull(asset.brand, asset.model).filter { it.isNotBlank() }.joinToString(" ")
        return listOfNotNull(asset.kind?.takeIf { it.isNotBlank() }, make.ifEmpty { null }).joinToString(" · ").ifEmpty { null }
    }

    /** Assets grouped by room, rooms A to Z, "No room" last; within a room by name. */
    fun grouped(assets: List<AssetRecord>): List<AssetGroup> {
        val byRoom = assets.groupBy { it.room?.trim()?.takeIf { room -> room.isNotEmpty() } ?: NO_ROOM }
        val named = byRoom.keys.filter { it != NO_ROOM }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        return (named + listOfNotNull(NO_ROOM.takeIf { it in byRoom })).map { room ->
            AssetGroup(room, byRoom.getValue(room).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }))
        }
    }

    /** The price as shown in the form: canonical digits. */
    fun priceDisplay(price: String?): String = price?.let { parsePrice(it)?.let(::priceText) }.orEmpty()
}

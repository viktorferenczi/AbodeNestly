package com.abodenestly.sync

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.util.UUID

/**
 * A live `pantry_item` row as D1 and D2 read it (PANT-02). Category, barcode and photo arrive with PANT-08, -09 and
 * -10. Dates are `YYYY-MM-DD` text, as the server's `date` columns. Local projection, not a contract entity
 * (same as [LocationRecord]).
 */
data class PantryItemRecord(
    val id: String,
    val name: String,
    val locationId: String?,
    /** Read-only here: only a movement or delta changes it (SPEC §5). A row not pulled since v8 reads 1, the server default. */
    val quantity: Double,
    val unit: String?,
    /** Empty for a row stored before the column existed and not yet pulled again. */
    val addedAt: String,
    val expiresAt: String?,
    val note: String?,
    /** At or under this quantity the item is low (PANT-04); null is no threshold, never low. */
    val lowThreshold: Double? = null,
    /** Whether a low item goes on the shopping list by itself (X1). A row not pulled since v8 reads the server default, true. */
    val autoAdd: Boolean = true,
) {
    companion object {
        fun of(e: PantryItemEntity) = PantryItemRecord(
            id = e.id, name = e.name, locationId = e.locationId, quantity = e.quantity ?: 1.0, unit = e.unit,
            addedAt = e.addedAt.orEmpty(), expiresAt = e.expiresAt, note = e.note,
            lowThreshold = e.lowThreshold, autoAdd = e.autoAdd ?: true,
        )
    }
}

/** What the D2 sheet saves, already trimmed (blank text is null). There is no quantity: only movements change it. */
data class PantryItemFields(
    val name: String,
    val unit: String?,
    val locationId: String?,
    val addedAt: String,
    val expiresAt: String?,
    val note: String?,
    val lowThreshold: Double? = null,
    val autoAdd: Boolean = true,
)

// Writes (SPEC §6.1): the local row and the outbox row in one transaction. Callers kick sync.

/**
 * Creates an item and queues its upsert. The upsert carries no `quantity` ([NEVER_SENT] strips it: the server rejects a
 * push that names it and fills in its default of 1), so the local row shows 1 until the next pull brings the real value.
 * The threshold and `auto_add` come from [fields] (null and true by default). The server owns `updated_at` and `sync_seq`, so the local row carries
 * placeholders until the next pull replaces it. Returns [id]. Throws [DatabaseNotOpenException] for another household.
 */
suspend fun DatabaseRegistry.createPantryItem(
    householdId: UUID,
    fields: PantryItemFields,
    now: Instant = Instant.now(),
    id: String = UUID.randomUUID().toString(),
): String {
    val stamp = syncStamp(now)
    val row: JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("household_id", JsonPrimitive(householdId.toString()))
        put("name", JsonPrimitive(fields.name.trim()))
        put("unit", text(fields.unit))
        put("location_id", text(fields.locationId))
        put("added_at", JsonPrimitive(fields.addedAt))
        put("expires_at", text(fields.expiresAt))
        put("note", text(fields.note))
        put("category_id", JsonNull)
        put("low_threshold", fields.lowThreshold?.let { JsonPrimitive(it) } ?: JsonNull)
        put("auto_add", JsonPrimitive(fields.autoAdd))
        put("barcode", JsonNull)
        put("quantity", JsonPrimitive(1)) // local only: never sent
        put("deleted_at", JsonNull)
        put("created_at", JsonPrimitive(stamp))
        put("updated_at", JsonPrimitive(stamp))
        put("sync_seq", JsonPrimitive(0))
    }
    upsert(householdId, "pantry_item", row, now)
    return id
}

/**
 * Writes and queues only [changes] (the columns the sheet changed), so an edit of another column made on another device
 * is not overwritten. An empty set writes nothing and returns false.
 */
suspend fun DatabaseRegistry.updatePantryItem(householdId: UUID, id: String, changes: JsonObject, now: Instant = Instant.now()): Boolean {
    if (changes.isEmpty()) return false
    patch(householdId, "pantry_item", id, changes, now)
    return true
}

/**
 * Soft delete. The `discarded` movement joins it with PANT-03/X5, once `pantry_movement` is a server table. A delete
 * delayed by an undo window can arrive after a household switch, so it names its household and throws
 * [DatabaseNotOpenException], touching nothing, when another one is open.
 */
suspend fun DatabaseRegistry.deletePantryItem(householdId: UUID, id: String, now: Instant = Instant.now()) {
    // TODO(X5/PANT-03): queue the `discarded` movement here, in the same transaction, once pantry_movement is a server table.
    remove(householdId, "pantry_item", id, now)
}

private fun text(value: String?) = if (value == null) JsonNull else JsonPrimitive(value)

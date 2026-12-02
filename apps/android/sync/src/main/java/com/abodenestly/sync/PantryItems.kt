package com.abodenestly.sync

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable

/**
 * A live `pantry_item` row as D1 and D2 read it (PANT-02). The barcode and photo arrive with PANT-09 and -10. Dates are `YYYY-MM-DD` text, as the server's `date` columns. Local projection, not a contract entity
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
    /** The item's category (PANT-08); it may name one that was deleted elsewhere. */
    val categoryId: String? = null,
) {
    companion object {
        fun of(e: PantryItemEntity) = PantryItemRecord(
            id = e.id, name = e.name, locationId = e.locationId, quantity = e.quantity ?: 1.0, unit = e.unit,
            addedAt = e.addedAt.orEmpty(), expiresAt = e.expiresAt, note = e.note,
            lowThreshold = e.lowThreshold, autoAdd = e.autoAdd ?: true, categoryId = e.categoryId,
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
    val categoryId: String? = null,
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
    /** Set only for a product a barcode lookup found (the foreign key needs its `product` row); null otherwise. */
    barcode: String? = null,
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
        put("category_id", text(fields.categoryId))
        put("low_threshold", fields.lowThreshold?.let { JsonPrimitive(it) } ?: JsonNull)
        put("auto_add", JsonPrimitive(fields.autoAdd))
        put("barcode", barcode?.let { JsonPrimitive(it) } ?: JsonNull)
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
 * Minus on a row (DESIGN D1): one unit as `used`, but never more than is left, so 0.5 goes to 0. The quantity is read and
 * the delta queued in one transaction, so two quick taps at 1 queue one movement. False, nothing written, at 0 or less.
 * Throws [DatabaseNotOpenException], touching nothing, when another household is open. Twin: iOS `consumePantryItem`.
 */
suspend fun DatabaseRegistry.consumePantryItem(householdId: UUID, id: String, now: Instant = Instant.now()): Boolean =
    withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            val raw = db.openHelper.writableDatabase
            val quantity = pantryQuantity(raw, id)
            if (quantity <= 0) return@Callable false
            applyDelta(raw, id, -minOf(1.0, quantity), "used", now)
            true
        })
    }

/** Plus on a row: one unit as `added`. */
suspend fun DatabaseRegistry.addPantryItem(householdId: UUID, id: String, now: Instant = Instant.now()) {
    delta(householdId, id, 1.0, "added", now)
}

/**
 * Soft delete. What is left is queued first as a `discarded` movement (none at 0 or less), then the delete, in one
 * transaction, so the movement is pushed first and an undone delete (which never gets here) writes nothing. A delete
 * delayed by an undo window can arrive after a household switch, so it names its household and throws
 * [DatabaseNotOpenException], touching nothing, when another one is open.
 */
suspend fun DatabaseRegistry.deletePantryItem(householdId: UUID, id: String, now: Instant = Instant.now()) {
    finishPantryItem(householdId, id, "discarded", now)
}

/**
 * Finishes an item (PANT-05): what is left is queued first as a movement with [reason] (`used` or `discarded`; none at 0
 * or less), then the soft delete, in one transaction. [deletePantryItem] is this with `discarded`. Throws
 * [DatabaseNotOpenException], touching nothing, when another household is open. Twin: iOS `finishPantryItem`.
 */
suspend fun DatabaseRegistry.finishPantryItem(householdId: UUID, id: String, reason: String, now: Instant = Instant.now()) {
    require(reason == "used" || reason == "discarded") { "A finished item is used or discarded, not $reason" }
    withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            val raw = db.openHelper.writableDatabase
            val quantity = pantryQuantity(raw, id)
            if (quantity > 0) applyDelta(raw, id, -quantity, reason, now)
            storeRemove(raw, "pantry_item", id, now)
        })
    }
}

private fun text(value: String?) = if (value == null) JsonNull else JsonPrimitive(value)

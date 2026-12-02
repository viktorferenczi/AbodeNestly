package com.abodenestly.sync

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.util.UUID

/**
 * A `category` row (PANT-08). [defaultShelfDays] is null for a category with no shelf life. [isDeleted] is set on a
 * soft-deleted row, which only D2 still needs, to keep naming a category that was deleted elsewhere; the Pantry logic
 * filters those out everywhere else. Local projection, not a contract entity (same as [LocationRecord]). Twin: iOS `CategoryRow`.
 */
data class CategoryRecord(val id: String, val name: String, val defaultShelfDays: Int? = null, val isDeleted: Boolean = false)

// Writes (SPEC §6.1): the local row and the outbox row in one transaction. Callers kick sync.

/**
 * Creates a category and queues its upsert. The server owns `updated_at` and `sync_seq`, so the local row carries
 * placeholders until the next pull replaces it. Returns [id]. Throws [DatabaseNotOpenException] for another household.
 */
suspend fun DatabaseRegistry.createCategory(
    householdId: UUID,
    name: String,
    shelfDays: Int?,
    now: Instant = Instant.now(),
    id: String = UUID.randomUUID().toString(),
): String {
    val stamp = syncStamp(now)
    val row: JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("household_id", JsonPrimitive(householdId.toString()))
        put("name", JsonPrimitive(name.trim()))
        put("default_shelf_days", if (shelfDays == null) JsonNull else JsonPrimitive(shelfDays))
        put("deleted_at", JsonNull)
        put("created_at", JsonPrimitive(stamp))
        put("updated_at", JsonPrimitive(stamp))
        put("sync_seq", JsonPrimitive(0))
    }
    upsert(householdId, "category", row, now)
    return id
}

/**
 * Writes and queues only [changes] (`name`, `default_shelf_days`), so an edit of another column made on another device is
 * not overwritten. An empty set writes nothing and returns false.
 */
suspend fun DatabaseRegistry.updateCategory(householdId: UUID, id: String, changes: JsonObject, now: Instant = Instant.now()): Boolean {
    if (changes.isEmpty()) return false
    patch(householdId, "category", id, changes, now)
    return true
}

/** Soft delete. Items keep their `category_id`; D2 shows a deleted category as "(deleted)". */
suspend fun DatabaseRegistry.deleteCategory(householdId: UUID, id: String, now: Instant = Instant.now()) =
    remove(householdId, "category", id, now)

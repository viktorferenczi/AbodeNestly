package com.abodenestly.sync

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.util.UUID

/**
 * A live `location` row for the Pantry screens (PANT-01). [kind] is the wire string (`fridge`, `freezer`, `pantry`,
 * `other`), or null for a row written before the column existed. Local projection, not a contract entity (same as [StoreRecord]).
 */
data class LocationRecord(val id: String, val name: String, val kind: String?)

// Writes (SPEC §6.1): the local row and the outbox row in one transaction. Callers kick sync.

/**
 * Creates a location and queues its upsert. The server owns `updated_at` and `sync_seq`, so the local row carries
 * placeholders until the next pull replaces it. Returns [id]. Throws [DatabaseNotOpenException] for another household.
 */
suspend fun DatabaseRegistry.createLocation(
    householdId: UUID,
    name: String,
    kind: String,
    now: Instant = Instant.now(),
    id: String = UUID.randomUUID().toString(),
): String {
    val stamp = syncStamp(now)
    val row: JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("household_id", JsonPrimitive(householdId.toString()))
        put("name", JsonPrimitive(name.trim()))
        put("kind", JsonPrimitive(kind))
        put("deleted_at", JsonNull)
        put("created_at", JsonPrimitive(stamp))
        put("updated_at", JsonPrimitive(stamp))
        put("sync_seq", JsonPrimitive(0))
    }
    upsert(householdId, "location", row, now)
    return id
}

/** Only `name` is written and queued, so a change to another column made on another device is not overwritten. */
suspend fun DatabaseRegistry.renameLocation(householdId: UUID, id: String, name: String, now: Instant = Instant.now()) =
    patch(householdId, "location", id, buildJsonObject { put("name", JsonPrimitive(name.trim())) }, now)

package com.abodenestly.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.OffsetDateTime

/** A pulled `pantry_movement` row, as D2's History reads it (PANT-07). Twin: iOS `PantryMovementRecord`. */
data class PantryMovementRecord(
    val id: String,
    val date: Instant,
    val delta: Double,
    val reason: String,
    val actorId: String? = null,
    val syncSeq: Long = 0,
)

/**
 * A `delta` change for the item still waiting in `outbox` or `outbox_failed`. [id] is the mutation id, which the server
 * keeps as the movement id, so a pulled movement with the same id is the same change. Twin: iOS `QueuedDeltaRecord`.
 */
data class QueuedDeltaRecord(val id: String, val date: Instant, val delta: Double, val reason: String)

/** What D2's History is built from: the pulled movements and the queued deltas of one item. */
data class PantryHistorySource(val pulled: List<PantryMovementRecord> = emptyList(), val queued: List<QueuedDeltaRecord> = emptyList())

/** A stored stamp (`2026-11-29T14:05:00.000Z`, or an offset form) as an instant; text that does not parse reads as the epoch, so the row sorts last. */
internal fun stampInstant(text: String?): Instant =
    text?.let { stamp ->
        runCatching { Instant.parse(stamp) }.recoverCatching { OffsetDateTime.parse(stamp).toInstant() }.getOrNull()
    } ?: Instant.EPOCH

/** The `{field, delta, reason}` of a queued delta, or null when the text is not one (such a row is left out, not shown wrong). */
private fun queuedDelta(id: String, data: String, clientTs: String): QueuedDeltaRecord? = runCatching {
    val body = Json.parseToJsonElement(data).jsonObject
    val delta = body["delta"]?.jsonPrimitive?.doubleOrNull ?: return null
    QueuedDeltaRecord(id, stampInstant(clientTs), delta, body["reason"]?.jsonPrimitive?.contentOrNull ?: "adjusted")
}.getOrNull()

/** The History source from the three reads. Soft-deleted movements are already left out by the query. */
internal fun historySource(movements: List<PantryMovementEntity>, queued: List<OutboxEntity>, failed: List<OutboxFailedEntity>): PantryHistorySource =
    PantryHistorySource(
        pulled = movements.map {
            PantryMovementRecord(it.id, stampInstant(it.createdAt), it.delta, it.reason, it.actorId, it.syncSeq ?: 0L)
        },
        queued = queued.mapNotNull { queuedDelta(it.id, it.data, it.clientTs) } + failed.mapNotNull { queuedDelta(it.id, it.data, it.clientTs) },
    )

/** One stock movement for PANT-11's Usage, pulled or still queued, whichever item it belongs to. [id] dedupes a queued change against its pulled twin. */
data class UsageMovement(val id: String, val itemId: String, val date: Instant, val delta: Double, val reason: String)

/** The household's movements for D5: pulled rows plus queued or failed `delta` changes, a pulled row replacing its queued twin by id. */
internal fun usageMovements(movements: List<PantryMovementEntity>, queued: List<OutboxEntity>, failed: List<OutboxFailedEntity>): List<UsageMovement> {
    val byId = LinkedHashMap<String, UsageMovement>()
    fun waiting(id: String, itemId: String, data: String, clientTs: String) {
        queuedDelta(id, data, clientTs)?.let { byId[id] = UsageMovement(id, itemId, it.date, it.delta, it.reason) }
    }
    queued.forEach { waiting(it.id, it.rowId, it.data, it.clientTs) }
    failed.forEach { waiting(it.id, it.rowId, it.data, it.clientTs) }
    for (m in movements) byId[m.id] = UsageMovement(m.id, m.pantryItemId, stampInstant(m.createdAt), m.delta, m.reason)
    return byId.values.toList()
}

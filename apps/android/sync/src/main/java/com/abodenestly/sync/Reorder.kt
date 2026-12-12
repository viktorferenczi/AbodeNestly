package com.abodenestly.sync

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable

/**
 * One drag's teach of a store's aisle order (SHOP-07), waiting to be written to the server. `store_item_order` has no `id` and
 * is pull-only in `/sync`, so it cannot ride the outbox: it waits in a local-only queue until [OrderQueue] drains it.
 */
data class QueuedOrder(val storeId: String, val nameKey: String, val meanPosition: Double, val samples: Int)

private const val QUEUE_PREFIX = "order_queue:"

private fun queueKey(storeId: String, nameKey: String) = "$QUEUE_PREFIX$storeId:$nameKey"

private fun queueValue(meanPosition: Double, samples: Int) = "$meanPosition|$samples"

/**
 * SHOP-07 AC2-AC4: a drop in one local transaction. Each [positions] entry is a `manual_position` patch (local row plus one
 * outbox upsert); when [teach] is set, the local `store_item_order` row is replaced and the teach is queued for the server.
 * Either everything is stored or nothing is. The caller kicks sync and drains the queue.
 */
suspend fun DatabaseRegistry.moveItems(
    householdId: UUID,
    positions: List<ItemPosition>,
    teach: StoreOrderRecord?,
    now: Instant = Instant.now(),
) {
    if (positions.isEmpty()) return
    withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            val raw = db.openHelper.writableDatabase
            for (p in positions) {
                storePatch(raw, "list_item", p.id, buildJsonObject { put("manual_position", JsonPrimitive(p.position)) }, now, localOnly = false)
            }
            if (teach != null) storeTeach(raw, householdId, teach)
        })
    }
}

private fun storeTeach(raw: SupportSQLiteDatabase, householdId: UUID, teach: StoreOrderRecord) {
    raw.execSQL(
        "INSERT OR REPLACE INTO store_item_order (store_id, name_key, household_id, mean_position, samples) VALUES (?, ?, ?, ?, ?)",
        arrayOf<Any?>(teach.storeId, teach.nameKey, householdId.toString(), teach.meanPosition, teach.samples),
    )
    raw.execSQL(
        "INSERT OR REPLACE INTO meta (`key`, value) VALUES (?, ?)",
        arrayOf<Any?>(queueKey(teach.storeId, teach.nameKey), queueValue(teach.meanPosition, teach.samples)),
    )
}

/** The teaches still waiting for the server, oldest key first. Throws [DatabaseNotOpenException] for another household. */
suspend fun DatabaseRegistry.queuedOrders(householdId: UUID): List<QueuedOrder> = withOpenFor(householdId) { db ->
    db.meta().withPrefix(QUEUE_PREFIX).mapNotNull { row ->
        val rest = row.key.removePrefix(QUEUE_PREFIX)
        val storeId = rest.substringBefore(':', "")
        val nameKey = rest.substringAfter(':', "")
        val position = row.value.substringBefore('|').toDoubleOrNull()
        val samples = row.value.substringAfter('|', "").toIntOrNull()
        if (storeId.isEmpty() || nameKey.isEmpty() || position == null || samples == null) null else QueuedOrder(storeId, nameKey, position, samples)
    }
}

/** Drops [order] from the queue once the server has it, unless a newer drag replaced it meanwhile. */
suspend fun DatabaseRegistry.clearQueuedOrder(householdId: UUID, order: QueuedOrder) = withOpenFor(householdId) { db ->
    db.meta().deleteIfValue(queueKey(order.storeId, order.nameKey), queueValue(order.meanPosition, order.samples))
}

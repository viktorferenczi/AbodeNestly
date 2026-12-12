package com.abodenestly.shopping

import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.ApiService
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.clearQueuedOrder
import com.abodenestly.sync.queuedOrders
import java.util.UUID

/**
 * SHOP-07: sends the queued store-order teaches to the server, oldest first, and stops at the first failure (offline) so the
 * rest wait for the next attempt. A teach replaced by a newer drag while its write was in flight stays queued. Twin: web `drainOrders`.
 * Never throws: a closed database or a failed write just leaves the queue as it is.
 */
object OrderQueue {
    suspend fun drain(householdId: UUID, database: DatabaseRegistry, api: ApiService) {
        val queued = runCatching { database.queuedOrders(householdId) }.getOrNull() ?: return
        for (order in queued) {
            val store = runCatching { UUID.fromString(order.storeId) }.getOrNull()
            if (store != null) {
                val result = api.upsertStoreItemOrder(householdId, store, order.nameKey, order.meanPosition, order.samples)
                if (result !is ApiResult.Success) return
            }
            // An unparseable store id can never be sent: drop it so it does not block the rest.
            runCatching { database.clearQueuedOrder(householdId, order) }
        }
    }
}

package com.abodenestly.sync

import androidx.room.ColumnInfo

/**
 * A `store_item_order` row (SHOP-05/06): where an item usually sits on the way round one store. The key is the store plus the
 * item's `name_key`; the table has no `id`. Local projection, not a contract entity. Twin: iOS `StoreOrderRow`.
 */
data class StoreOrderRecord(val storeId: String, val nameKey: String, val meanPosition: Double, val samples: Int)

/** An item's name and creation stamp, for showing a learned `name_key` the way it was typed (C5). */
data class ItemNameRow(
    val name: String,
    @ColumnInfo(name = "created_at") val createdAt: String?,
)

/** One planned write of a move: this row gets this position. */
data class OrderWrite(val nameKey: String, val position: Double)

/** SHOP-06 sort rules, shared by the list screen and the store screen. Twins: iOS `AisleOrder`, web `AisleOrder.ts`. */
object AisleOrder {
    /** A drag sets the position directly and counts as this many samples, so check-offs move it slowly after (DESIGN C5). */
    const val DRAG_SAMPLES = 5

    /**
     * The unchecked rows in the order the household walks [storeId]: learned items by ascending position, items with no row
     * after them, and without a store plain oldest first. Ties keep oldest first (then id) on every device.
     */
    fun sort(items: List<ListItemRecord>, orders: List<StoreOrderRecord>, storeId: String?): List<ListItemRecord> {
        val oldestFirst = compareBy<ListItemRecord>({ it.createdAt ?: "" }, { it.id })
        // SHOP-07: dragged rows come first by manual_position, then the learned order (same as web and api/_lib/shares.ts).
        val dragged = Comparator<ListItemRecord> { a, b ->
            val ma = a.manualPosition
            val mb = b.manualPosition
            when {
                ma == null && mb == null -> 0
                ma == null -> 1
                mb == null -> -1
                else -> ma.compareTo(mb)
            }
        }
        if (storeId == null) return items.sortedWith(dragged.then(oldestFirst))
        val position = HashMap<String, Double>()
        for (order in orders) if (order.storeId == storeId) position[order.nameKey] = order.meanPosition
        return items.sortedWith { a, b ->
            val m = dragged.compare(a, b)
            if (m != 0) return@sortedWith m
            val pa = position[NameKey.make(a.name)]
            val pb = position[NameKey.make(b.name)]
            when {
                pa == null && pb == null -> oldestFirst.compare(a, b)
                pa == null -> 1
                pb == null -> -1
                pa == pb -> oldestFirst.compare(a, b)
                else -> pa.compareTo(pb)
            }
        }
    }

    /** The learned rows of one store, first stop first (C5). */
    fun rows(orders: List<StoreOrderRecord>, storeId: String): List<StoreOrderRecord> =
        orders.filter { it.storeId == storeId }.sortedWith(compareBy({ it.meanPosition }, { it.nameKey }))

    /** The most recent spelling of each `name_key` among the household's items, so C5 shows what the person typed. */
    fun names(items: List<ItemNameRow>): Map<String, String> {
        val out = HashMap<String, Pair<String, String>>()
        for (item in items) {
            val key = NameKey.make(item.name)
            val at = item.createdAt ?: ""
            val seen = out[key]
            if (seen != null && seen.second >= at) continue
            out[key] = item.name to at
        }
        return out.mapValues { it.value.first }
    }

    /** [to] when moving the row at [from] is a move, or null. */
    fun moveTarget(from: Int, to: Int, count: Int): Int? =
        if (from == to || from < 0 || to < 0 || from >= count || to >= count) null else to

    /**
     * The writes that make the row at [from] land at [to]. Positions are means, not ranks, so setting the row to its index is not
     * enough: with ties or gaps (0,1,2 or 10,20,30) it can stay where it was. The row takes the midpoint of its new neighbours
     * (one write); when they tie, every row whose position is not its index is renumbered.
     */
    fun planMove(rows: List<StoreOrderRecord>, from: Int, to: Int): List<OrderWrite> {
        if (from !in rows.indices) return emptyList()
        val order = rows.toMutableList()
        val moved = order.removeAt(from)
        val at = to.coerceIn(0, order.size)
        order.add(at, moved)
        val prev = order.getOrNull(at - 1)?.meanPosition
        val next = order.getOrNull(at + 1)?.meanPosition
        val position = when {
            prev != null && next != null -> (prev + next) / 2
            prev != null -> prev + 1
            next != null -> next - 1
            else -> 0.0
        }
        if ((prev == null || position > prev) && (next == null || position < next)) return listOf(OrderWrite(moved.nameKey, position))
        return order.withIndex().mapNotNull { (index, row) -> if (row.meanPosition == index.toDouble()) null else OrderWrite(row.nameKey, index.toDouble()) }
    }

    /**
     * SHOP-07 AC2: the new `manual_position` of each row once the row at [from] is dropped at [to]. Every row of [rows] (the
     * unchecked rows as shown) takes its index, so the order stays fully manual after a drag; only rows whose value changes
     * are returned (fewer writes). Empty when the drop is not a move.
     */
    fun reorderPlan(rows: List<ListItemRecord>, from: Int, to: Int): List<ItemPosition> {
        val target = moveTarget(from, to, rows.size) ?: return emptyList()
        val order = rows.toMutableList()
        order.add(target, order.removeAt(from))
        return order.withIndex().mapNotNull { (index, row) -> if (row.manualPosition == index) null else ItemPosition(row.id, index) }
    }
}

/** One planned write of a drop: this `list_item` gets this `manual_position`. */
data class ItemPosition(val id: String, val position: Int)

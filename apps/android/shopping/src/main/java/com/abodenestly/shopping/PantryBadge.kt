package com.abodenestly.shopping

import com.abodenestly.sync.ListItemRecord

/** SHOP-16 rules, shared by the row badge and the check-off prompt. They read only the local row, so they work offline. */
object PantryBadge {
    const val TEXT = "from pantry"

    /** AC1/AC4: the badge of a pantry-sourced item, only while the pantry module is on. */
    fun badge(item: ListItemRecord, pantryOn: Boolean): String? = if (pantryOn && item.source == "pantry") TEXT else null

    /** AC2/AC4: checking off such an item asks "Restock pantry?". */
    fun offersRestock(item: ListItemRecord, pantryOn: Boolean): Boolean = badge(item, pantryOn) != null
}

package com.abodenestly.shopping

import com.abodenestly.sync.ListItemRecord

/**
 * SHOP-17 AC1: a line sent from a maintenance task says which job it is for, "for: Boiler service". The title comes from the local
 * `maint_task` row, so a rename shows after the next pull (AC2) and the badge renders offline (AC4). A manual line has no badge (AC3).
 * It does not look at the module switches (AC5). A task the device has no row for shows no badge rather than a guess.
 */
object TaskBadge {
    fun badge(item: ListItemRecord, titles: Map<String, String>): String? {
        if (item.source != "maintenance") return null
        val title = item.maintTaskId?.let { titles[it] }?.takeIf { it.isNotEmpty() } ?: return null
        return "for: $title"
    }
}

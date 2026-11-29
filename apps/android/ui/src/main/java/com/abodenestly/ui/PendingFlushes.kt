package com.abodenestly.ui

import androidx.compose.runtime.compositionLocalOf

/**
 * Writes that wait inside an undo window and must be committed before the open household changes: once the switch opens
 * the next household's database, a late write would find its own closed and be dropped. A module registers its flush
 * while its screen is on; the app shell awaits [run] before it switches. Twin: iOS `PendingFlushes`.
 */
class PendingFlushes {
    /** Pantry's deletes (PANT-02); null while the Pantry tab is not composed. */
    @Volatile var pantry: (suspend () -> Unit)? = null

    suspend fun run() {
        pantry?.invoke()
    }
}

/** Provided by the app shell; null in a screen mounted on its own (tests). */
val LocalPendingFlushes = compositionLocalOf<PendingFlushes?> { null }

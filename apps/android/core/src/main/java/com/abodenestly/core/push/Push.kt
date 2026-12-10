package com.abodenestly.core.push

import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.ApiService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * PANT-16 AC1: with notification permission granted, the app sends this device's FCM token to `POST /devices` when it starts, and
 * again whenever Firebase issues a new one. Twins: web `registerPush`, iOS `PushRegistrar`.
 *
 * @param token the current FCM token, or null when push is not configured for this build (no Firebase keys) or not available yet.
 * @param allowed `NotificationManagerCompat.areNotificationsEnabled()`, injected so tests need no system.
 */
class PushRegistrar(
    private val api: ApiService,
    private val token: suspend () -> String?,
    private val allowed: () -> Boolean,
) {
    /** At start (signed in): registers the current token when the person already allowed notifications. Returns whether it was sent. */
    suspend fun start(): Boolean = if (allowed()) register() else false

    /** Sends the current token regardless of the earlier answer; used right after the person allowed notifications. */
    suspend fun register(): Boolean {
        val current = token()?.takeIf { it.isNotBlank() } ?: return false
        return send(current)
    }

    /** Firebase issued a new token (`onNewToken`): registers it when notifications are allowed. */
    suspend fun onNewToken(token: String): Boolean = if (allowed() && token.isNotBlank()) send(token) else false

    private suspend fun send(token: String): Boolean = api.registerDevice("android", token) is ApiResult.Success
}

/**
 * Where a tapped notice sends the app (PANT-16 AC2): the launch intent and the inbox write it, the shell reads it, switches to the
 * Pantry tab, and the Pantry tab opens the item and clears it.
 */
class PushRouter {
    private val mutablePantryItem = MutableStateFlow<String?>(null)

    /** The pantry item to open; cleared with [consumePantryItem] once the Pantry tab has handled it. */
    val pantryItem: StateFlow<String?> = mutablePantryItem.asStateFlow()

    fun openPantryItem(id: String) {
        mutablePantryItem.value = id
    }

    /** Clears [id] only while it is still the pending one, so a newer tap is not lost. */
    fun consumePantryItem(id: String) {
        mutablePantryItem.compareAndSet(id, null)
    }

    companion object {
        /** What an eat-soon push names: the `type` and `pantry_item_id` keys of its data (`api/_lib/push/types.ts` `stringData`). */
        fun pantryItemIn(data: Map<String, String?>): String? =
            if (data["type"] == "eat_soon") data["pantry_item_id"]?.takeIf { it.isNotBlank() } else null
    }
}

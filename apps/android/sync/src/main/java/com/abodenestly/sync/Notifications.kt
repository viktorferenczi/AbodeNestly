package com.abodenestly.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.time.Instant

/**
 * A row of the in-app inbox (PANT-16, DESIGN B10). Local projection of `notification`, not a contract entity.
 * [pantryItemId] is the `pantry_item_id` an eat-soon notice carries in its `data`. Twin: iOS `NoticeRecord`.
 */
data class NoticeRecord(
    val id: String,
    val type: String,
    val title: String,
    val body: String,
    val pantryItemId: String? = null,
    val createdAt: Instant,
    val readAt: Instant? = null,
) {
    val isUnread: Boolean get() = readAt == null
}

/** The `pantry_item_id` inside a notice's `data` text, or null when it has none or is not JSON. */
internal fun pantryItemIdIn(data: String?): String? {
    if (data.isNullOrBlank()) return null
    val value = runCatching { Json.parseToJsonElement(data).jsonObject["pantry_item_id"] }.getOrNull()
    return (value as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}

internal fun NotificationEntity.toRecord(): NoticeRecord? {
    val created = createdAt?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
    return NoticeRecord(
        id = id, type = type, title = title, body = body, pantryItemId = pantryItemIdIn(data), createdAt = created,
        readAt = readAt?.let { runCatching { Instant.parse(it) }.getOrNull() },
    )
}

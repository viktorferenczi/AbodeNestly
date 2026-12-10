package com.abodenestly.core.inbox

import com.abodenestly.sync.NoticeRecord
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** DESIGN B10, PANT-16. The pure rules of the notification inbox. Twin: iOS `Inbox`, web `Inbox.ts`. */
object Inbox {
    /** Where a tap on a notice goes. */
    sealed interface Target {
        data class PantryItem(val id: String) : Target
    }

    fun unreadCount(rows: List<NoticeRecord>): Int = rows.count { it.isUnread }

    /** An eat-soon notice opens the item it names, unless the pantry module is off (X7); other notices have no destination yet. */
    fun target(notice: NoticeRecord, pantryOn: Boolean): Target? {
        val item = notice.pantryItemId
        return if (notice.type == "eat_soon" && pantryOn && item != null) Target.PantryItem(item) else null
    }

    /** "Just now", "5 min ago", "3 h ago", "Yesterday", then the date. */
    fun timeText(at: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val elapsed = Duration.between(at, now).seconds.coerceAtLeast(0)
        return when {
            elapsed < 60 -> "Just now"
            elapsed < 3_600 -> "${elapsed / 60} min ago"
            elapsed < 86_400 -> "${elapsed / 3_600} h ago"
            elapsed < 2 * 86_400 -> "Yesterday"
            else -> DateTimeFormatter.ofPattern("d MMM", locale).withZone(zone).format(at)
        }
    }

    /** The bell's TalkBack label. */
    fun bellLabel(unread: Int): String = if (unread > 0) "Notifications, $unread unread" else "Notifications"
}

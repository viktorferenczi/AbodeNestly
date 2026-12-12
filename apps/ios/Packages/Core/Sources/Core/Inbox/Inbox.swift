import Foundation
import Sync

/// DESIGN B10, PANT-16. The pure rules of the notification inbox.
public enum Inbox {
    /// Where a tap on a notice goes.
    public enum Target: Equatable, Sendable {
        case pantryItem(UUID)
        case task(UUID)
        case asset(UUID)
    }

    public static func unreadCount(_ rows: [NoticeRecord]) -> Int { rows.filter(\.isUnread).count }

    /// An eat-soon notice opens the item it names, unless the pantry module is off (X7); a task-due notice opens its task,
    /// unless maintenance is off (MAINT-08 AC1); a warranty notice opens its asset on the same terms (MAINT-11 AC1); other notices have no destination yet.
    public static func target(for notice: NoticeRecord, pantryOn: Bool, maintenanceOn: Bool = false) -> Target? {
        switch notice.type {
        case "eat_soon":
            guard pantryOn, let item = notice.pantryItemId else { return nil }
            return .pantryItem(item)
        case "task_due":
            guard maintenanceOn, let task = notice.taskId else { return nil }
            return .task(task)
        case "warranty":
            guard maintenanceOn, let asset = notice.assetId else { return nil }
            return .asset(asset)
        default:
            return nil
        }
    }

    /// The SF Symbol of a notice type; unknown types get a bell.
    public static func symbol(for type: String) -> String {
        switch type {
        case "eat_soon": "leaf"
        case "low_stock": "chart.line.downtrend.xyaxis"
        case "task_due": "wrench.and.screwdriver"
        case "warranty": "doc.text"
        case "activity": "bubble.left"
        default: "bell"
        }
    }

    /// "Just now", "5 min ago", "3 h ago", "Yesterday", then the date.
    public static func timeText(_ date: Date, now: Date, locale: Locale = .current) -> String {
        let elapsed = max(0, now.timeIntervalSince(date))
        if elapsed < 60 { return "Just now" }
        if elapsed < 3600 { return "\(Int(elapsed / 60)) min ago" }
        if elapsed < 86_400 { return "\(Int(elapsed / 3600)) h ago" }
        if elapsed < 2 * 86_400 { return "Yesterday" }
        return date.formatted(.dateTime.day().month(.abbreviated).locale(locale))
    }

    /// The bell's VoiceOver label.
    public static func bellLabel(unread: Int) -> String { unread > 0 ? "Notifications, \(unread) unread" : "Notifications" }
}

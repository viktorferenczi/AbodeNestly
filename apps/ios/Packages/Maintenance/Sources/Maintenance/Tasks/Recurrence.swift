import Foundation

/// The unit of a repeat: the RFC 5545 `FREQ` values a task can use.
public enum RecurrenceUnit: String, CaseIterable, Sendable {
    case day = "DAILY"
    case week = "WEEKLY"
    case month = "MONTHLY"
    case year = "YEARLY"

    /// "day", "week", …
    public var noun: String {
        switch self {
        case .day: "day"
        case .week: "week"
        case .month: "month"
        case .year: "year"
        }
    }

    var component: Calendar.Component {
        switch self {
        case .day: .day
        case .week: .weekOfYear
        case .month: .month
        case .year: .year
        }
    }
}

/// "Every `interval` `unit`s", the part of an RRULE the picker edits (DESIGN RRulePicker). The server rolls `next_due`
/// with the `rrule` library; this is its local twin for the schedule line and the first due date, so it only needs
/// `FREQ` and `INTERVAL`. Web twin: `web/src/maintenance/Recurrence.ts`.
public struct Recurrence: Equatable, Sendable {
    public static let maxInterval = 999

    public var unit: RecurrenceUnit
    public var interval: Int

    public init(unit: RecurrenceUnit, interval: Int = 1) {
        self.unit = unit
        self.interval = interval
    }

    /// Parses an RRULE value. Parts other than `FREQ` and `INTERVAL` (a `BYDAY` from another client) are ignored for the
    /// schedule line; an unsupported `FREQ`, a missing one or a bad interval gives nil.
    public init?(rrule: String) {
        var unit: RecurrenceUnit?
        var interval = 1
        for part in rrule.split(separator: ";") {
            let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
            guard pair.count == 2 else { return nil }
            switch pair[0].uppercased() {
            case "FREQ": unit = RecurrenceUnit(rawValue: pair[1].uppercased())
            case "INTERVAL":
                guard let value = Int(pair[1]), (1...Self.maxInterval).contains(value) else { return nil }
                interval = value
            default: break
            }
        }
        guard let unit else { return nil }
        self.init(unit: unit, interval: interval)
    }

    /// `FREQ=MONTHLY;INTERVAL=3`; the interval is left out when it is 1.
    public var rrule: String {
        interval == 1 ? "FREQ=\(unit.rawValue)" : "FREQ=\(unit.rawValue);INTERVAL=\(interval)"
    }

    /// "Every month", "Every 3 months".
    public var label: String {
        interval == 1 ? "Every \(unit.noun)" : "Every \(interval) \(unit.noun)s"
    }

    /// One step after `date`, in UTC days. A month-end clamps to the shorter month, as the `rrule` library does not roll
    /// over either.
    public func advance(_ date: Date) -> Date {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
        return calendar.date(byAdding: unit.component, value: interval, to: date) ?? date
    }
}

extension Recurrence {
    /// The date a recurring task is due next after it was finished on `doneAt` (MAINT-05): the twin of `nextDue` in
    /// `api/_lib/recurrence.ts`. The series is anchored on the current due date (the done date when the task has none) and
    /// the answer is its first date after both the due date and the done date, so doing a job early does not skip the
    /// occurrence it was early for and a job done late jumps to an occurrence still ahead. A monthly or yearly series
    /// skips a date that does not exist (the 31st in a short month), as RFC 5545 does. All dates are UTC days. Nil when no
    /// date is found within a sane number of steps.
    public func nextDue(currentDue: Date?, doneAt: Date) -> Date? {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
        let anchor = calendar.startOfDay(for: currentDue ?? doneAt)
        let after = max(anchor, calendar.startOfDay(for: doneAt))
        let anchorParts = calendar.dateComponents([.day, .month], from: anchor)
        for step in 1...5000 {
            guard let candidate = calendar.date(byAdding: unit.component, value: step * interval, to: anchor) else { return nil }
            if unit == .month || unit == .year {
                let parts = calendar.dateComponents([.day, .month], from: candidate)
                guard parts.day == anchorParts.day, unit == .month || parts.month == anchorParts.month else { continue }
            }
            if candidate > after { return candidate }
        }
        return nil
    }
}

/// The presets of the RRulePicker; `custom` takes an interval and a unit.
public enum TaskFrequency: String, CaseIterable, Identifiable, Sendable {
    case weekly, monthly, quarterly, twiceYearly, yearly, custom

    public var id: String { rawValue }

    public var title: String {
        switch self {
        case .weekly: "Weekly"
        case .monthly: "Monthly"
        case .quarterly: "Every 3 months"
        case .twiceYearly: "Twice a year"
        case .yearly: "Yearly"
        case .custom: "Custom"
        }
    }

    /// The rule of a preset; nil for Custom.
    public var preset: Recurrence? {
        switch self {
        case .weekly: Recurrence(unit: .week)
        case .monthly: Recurrence(unit: .month)
        case .quarterly: Recurrence(unit: .month, interval: 3)
        case .twiceYearly: Recurrence(unit: .month, interval: 6)
        case .yearly: Recurrence(unit: .year)
        case .custom: nil
        }
    }

    /// The preset whose rule is `recurrence`, else Custom.
    public static func matching(_ recurrence: Recurrence) -> TaskFrequency {
        allCases.first { $0.preset == recurrence } ?? .custom
    }
}

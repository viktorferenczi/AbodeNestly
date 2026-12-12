import Contract
import Foundation
import Sync

/// What the task form holds, as typed.
public struct TaskForm: Equatable, Sendable {
    public var title = ""
    public var description = ""
    public var assetId: UUID?
    public var frequency: TaskFrequency = .monthly
    /// Only read when `frequency` is `.custom`.
    public var customInterval = "1"
    public var customUnit: RecurrenceUnit = .month
    /// The first (next) due day; nil lets the rule pick it, one step after today.
    public var nextDue: Date?
    /// The member the task is for; nil is "Nobody", the whole household (MAINT-15).
    public var assignedTo: UUID?

    public init(
        title: String = "", description: String = "", assetId: UUID? = nil, frequency: TaskFrequency = .monthly,
        customInterval: String = "1", customUnit: RecurrenceUnit = .month, nextDue: Date? = nil, assignedTo: UUID? = nil
    ) {
        self.title = title
        self.description = description
        self.assetId = assetId
        self.frequency = frequency
        self.customInterval = customInterval
        self.customUnit = customUnit
        self.nextDue = nextDue
        self.assignedTo = assignedTo
    }

    /// An existing task for the edit sheet. A one-off or an RRULE this app cannot read opens as the default repeat.
    public init(_ row: MaintTaskRow) {
        let recurrence = row.rrule.flatMap { Recurrence(rrule: $0) }
        self.init(
            title: row.title, description: row.description ?? "", assetId: row.assetId,
            frequency: recurrence.map(TaskFrequency.matching) ?? .monthly,
            customInterval: String(recurrence?.interval ?? 1), customUnit: recurrence?.unit ?? .month,
            nextDue: row.nextDue.flatMap(Assets.day), assignedTo: row.assignedTo
        )
    }
}

/// Why a task cannot be saved.
public enum TaskProblem: Equatable, Sendable {
    case emptyTitle
    case badInterval

    public var message: String {
        switch self {
        case .emptyTitle: "Give the task a title"
        case .badInterval: "Use a whole number from 1 to \(Recurrence.maxInterval)"
        }
    }
}

/// DESIGN E2, E3 and E5 logic, kept apart from the views so it is table-testable. Web twin: `web/src/maintenance/Tasks.ts`.
public enum Tasks {
    /// The rule the form describes; nil while a Custom interval is not a valid number.
    public static func recurrence(_ form: TaskForm) -> Recurrence? {
        if let preset = form.frequency.preset { return preset }
        let text = form.customInterval.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let value = Int(text), (1...Recurrence.maxInterval).contains(value) else { return nil }
        return Recurrence(unit: form.customUnit, interval: value)
    }

    /// The title is required and a Custom interval is a whole number.
    public static func problems(_ form: TaskForm) -> [TaskProblem] {
        var found: [TaskProblem] = []
        if form.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { found.append(.emptyTitle) }
        if recurrence(form) == nil { found.append(.badInterval) }
        return found
    }

    /// The first due day: the one picked, else one step after `today`.
    public static func firstDue(_ form: TaskForm, today: Date) -> Date? {
        form.nextDue ?? recurrence(form)?.advance(today)
    }

    private static func trimmedOrNull(_ text: String) -> JSONValue {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? .null : .string(trimmed)
    }

    /// The editable columns, for a patch and for the new row. Needs a valid form (`problems` is empty).
    public static func fields(_ form: TaskForm, today: Date) -> [String: JSONValue] {
        [
            "title": .string(form.title.trimmingCharacters(in: .whitespacesAndNewlines)),
            "description": trimmedOrNull(form.description),
            "asset_id": form.assetId.map { .string($0.uuidString.lowercased()) } ?? .null,
            "assigned_to": form.assignedTo.map { .string($0.uuidString.lowercased()) } ?? .null,
            "rrule": recurrence(form).map { .string($0.rrule) } ?? .null,
            "next_due": firstDue(form, today: today).map { .string(Assets.dayText($0)) } ?? .null,
        ]
    }

    /// The `maint_task` row for a new task; the server owns `updated_at` and `sync_seq`, so the local row carries
    /// placeholders until the next pull replaces it.
    public static func row(id: UUID, householdId: UUID, form: TaskForm, today: Date, now: Date) -> [String: JSONValue] {
        let stamp = now.formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
        var row = fields(form, today: today)
        row["id"] = .string(id.uuidString.lowercased())
        row["household_id"] = .string(householdId.uuidString.lowercased())
        row["deleted_at"] = .null
        row["created_at"] = .string(stamp)
        row["updated_at"] = .string(stamp)
        row["sync_seq"] = .int(0)
        return row
    }

    /// "Every 3 months · next Mar 12, 2027" (DESIGN E3). A task with no rule is "One-off · due …"; a rule this app cannot
    /// read is "Repeats". Always says when it is next due, from the local row.
    public static func schedule(rrule: String?, nextDue: String?, locale: Locale = .current) -> String {
        let when = nextDue.flatMap(Assets.day).map { Assets.display(day: $0, locale: locale) }
        guard let rrule else { return when.map { "One-off · due \($0)" } ?? "One-off" }
        let head = Recurrence(rrule: rrule)?.label ?? "Repeats"
        return when.map { "\(head) · next \($0)" } ?? head
    }

    /// Due before `today` (a UTC day, as `next_due` is a date with no zone).
    public static func isOverdue(nextDue: String?, today: Date) -> Bool {
        guard let nextDue, let due = Assets.day(nextDue) else { return false }
        return due < today
    }
}

import Contract
import Foundation
import Sync

/// What the E4 sheet edits, as typed. `doneBy` is a user id, or nil for nobody; `contractorId` nil is None.
public struct MarkDoneForm: Equatable, Sendable {
    public var doneAt: Date
    public var doneBy: UUID?
    public var contractorId: UUID?
    public var cost: String
    public var notes: String

    public init(doneAt: Date, doneBy: UUID? = nil, contractorId: UUID? = nil, cost: String = "", notes: String = "") {
        self.doneAt = doneAt
        self.doneBy = doneBy
        self.contractorId = contractorId
        self.cost = cost
        self.notes = notes
    }

    /// DESIGN E4: the date is today and the person who did it is the one tapping.
    public static func new(today: Date, me: UUID?) -> MarkDoneForm { MarkDoneForm(doneAt: today, doneBy: me) }
}

public enum MarkDoneProblem: Equatable, Sendable {
    case badCost

    public var message: String { "Use an amount like 49.90" }
}

/// The result of a save: the log that was written and the task's date afterwards. `queued` is true when the device was
/// offline, so the change waits in the outbox (the sheet's `offline-queued` state).
public struct MarkDoneOutcome: Equatable, Sendable {
    public var logId: UUID
    public var nextDue: String?
    public var queued: Bool
}

/// DESIGN E4, MAINT-05. Pure rules; the model writes them. Web twin: `web/src/maintenance/MarkDone.ts`.
public enum MarkDone {
    /// A cost, when given, is a non-negative amount (the "." or "," mark).
    public static func problems(_ form: MarkDoneForm) -> [MarkDoneProblem] {
        let cost = form.cost.trimmingCharacters(in: .whitespacesAndNewlines)
        return cost.isEmpty || Assets.parsePrice(cost) != nil ? [] : [.badCost]
    }

    /// The task's date after it was finished on `doneAt`: a recurring task rolls by its rule, a one-off keeps its date, and
    /// a rule this client cannot read leaves the date to the server's later change (nil here means "do not touch it").
    public static func rolled(rrule: String?, nextDue: String?, doneAt: Date) -> String? {
        guard let rrule, let rule = Recurrence(rrule: rrule) else { return nil }
        let current = nextDue.flatMap { Assets.day($0) }
        return rule.nextDue(currentDue: current, doneAt: doneAt).map { Assets.dayText($0) }
    }

    private static func trimmedOrNull(_ text: String) -> JSONValue {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? .null : .string(trimmed)
    }

    /// The new `maint_log` row. The server owns `updated_at` and `sync_seq`, so the local row carries placeholders until the
    /// next pull replaces it. The cost goes over the wire as the shortest digits of its decimal text, as the asset price does.
    public static func row(id: UUID, householdId: UUID, task: MaintTaskRow, form: MarkDoneForm, now: Date) -> [String: JSONValue] {
        let stamp = now.formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
        let cost: JSONValue = Assets.parsePrice(form.cost).map { .double(Double(Assets.priceText($0)) ?? 0) } ?? .null
        return [
            "id": .string(id.uuidString.lowercased()),
            "household_id": .string(householdId.uuidString.lowercased()),
            "task_id": .string(task.id.uuidString.lowercased()),
            "asset_id": task.assetId.map { .string($0.uuidString.lowercased()) } ?? .null,
            "done_at": .string(Assets.dayText(form.doneAt)),
            "done_by": form.doneBy.map { .string($0.uuidString.lowercased()) } ?? .null,
            "contractor_id": form.contractorId.map { .string($0.uuidString.lowercased()) } ?? .null,
            "cost": cost,
            "notes": trimmedOrNull(form.notes),
            "deleted_at": .null,
            "created_at": .string(stamp),
            "updated_at": .string(stamp),
            "sync_seq": .int(0),
        ]
    }
}

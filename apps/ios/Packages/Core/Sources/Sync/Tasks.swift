import Foundation
import GRDB

/// A live `maint_task` row (MAINT-03). `nextDue` is `YYYY-MM-DD` text as stored; `rrule` is the RFC 5545 value, nil for a
/// one-off.
public struct MaintTaskRow: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var title: String
    public var description: String?
    public var assetId: UUID?
    public var rrule: String?
    public var nextDue: String?
    /// The member the task is for (MAINT-15); nil is the whole household.
    public var assignedTo: UUID?

    public init(
        id: UUID, title: String, description: String? = nil, assetId: UUID? = nil, rrule: String? = nil, nextDue: String? = nil,
        assignedTo: UUID? = nil
    ) {
        self.id = id
        self.title = title
        self.description = description
        self.assetId = assetId
        self.rrule = rrule
        self.nextDue = nextDue
        self.assignedTo = assignedTo
    }
}

extension HouseholdDatabase {
    /// The household's live tasks, the soonest due first (undated last), re-emitted whenever one changes. Finishes at once
    /// when the household is not open.
    public func observeMaintTasks(householdId: UUID) -> AsyncStream<[MaintTaskRow]> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> [MaintTaskRow] in
            try Row.fetchAll(
                db,
                sql: """
                SELECT id, title, description, asset_id, rrule, next_due, assigned_to FROM maint_task
                WHERE household_id = ? AND deleted_at IS NULL
                ORDER BY next_due IS NULL, next_due, title COLLATE NOCASE, id
                """,
                arguments: [key]
            ).compactMap { row -> MaintTaskRow? in
                guard let id = (row["id"] as String?).flatMap({ UUID(uuidString: $0) }), let title = row["title"] as String? else { return nil }
                return MaintTaskRow(
                    id: id, title: title, description: row["description"] as String?,
                    assetId: (row["asset_id"] as String?).flatMap { UUID(uuidString: $0) }, rrule: row["rrule"] as String?,
                    nextDue: row["next_due"] as String?,
                    assignedTo: (row["assigned_to"] as String?).flatMap { UUID(uuidString: $0) }
                )
            }
        }
        return AsyncStream { continuation in
            let task = Task {
                do {
                    for try await value in observation.values(in: pool) { continuation.yield(value) }
                } catch {
                    // A closed pool ends the observation; the screen keeps its last value.
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }
}

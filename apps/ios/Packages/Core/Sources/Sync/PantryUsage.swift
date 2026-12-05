import Foundation
import GRDB

/// A live item as D5 groups it (PANT-11): only what the usage figures need.
public struct PantryUsageItem: Sendable, Equatable {
    public var id: UUID
    public var name: String
    public var unit: String?

    public init(id: UUID, name: String, unit: String? = nil) {
        self.id = id
        self.name = name
        self.unit = unit
    }
}

/// A pulled `pantry_movement` as D5 counts it.
public struct PantryUsageMovement: Sendable, Equatable {
    public var itemId: UUID
    public var delta: Double
    public var reason: String
    public var date: Date

    public init(itemId: UUID, delta: Double, reason: String, date: Date) {
        self.itemId = itemId
        self.delta = delta
        self.reason = reason
        self.date = date
    }
}

/// What D5 is built from: the household's live items and its pulled movements. Queued deltas are not included, like web.
public struct PantryUsageSource: Sendable, Equatable {
    public var items: [PantryUsageItem]
    public var movements: [PantryUsageMovement]

    public init(items: [PantryUsageItem] = [], movements: [PantryUsageMovement] = []) {
        self.items = items
        self.movements = movements
    }
}

extension HouseholdDatabase {
    /// The household's live items and non-deleted movements, re-emitted whenever either table changes. Finishes at once when
    /// the household is not open.
    public func observePantryUsage(householdId: UUID) -> AsyncStream<PantryUsageSource> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> PantryUsageSource in
            let items = try Row.fetchAll(
                db, sql: "SELECT id, name, unit FROM pantry_item WHERE household_id = ? AND deleted_at IS NULL", arguments: [key]
            ).compactMap { row -> PantryUsageItem? in
                guard let id = UUID(uuidString: row["id"]) else { return nil }
                let name: String = row["name"]
                let unit: String? = row["unit"]
                return PantryUsageItem(id: id, name: name, unit: unit)
            }
            let movements = try Row.fetchAll(
                db,
                sql: "SELECT pantry_item_id, delta, reason, created_at FROM pantry_movement WHERE household_id = ? AND deleted_at IS NULL",
                arguments: [key]
            ).compactMap { row -> PantryUsageMovement? in
                let itemText: String = row["pantry_item_id"]
                let created: String? = row["created_at"]
                guard let itemId = UUID(uuidString: itemText), let date = created.flatMap({ Self.date($0) }) else { return nil }
                let delta: Double? = row["delta"]
                let reason: String? = row["reason"]
                return PantryUsageMovement(itemId: itemId, delta: delta ?? 0, reason: reason ?? "adjusted", date: date)
            }
            return PantryUsageSource(items: items, movements: movements)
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

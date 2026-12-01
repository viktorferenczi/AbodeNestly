import Contract
import Foundation
import GRDB

/// A `category` row (PANT-08). `defaultShelfDays` is `nil` for a category with no shelf life. `isDeleted` is set on a
/// soft-deleted row, which only D2 still needs, to keep naming a category that was deleted elsewhere.
public struct CategoryRow: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var name: String
    public var defaultShelfDays: Int?
    public var isDeleted: Bool

    public init(id: UUID, name: String, defaultShelfDays: Int? = nil, isDeleted: Bool = false) {
        self.id = id
        self.name = name
        self.defaultShelfDays = defaultShelfDays
        self.isDeleted = isDeleted
    }
}

extension HouseholdDatabase {
    /// The household's categories, re-emitted whenever they change. Soft-deleted rows are included, marked with
    /// `isDeleted`, so D2 can keep naming a category that was deleted elsewhere; the Pantry logic filters them. Finishes at
    /// once when the household is not open.
    public func observeCategories(householdId: UUID) -> AsyncStream<[CategoryRow]> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> [CategoryRow] in
            try Row.fetchAll(
                db,
                sql: "SELECT id, name, default_shelf_days, deleted_at FROM category WHERE household_id = ?",
                arguments: [key]
            ).compactMap { row -> CategoryRow? in
                let days: Int? = row["default_shelf_days"]
                let deletedAt: String? = row["deleted_at"]
                let name: String = row["name"]
                return UUID(uuidString: row["id"]).map {
                    CategoryRow(id: $0, name: name, defaultShelfDays: days, isDeleted: deletedAt != nil)
                }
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

    /// Stores a new category and queues its upsert in one transaction. The server owns `updated_at` and `sync_seq`, so
    /// the local row carries placeholders until the next pull replaces it. The caller kicks sync afterwards.
    public func createCategory(householdId: UUID, id: UUID, name: String, shelfDays: Int?, now: Date = Date()) throws {
        let stamp = now.formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
        let days: JSONValue = shelfDays.map { JSONValue.int($0) } ?? .null
        try upsert(
            table: "category",
            row: [
                "id": .string(id.uuidString.lowercased()), "household_id": .string(householdId.uuidString.lowercased()),
                "name": .string(name.trimmingCharacters(in: .whitespacesAndNewlines)), "default_shelf_days": days,
                "deleted_at": .null, "created_at": .string(stamp), "updated_at": .string(stamp), "sync_seq": .int(0),
            ],
            now: now
        )
    }

    /// Writes and queues only `changes` (`name`, `default_shelf_days`), so an edit of another column on another device is
    /// not overwritten. An empty set writes nothing and returns `false`.
    @discardableResult
    public func updateCategory(id: UUID, changes: [String: JSONValue], now: Date = Date()) throws -> Bool {
        guard !changes.isEmpty else { return false }
        try patch(table: "category", id: id, fields: changes, now: now)
        return true
    }

    /// Soft delete. Items keep their `category_id`; D2 shows a deleted category as "(deleted)".
    public func deleteCategory(id: UUID, now: Date = Date()) throws {
        try remove(table: "category", id: id, now: now)
    }
}

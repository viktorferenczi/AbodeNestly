import Foundation
import GRDB

/// A live `house` row (MAINT-01).
public struct HouseRow: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var name: String
    public var address: String?
    public var buildYear: Int?
    public var notes: String?

    public init(id: UUID, name: String, address: String? = nil, buildYear: Int? = nil, notes: String? = nil) {
        self.id = id
        self.name = name
        self.address = address
        self.buildYear = buildYear
        self.notes = notes
    }
}

extension HouseholdDatabase {
    /// The household's live houses, oldest first, re-emitted whenever one changes. Finishes at once when the household
    /// is not open.
    public func observeHouses(householdId: UUID) -> AsyncStream<[HouseRow]> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> [HouseRow] in
            try Row.fetchAll(
                db,
                sql: """
                SELECT id, name, address, build_year, notes FROM house
                WHERE household_id = ? AND deleted_at IS NULL ORDER BY created_at, id
                """,
                arguments: [key]
            ).compactMap { row -> HouseRow? in
                guard let id = (row["id"] as String?).flatMap({ UUID(uuidString: $0) }), let name = row["name"] as String? else { return nil }
                return HouseRow(id: id, name: name, address: row["address"] as String?, buildYear: row["build_year"] as Int?, notes: row["notes"] as String?)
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

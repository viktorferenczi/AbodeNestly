import Contract
import Foundation
import GRDB

/// What kind of place a `location` row is. The server seeds `fridge`, `freezer` and `pantry`; `other` is a person's own
/// place (SPEC §4 PANT-01).
public enum LocationKind: String, Sendable, CaseIterable, Equatable {
    case fridge, freezer, pantry, other
}

/// A live `location` row with how many live items are kept in it (PANT-01).
public struct LocationRow: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var name: String
    public var kind: LocationKind
    /// How many live pantry items are kept here (PANT-02).
    public var items: Int

    public init(id: UUID, name: String, kind: LocationKind = .other, items: Int = 0) {
        self.id = id
        self.name = name
        self.kind = kind
        self.items = items
    }
}

extension HouseholdDatabase {
    /// The household's live locations, re-emitted whenever they change. Finishes at once when the household is not
    /// open. A row without a `kind` (written before the column existed) reads as `other`.
    public func observeLocations(householdId: UUID) -> AsyncStream<[LocationRow]> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> [LocationRow] in
            try Row.fetchAll(
                db,
                sql: """
                SELECT l.id AS id, l.name AS name, l.kind AS kind,
                  (SELECT COUNT(*) FROM pantry_item p WHERE p.household_id = l.household_id AND p.location_id = l.id AND p.deleted_at IS NULL) AS items
                FROM location l WHERE l.household_id = ? AND l.deleted_at IS NULL
                """,
                arguments: [key]
            ).compactMap { row -> LocationRow? in
                let kind: String? = row["kind"]
                return UUID(uuidString: row["id"]).map {
                    LocationRow(
                        id: $0, name: row["name"], kind: kind.flatMap(LocationKind.init(rawValue:)) ?? .other,
                        items: row["items"] ?? 0
                    )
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

    /// Stores a new location and queues its upsert in one transaction. The server owns `updated_at` and `sync_seq`, so
    /// the local row carries placeholders until the next pull replaces it. The caller kicks sync afterwards.
    public func createLocation(householdId: UUID, id: UUID, name: String, kind: LocationKind, now: Date = Date()) throws {
        let stamp = now.formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
        try upsert(
            table: "location",
            row: [
                "id": .string(id.uuidString.lowercased()), "household_id": .string(householdId.uuidString.lowercased()),
                "name": .string(name.trimmingCharacters(in: .whitespacesAndNewlines)), "kind": .string(kind.rawValue),
                "deleted_at": .null, "created_at": .string(stamp), "updated_at": .string(stamp), "sync_seq": .int(0),
            ],
            now: now
        )
    }

    /// Only `name` is written and queued, so a change to another column made on another device is not overwritten.
    public func renameLocation(id: UUID, name: String, now: Date = Date()) throws {
        try patch(
            table: "location", id: id, fields: ["name": .string(name.trimmingCharacters(in: .whitespacesAndNewlines))], now: now
        )
    }
}

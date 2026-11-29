import Foundation
import GRDB

/// A pulled `pantry_movement` row, as D2's History reads it (PANT-07).
public struct PantryMovementRecord: Sendable, Equatable {
    public var id: String
    public var date: Date
    public var delta: Double
    public var reason: String
    public var actorId: String?
    public var syncSeq: Int

    public init(id: String, date: Date, delta: Double, reason: String, actorId: String? = nil, syncSeq: Int = 0) {
        self.id = id
        self.date = date
        self.delta = delta
        self.reason = reason
        self.actorId = actorId
        self.syncSeq = syncSeq
    }
}

/// A `delta` change for the item still waiting in `outbox` or `outbox_failed`. `id` is the mutation id, which the server
/// keeps as the movement id, so a pulled movement with the same id is the same change.
public struct QueuedDeltaRecord: Sendable, Equatable {
    public var id: String
    public var date: Date
    public var delta: Double
    public var reason: String

    public init(id: String, date: Date, delta: Double, reason: String) {
        self.id = id
        self.date = date
        self.delta = delta
        self.reason = reason
    }
}

/// What D2's History is built from: the pulled movements and the queued deltas of one item.
public struct PantryHistorySource: Sendable, Equatable {
    public var pulled: [PantryMovementRecord]
    public var queued: [QueuedDeltaRecord]

    public init(pulled: [PantryMovementRecord] = [], queued: [QueuedDeltaRecord] = []) {
        self.pulled = pulled
        self.queued = queued
    }
}

extension HouseholdDatabase {
    /// The item's movements (soft-deleted ones left out) and its queued or failed deltas, from the local database only.
    public func pantryHistory(householdId: UUID, itemId: UUID) throws -> PantryHistorySource {
        let pool = try requirePool()
        guard handle?.householdId == householdId else { throw HouseholdDatabaseError.notOpen }
        let key = itemId.uuidString.lowercased()
        return try pool.read { db in try Self.fetchHistory(db, itemId: key) }
    }

    /// The same read, re-emitted whenever a movement or the outbox changes, so an open sheet follows a pull or a tap.
    /// Finishes at once when the household is not open.
    public func observePantryHistory(householdId: UUID, itemId: UUID) -> AsyncStream<PantryHistorySource> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = itemId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> PantryHistorySource in try Self.fetchHistory(db, itemId: key) }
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

    private struct DeltaData: Decodable {
        var delta: Double
        var reason: String
    }

    private static func fetchHistory(_ db: Database, itemId: String) throws -> PantryHistorySource {
        let pulled = try Row.fetchAll(
            db,
            sql: """
            SELECT id, created_at, delta, reason, actor_id, sync_seq FROM pantry_movement
            WHERE pantry_item_id = ? AND deleted_at IS NULL
            """,
            arguments: [itemId]
        ).map { row -> PantryMovementRecord in
            let id: String = row["id"]
            let created: String? = row["created_at"]
            let delta: Double? = row["delta"]
            let reason: String? = row["reason"]
            let actor: String? = row["actor_id"]
            let seq: Int? = row["sync_seq"]
            return PantryMovementRecord(
                id: id, date: created.flatMap { Self.date($0) } ?? .distantPast, delta: delta ?? 0, reason: reason ?? "adjusted",
                actorId: actor, syncSeq: seq ?? 0
            )
        }
        var queued: [QueuedDeltaRecord] = []
        for table in ["outbox", "outbox_failed"] {
            let rows = try Row.fetchAll(
                db,
                sql: "SELECT id, data, client_ts FROM \(table) WHERE table_name = 'pantry_item' AND op = 'delta' AND row_id = ? ORDER BY seq",
                arguments: [itemId]
            )
            for row in rows {
                let id: String = row["id"]
                let text: String = row["data"]
                let stamp: String = row["client_ts"]
                guard let data = try? JSONDecoder().decode(DeltaData.self, from: Data(text.utf8)) else { continue }
                queued.append(QueuedDeltaRecord(id: id, date: Self.date(stamp) ?? .distantPast, delta: data.delta, reason: data.reason))
            }
        }
        return PantryHistorySource(pulled: pulled, queued: queued)
    }
}

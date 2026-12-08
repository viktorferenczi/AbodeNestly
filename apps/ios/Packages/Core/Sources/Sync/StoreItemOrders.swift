import Foundation
import GRDB

/// A `store_item_order` row (SHOP-05/06): where an item usually sits on the way round one store. The key is the store
/// plus the item's `name_key`; the table has no `id`.
public struct StoreOrderRow: Sendable, Equatable, Hashable {
    public var storeId: UUID
    public var nameKey: String
    public var meanPosition: Double
    public var samples: Int

    public init(storeId: UUID, nameKey: String, meanPosition: Double, samples: Int) {
        self.storeId = storeId
        self.nameKey = nameKey
        self.meanPosition = meanPosition
        self.samples = samples
    }
}

/// SHOP-06 sort rules, shared by the list screen and the store screen. Web twin: `web/src/shopping/AisleOrder.ts`.
public enum AisleOrder {
    /// A drag sets the position directly and counts as this many samples, so check-offs move it slowly after (DESIGN C5).
    public static let dragSamples = 5

    /// The unchecked rows in the order the household walks `storeId`: learned items by ascending position, items with
    /// no row after them, and without a store plain oldest first. Ties keep oldest first (then id) on every device.
    public static func sort(_ items: [ListItemRecord], orders: [StoreOrderRow], storeId: UUID?) -> [ListItemRecord] {
        let oldestFirst: (ListItemRecord, ListItemRecord) -> Bool = {
            ($0.createdAt ?? "", $0.id.uuidString) < ($1.createdAt ?? "", $1.id.uuidString)
        }
        guard let storeId else { return items.sorted(by: oldestFirst) }
        var position: [String: Double] = [:]
        for order in orders where order.storeId == storeId { position[order.nameKey] = order.meanPosition }
        return items.sorted { a, b in
            switch (position[NameKey.make(a.name)], position[NameKey.make(b.name)]) {
            case (nil, nil): return oldestFirst(a, b)
            case (nil, _): return false
            case (_, nil): return true
            case let (pa?, pb?): return pa == pb ? oldestFirst(a, b) : pa < pb
            }
        }
    }

    /// The learned rows of one store, first stop first (C5).
    public static func rows(_ orders: [StoreOrderRow], storeId: UUID) -> [StoreOrderRow] {
        orders.filter { $0.storeId == storeId }.sorted { ($0.meanPosition, $0.nameKey) < ($1.meanPosition, $1.nameKey) }
    }

    /// The most recent spelling of each `name_key` among the household's items, so C5 shows what the person typed.
    public static func names(_ items: [ListItemRecord]) -> [String: String] {
        var out: [String: (name: String, at: String)] = [:]
        for item in items {
            let key = NameKey.make(item.name)
            let at = item.createdAt ?? ""
            if let seen = out[key], seen.at >= at { continue }
            out[key] = (item.name, at)
        }
        return out.mapValues(\.name)
    }

    /// `index` for the row at `from` moved to `to`, or `nil` when that is no move.
    public static func moveTarget(from: Int, to: Int, count: Int) -> Int? {
        from == to || from < 0 || to < 0 || from >= count || to >= count ? nil : to
    }
}

extension HouseholdDatabase {
    /// Every learned position of the household, re-emitted on change. Finishes at once when the household is not open.
    public func observeStoreItemOrders(householdId: UUID) -> AsyncStream<[StoreOrderRow]> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> [StoreOrderRow] in
            try Row.fetchAll(
                db,
                sql: "SELECT store_id, name_key, mean_position, samples FROM store_item_order WHERE household_id = ? AND mean_position IS NOT NULL",
                arguments: [key]
            ).compactMap { row -> StoreOrderRow? in
                guard let storeId = UUID(uuidString: row["store_id"]) else { return nil }
                let samples: Int? = row["samples"]
                return StoreOrderRow(storeId: storeId, nameKey: row["name_key"], meanPosition: row["mean_position"], samples: samples ?? 1)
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

    /// Stores a position the server has just accepted so the screen updates at once. Nothing is queued: the table has no
    /// `id`, so `/sync` cannot carry it (SPEC §7) and the next pull brings the server's copy.
    public func putStoreItemOrder(householdId: UUID, _ row: StoreOrderRow) throws {
        let pool = try requirePool()
        guard handle?.householdId == householdId else { return }
        try pool.write { db in
            try db.execute(
                sql: """
                INSERT INTO store_item_order (household_id, store_id, name_key, mean_position, samples) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (store_id, name_key) DO UPDATE SET mean_position = excluded.mean_position, samples = excluded.samples
                """,
                arguments: [householdId.uuidString.lowercased(), row.storeId.uuidString.lowercased(), row.nameKey, row.meanPosition, row.samples]
            )
        }
    }

    /// Drops every learned position of one store after the server has deleted them.
    public func deleteStoreItemOrders(householdId: UUID, storeId: UUID) throws {
        let pool = try requirePool()
        guard handle?.householdId == householdId else { return }
        try pool.write { db in
            try db.execute(sql: "DELETE FROM store_item_order WHERE store_id = ?", arguments: [storeId.uuidString.lowercased()])
        }
    }
}

extension HouseholdDatabase {
    /// The household's item names, oldest first, for showing a learned `name_key` the way it was typed (C5). A closed
    /// household reads as nothing.
    public func itemNamesForOrders(householdId: UUID) async -> [ListItemRecord] {
        guard let pool, handle?.householdId == householdId else { return [] }
        let key = householdId.uuidString.lowercased()
        let rows = (try? await pool.read { db in
            try Row.fetchAll(db, sql: "SELECT id, name, created_at FROM list_item WHERE household_id = ?", arguments: [key])
        }) ?? []
        return rows.compactMap { row -> ListItemRecord? in
            UUID(uuidString: row["id"]).map { ListItemRecord(id: $0, name: row["name"], createdAt: row["created_at"]) }
        }
    }
}

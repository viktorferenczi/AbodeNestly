import Foundation
import GRDB

extension HouseholdDatabase {
    /// SHOP-07 AC2-AC4: one drop in one local transaction. Each planned row gets its new `manual_position` locally and as
    /// a `{manual_position}` outbox upsert, and, when `teach` is given, the store-order teach is stored locally and in
    /// `order_queue` (a newer drag of the same item replaces the queued one). Offline nothing is lost; the caller kicks
    /// sync and drains the queue afterwards.
    public func moveListItems(
        householdId: UUID, plan: [(id: UUID, position: Int)], teach: StoreOrderRow?, now: Date = Date()
    ) throws {
        let pool = try requirePool()
        guard handle?.householdId == householdId else { throw HouseholdDatabaseError.notOpen }
        let household = householdId.uuidString.lowercased()
        try pool.write { db in
            for step in plan {
                let rowId = step.id.uuidString.lowercased()
                let data: [String: JSONValue] = SyncTables.sendable(table: "list_item", fields: ["manual_position": .int(step.position)])
                try Self.requireTable(db, "list_item")
                try Self.update(db, table: "list_item", rowId: rowId, values: data)
                try Self.queue(db, table: "list_item", op: "upsert", rowId: rowId, data: data, now: now)
            }
            guard let teach else { return }
            let arguments: StatementArguments = [household, teach.storeId.uuidString.lowercased(), teach.nameKey, teach.meanPosition, teach.samples]
            try db.execute(
                sql: "INSERT OR REPLACE INTO order_queue (household_id, store_id, name_key, mean_position, samples) VALUES (?, ?, ?, ?, ?)",
                arguments: arguments
            )
            try db.execute(
                sql: """
                INSERT INTO store_item_order (household_id, store_id, name_key, mean_position, samples) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (store_id, name_key) DO UPDATE SET mean_position = excluded.mean_position, samples = excluded.samples
                """,
                arguments: arguments
            )
        }
    }

    /// The teaches still waiting for the server, oldest first by store and name (a closed household reads as nothing).
    public func queuedOrders(householdId: UUID) async -> [StoreOrderRow] {
        guard let pool, handle?.householdId == householdId else { return [] }
        let key = householdId.uuidString.lowercased()
        let rows = (try? await pool.read { db in
            try Row.fetchAll(
                db, sql: "SELECT store_id, name_key, mean_position, samples FROM order_queue WHERE household_id = ? ORDER BY store_id, name_key",
                arguments: [key]
            )
        }) ?? []
        return rows.compactMap { row -> StoreOrderRow? in
            guard let storeId = UUID(uuidString: row["store_id"]) else { return nil }
            return StoreOrderRow(storeId: storeId, nameKey: row["name_key"], meanPosition: row["mean_position"], samples: row["samples"])
        }
    }

    /// The server accepted `row`: it leaves the queue, unless a newer drag replaced it while the write was in flight.
    public func settleQueuedOrder(_ row: StoreOrderRow) throws {
        let pool = try requirePool()
        try pool.write { db in
            try db.execute(
                sql: "DELETE FROM order_queue WHERE store_id = ? AND name_key = ? AND mean_position = ?",
                arguments: [row.storeId.uuidString.lowercased(), row.nameKey, row.meanPosition]
            )
        }
    }
}

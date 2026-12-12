import Foundation
import GRDB

/// A `list_item` row as the list detail, the item sheet and the autocomplete read it (SHOP-02, SHOP-03).
public struct ListItemRecord: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var listId: UUID?
    public var name: String
    /// The server's `name_key`, or the client's own until the next pull; `nil` for a row that never had one.
    public var nameKey: String?
    public var checked: Bool
    /// Millisecond UTC text, or `nil` while the item is live.
    public var deletedAt: String?
    /// Millisecond UTC text, or `nil` for a row from before the server stamped it.
    public var createdAt: String?
    public var quantity: Double?
    public var unit: String?
    public var note: String?
    /// Millisecond UTC text of the check-off, or `nil` while unchecked (or for a row from before it was stamped).
    public var checkedAt: String?
    /// The scanned product's code, when the row came from a lookup (SHOP-10).
    public var barcode: String?
    /// `manual`, `pantry`, `maintenance`, `template` or `recipe`; `nil` for a row that never had one (SHOP-16).
    public var source: String?
    /// The pantry item a `pantry`-sourced line came from (PANT-15); `nil` otherwise.
    public var pantryItemId: UUID?
    /// The maintenance task a `maintenance`-sourced line came from (X3); `nil` otherwise (SHOP-17).
    public var maintTaskId: UUID?
    /// Where a drag put this row (SHOP-07); `nil` until the row has been dragged. Dragged rows sort first.
    public var manualPosition: Int?

    public init(
        id: UUID, listId: UUID? = nil, name: String, nameKey: String? = nil, checked: Bool = false,
        deletedAt: String? = nil, createdAt: String? = nil, quantity: Double? = nil, unit: String? = nil, note: String? = nil,
        checkedAt: String? = nil, barcode: String? = nil, source: String? = nil,
        pantryItemId: UUID? = nil, maintTaskId: UUID? = nil, manualPosition: Int? = nil
    ) {
        self.manualPosition = manualPosition
        self.maintTaskId = maintTaskId
        self.pantryItemId = pantryItemId
        self.source = source
        self.barcode = barcode
        self.checkedAt = checkedAt
        self.quantity = quantity
        self.unit = unit
        self.note = note
        self.id = id
        self.listId = listId
        self.name = name
        self.nameKey = nameKey
        self.checked = checked
        self.deletedAt = deletedAt
        self.createdAt = createdAt
    }
}

/// Everything the list detail shows, in one read so the tables never disagree.
public struct ListDetailSnapshot: Sendable, Equatable {
    /// `nil` when the list row is missing or deleted.
    public var list: ListRecord?
    /// The list's store, when it points to a live store.
    public var storeName: String?
    /// The household's live stores, for the store picker.
    public var stores: [StoreRecord]
    /// This list's live items.
    public var items: [ListItemRecord]
    /// The household's item history: live rows plus rows that were checked at some point, on every list.
    public var history: [ListItemRecord]
    /// The household's maintenance task titles by id, for the "for: …" badge (SHOP-17).
    public var taskTitles: [UUID: String]

    public init(
        list: ListRecord? = nil, storeName: String? = nil, stores: [StoreRecord] = [], items: [ListItemRecord] = [],
        history: [ListItemRecord] = [], taskTitles: [UUID: String] = [:]
    ) {
        self.taskTitles = taskTitles
        self.list = list
        self.storeName = storeName
        self.stores = stores
        self.items = items
        self.history = history
    }
}

extension HouseholdDatabase {
    /// SHOP-13: writes the server's `share_token` (or `nil` once sharing stopped) straight onto the local list row. It is
    /// server-owned (SPEC §6.2), so there is no outbox entry; the next pull would bring the same value. Throws when the
    /// household is not open or the row is not here.
    public func setShareToken(listId: UUID, token: String?) throws {
        guard let pool else { throw HouseholdDatabaseError.notOpen }
        let rowId: String = listId.uuidString.lowercased()
        try pool.write { db in
            try db.execute(sql: "UPDATE shopping_list SET share_token = ? WHERE id = ?", arguments: [token, rowId])
            guard db.changesCount > 0 else { throw SyncWriteError.rowNotFound }
        }
    }

    /// The stored state of one item, read straight from the database (not the observed snapshot, which can lag a sync
    /// apply). `nil` when there is no such row.
    public func listItemState(id: UUID) throws -> (checked: Bool, deletedAt: String?)? {
        guard let pool else { throw HouseholdDatabaseError.notOpen }
        return try pool.read { db in
            try Row.fetchOne(db, sql: "SELECT checked, deleted_at FROM list_item WHERE id = ?", arguments: [id.uuidString.lowercased()])
                .map { row in
                    let checked: Bool? = row["checked"]
                    return (checked ?? false, row["deleted_at"])
                }
        }
    }

    /// The stored name and `deleted_at` of one item (SHOP-10: a queued barcode lookup renames it only while it still bears
    /// the code and is not deleted). `nil` when there is no such row.
    public func listItemIdentity(id: UUID) throws -> (name: String, deletedAt: String?)? {
        try itemIdentity(table: "list_item", id: id)
    }

    /// The same for a row of `list_item` or `pantry_item` (PANT-09). Any other table reads as "no such row" (a bad queue
    /// entry is then dropped, not retried), and it never reaches the SQL, which takes the name by interpolation.
    public func itemIdentity(table: String, id: UUID) throws -> (name: String, deletedAt: String?)? {
        guard table == "list_item" || table == "pantry_item" else { return nil }
        guard let pool else { throw HouseholdDatabaseError.notOpen }
        return try pool.read { db in
            try Row.fetchOne(db, sql: "SELECT name, deleted_at FROM \(table) WHERE id = ?", arguments: [id.uuidString.lowercased()])
                .map { row in
                    let name: String? = row["name"]
                    return (name ?? "", row["deleted_at"])
                }
        }
    }

    /// The live items of one list, read straight from the database (SHOP-11 copies them, so a lagging observation must
    /// not be the source). Unordered; the caller sorts.
    public func liveListItems(listId: UUID) throws -> [ListItemRecord] {
        guard let pool, let household = handle?.householdId else { throw HouseholdDatabaseError.notOpen }
        let key = household.uuidString.lowercased()
        return try pool.read { db in
            let rows = try Row.fetchAll(
                db,
                sql: """
                SELECT id, list_id, name, name_key, quantity, unit, note, barcode, checked, checked_at, deleted_at, created_at, source, pantry_item_id, maint_task_id
                FROM list_item WHERE household_id = ? AND list_id = ? AND deleted_at IS NULL
                """,
                arguments: [key, listId.uuidString.lowercased()]
            )
            var items: [ListItemRecord] = []
            for row in rows {
                guard let id = UUID(uuidString: row["id"]) else { continue }
                let checked: Bool? = row["checked"]
                items.append(ListItemRecord(
                    id: id, listId: listId, name: row["name"], nameKey: row["name_key"], checked: checked ?? false,
                    deletedAt: row["deleted_at"], createdAt: row["created_at"], quantity: row["quantity"], unit: row["unit"],
                    note: row["note"], checkedAt: row["checked_at"], barcode: row["barcode"], source: row["source"],
                    pantryItemId: (row["pantry_item_id"] as String?).flatMap { UUID(uuidString: $0) },
                    maintTaskId: (row["maint_task_id"] as String?).flatMap { UUID(uuidString: $0) }
                ))
            }
            return items
        }
    }

    /// One list with its store name, its live items and the household's item history, re-emitted whenever any of them
    /// changes. Finishes at once when the household is not open.
    public func observeListDetail(householdId: UUID, listId: UUID) -> AsyncStream<ListDetailSnapshot> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let listKey = listId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> ListDetailSnapshot in
            let listRow = try Row.fetchOne(
                db,
                sql: """
                SELECT id, name, store_id, is_template, archived_at, created_at, share_token FROM shopping_list
                WHERE household_id = ? AND id = ? AND deleted_at IS NULL
                """,
                arguments: [key, listKey]
            )
            let list = listRow.flatMap { row -> ListRecord? in
                guard let id = UUID(uuidString: row["id"]) else { return nil }
                let storeId: String? = row["store_id"]
                let template: Bool? = row["is_template"]
                return ListRecord(
                    id: id, name: row["name"], storeId: storeId.flatMap { UUID(uuidString: $0) }, isTemplate: template ?? false,
                    archivedAt: row["archived_at"], createdAt: row["created_at"], shareToken: row["share_token"]
                )
            }
            let stores = try Row.fetchAll(
                db, sql: "SELECT id, name FROM store WHERE household_id = ? AND deleted_at IS NULL", arguments: [key]
            ).compactMap { row -> StoreRecord? in
                UUID(uuidString: row["id"]).map { StoreRecord(id: $0, name: row["name"]) }
            }
            let storeName = list?.storeId.flatMap { id in stores.first { $0.id == id }?.name }
            let rows = try Row.fetchAll(
                db,
                sql: """
                SELECT id, list_id, name, name_key, quantity, unit, note, barcode, checked, checked_at, deleted_at, created_at, source, pantry_item_id, maint_task_id, manual_position FROM list_item
                WHERE household_id = ? AND (deleted_at IS NULL OR checked = 1)
                """,
                arguments: [key]
            ).compactMap { row -> ListItemRecord? in
                guard let id = UUID(uuidString: row["id"]) else { return nil }
                let list: String? = row["list_id"]
                let checked: Bool? = row["checked"]
                return ListItemRecord(
                    id: id, listId: list.flatMap { UUID(uuidString: $0) }, name: row["name"], nameKey: row["name_key"],
                    checked: checked ?? false, deletedAt: row["deleted_at"], createdAt: row["created_at"],
                    quantity: row["quantity"], unit: row["unit"], note: row["note"], checkedAt: row["checked_at"],
                    barcode: row["barcode"], source: row["source"],
                    pantryItemId: (row["pantry_item_id"] as String?).flatMap { UUID(uuidString: $0) },
                    maintTaskId: (row["maint_task_id"] as String?).flatMap { UUID(uuidString: $0) },
                    manualPosition: row["manual_position"]
                )
            }
            // SHOP-17: task titles for the "for: …" badge, soft-deleted tasks included (the line still came from that job).
            var taskTitles: [UUID: String] = [:]
            for row in try Row.fetchAll(db, sql: "SELECT id, title FROM maint_task WHERE household_id = ?", arguments: [key]) {
                if let id = (row["id"] as String?).flatMap({ UUID(uuidString: $0) }), let title = row["title"] as String? { taskTitles[id] = title }
            }
            let items = rows.filter { $0.listId == listId && $0.deletedAt == nil }
            return ListDetailSnapshot(list: list, storeName: storeName, stores: stores, items: items, history: rows, taskTitles: taskTitles)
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

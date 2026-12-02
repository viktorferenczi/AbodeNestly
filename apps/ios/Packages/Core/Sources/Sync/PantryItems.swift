import Contract
import Foundation
import GRDB

/// A live `pantry_item` row as D1 and D2 read it (PANT-02, PANT-04). Barcode and photo arrive with PANT-09
/// and -10. Dates are `YYYY-MM-DD` text, as the server's `date` columns.
public struct PantryItemRow: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var name: String
    public var locationId: UUID?
    /// The item's category (PANT-08); it may name one that was deleted elsewhere.
    public var categoryId: UUID?
    /// Read-only here: only a movement or delta changes it (SPEC §5).
    public var quantity: Double
    public var unit: String?
    /// Empty for a row stored before the column existed and not yet pulled again.
    public var addedAt: String
    public var expiresAt: String?
    public var note: String?
    /// `nil` means no threshold: never low, never auto-added (PANT-04).
    public var lowThreshold: Double?
    /// Whether X1 may add the item to the shopping list when it is low. The schema default is true.
    public var autoAdd: Bool

    public init(
        id: UUID, name: String, locationId: UUID? = nil, quantity: Double = 1, unit: String? = nil, addedAt: String = "",
        expiresAt: String? = nil, note: String? = nil, lowThreshold: Double? = nil, autoAdd: Bool = true,
        categoryId: UUID? = nil
    ) {
        self.id = id
        self.name = name
        self.locationId = locationId
        self.categoryId = categoryId
        self.quantity = quantity
        self.unit = unit
        self.addedAt = addedAt
        self.expiresAt = expiresAt
        self.note = note
        self.lowThreshold = lowThreshold
        self.autoAdd = autoAdd
    }
}

/// What the D2 sheet saves, already trimmed (blank text is `nil`). There is no quantity: only movements change it.
public struct PantryItemFields: Sendable, Equatable {
    public var name: String
    public var unit: String?
    public var locationId: UUID?
    public var addedAt: String
    public var expiresAt: String?
    public var note: String?
    /// `nil` is no threshold.
    public var lowThreshold: Double?
    public var autoAdd: Bool
    /// `nil` is no category (PANT-08).
    public var categoryId: UUID?

    public init(
        name: String, unit: String?, locationId: UUID?, addedAt: String, expiresAt: String?, note: String?,
        lowThreshold: Double? = nil, autoAdd: Bool = true, categoryId: UUID? = nil
    ) {
        self.categoryId = categoryId
        self.name = name
        self.unit = unit
        self.locationId = locationId
        self.addedAt = addedAt
        self.expiresAt = expiresAt
        self.note = note
        self.lowThreshold = lowThreshold
        self.autoAdd = autoAdd
    }
}

extension HouseholdDatabase {
    /// The household's live items, re-emitted whenever they change. Finishes at once when the household is not open. An
    /// item soft-deleted here or by a pull leaves the list, which is how an open edit sheet learns its row is gone.
    public func observePantryItems(householdId: UUID) -> AsyncStream<[PantryItemRow]> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> [PantryItemRow] in
            try Row.fetchAll(
                db,
                sql: """
                SELECT id, name, location_id, category_id, quantity, unit, added_at, expires_at, note, low_threshold, auto_add FROM pantry_item
                WHERE household_id = ? AND deleted_at IS NULL
                """,
                arguments: [key]
            ).compactMap { row -> PantryItemRow? in
                let location: String? = row["location_id"]
                let category: String? = row["category_id"]
                let quantity: Double? = row["quantity"]
                let unit: String? = row["unit"]
                let added: String? = row["added_at"]
                let expires: String? = row["expires_at"]
                let note: String? = row["note"]
                let threshold: Double? = row["low_threshold"]
                let autoAdd: Bool? = row["auto_add"]
                let name: String = row["name"]
                let locationId: UUID? = location.flatMap { UUID(uuidString: $0) }
                let categoryId: UUID? = category.flatMap { UUID(uuidString: $0) }
                guard let id = UUID(uuidString: row["id"]) else { return nil }
                return PantryItemRow(
                    id: id, name: name, locationId: locationId, quantity: quantity ?? 1, unit: unit, addedAt: added ?? "",
                    expiresAt: expires, note: note, lowThreshold: threshold, autoAdd: autoAdd ?? true,
                    categoryId: categoryId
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

    /// Stores a new item and queues its upsert in one transaction. The upsert carries no `quantity` (the server rejects a
    /// push that names it and fills in its default of 1), so the local row shows 1 until the next pull brings the real
    /// value. The threshold and `auto_add` come from `fields` (PANT-04). `barcode` only for a product a lookup found (PANT-09:
    /// `pantry_item.barcode` has a foreign key to `product`). The caller kicks sync afterwards.
    public func createPantryItem(householdId: UUID, id: UUID, fields: PantryItemFields, barcode: String? = nil, now: Date = Date()) throws {
        let stamp = now.formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
        let threshold: JSONValue = fields.lowThreshold.map { JSONValue.double($0) } ?? .null
        try upsert(
            table: "pantry_item",
            row: [
                "id": .string(id.uuidString.lowercased()), "household_id": .string(householdId.uuidString.lowercased()),
                "name": .string(fields.name.trimmingCharacters(in: .whitespacesAndNewlines)),
                "unit": Self.json(fields.unit), "location_id": Self.json(fields.locationId?.uuidString.lowercased()),
                "added_at": .string(fields.addedAt), "expires_at": Self.json(fields.expiresAt), "note": Self.json(fields.note),
                "category_id": Self.json(fields.categoryId?.uuidString.lowercased()), "low_threshold": threshold,
                "auto_add": .bool(fields.autoAdd), "barcode": Self.json(barcode), "deleted_at": .null,
                "created_at": .string(stamp), "updated_at": .string(stamp), "sync_seq": .int(0),
            ],
            now: now
        )
    }

    /// Writes and queues only `changes` (columns the sheet changed), so an edit of another column on another device is
    /// not overwritten. An empty set writes nothing and returns `false`.
    @discardableResult
    public func updatePantryItem(id: UUID, changes: [String: JSONValue], now: Date = Date()) throws -> Bool {
        guard !changes.isEmpty else { return false }
        try patch(table: "pantry_item", id: id, fields: changes, now: now)
        return true
    }

    /// Minus on a row (DESIGN D1): one unit as `used`, but never more than is left, so 0.5 goes to 0. The quantity is read
    /// and the delta queued in one write, so two quick taps at 1 queue one movement. `false`, nothing written, at 0 or
    /// less. A tap after a household switch throws `notOpen`, touching nothing.
    @discardableResult
    public func consumePantryItem(householdId: UUID, id: UUID, now: Date = Date()) throws -> Bool {
        let pool = try requirePool()
        guard handle?.householdId == householdId else { throw HouseholdDatabaseError.notOpen }
        let rowId = id.uuidString.lowercased()
        return try pool.write { db in
            let quantity = try Double.fetchOne(db, sql: "SELECT quantity FROM pantry_item WHERE id = ?", arguments: [rowId]) ?? 0
            guard quantity > 0 else { return false }
            try Self.applyDelta(db, rowId: rowId, delta: -min(1, quantity), reason: "used", now: now)
            return true
        }
    }

    /// Plus on a row: one unit as `added`.
    public func addPantryItem(householdId: UUID, id: UUID, now: Date = Date()) throws {
        guard handle?.householdId == householdId else { throw HouseholdDatabaseError.notOpen }
        try delta(pantryItemId: id, delta: 1, reason: "added", now: now)
    }

    /// Soft delete. What is left is queued first as a `discarded` movement (none at 0 or less), then the delete, in one
    /// write, so the movement is pushed first and an undone delete (which never gets here) writes nothing. A delete
    /// delayed by an undo window can arrive after a household switch, so it names the household it belongs to and
    /// throws `notOpen`, touching nothing, when another one is open.
    public func deletePantryItem(householdId: UUID, id: UUID, now: Date = Date()) throws {
        try finishPantryItem(householdId: householdId, id: id, reason: "discarded", now: now)
    }

    /// Finishes an item (DESIGN D1 delete, D3 Used and Discard): what is left is queued first as a movement with `reason`
    /// (`used` or `discarded`; none at 0 or less), then the soft delete, in one write. Same household rule as
    /// `deletePantryItem`.
    public func finishPantryItem(householdId: UUID, id: UUID, reason: String, now: Date = Date()) throws {
        let pool = try requirePool()
        guard handle?.householdId == householdId else { throw HouseholdDatabaseError.notOpen }
        let rowId = id.uuidString.lowercased()
        try pool.write { db in
            try Self.requireTable(db, "pantry_item")
            let quantity = try Double.fetchOne(db, sql: "SELECT quantity FROM pantry_item WHERE id = ?", arguments: [rowId]) ?? 0
            if quantity > 0 { try Self.applyDelta(db, rowId: rowId, delta: -quantity, reason: reason, now: now) }
            try Self.update(db, table: "pantry_item", rowId: rowId, values: ["deleted_at": .string(Self.text(now))])
            try Self.queue(db, table: "pantry_item", op: "delete", rowId: rowId, data: nil, now: now)
        }
    }

    private static func json(_ text: String?) -> JSONValue {
        text.map { JSONValue.string($0) } ?? .null
    }
}

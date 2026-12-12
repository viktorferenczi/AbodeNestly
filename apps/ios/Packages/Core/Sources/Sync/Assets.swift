import Foundation
import GRDB

/// A live `asset` row (MAINT-02). Dates are `YYYY-MM-DD` text as stored; money is a `Decimal`.
public struct AssetRow: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var houseId: UUID?
    public var name: String
    public var kind: String?
    public var brand: String?
    public var model: String?
    public var serial: String?
    public var room: String?
    public var purchaseDate: String?
    public var purchasePrice: Decimal?
    public var warrantyUntil: String?
    public var qrCode: String?
    public var notes: String?

    public init(
        id: UUID, name: String, kind: String? = nil, brand: String? = nil, model: String? = nil, serial: String? = nil,
        room: String? = nil, purchaseDate: String? = nil, purchasePrice: Decimal? = nil, warrantyUntil: String? = nil,
        qrCode: String? = nil, notes: String? = nil, houseId: UUID? = nil
    ) {
        self.id = id
        self.houseId = houseId
        self.name = name
        self.kind = kind
        self.brand = brand
        self.model = model
        self.serial = serial
        self.room = room
        self.purchaseDate = purchaseDate
        self.purchasePrice = purchasePrice
        self.warrantyUntil = warrantyUntil
        self.qrCode = qrCode
        self.notes = notes
    }
}

extension HouseholdDatabase {
    /// The household's live assets, by name, re-emitted whenever one changes. Finishes at once when the household is
    /// not open.
    public func observeAssets(householdId: UUID) -> AsyncStream<[AssetRow]> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> [AssetRow] in
            try Row.fetchAll(
                db,
                sql: """
                SELECT id, house_id, name, kind, brand, model, serial, room, purchase_date, purchase_price, warranty_until, qr_code, notes
                FROM asset WHERE household_id = ? AND deleted_at IS NULL ORDER BY name COLLATE NOCASE, id
                """,
                arguments: [key]
            ).compactMap { row -> AssetRow? in
                guard let id = (row["id"] as String?).flatMap({ UUID(uuidString: $0) }), let name = row["name"] as String? else { return nil }
                // TEXT column: the canonical decimal string, whether it was pulled as a number or typed here.
                let price = (row["purchase_price"] as String?).flatMap { ItemPriceText.decimal($0) }
                return AssetRow(
                    id: id, name: name, kind: row["kind"] as String?, brand: row["brand"] as String?, model: row["model"] as String?,
                    serial: row["serial"] as String?, room: row["room"] as String?, purchaseDate: row["purchase_date"] as String?,
                    purchasePrice: price, warrantyUntil: row["warranty_until"] as String?, qrCode: row["qr_code"] as String?,
                    notes: row["notes"] as String?,
                    houseId: (row["house_id"] as String?).flatMap { UUID(uuidString: $0) }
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

extension HouseholdDatabase {
    /// The household's ISO 4217 code, `EUR` (the server's default) until the household row has been pulled.
    public func householdCurrency(householdId: UUID) -> String {
        guard let pool, handle?.householdId == householdId else { return "EUR" }
        let key = householdId.uuidString.lowercased()
        let code: String? = try? pool.read { db in
            try String.fetchOne(db, sql: "SELECT currency FROM household WHERE id = ?", arguments: [key])
        }
        return (code?.isEmpty == false ? code : nil) ?? "EUR"
    }
}

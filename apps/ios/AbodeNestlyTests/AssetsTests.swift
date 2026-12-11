import Contract
import Foundation
import Testing
@testable import Maintenance
@testable import Sync

/// 2027-01-15 08:00 UTC.
private let assetNow = Date(timeIntervalSince1970: 1_800_000_000)
private let usEnglish = Locale(identifier: "en_US")

/// A household database plus an assets model on it, following the local rows.
@MainActor
final class AssetHarness {
    let household = UUID()
    let db: HouseholdDatabase
    let model: AssetsModel
    private let kicks = KickCounter()
    private var follower: Task<Void, Never>?
    private var seededOutbox = 0

    init(makeId: @escaping @MainActor () -> UUID = { UUID() }, seed: (HouseholdDatabase, UUID) async throws -> Void = { _, _ in }) async throws {
        let db = try await openSyncDatabase(household)
        self.db = db
        try await seed(db, household)
        seededOutbox = try await db.outboxForTesting().count
        let kicks = kicks
        model = AssetsModel(householdId: household, database: db, kick: { await kicks.add() }, now: { assetNow }, makeId: makeId)
        let model = model
        follower = Task { await model.start() }
        await settle { model.loaded }
    }

    var kickCount: Int { get async { await kicks.count } }

    func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    /// Outbox rows queued after seeding, for the asset table.
    func outbox() async throws -> [(op: String, rowId: String, data: String)] {
        try await db.outboxForTesting().dropFirst(seededOutbox).filter { $0.table == "asset" }.map { ($0.op, $0.rowId, $0.data) }
    }

    deinit { follower?.cancel() }
}

func assetRow(
    _ id: UUID = UUID(), name: String, room: String? = nil, warranty: String? = nil, extra: [String: JSONValue] = [:]
) -> [String: JSONValue] {
    var row: [String: JSONValue] = [
        "id": .string(id.uuidString.lowercased()), "name": .string(name), "room": room.map { JSONValue.string($0) } ?? .null,
        "warranty_until": warranty.map { JSONValue.string($0) } ?? .null, "deleted_at": .null, "created_at": .string("2026-01-01T00:00:00.000Z"),
    ]
    row.merge(extra) { _, new in new }
    return row
}

private extension Calendar {
    func with(zone: String) -> Calendar {
        var copy = self
        copy.timeZone = TimeZone(identifier: zone)!
        return copy
    }
}

private func day(_ text: String) -> Date { Assets.day(text)! }

@Suite("MAINT-02 asset logic")
struct AssetLogicTests {
    @Test("MAINT-02: a name is required and a price, when given, is a non-negative number")
    func validation() {
        #expect(Assets.problems(AssetForm()) == [.emptyName])
        #expect(Assets.problems(AssetForm(name: "Boiler", price: "1299.90")).isEmpty)
        #expect(Assets.problems(AssetForm(name: "Boiler", price: "1299,90")).isEmpty)
        #expect(Assets.problems(AssetForm(name: "Boiler", price: "abc")) == [.badPrice])
        #expect(Assets.problems(AssetForm(name: "Boiler", price: "-5")) == [.badPrice])
        #expect(AssetProblem.emptyName.message == "Give the asset a name")
        #expect(AssetProblem.badPrice.message == "Use a number for the price")
    }

    @Test("MAINT-02: AC2 every field is written trimmed, dates as UTC days and an empty optional field as null")
    func fields() {
        let form = AssetForm(
            name: " Boiler ", kind: "boiler", brand: "Vaillant", model: "ecoTEC", serial: " SN-1 ", room: "Basement",
            purchaseDate: day("2024-03-12"), price: "1299.90", warrantyUntil: day("2029-03-12"), notes: "Serviced yearly"
        )
        let all = Assets.fields(form)
        #expect(all["name"] == .string("Boiler"))
        #expect(all["serial"] == .string("SN-1"))
        #expect(all["purchase_date"] == .string("2024-03-12"))
        #expect(all["warranty_until"] == .string("2029-03-12"))
        #expect(all["purchase_price"] == .double(1299.9))
        let bare = Assets.fields(AssetForm(name: "Boiler"))
        for key in ["kind", "brand", "model", "serial", "room", "purchase_date", "purchase_price", "warranty_until", "notes", "house_id"] {
            #expect(bare[key] == .null, "\(key)")
        }
    }

    @Test("MAINT-02: the house is written as its lowercase id, or null for none")
    func house() {
        let id = UUID()
        #expect(Assets.fields(AssetForm(name: "Boiler", houseId: id))["house_id"] == .string(id.uuidString.lowercased()))
        #expect(Assets.fields(AssetForm(name: "Boiler"))["house_id"] == .null)
    }

    @Test("MAINT-02: a date toggled on defaults to the device's own calendar day")
    func localToday() {
        var tokyo = Calendar(identifier: .gregorian)
        tokyo.timeZone = TimeZone(identifier: "Asia/Tokyo")!
        // 2027-01-15 20:00 UTC is already 2027-01-16 in Tokyo.
        let late = Date(timeIntervalSince1970: 1_800_000_000 + 12 * 3600)
        #expect(Assets.dayText(Assets.localToday(now: late, calendar: tokyo)) == "2027-01-16")
        #expect(Assets.dayText(Assets.localToday(now: late, calendar: Calendar(identifier: .gregorian).with(zone: "UTC"))) == "2027-01-15")
    }

    @Test("MAINT-02: days round-trip in UTC and a day that does not exist is refused")
    func days() {
        #expect(Assets.dayText(day("2027-02-28")) == "2027-02-28")
        #expect(Assets.day("2027-02-30") == nil)
        #expect(Assets.day("2027-2-3") == nil)
        #expect(Assets.day("soon") == nil)
    }

    @Test("MAINT-02: AC3 the warranty caption is warn within 30 days, danger once ended, and always says when")
    func warranty() {
        let cases: [(String?, WarrantyStatus)] = [
            (nil, .none),
            ("2027-01-14", .expired("Warranty ended Jan 14, 2027")),
            ("2027-01-15", .expiring("Warranty ends Jan 15, 2027")),
            ("2027-02-14", .expiring("Warranty ends Feb 14, 2027")),
            ("2027-02-15", .active("Warranty until Feb 15, 2027")),
            ("not a date", .none),
        ]
        for (until, expected) in cases {
            #expect(Assets.warranty(until: until, now: assetNow, locale: usEnglish) == expected, "\(until ?? "nil")")
        }
    }

    @Test("MAINT-02: assets are grouped by room A to Z, the room-less last, each room by name")
    func grouping() {
        func asset(_ name: String, _ room: String?) -> AssetRow { AssetRow(id: UUID(), name: name, room: room) }
        let groups = Assets.groups([
            asset("Washer", "Utility"), asset("Boiler", "basement"), asset("Roof", nil), asset("Dryer", "Utility"), asset("Fridge", "  "),
        ])
        #expect(groups.map(\.room) == ["basement", "Utility", "No room"])
        #expect(groups[1].rows.map(\.name) == ["Dryer", "Washer"])
        #expect(groups[2].rows.map(\.name) == ["Fridge", "Roof"])
    }

    @Test("MAINT-02: the subtitle is the kind then brand and model, whichever are set")
    func subtitle() {
        #expect(Assets.subtitle(AssetRow(id: UUID(), name: "B", kind: "Boiler", brand: "Vaillant", model: "ecoTEC")) == "Boiler · Vaillant ecoTEC")
        #expect(Assets.subtitle(AssetRow(id: UUID(), name: "B", brand: "Vaillant")) == "Vaillant")
        #expect(Assets.subtitle(AssetRow(id: UUID(), name: "B")) == nil)
    }
}

@MainActor
@Suite("MAINT-02 asset model", .serialized)
struct AssetModelTests {
    private let full = AssetForm(
        name: "Boiler", kind: "boiler", brand: "Vaillant", model: "ecoTEC", serial: "SN-1", room: "Basement",
        purchaseDate: day("2024-03-12"), price: "1299.90", warrantyUntil: day("2029-03-12"), notes: "Serviced yearly"
    )

    @Test("MAINT-02: AC2 a new asset keeps every field when reopened and queues exactly one upsert")
    func create() async throws {
        let id = UUID()
        let h = try await AssetHarness(makeId: { id })
        #expect(await h.model.save(id: nil, form: full))
        await h.settle { h.model.assets.count == 1 }
        #expect(h.model.assets == [
            AssetRow(
                id: id, name: "Boiler", kind: "boiler", brand: "Vaillant", model: "ecoTEC", serial: "SN-1", room: "Basement",
                purchaseDate: "2024-03-12", purchasePrice: Decimal(string: "1299.9"), warrantyUntil: "2029-03-12", qrCode: nil,
                notes: "Serviced yearly"
            )
        ])
        // Reopened, the price reads back in its canonical digits.
        var expected = full
        expected.price = "1299.9"
        let reopened = try #require(h.model.asset(id))
        #expect(AssetForm(reopened) == expected)
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.op == "upsert")
        #expect(queued.first?.rowId == id.uuidString.lowercased())
        #expect(await h.kickCount == 1)
    }

    @Test("MAINT-02: AC5 offline, an edit of the serial is kept locally and queues exactly one upsert; no file is touched")
    func editSerialQueues() async throws {
        let id = UUID()
        let h = try await AssetHarness(seed: { db, _ in
            try await db.upsert(table: "asset", row: assetRow(id, name: "Boiler", extra: ["serial": .string("OLD")]))
        })
        await h.settle { h.model.assets.count == 1 }
        var form = AssetForm(try #require(h.model.asset(id)))
        form.serial = "NEW-123"
        #expect(await h.model.save(id: id, form: form))
        await h.settle { h.model.assets.first?.serial == "NEW-123" }
        #expect(h.model.assets.first?.serial == "NEW-123")
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.rowId == id.uuidString.lowercased())
        #expect(queued.first?.data.contains(#""serial":"NEW-123""#) == true)
        // The upload queue is the attachment control's (CORE-11); an asset edit never writes to it.
        #expect(try await h.db.outboxForTesting().allSatisfy { $0.table == "asset" })
    }

    @Test("MAINT-02: the house of an asset is saved and read back")
    func houseRoundTrip() async throws {
        let houseId = UUID()
        let id = UUID()
        let h = try await AssetHarness(makeId: { id })
        var form = AssetForm(name: "Boiler")
        form.houseId = houseId
        #expect(await h.model.save(id: nil, form: form))
        await h.settle { h.model.assets.count == 1 }
        #expect(h.model.assets.first?.houseId == houseId)
    }

    @Test("MAINT-02: a form with a problem writes nothing")
    func invalid() async throws {
        let h = try await AssetHarness()
        #expect(await h.model.save(id: nil, form: AssetForm(name: " ")) == false)
        #expect(await h.model.save(id: nil, form: AssetForm(name: "Boiler", price: "lots")) == false)
        #expect(try await h.outbox().isEmpty)
    }

    @Test("MAINT-02: a pulled price that arrived as a number reads back exactly")
    func pulledPrice() async throws {
        let h = try await AssetHarness(seed: { db, _ in
            try await db.upsert(table: "asset", row: assetRow(name: "Roof", extra: ["purchase_price": .double(24500.5)]))
        })
        await h.settle { h.model.assets.count == 1 }
        #expect(h.model.assets.first?.purchasePrice == Decimal(string: "24500.5"))
    }

    @Test("MAINT-02: the model's warranty line follows its clock")
    func modelWarranty() async throws {
        let h = try await AssetHarness(seed: { db, _ in
            try await db.upsert(table: "asset", row: assetRow(name: "Boiler", warranty: "2027-02-01"))
        })
        await h.settle { h.model.assets.count == 1 }
        let row = try #require(h.model.assets.first)
        guard case .expiring = h.model.warranty(row) else {
            Issue.record("expected expiring, got \(h.model.warranty(row))")
            return
        }
    }
}

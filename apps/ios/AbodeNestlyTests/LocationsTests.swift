import Contract
import Foundation
import Testing
@testable import Pantry
@testable import Sync

private let fixedNow = Date(timeIntervalSince1970: 1_800_000_000)

func locationRow(_ id: UUID = UUID(), name: String, kind: String = "other") -> [String: JSONValue] {
    ["id": .string(id.uuidString.lowercased()), "name": .string(name), "kind": .string(kind)]
}

/// What CORE-02-db seeds for every household, as a pull would deliver it.
func seedDefaultLocations(_ db: HouseholdDatabase, _ household: UUID) async throws {
    try await db.upsert(table: "location", row: locationRow(name: "Fridge", kind: "fridge"))
    try await db.upsert(table: "location", row: locationRow(name: "Freezer", kind: "freezer"))
    try await db.upsert(table: "location", row: locationRow(name: "Pantry", kind: "pantry"))
}

/// A household database plus a settings model and an items model on it, following the local rows (PANT-02 shares it).
@MainActor
final class LocationsHarness {
    let household = UUID()
    let db: HouseholdDatabase
    let model: PantrySettingsModel
    let items: PantryItemsModel
    private let kicks = KickCounter()
    private var follower: Task<Void, Never>?
    private var itemsFollower: Task<Void, Never>?
    private var seededOutbox = 0

    init(
        makeId: @escaping @MainActor () -> UUID = { UUID() }, undoWindow: Duration = .seconds(30),
        searchDebounce: Duration = .milliseconds(150),
        seed: (HouseholdDatabase, UUID) async throws -> Void = { _, _ in },
        writeConversion: (@Sendable (String, String, Double) async -> Bool)? = nil
    ) async throws {
        let db = try await openSyncDatabase(household)
        self.db = db
        try await seed(db, household)
        seededOutbox = try await db.outboxForTesting().count
        let kicks = kicks
        model = PantrySettingsModel(householdId: household, database: db, kick: { await kicks.add() }, now: { fixedNow }, makeId: makeId,
            writeConversion: writeConversion
        )
        let model = model
        items = PantryItemsModel(
            householdId: household, database: db, locations: model, kick: { await kicks.add() }, now: { fixedNow }, makeId: makeId,
            undoWindow: undoWindow, searchDebounce: searchDebounce
        )
        let items = items
        follower = Task { await model.start() }
        itemsFollower = Task { await items.start() }
        await settle { model.loaded && items.isReady }
    }

    var kickCount: Int { get async { await kicks.count } }

    func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    /// Outbox rows queued after seeding, for one table.
    func outbox(_ table: String = "location") async throws -> [(op: String, rowId: String, data: String)] {
        try await db.outboxForTesting().dropFirst(seededOutbox).filter { $0.table == table }.map { ($0.op, $0.rowId, $0.data) }
    }

    deinit {
        follower?.cancel()
        itemsFollower?.cancel()
    }
}

@Suite("PANT-01 locations logic")
struct LocationsLogicTests {
    private func row(_ name: String, _ kind: LocationKind, id: UUID = UUID()) -> LocationRow {
        LocationRow(id: id, name: name, kind: kind)
    }

    @Test("PANT-01: defaults come first in kind order, then custom places by name ignoring case")
    func sorting() {
        let sorted = Locations.sorted([
            row("zoo shelf", .other), row("Pantry", .pantry), row("Garage", .other), row("Fridge", .fridge),
            row("Freezer", .freezer), row("attic", .other),
        ])
        #expect(sorted.map(\.name) == ["Fridge", "Freezer", "Pantry", "attic", "Garage", "zoo shelf"])
    }

    @Test("PANT-01: the id breaks a tie between equal names so the order never flickers")
    func sortingTies() {
        let a = UUID(uuidString: "00000000-0000-0000-0000-000000000001")!, b = UUID(uuidString: "00000000-0000-0000-0000-000000000002")!
        let sorted = Locations.sorted([row("shelf", .other, id: b), row("Shelf", .other, id: a)])
        #expect(sorted.map(\.id) == [a, b])
    }

    @Test("PANT-01: defaults-only holds for the three seeded places and ends with the first custom one")
    func defaultsOnly() {
        let defaults = [row("Fridge", .fridge), row("Freezer", .freezer), row("Pantry", .pantry)]
        #expect(Locations.isDefaultsOnly(defaults))
        #expect(Locations.isDefaultsOnly(Array(defaults.prefix(2))))
        #expect(!Locations.isDefaultsOnly(defaults + [row("Garage shelf", .other)]))
    }

    @Test("PANT-01: names validate trimmed and case-insensitive, and keep their own name on rename")
    func validation() {
        let fridge = row("Fridge", .fridge)
        #expect(Locations.validate(name: "", existing: []) == .empty)
        #expect(Locations.validate(name: "  \n", existing: []) == .empty)
        #expect(Locations.validate(name: " fridge ", existing: [fridge]) == .duplicate("Fridge"))
        #expect(Locations.validate(name: "fridge", existing: [fridge], exceptId: fridge.id) == nil)
        #expect(Locations.validate(name: "Garage", existing: [fridge]) == nil)
        #expect(LocationNameProblem.empty.message == "Enter a name")
        #expect(LocationNameProblem.duplicate("Fridge").message == "You already have a location called Fridge")
    }

    @Test("PANT-01: the kind icon is redundant only when the name equals the kind label, ignoring case and spaces")
    func kindRedundancy() {
        #expect(Locations.kindIsRedundant(row("Fridge", .fridge)))
        #expect(Locations.kindIsRedundant(row("  freezer ", .freezer)))
        #expect(!Locations.kindIsRedundant(row("Wine fridge", .fridge)))
        #expect(!Locations.kindIsRedundant(row("Fridge", .pantry)))
        #expect(Locations.kindIsRedundant(row("other", .other)))
    }

    @Test("PANT-01: the items label shows only when something is in the place")
    func itemsLabel() {
        #expect(Locations.itemsLabel(0) == nil)
        #expect(Locations.itemsLabel(1) == "1 item")
        #expect(Locations.itemsLabel(12) == "12 items")
    }

    private struct Item: LocationScoped, Equatable {
        var name: String
        var locationId: UUID?
    }

    @Test("PANT-01: itemsIn filters by place and nil means All")
    func itemsIn() {
        let fridge = UUID(), shelf = UUID()
        let items = [Item(name: "Milk", locationId: fridge), Item(name: "Rice", locationId: shelf), Item(name: "Loose", locationId: nil)]
        #expect(Locations.itemsIn(items, locationId: nil).count == 3)
        #expect(Locations.itemsIn(items, locationId: fridge).map(\.name) == ["Milk"])
        #expect(Locations.itemsIn(items, locationId: UUID()).isEmpty)
    }

    @Test("PANT-01: a stored selection that names no live place falls back to All")
    func selection() {
        let fridge = row("Fridge", .fridge)
        #expect(Locations.selection(fridge.id.uuidString, in: [fridge]) == fridge.id)
        #expect(Locations.selection(UUID().uuidString, in: [fridge]) == nil)
        #expect(Locations.selection("", in: [fridge]) == nil)
        #expect(Locations.selection("nonsense", in: [fridge]) == nil)
    }
}

@MainActor
@Suite("PANT-01 locations model", .serialized)
struct LocationsModelTests {
    @Test("PANT-01: AC4 create trims the name, stores one row with its kind and queues exactly one upsert")
    func create() async throws {
        let id = UUID()
        let h = try await LocationsHarness(makeId: { id }, seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        #expect(await h.model.create(name: "  Garage shelf ", kind: .other) == id)
        await h.settle { h.model.rows.count == 4 }
        #expect(h.model.rows.map(\.name) == ["Fridge", "Freezer", "Pantry", "Garage shelf"])
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.op == "upsert")
        #expect(queued.first?.rowId == id.uuidString.lowercased())
        #expect(queued.first?.data.contains(#""name":"Garage shelf""#) == true)
        #expect(queued.first?.data.contains(#""kind":"other""#) == true)
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-01: empty and duplicate names write nothing")
    func invalid() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        #expect(await h.model.create(name: "  ", kind: .other) == nil)
        #expect(await h.model.create(name: "FRIDGE", kind: .fridge) == nil)
        #expect(try await h.outbox().isEmpty)
        #expect(await h.kickCount == 0)
    }

    @Test("PANT-01: AC3 rename queues the name only and the row reads back renamed")
    func rename() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        let fridge = try #require(h.model.rows.first)
        #expect(await h.model.rename(id: fridge.id, name: " Big fridge "))
        await h.settle { h.model.rows.first?.name == "Big fridge" }
        #expect(h.model.rows.first?.name == "Big fridge")
        #expect(h.model.rows.first?.kind == .fridge)
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.data == #"{"name":"Big fridge"}"#)
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-01: a rename to the same name, or to another place's name, writes nothing")
    func renameUnchanged() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        let fridge = try #require(h.model.rows.first)
        #expect(await h.model.rename(id: fridge.id, name: "Fridge"))
        #expect(await h.model.rename(id: fridge.id, name: "  Fridge  "))
        #expect(await h.model.rename(id: fridge.id, name: "freezer") == false)
        #expect(await h.model.rename(id: fridge.id, name: " ") == false)
        #expect(try await h.outbox().isEmpty)
        #expect(await h.kickCount == 0)
    }

    @Test("PANT-01: a second create while one is running writes once")
    func doubleTap() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        async let first = h.model.create(name: "Garage shelf", kind: .other)
        async let second = h.model.create(name: "Garage shelf", kind: .other)
        let ids = await [first, second]
        #expect(ids.compactMap { $0 }.count == 1)
        #expect(try await h.outbox().count == 1)
    }

    @Test("PANT-01: two start calls share one observation, which outlives the first caller")
    func sharedObservation() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        let model = PantrySettingsModel(householdId: h.household, database: h.db, kick: {})
        let first = Task { await model.start() }
        let second = Task { await model.start() }
        await h.settle { model.rows.count == 3 }
        #expect(model.observationsStarted == 1)

        // The first caller going away leaves the shared observation running for the second.
        first.cancel()
        await first.value
        try await h.db.upsert(table: "location", row: locationRow(name: "Garage shelf"))
        await h.settle { model.rows.count == 4 }
        #expect(model.rows.count == 4)
        #expect(model.observationsStarted == 1)

        // Once every caller is gone, a later start follows the rows again.
        second.cancel()
        await second.value
        let third = Task { await model.start() }
        await h.settle { model.observationsStarted == 2 }
        #expect(model.observationsStarted == 2)
        third.cancel()
        await third.value
    }

    @Test("PANT-01: a deleted location is not listed and a row without a kind reads as other")
    func observe() async throws {
        let gone = UUID()
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "location", row: ["id": .string(UUID().uuidString.lowercased()), "name": .string("Old place")])
            try await db.upsert(table: "location", row: locationRow(gone, name: "Gone"))
            try await db.remove(table: "location", id: gone)
        })
        await h.settle { h.model.rows.count == 1 }
        #expect(h.model.rows.map(\.name) == ["Old place"])
        #expect(h.model.rows.first?.kind == .other)
        #expect(h.model.rows.first?.items == 0)
    }
}

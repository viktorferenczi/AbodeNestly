import Contract
import Foundation
import Testing
@testable import Maintenance
@testable import Sync

private let fixedNow = Date(timeIntervalSince1970: 1_800_000_000)

/// A household database plus a house model on it, following the local rows.
@MainActor
final class HouseHarness {
    let household = UUID()
    let db: HouseholdDatabase
    let model: HouseModel
    private let kicks = KickCounter()
    private var follower: Task<Void, Never>?
    private var seededOutbox = 0

    init(makeId: @escaping @MainActor () -> UUID = { UUID() }, seed: (HouseholdDatabase, UUID) async throws -> Void = { _, _ in }) async throws {
        let db = try await openSyncDatabase(household)
        self.db = db
        try await seed(db, household)
        seededOutbox = try await db.outboxForTesting().count
        let kicks = kicks
        model = HouseModel(householdId: household, database: db, kick: { await kicks.add() }, now: { fixedNow }, makeId: makeId)
        let model = model
        follower = Task { await model.start() }
        await settle { model.loaded }
    }

    var kickCount: Int { get async { await kicks.count } }

    func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    /// Outbox rows queued after seeding, for the house table.
    func outbox() async throws -> [(op: String, rowId: String, data: String)] {
        try await db.outboxForTesting().dropFirst(seededOutbox).filter { $0.table == "house" }.map { ($0.op, $0.rowId, $0.data) }
    }

    deinit { follower?.cancel() }
}

func houseRow(_ id: UUID = UUID(), name: String, created: String = "2026-01-01T00:00:00.000Z") -> [String: JSONValue] {
    [
        "id": .string(id.uuidString.lowercased()), "name": .string(name), "address": .null, "build_year": .null, "notes": .null,
        "deleted_at": .null, "created_at": .string(created),
    ]
}

@Suite("MAINT-01 house logic")
struct HouseLogicTests {
    @Test("MAINT-01: a name is required and a build year, when given, is four digits")
    func validation() {
        #expect(Houses.problems(HouseForm()) == [.emptyName])
        #expect(Houses.problems(HouseForm(name: "Home", buildYear: "1987")).isEmpty)
        #expect(Houses.problems(HouseForm(name: "Home", buildYear: "87")) == [.badYear])
        #expect(Houses.problems(HouseForm(name: "Home", buildYear: "0999")) == [.badYear])
        #expect(Houses.problems(HouseForm(name: "Home", buildYear: "19a7")) == [.badYear])
        #expect(HouseProblem.emptyName.message == "Give the house a name")
        #expect(HouseProblem.badYear.message == "Use a four-digit year")
    }

    @Test("MAINT-01: the four fields trim, and an empty optional field becomes null")
    func fields() {
        let all = Houses.fields(HouseForm(name: " Home ", address: " 1 Main St ", buildYear: "1987", notes: "Roof 2015"))
        #expect(all == ["name": .string("Home"), "address": .string("1 Main St"), "build_year": .int(1987), "notes": .string("Roof 2015")])
        let bare = Houses.fields(HouseForm(name: "Home"))
        #expect(bare["address"] == .null && bare["build_year"] == .null && bare["notes"] == .null)
    }
}

@MainActor
@Suite("MAINT-01 house model", .serialized)
struct HouseModelTests {
    @Test("MAINT-01: AC2 a new house keeps every field and queues exactly one upsert")
    func create() async throws {
        let id = UUID()
        let h = try await HouseHarness(makeId: { id })
        #expect(await h.model.save(id: nil, form: HouseForm(name: "Home", address: "1 Main St", buildYear: "1987", notes: "Roof 2015")))
        await h.settle { h.model.houses.count == 1 }
        #expect(h.model.houses == [HouseRow(id: id, name: "Home", address: "1 Main St", buildYear: 1987, notes: "Roof 2015")])
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.op == "upsert")
        #expect(queued.first?.rowId == id.uuidString.lowercased())
        #expect(queued.first?.data.contains(#""build_year":1987"#) == true)
        #expect(await h.kickCount == 1)
    }

    @Test("MAINT-01: AC4 offline, an edit of the name is kept locally and queues exactly one upsert of the four fields")
    func editQueues() async throws {
        let id = UUID()
        let h = try await HouseHarness(seed: { db, _ in try await db.upsert(table: "house", row: houseRow(id, name: "Old")) })
        await h.settle { h.model.houses.count == 1 }
        #expect(await h.model.save(id: id, form: HouseForm(name: "New name")))
        await h.settle { h.model.houses.first?.name == "New name" }
        #expect(h.model.houses.map(\.name) == ["New name"])
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.rowId == id.uuidString.lowercased())
        #expect(queued.first?.data.contains(#""name":"New name""#) == true)
    }

    @Test("MAINT-01: a form with a problem writes nothing")
    func invalid() async throws {
        let h = try await HouseHarness()
        #expect(await h.model.save(id: nil, form: HouseForm(name: "  ")) == false)
        #expect(await h.model.save(id: nil, form: HouseForm(name: "Home", buildYear: "87")) == false)
        #expect(try await h.outbox().isEmpty)
    }

    @Test("MAINT-01: AC3 two houses are listed oldest first")
    func twoHouses() async throws {
        let h = try await HouseHarness(seed: { db, _ in
            try await db.upsert(table: "house", row: houseRow(name: "Cabin", created: "2026-02-01T00:00:00.000Z"))
            try await db.upsert(table: "house", row: houseRow(name: "Main house"))
        })
        await h.settle { h.model.houses.count == 2 }
        #expect(h.model.houses.map(\.name) == ["Main house", "Cabin"])
    }
}

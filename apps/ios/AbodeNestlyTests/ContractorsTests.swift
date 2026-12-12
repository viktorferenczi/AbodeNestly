import Contract
import Foundation
import Testing
@testable import Maintenance
@testable import Sync

/// A household database plus a contractors model on it, following the local rows.
@MainActor
final class ContractorHarness {
    let household = UUID()
    let db: HouseholdDatabase
    let model: ContractorsModel
    private let kicks = KickCounter()
    private var follower: Task<Void, Never>?
    private var seededOutbox = 0

    init(makeId: @escaping @MainActor () -> UUID = { UUID() }, seed: (HouseholdDatabase, UUID) async throws -> Void = { _, _ in }) async throws {
        let db = try await openSyncDatabase(household)
        self.db = db
        try await seed(db, household)
        seededOutbox = try await db.outboxForTesting().count
        let kicks = kicks
        model = ContractorsModel(
            householdId: household, database: db, kick: { await kicks.add() }, now: { Date(timeIntervalSince1970: 1_800_000_000) }, makeId: makeId
        )
        let model = model
        follower = Task { await model.start() }
        await settle { model.loaded }
    }

    var kickCount: Int { get async { await kicks.count } }

    func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    /// Outbox rows queued after seeding, for the contractor table.
    func outbox() async throws -> [(op: String, rowId: String, data: String)] {
        try await db.outboxForTesting().dropFirst(seededOutbox).filter { $0.table == "contractor" }.map { ($0.op, $0.rowId, $0.data) }
    }

    deinit { follower?.cancel() }
}

func contractorRow(_ id: UUID = UUID(), name: String, trade: String? = nil, phone: String? = nil, email: String? = nil, notes: String? = nil) -> [String: JSONValue] {
    func value(_ text: String?) -> JSONValue { text.map { JSONValue.string($0) } ?? .null }
    return [
        "id": .string(id.uuidString.lowercased()), "name": .string(name), "trade": value(trade), "phone": value(phone),
        "email": value(email), "notes": value(notes), "deleted_at": .null, "created_at": .string("2026-01-01T00:00:00.000Z"),
    ]
}

@Suite("MAINT-09 contractor logic")
struct ContractorLogicTests {
    @Test("MAINT-09: a name is required and an email, when given, must look like one")
    func validation() {
        #expect(Contractors.problems(ContractorForm()) == [.emptyName])
        #expect(Contractors.problems(ContractorForm(name: "Joe")).isEmpty)
        #expect(Contractors.problems(ContractorForm(name: "Joe", email: "joe@example.com")).isEmpty)
        for bad in ["joe", "joe@", "@example.com", "a@b@c", "jo e@example.com"] {
            #expect(Contractors.problems(ContractorForm(name: "Joe", email: bad)) == [.badEmail], "\(bad)")
        }
        #expect(ContractorProblem.emptyName.message == "Give the contractor a name")
    }

    @Test("MAINT-09: the five fields trim and an empty optional field becomes null")
    func fields() {
        let all = Contractors.fields(ContractorForm(name: " Joe ", trade: " Plumber ", phone: " +36 1 234 ", email: " joe@example.com ", notes: " Fast "))
        #expect(all == [
            "name": .string("Joe"), "trade": .string("Plumber"), "phone": .string("+36 1 234"), "email": .string("joe@example.com"),
            "notes": .string("Fast"),
        ])
        let bare = Contractors.fields(ContractorForm(name: "Joe"))
        #expect(bare["trade"] == .null && bare["phone"] == .null && bare["email"] == .null && bare["notes"] == .null)
    }

    @Test("MAINT-09: AC2 a phone becomes a tel: link of digits, keeping a leading plus")
    func dial() {
        #expect(Contractors.dialURL("+36 1 234-5678")?.absoluteString == "tel:+3612345678")
        #expect(Contractors.dialURL("(555) 010 2030")?.absoluteString == "tel:5550102030")
        #expect(Contractors.dialURL("call me") == nil)
        #expect(Contractors.dialURL(nil) == nil)
    }

    @Test("MAINT-09: AC3 an email becomes a mailto: link")
    func mail() {
        #expect(Contractors.mailURL(" joe@example.com ")?.absoluteString == "mailto:joe@example.com")
        #expect(Contractors.mailURL("nope") == nil)
        #expect(Contractors.mailURL(nil) == nil)
    }
}

@MainActor
@Suite("MAINT-09 contractor model", .serialized)
struct ContractorModelTests {
    @Test("MAINT-09: AC1 and AC4 offline, a new contractor keeps its fields and queues exactly one upsert")
    func createOffline() async throws {
        let id = UUID()
        let h = try await ContractorHarness(makeId: { id })
        #expect(await h.model.save(id: nil, form: ContractorForm(name: "Joe", trade: "Plumber", phone: "555 0100", email: "joe@example.com", notes: "Fast")))
        await h.settle { h.model.contractors.count == 1 }
        #expect(h.model.contractors == [ContractorRow(id: id, name: "Joe", trade: "Plumber", phone: "555 0100", email: "joe@example.com", notes: "Fast")])
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.op == "upsert")
        #expect(queued.first?.rowId == id.uuidString.lowercased())
        #expect(queued.first?.data.contains(#""trade":"Plumber""#) == true)
        #expect(await h.kickCount == 1)
    }

    @Test("MAINT-09: an edit queues one patch and a form with a problem writes nothing")
    func editAndInvalid() async throws {
        let id = UUID()
        let h = try await ContractorHarness(seed: { db, _ in try await db.upsert(table: "contractor", row: contractorRow(id, name: "Old")) })
        await h.settle { h.model.contractors.count == 1 }
        #expect(await h.model.save(id: nil, form: ContractorForm(name: " ")) == false)
        #expect(await h.model.save(id: id, form: ContractorForm(name: "Joe", email: "bad")) == false)
        #expect(try await h.outbox().isEmpty)
        #expect(await h.model.save(id: id, form: ContractorForm(name: "Joe")))
        await h.settle { h.model.contractors.first?.name == "Joe" }
        #expect(try await h.outbox().count == 1)
    }

    @Test("MAINT-09: contractors are listed by name, case-insensitively")
    func ordering() async throws {
        let h = try await ContractorHarness(seed: { db, _ in
            try await db.upsert(table: "contractor", row: contractorRow(name: "zed"))
            try await db.upsert(table: "contractor", row: contractorRow(name: "Anna"))
            try await db.upsert(table: "contractor", row: contractorRow(name: "bob"))
        })
        await h.settle { h.model.contractors.count == 3 }
        #expect(h.model.contractors.map(\.name) == ["Anna", "bob", "zed"])
    }
}

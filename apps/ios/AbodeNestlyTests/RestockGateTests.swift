import Contract
import Foundation
import Testing
@testable import Shopping
@testable import Sync

private func seedLine(
    _ db: HouseholdDatabase, list: UUID, pantryItem: UUID?, name: String, quantity: Double?, source: String
) async throws {
    var row: [String: JSONValue] = [
        "id": .string(UUID().uuidString.lowercased()), "list_id": .string(list.uuidString.lowercased()), "name": .string(name),
        "checked": .bool(false), "deleted_at": .null, "created_at": .string("2026-11-01T10:00:00.000Z"), "source": .string(source),
        "quantity": quantity.map { JSONValue.double($0) } ?? .null,
    ]
    if let pantryItem { row["pantry_item_id"] = .string(pantryItem.uuidString.lowercased()) }
    try await db.upsert(table: "list_item", row: row)
}

/// X2: "Restock pantry?" is offered, and a movement written, only while the pantry module is on and the line came from the pantry.
@MainActor
@Suite("X2 restock only when pantry is on", .serialized)
struct RestockGateTests {
    private func harness(pantryOn: Bool, source: String = "pantry", quantity: Double? = 2) async throws -> (DetailHarness, UUID) {
        let pantry = UUID()
        let h = try await DetailHarness(seed: { db, list in
            try await db.upsert(table: "pantry_item", row: pantryRow(pantry, name: "Eggs", quantity: 3))
            try await seedLine(db, list: list, pantryItem: pantry, name: "Eggs", quantity: quantity, source: source)
        }, undoWindow: .seconds(30))
        h.model.pantryOn = pantryOn
        await h.settle { h.model.unchecked.count == 1 }
        return (h, pantry)
    }

    private func movements(_ h: DetailHarness) async throws -> Int {
        try await h.db.outboxForTesting().filter { $0.table == "pantry_item" && $0.op == "delta" }.count
    }

    @Test("X2: AC1 shopping and pantry on, a pantry source: the prompt appears and Yes queues the list quantity, or 1")
    func offered() async throws {
        let (h, pantry) = try await harness(pantryOn: true, quantity: 2)
        h.model.check(try #require(h.model.unchecked.first))
        #expect(h.model.restockPrompt?.name == "Eggs")
        await h.model.answerRestock(yes: true).value
        #expect(try await movements(h) == 1)
        #expect(try await h.db.pantryQuantityForTesting(id: pantry) == 5)
        #expect(HouseholdDatabase.restockDelta(nil) == 1)
    }

    @Test("X2: AC2 only shopping on: checking a line off shows no prompt")
    func shoppingOnly() async throws {
        let (h, _) = try await harness(pantryOn: false)
        h.model.check(try #require(h.model.unchecked.first))
        #expect(h.model.restockPrompt == nil)
    }

    @Test("X2: AC3 pantry off with the pantry-sourced row still local: no prompt, and answering Yes queues no movement")
    func pantryOff() async throws {
        let (h, pantry) = try await harness(pantryOn: false)
        h.model.check(try #require(h.model.unchecked.first))
        await h.model.answerRestock(yes: true).value
        #expect(try await movements(h) == 0)
        #expect(try await h.db.pantryQuantityForTesting(id: pantry) == 3)
    }

    @Test("X2: AC3 the module switched off while the prompt is open: Yes writes nothing")
    func switchedOffWhileOpen() async throws {
        let (h, pantry) = try await harness(pantryOn: true)
        h.model.check(try #require(h.model.unchecked.first))
        #expect(h.model.restockPrompt != nil)
        h.model.pantryOn = false
        await h.model.answerRestock(yes: true).value
        #expect(try await movements(h) == 0)
        #expect(try await h.db.pantryQuantityForTesting(id: pantry) == 3)
    }

    @Test("X2: AC4 a manual line with both modules on: no prompt, no movement")
    func manualSource() async throws {
        let (h, _) = try await harness(pantryOn: true, source: "manual")
        h.model.check(try #require(h.model.unchecked.first))
        #expect(h.model.restockPrompt == nil)
        #expect(try await movements(h) == 0)
    }
}

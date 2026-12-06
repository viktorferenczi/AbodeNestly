import Contract
import Foundation
import Testing
@testable import Shopping
@testable import Sync

private func seedPantryLine(
    _ db: HouseholdDatabase, list: UUID, pantryItem: UUID, name: String, quantity: Double?, source: String = "pantry"
) async throws {
    try await db.upsert(table: "list_item", row: [
        "id": .string(UUID().uuidString.lowercased()), "list_id": .string(list.uuidString.lowercased()), "name": .string(name),
        "checked": .bool(false), "deleted_at": .null, "created_at": .string("2026-11-01T10:00:00.000Z"), "source": .string(source),
        "pantry_item_id": .string(pantryItem.uuidString.lowercased()), "quantity": quantity.map { JSONValue.double($0) } ?? .null,
    ])
}

@MainActor
@Suite("PANT-15 restock from a checked-off list item", .serialized)
struct RestockTests {
    private func harness(quantity: Double?, stock: Double = 3, deleted: Bool = false) async throws -> (DetailHarness, UUID) {
        let pantry = UUID()
        let h = try await DetailHarness(seed: { db, list in
            var row = pantryRow(pantry, name: "Eggs", quantity: stock)
            if deleted { row["deleted_at"] = .string("2026-11-02T10:00:00.000Z") }
            try await db.upsert(table: "pantry_item", row: row)
            try await seedPantryLine(db, list: list, pantryItem: pantry, name: "Eggs", quantity: quantity)
        }, undoWindow: .seconds(30))
        h.model.pantryOn = true
        await h.settle { h.model.unchecked.count == 1 }
        return (h, pantry)
    }

    private func restocked(_ h: DetailHarness) async throws -> [(id: String, table: String, op: String, rowId: String, data: String)] {
        try await h.db.outboxForTesting().filter { $0.table == "pantry_item" && $0.op == "delta" }
    }

    @Test("PANT-15: the delta is the list quantity, or 1 when it is empty")
    func deltaRule() {
        #expect(HouseholdDatabase.restockDelta(2) == 2)
        #expect(HouseholdDatabase.restockDelta(nil) == 1)
        #expect(HouseholdDatabase.restockDelta(0) == 1)
    }

    @Test("PANT-15: AC1 Yes queues a restocked delta of the list quantity and moves the local quantity")
    func yes() async throws {
        let (h, pantry) = try await harness(quantity: 2)
        h.model.check(try #require(h.model.unchecked.first))
        await h.model.answerRestock(yes: true).value
        let out = try await restocked(h)
        #expect(out.count == 1 && out[0].rowId == pantry.uuidString.lowercased())
        #expect(out[0].data.contains("\"restocked\"") && out[0].data.contains("2"))
        #expect(try await h.db.pantryQuantityForTesting(id: pantry) == 5)
        #expect(await h.kickCount >= 1)
    }

    @Test("PANT-15: AC2 an empty quantity restocks 1; AC4 it works offline, nothing but the local database is touched")
    func emptyAndOffline() async throws {
        let (h, pantry) = try await harness(quantity: nil)
        h.model.check(try #require(h.model.unchecked.first))
        await h.model.answerRestock(yes: true).value
        #expect(try await h.db.pantryQuantityForTesting(id: pantry) == 4)
        #expect(try await restocked(h).count == 1)
    }

    @Test("PANT-15: AC3 No queues no movement")
    func no() async throws {
        let (h, pantry) = try await harness(quantity: 2)
        h.model.check(try #require(h.model.unchecked.first))
        h.model.answerRestock(yes: false)
        #expect(try await restocked(h).isEmpty)
        #expect(try await h.db.pantryQuantityForTesting(id: pantry) == 3)
    }

    @Test("PANT-15: a deleted pantry item is not restocked")
    func deletedItem() async throws {
        let (h, _) = try await harness(quantity: 2, deleted: true)
        h.model.check(try #require(h.model.unchecked.first))
        await h.model.answerRestock(yes: true).value
        #expect(try await restocked(h).isEmpty)
    }
}

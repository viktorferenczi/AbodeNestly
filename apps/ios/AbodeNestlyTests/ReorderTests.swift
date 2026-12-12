import Foundation
import Testing
@testable import Shopping
@testable import Sync

private func row(_ name: String, _ n: Int, manual: Int? = nil) -> ListItemRecord {
    ListItemRecord(id: UUID(), name: name, createdAt: "2026-11-01T10:00:0\(n).000Z", manualPosition: manual)
}

/// Milk, Eggs, Bread, oldest first, on a list at a store.
private func seedShop(_ db: HouseholdDatabase, _ list: UUID, store: UUID?) async throws {
    if let store { try await db.upsert(table: "store", row: storeRow(store, name: "Test Market")) }
    try await seedList(db, id: list, name: "Groceries", store: store)
    try await seedItem(db, list: list, name: "Milk", created: "2026-11-01T10:00:01.000Z")
    try await seedItem(db, list: list, name: "Eggs", created: "2026-11-01T10:00:02.000Z")
    try await seedItem(db, list: list, name: "Bread", created: "2026-11-01T10:00:03.000Z")
}

@Suite("SHOP-07 reorder logic")
struct ReorderLogicTests {
    @Test("SHOP-07: AC2 the moved row takes the drop index and the rows between shift by one")
    func plan() {
        let items = [row("Milk", 1), row("Bread", 2), row("Eggs", 3)]
        let out = AisleOrder.reorderPlan(items, from: 0, to: 2)
        #expect(out.map(\.id) == [items[1].id, items[2].id, items[0].id])
        #expect(out.map(\.position) == [0, 1, 2])
    }

    @Test("SHOP-07: rows that already hold their index are not written")
    func onlyChanged() {
        let items = [row("Milk", 1, manual: 0), row("Bread", 2, manual: 1), row("Eggs", 3, manual: 2)]
        let out = AisleOrder.reorderPlan(items, from: 1, to: 2)
        #expect(out.map(\.id) == [items[2].id, items[1].id])
        #expect(out.map(\.position) == [1, 2])
    }

    @Test("SHOP-07: a no-op or out-of-range move plans nothing", arguments: [(1, 1), (0, 9), (-1, 0), (3, 0)])
    func noMove(from: Int, to: Int) {
        #expect(AisleOrder.reorderPlan([row("Milk", 1), row("Bread", 2), row("Eggs", 3)], from: from, to: to).isEmpty)
    }

    @Test("SHOP-07: onMove offsets become a drop index (moving down lands one before the offset)", arguments: [
        (0, 3, 0, 2), (0, 1, 0, 0), (2, 0, 2, 0), (1, 2, 1, 1), (0, 2, 0, 1),
    ])
    func dropIndex(offset: Int, destination: Int, from: Int, to: Int) throws {
        let drop = try #require(AisleOrder.dropIndex(from: IndexSet(integer: offset), to: destination))
        #expect(drop.from == from && drop.to == to)
    }

    @Test("SHOP-07: more than one moved row is not a drop")
    func manyOffsets() {
        #expect(AisleOrder.dropIndex(from: IndexSet([0, 1]), to: 3) == nil)
    }

    @Test("SHOP-07: dragged rows sort first, then the learned order, then oldest first")
    func sortManualFirst() {
        let store = UUID()
        let milk = row("Milk", 1), bread = row("Bread", 2, manual: 1), eggs = row("Eggs", 3, manual: 0), jam = row("Jam", 4)
        let orders = [StoreOrderRow(storeId: store, nameKey: "jam", meanPosition: 0, samples: 5)]
        #expect(AisleOrder.sort([milk, bread, eggs, jam], orders: orders, storeId: store).map(\.name) == ["Eggs", "Bread", "Jam", "Milk"])
        // Without a store the learned order does not apply: dragged rows, then oldest first.
        #expect(AisleOrder.sort([milk, bread, eggs, jam], orders: orders, storeId: nil).map(\.name) == ["Eggs", "Bread", "Milk", "Jam"])
    }
}

@MainActor
@Suite("SHOP-07 reorder writes", .serialized)
struct ReorderWriteTests {
    @Test("SHOP-07: AC2 a drop sets manual_position to the drop index and queues one manual_position upsert per changed row")
    func dropWrites() async throws {
        let h = try await DetailHarness(seed: { db, list in try await seedShop(db, list, store: nil) })
        await h.settle { h.model.unchecked.count == 3 }
        #expect(h.model.unchecked.map(\.name) == ["Milk", "Eggs", "Bread"])
        #expect(await h.model.move(from: 0, to: 2))
        await h.settle { h.model.unchecked.map(\.name) == ["Eggs", "Bread", "Milk"] }
        #expect(h.model.unchecked.map(\.name) == ["Eggs", "Bread", "Milk"])
        let stored = try await h.db.queryForTesting("SELECT name, manual_position FROM list_item ORDER BY name")
        #expect(stored.map { "\($0["name"] ?? ""):\($0["manual_position"] ?? "")" } == ["Bread:1", "Eggs:0", "Milk:2"])
        let queued = try await h.outbox()
        #expect(queued.count == 3 && queued.allSatisfy { $0.op == "upsert" })
        #expect(Set(queued.map(\.data)) == [#"{"manual_position":0}"#, #"{"manual_position":1}"#, #"{"manual_position":2}"#])
        #expect(await h.kickCount >= 1)
    }

    @Test("SHOP-07: AC3 with a store the drop queues the teach: mean_position is the drop index, samples 5")
    func teachWithStore() async throws {
        let store = UUID()
        let h = try await DetailHarness(seed: { db, list in try await seedShop(db, list, store: store) })
        await h.settle { h.model.unchecked.count == 3 }
        #expect(await h.model.move(from: 0, to: 1))
        let queue = try await h.db.queryForTesting("SELECT store_id, name_key, mean_position, samples FROM order_queue")
        #expect(queue.count == 1)
        #expect(queue.first?["store_id"] == store.uuidString.lowercased())
        #expect(queue.first?["name_key"] == "milk" && queue.first?["mean_position"] == "1.0" && queue.first?["samples"] == "5")
        // The same drop is already in the local learned order, so the list sorts by it offline.
        let local = await h.db.currentStoreOrders(householdId: h.household, storeId: store)
        #expect(local.map(\.nameKey) == ["milk"] && local.first?.meanPosition == 1)
    }

    @Test("SHOP-07: AC3 a list without a store teaches nothing")
    func noStoreNoTeach() async throws {
        let h = try await DetailHarness(seed: { db, list in try await seedShop(db, list, store: nil) })
        await h.settle { h.model.unchecked.count == 3 }
        #expect(await h.model.move(from: 2, to: 0))
        #expect(try await h.db.queryForTesting("SELECT * FROM order_queue").isEmpty)
        #expect(try await h.outbox().count == 3)
    }

    @Test("SHOP-07: a drop on the row's own place writes nothing")
    func noOp() async throws {
        let h = try await DetailHarness(seed: { db, list in try await seedShop(db, list, store: nil) })
        await h.settle { h.model.unchecked.count == 3 }
        #expect(await h.model.move(from: 1, to: 1) == false)
        #expect(try await h.outbox().isEmpty)
    }
}

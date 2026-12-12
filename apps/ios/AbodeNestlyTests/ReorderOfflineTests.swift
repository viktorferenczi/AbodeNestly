import Foundation
import Testing
@testable import Core
@testable import Shopping
@testable import Sync

/// TESTING §6, the same steps as `web/e2e/SHOP-07-reorder.offline.spec.ts`: with the network down a drop still changes
/// the order and queues both writes (the `manual_position` upserts and the store teach); once the network is back the
/// teach is sent exactly once and the queue is empty.
@MainActor
@Suite("SHOP-07 offline", .serialized)
struct ReorderOfflineTests {
    @Test("SHOP-07: AC4 offline a drop queues both writes; online the teach goes out once")
    func offlineThenOnline() async throws {
        let store = UUID()
        let fake = FakeAuthService()
        fake.setStoreItemOrderResult(.failure(.network))
        let h = try await DetailHarness(seed: { db, list in
            try await db.upsert(table: "store", row: storeRow(store, name: "Test Market"))
            try await seedList(db, id: list, name: "Groceries", store: store)
            try await seedItem(db, list: list, name: "Milk", created: "2026-11-01T10:00:01.000Z")
            try await seedItem(db, list: list, name: "Eggs", created: "2026-11-01T10:00:02.000Z")
            try await seedItem(db, list: list, name: "Bread", created: "2026-11-01T10:00:03.000Z")
        }, placeOrder: { storeId, key, position, samples in
            // The household id is not needed to tell the calls apart in this test.
            if case .success = await fake.upsertStoreItemOrder(householdId: UUID(), storeId: storeId, nameKey: key, meanPosition: position, samples: samples) { return true }
            return false
        })
        await h.settle { h.model.unchecked.count == 3 }

        #expect(await h.model.move(from: 0, to: 1))
        await h.settle { h.model.unchecked.map(\.name) == ["Eggs", "Milk", "Bread"] }
        #expect(h.model.unchecked.map(\.name) == ["Eggs", "Milk", "Bread"])
        #expect(try await h.outbox().count == 3)
        let queued = try await h.db.queryForTesting("SELECT name_key, mean_position, samples FROM order_queue")
        #expect(queued.count == 1 && queued.first?["name_key"] == "milk" && queued.first?["samples"] == "5")
        // The drop tried the server once and was refused: it is still queued.
        #expect(fake.calls.count == 1)

        fake.setStoreItemOrderResult(.success(()))
        await h.model.drainOrders()
        #expect(fake.calls.count == 2)
        if case .upsertStoreItemOrder(_, let sentStore, let key, let position, let samples)? = fake.calls.last {
            #expect(sentStore == store && key == "milk" && position == 1 && samples == 5)
        } else {
            Issue.record("the queued teach was not sent")
        }
        #expect(try await h.db.queryForTesting("SELECT * FROM order_queue").isEmpty)

        // Nothing left to send.
        await h.model.drainOrders()
        #expect(fake.calls.count == 2)
    }

    @Test("SHOP-07: a newer drag of the same item replaces the queued teach, so only the last position is sent")
    func newerDragReplaces() async throws {
        let store = UUID()
        let fake = FakeAuthService()
        fake.setStoreItemOrderResult(.failure(.network))
        let h = try await DetailHarness(seed: { db, list in
            try await db.upsert(table: "store", row: storeRow(store, name: "Test Market"))
            try await seedList(db, id: list, name: "Groceries", store: store)
            try await seedItem(db, list: list, name: "Milk", created: "2026-11-01T10:00:01.000Z")
            try await seedItem(db, list: list, name: "Eggs", created: "2026-11-01T10:00:02.000Z")
            try await seedItem(db, list: list, name: "Bread", created: "2026-11-01T10:00:03.000Z")
        }, placeOrder: { storeId, key, position, samples in
            if case .success = await fake.upsertStoreItemOrder(householdId: UUID(), storeId: storeId, nameKey: key, meanPosition: position, samples: samples) { return true }
            return false
        })
        await h.settle { h.model.unchecked.count == 3 }
        #expect(await h.model.move(from: 0, to: 1))
        await h.settle { h.model.unchecked.map(\.name) == ["Eggs", "Milk", "Bread"] }
        #expect(await h.model.move(from: 1, to: 2))
        await h.settle { h.model.unchecked.map(\.name) == ["Eggs", "Bread", "Milk"] }
        let queued = try await h.db.queryForTesting("SELECT name_key, mean_position FROM order_queue")
        #expect(queued.count == 1 && queued.first?["mean_position"] == "2.0")
    }
}

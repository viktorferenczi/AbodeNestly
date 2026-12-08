import Foundation
import Testing
@testable import Core
@testable import Shopping
@testable import Sync

/// TESTING §6, the same steps as `web/e2e/SHOP-06-aisle.offline.spec.ts`: with the network down the learned order still
/// sorts the list (it reads the local table), and a drag is refused with nothing changed; once the network is back the
/// same drag is written to the server and shown.
@MainActor
@Suite("SHOP-06 offline", .serialized)
struct AisleOrderOfflineTests {
    @Test("SHOP-06: offline the list still sorts by the learned order and a drag changes nothing; online it goes through")
    func offlineThenOnline() async throws {
        let store = UUID()
        let h = try await DetailHarness(seed: { db, list in
            try await db.upsert(table: "store", row: storeRow(store, name: "Test Market"))
            try await seedList(db, id: list, name: "Groceries", store: store)
            try await seedItem(db, list: list, name: "Milk", created: "2026-11-01T10:00:00.000Z")
            try await seedItem(db, list: list, name: "Eggs", created: "2026-11-01T10:01:00.000Z")
        })
        try await seedPositions(h.db, household: h.household, store: store, [("eggs", 0), ("milk", 1)])
        await h.settle { h.model.storeOrders.count == 2 }
        #expect(h.model.unchecked.map(\.name) == ["Eggs", "Milk"])

        let fake = FakeAuthService()
        fake.setStoreItemOrderResult(.failure(.network))
        let household = h.household
        let detail = StoreDetailModel(
            householdId: household, storeId: store, database: h.db,
            place: { key, position, samples in
                if case .success = await fake.upsertStoreItemOrder(householdId: household, storeId: store, nameKey: key, meanPosition: position, samples: samples) { return true }
                return false
            },
            forget: { if case .success = await fake.deleteStoreItemOrders(storeId: store) { true } else { false } }
        )
        Task { await detail.start() }
        await h.settle { detail.rows.count == 2 }
        #expect(await detail.move(from: 1, to: 0) == false)
        #expect(detail.writeFailed)
        #expect(h.model.unchecked.map(\.name) == ["Eggs", "Milk"])

        fake.setStoreItemOrderResult(.success(()))
        #expect(await detail.move(from: 1, to: 0))
        await h.settle { h.model.unchecked.map(\.name) == ["Milk", "Eggs"] }
        #expect(h.model.unchecked.map(\.name) == ["Milk", "Eggs"])
        #expect(fake.calls.count == 2)
    }
}

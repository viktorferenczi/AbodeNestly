import Contract
import Core
import Foundation
import Testing
@testable import Shopping
@testable import Sync

/// Learned positions arrive by pull in production; seed them the way a sync page would.
func seedPositions(_ db: HouseholdDatabase, household: UUID, store: UUID, _ positions: [(String, Double)]) async throws {
    let rows = positions.map { key, position in
        jsonRow([
            "household_id": household.uuidString.lowercased(), "store_id": store.uuidString.lowercased(), "name_key": key,
            "mean_position": position, "samples": 2,
        ])
    }
    _ = try await db.applyPull(householdId: household, page: SyncPullPage(cursor: 1, hasMore: false, changes: ["store_item_order": rows]))
}

private func item(_ name: String, created: String) -> ListItemRecord {
    ListItemRecord(id: UUID(), name: name, createdAt: created)
}

@Suite("SHOP-06 aisle order logic")
struct AisleOrderLogicTests {
    private let store = UUID()

    private func rows(_ positions: [Double]) -> [StoreOrderRow] {
        positions.enumerated().map { StoreOrderRow(storeId: store, nameKey: "k\($0.offset)", meanPosition: $0.element, samples: 1) }
    }

    /// The keys in walking order once the plan's writes are applied.
    private func landed(_ input: [StoreOrderRow], from: Int, to: Int) -> [String] {
        var position = Dictionary(uniqueKeysWithValues: input.map { ($0.nameKey, $0.meanPosition) })
        for write in AisleOrder.planMove(input, from: from, to: to) { position[write.nameKey] = write.position }
        return input.map(\.nameKey).sorted { (position[$0]!, $0) < (position[$1]!, $1) }
    }

    @Test("SHOP-06: planMove puts the row between its new neighbours with one write")
    func midpoint() {
        let down = AisleOrder.planMove(rows([0, 1, 2]), from: 0, to: 1)
        #expect(down.count == 1 && down[0].nameKey == "k0" && down[0].position == 1.5)
        let end = AisleOrder.planMove(rows([10, 20, 30]), from: 0, to: 2)
        #expect(end.count == 1 && end[0].position == 31)
        let front = AisleOrder.planMove(rows([10, 20, 30]), from: 2, to: 0)
        #expect(front.count == 1 && front[0].position == 9)
    }

    @Test("SHOP-06: planMove lands at the target index over gaps, ties and fractions")
    func landsAtTarget() {
        for positions in [[0, 1, 2, 3], [10, 20, 30, 40], [1, 1, 1, 1], [0, 0.5, 0.75, 3]] as [[Double]] {
            let input = rows(positions)
            for from in input.indices {
                for to in input.indices where to != from {
                    var expected = input.map(\.nameKey).filter { $0 != "k\(from)" }
                    expected.insert("k\(from)", at: to)
                    #expect(landed(input, from: from, to: to) == expected)
                }
            }
        }
    }

    @Test("SHOP-06: planMove renumbers the rows whose position is not their index when the neighbours tie")
    func tie() {
        let plan = AisleOrder.planMove(rows([1, 1, 1]), from: 0, to: 1)
        #expect(plan.map(\.nameKey) == ["k1", "k2"] && plan.map(\.position) == [0, 2])
    }

    @Test("SHOP-06: AC1 learned items sort by ascending position")
    func learnedFirst() {
        let milk = item("Milk", created: "2026-11-01T10:00:00.000Z"), eggs = item("Eggs", created: "2026-11-01T10:01:00.000Z")
        let orders = [
            StoreOrderRow(storeId: store, nameKey: "milk", meanPosition: 2, samples: 1),
            StoreOrderRow(storeId: store, nameKey: "eggs", meanPosition: 1, samples: 1),
        ]
        #expect(AisleOrder.sort([milk, eggs], orders: orders, storeId: store).map(\.name) == ["Eggs", "Milk"])
    }

    @Test("SHOP-06: AC2 an item with no row goes after the learned ones, oldest first")
    func unseenLast() {
        let a = item("Apples", created: "2026-11-01T10:00:00.000Z"), b = item("Bread", created: "2026-11-01T10:01:00.000Z")
        let c = item("Cheese", created: "2026-11-01T10:02:00.000Z")
        let orders = [StoreOrderRow(storeId: store, nameKey: "cheese", meanPosition: 5, samples: 1)]
        #expect(AisleOrder.sort([a, b, c], orders: orders, storeId: store).map(\.name) == ["Cheese", "Apples", "Bread"])
    }

    @Test("SHOP-06: AC3 a list without a store is oldest first and ignores positions")
    func noStore() {
        let a = item("Apples", created: "2026-11-01T10:00:00.000Z"), b = item("Bread", created: "2026-11-01T10:01:00.000Z")
        let orders = [StoreOrderRow(storeId: store, nameKey: "bread", meanPosition: 0, samples: 1)]
        #expect(AisleOrder.sort([b, a], orders: orders, storeId: nil).map(\.name) == ["Apples", "Bread"])
    }

    @Test("SHOP-06: another store's rows do not count, and a name matches by its key")
    func otherStoreAndKey() {
        let milk = item("  MILK ", created: "2026-11-01T10:00:00.000Z"), eggs = item("Eggs", created: "2026-11-01T10:01:00.000Z")
        let orders = [
            StoreOrderRow(storeId: UUID(), nameKey: "eggs", meanPosition: 0, samples: 1),
            StoreOrderRow(storeId: store, nameKey: "milk", meanPosition: 3, samples: 1),
        ]
        #expect(AisleOrder.sort([eggs, milk], orders: orders, storeId: store).map(\.name) == ["  MILK ", "Eggs"])
    }

    @Test("SHOP-06: equal positions keep oldest first")
    func ties() {
        let a = item("A", created: "2026-11-01T10:00:00.000Z"), b = item("B", created: "2026-11-01T10:01:00.000Z")
        let orders = [
            StoreOrderRow(storeId: store, nameKey: "a", meanPosition: 1, samples: 1),
            StoreOrderRow(storeId: store, nameKey: "b", meanPosition: 1, samples: 1),
        ]
        #expect(AisleOrder.sort([b, a], orders: orders, storeId: store).map(\.name) == ["A", "B"])
    }

    @Test("SHOP-06: moveTarget refuses no-ops and out-of-range moves")
    func moves() {
        #expect(AisleOrder.moveTarget(from: 1, to: 1, count: 3) == nil)
        #expect(AisleOrder.moveTarget(from: 0, to: 3, count: 3) == nil)
        #expect(AisleOrder.moveTarget(from: -1, to: 0, count: 3) == nil)
        #expect(AisleOrder.moveTarget(from: 0, to: 2, count: 3) == 2)
    }

    @Test("SHOP-06: names show the latest spelling of a key")
    func names() {
        let old = item("milk", created: "2026-11-01T10:00:00.000Z"), new = item("Milk", created: "2026-11-02T10:00:00.000Z")
        #expect(AisleOrder.names([new, old])["milk"] == "Milk")
    }
}

@MainActor
@Suite("SHOP-06 list sort", .serialized)
struct AisleOrderListTests {
    @Test("SHOP-06: AC1 the open list follows the learned order of its store, and AC3 plain order returns without one")
    func listFollowsStore() async throws {
        let store = UUID()
        let h = try await DetailHarness(seed: { db, list in
            try await db.upsert(table: "store", row: storeRow(store, name: "Test Market"))
            try await seedList(db, id: list, name: "Groceries", store: store)
            try await seedItem(db, list: list, name: "Milk", created: "2026-11-01T10:00:00.000Z")
            try await seedItem(db, list: list, name: "Eggs", created: "2026-11-01T10:01:00.000Z")
            try await seedItem(db, list: list, name: "Zucchini", created: "2026-11-01T10:02:00.000Z")
        })
        await h.settle { h.model.snapshot.items.count == 3 }
        #expect(h.model.unchecked.map(\.name) == ["Milk", "Eggs", "Zucchini"])
        try await seedPositions(h.db, household: h.household, store: store, [("eggs", 1), ("milk", 2)])
        await h.settle { h.model.storeOrders.count == 2 }
        #expect(h.model.unchecked.map(\.name) == ["Eggs", "Milk", "Zucchini"])
        _ = await h.model.setStore(nil)
        await h.settle { h.model.snapshot.list?.storeId == nil }
        #expect(h.model.unchecked.map(\.name) == ["Milk", "Eggs", "Zucchini"])
    }
}

@MainActor
@Suite("SHOP-06 store detail model", .serialized)
struct StoreDetailModelTests {
    private func make(
        place: @escaping @Sendable (String, Double, Int) async -> Bool = { _, _, _ in true },
        forget: @escaping @Sendable () async -> Bool = { true }, positions: [(String, Double)] = [("eggs", 0), ("milk", 1), ("bread", 2)]
    ) async throws -> (StoreDetailModel, HouseholdDatabase, UUID, UUID) {
        let household = UUID(), store = UUID()
        let db = try await openSyncDatabase(household)
        try await db.upsert(table: "store", row: storeRow(store, name: "Test Market"))
        try await seedPositions(db, household: household, store: store, positions)
        let model = StoreDetailModel(householdId: household, storeId: store, database: db, place: place, forget: forget)
        Task { await model.start() }
        for _ in 0..<2000 where model.rows.count != positions.count { try await Task.sleep(for: .milliseconds(5)) }
        return (model, db, household, store)
    }

    @Test("SHOP-06: AC4 the rows come first stop first")
    func ordered() async throws {
        let (model, _, _, _) = try await make(positions: [("bread", 3), ("eggs", 1), ("milk", 2)])
        #expect(model.rows.map(\.nameKey) == ["eggs", "milk", "bread"])
    }

    @Test("SHOP-06: AC4 a drag writes the new index with 5 samples to the server, then locally")
    func move() async throws {
        let calls = CallLog()
        let (model, db, household, store) = try await make(place: { key, position, samples in
            await calls.add("\(key):\(position):\(samples)")
            return true
        })
        #expect(await model.move(from: 2, to: 0))
        #expect(await calls.items == ["bread:-1.0:5"])
        var local: [StoreOrderRow] = []
        for await rows in await db.observeStoreItemOrders(householdId: household) { local = rows; break }
        #expect(local.first { $0.storeId == store && $0.nameKey == "bread" }?.meanPosition == -1)
    }

    @Test("SHOP-06: a refused write changes nothing locally and shows the failure")
    func refused() async throws {
        let (model, _, _, _) = try await make(place: { _, _, _ in false })
        #expect(await model.move(from: 2, to: 0) == false)
        #expect(model.writeFailed)
        #expect(model.rows.map(\.nameKey) == ["eggs", "milk", "bread"])
    }

    @Test("SHOP-06: a move to the same place or off the end writes nothing")
    func noMove() async throws {
        let calls = CallLog()
        let (model, _, _, _) = try await make(place: { key, _, _ in await calls.add(key); return true })
        #expect(await model.move(from: 1, to: 1) == false)
        #expect(await model.move(from: 0, to: 3) == false)
        #expect(await calls.items.isEmpty)
    }

    @Test("SHOP-06: AC5 reset clears the store's rows locally after the server accepted")
    func reset() async throws {
        let (model, _, _, _) = try await make()
        model.confirmingReset = true
        #expect(await model.resetLearning())
        #expect(!model.confirmingReset)
        for _ in 0..<2000 where !model.rows.isEmpty { try await Task.sleep(for: .milliseconds(5)) }
        #expect(model.rows.isEmpty)
    }

    @Test("SHOP-06: a refused reset keeps the rows")
    func resetRefused() async throws {
        let (model, _, _, _) = try await make(forget: { false })
        #expect(await model.resetLearning() == false)
        #expect(model.writeFailed)
        #expect(model.rows.count == 3)
    }
}

private actor CallLog {
    private(set) var items: [String] = []
    func add(_ item: String) { items.append(item) }
}

@Suite("SHOP-06 auth writes")
struct AisleOrderAuthTests {
    @Test("SHOP-06: the fake records the order writes and honours a set failure")
    func fake() async {
        let fake = FakeAuthService()
        let household = UUID(), store = UUID()
        let first = await fake.upsertStoreItemOrder(householdId: household, storeId: store, nameKey: "milk", meanPosition: 1, samples: 5)
        guard case .success = first else { Issue.record("expected success"); return }
        fake.setStoreItemOrderResult(.failure(.unknown))
        let second = await fake.deleteStoreItemOrders(storeId: store)
        guard case .failure(.unknown) = second else { Issue.record("expected failure"); return }
        #expect(fake.calls == [
            .upsertStoreItemOrder(householdId: household, storeId: store, nameKey: "milk", meanPosition: 1, samples: 5),
            .deleteStoreItemOrders(storeId: store),
        ])
    }
}

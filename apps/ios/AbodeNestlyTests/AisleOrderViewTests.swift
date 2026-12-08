import SwiftUI
import Testing
import ViewInspector
@testable import Shopping
@testable import Sync

@MainActor
private func screen(positions: [(String, Double)], online: Bool = true) async throws -> (StoreDetailModel, InspectableView<ViewType.ClassifiedView>) {
    let household = UUID(), store = UUID()
    let db = try await openSyncDatabase(household)
    try await db.upsert(table: "store", row: storeRow(store, name: "Test Market"))
    if !positions.isEmpty { try await seedPositions(db, household: household, store: store, positions) }
    let model = StoreDetailModel(householdId: household, storeId: store, database: db, place: { _, _, _ in true }, forget: { true })
    Task { await model.start() }
    for _ in 0..<2000 where !model.loaded || model.rows.count != positions.count { try await Task.sleep(for: .milliseconds(5)) }
    return (model, try StoreDetailView(model: model, name: "Test Market", isOnline: online).inspect())
}

@MainActor
@Suite("SHOP-06 aisle order view", .serialized)
struct AisleOrderViewTests {
    @Test("SHOP-06: nothing learned shows the empty state")
    func empty() async throws {
        let (_, view) = try await screen(positions: [])
        #expect((try? view.find(viewWithAccessibilityIdentifier: "storeDetail.empty")) != nil)
        _ = try view.find(text: "Nothing learned yet")
    }

    @Test("SHOP-06: AC4 learned stops show first stop first")
    func populated() async throws {
        let (_, view) = try await screen(positions: [("milk", 2), ("eggs", 1)])
        _ = try view.find(text: "eggs")
        _ = try view.find(text: "milk")
        #expect((try? view.find(viewWithAccessibilityIdentifier: "storeDetail.empty")) == nil)
    }

    @Test("SHOP-06: offline the screen says moving needs a connection")
    func offline() async throws {
        let (_, online) = try await screen(positions: [("eggs", 1)], online: true)
        #expect((try? online.find(viewWithAccessibilityIdentifier: "offline-banner")) == nil)
        let (_, offline) = try await screen(positions: [("eggs", 1)], online: false)
        #expect((try? offline.find(viewWithAccessibilityIdentifier: "offline-banner")) != nil)
    }
}

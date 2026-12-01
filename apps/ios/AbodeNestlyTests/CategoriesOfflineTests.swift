import Contract
import Foundation
import SwiftUI
import Testing
import ViewInspector
import os
@testable import Core
@testable import Pantry
@testable import Sync

/// Like the other offline suites' stubs, with its own handler so the suites can run side by side.
final class CategoryStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

/// TESTING §6, the same steps as `LocationsOfflineTests` and the PANT-08 web test: add a category while the network
/// throws, it shows at once with an outbox row, Suggest still sets the expiry from the local shelf life (AC4), the item
/// saves with its `category_id`; then the network returns and the next kick pushes both. Seeds may be queued too, so only
/// the rows this test made are asserted.
@MainActor
@Suite("PANT-08 offline", .serialized)
struct CategoriesOfflineTests {
    @Test("PANT-08: AC4 a category added and used offline appears at once, Suggest works from local data, and both are pushed once the network returns")
    func offlineThenOnline() async throws {
        let bodies = OSAllocatedUnfairLock<[Data]>(initialState: [])
        CategoryStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let h = try await LocationsHarness(seed: seedDefaultCategories)
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: CategoryStubProtocol.self), database: h.db, isOnline: { true })
        let settings = PantrySettingsModel(householdId: h.household, database: h.db, kick: { await engine.kick() })
        let items = PantryItemsModel(householdId: h.household, database: h.db, locations: settings, kick: { await engine.kick() })
        let follower = Task { await items.start() }
        defer { follower.cancel() }
        await h.settle { items.isReady && settings.categoryRows.count == 10 }
        #expect(settings.categoryRows.count == 10)

        let id = try #require(await settings.createCategory(name: "Leftovers", shelfDays: 3))
        #expect(await engine.currentPhase == .offline)
        await h.settle { settings.categoryRows.count == 11 && h.model.categoryRows.count == 11 }
        #expect(settings.categoryRows.contains { $0.id == id && $0.name == "Leftovers" })
        let queued = try await h.outbox("category")
        #expect(queued.count == 1 && queued.first?.rowId == id.uuidString.lowercased())

        // Suggest reads only the local category, so it works with the network down.
        await h.settle { items.categories.count == 11 }
        let draft = PantryItemSheet.Draft(item: nil, defaultLocationId: nil, today: "2027-01-15", places: [])
        draft.name = "Stew"
        draft.categoryId = id
        let sheet = PantryItemSheet(
            item: nil, locations: [], categories: items.categories, defaultLocationId: nil, today: "2027-01-15", draft: draft,
            onSave: { _ in true }, onClose: {}
        )
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.suggest").button().tap()
        #expect(draft.hasExpiry && PantryItems.iso(draft.expires) == "2027-01-18")

        #expect(await items.create(draft.fields(offering: [])))
        #expect(await engine.currentPhase == .offline)
        await h.settle { items.stored.count == 1 }
        let stored = try #require(items.stored.first)
        #expect(stored.categoryId == id && stored.expiresAt == "2027-01-18")

        CategoryStubProtocol.own.withLock {
            $0 = { request in
                if request.httpMethod == "POST" {
                    let body = bodyData(of: request)
                    bodies.withLock { $0.append(body) }
                    let ids = ((try? JSONDecoder().decode(SyncPushBody.self, from: body))?.mutations.map(\.id)) ?? []
                    return (200, try JSONEncoder().encode(SyncPushResult(applied: ids)))
                }
                return (200, Data(#"{"cursor":1,"has_more":false,"changes":{}}"#.utf8))
            }
        }
        await engine.kick()
        let pushed = try #require(bodies.withLock { $0.first })
        let body = try JSONDecoder().decode(SyncPushBody.self, from: pushed)
        let mine = try #require(body.mutations.first { $0.table == "category" && $0.rowId == id.uuidString.lowercased() })
        #expect(mine.data?["name"] == .string("Leftovers"))
        #expect(mine.data?["default_shelf_days"] == .int(3))
        let item = try #require(body.mutations.first { $0.table == "pantry_item" && $0.rowId == stored.id.uuidString.lowercased() })
        #expect(item.data?["category_id"] == .string(id.uuidString.lowercased()))
        #expect(item.data?["expires_at"] == .string("2027-01-18"))
        #expect(item.data?["quantity"] == nil)
        // The category is queued before the item that names it, so the server sees it first.
        let order = body.mutations.map(\.rowId)
        let categoryAt = try #require(order.firstIndex(of: id.uuidString.lowercased()))
        let itemAt = try #require(order.firstIndex(of: stored.id.uuidString.lowercased()))
        #expect(categoryAt < itemAt)
        #expect(try await h.outbox("category").isEmpty)
        #expect(try await h.outbox("pantry_item").isEmpty)
        #expect(await engine.currentPhase == .idle)
    }
}

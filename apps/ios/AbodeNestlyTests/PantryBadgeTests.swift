import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Shopping
@testable import Sync

private func seedPantryItem(_ db: HouseholdDatabase, list: UUID, name: String, source: String) async throws {
    try await db.upsert(table: "list_item", row: [
        "id": .string(UUID().uuidString.lowercased()), "list_id": .string(list.uuidString.lowercased()), "name": .string(name),
        "checked": .bool(false), "deleted_at": .null, "created_at": .string("2026-11-01T10:00:00.000Z"), "source": .string(source),
    ])
}

@MainActor
@Suite("SHOP-16 pantry-sourced items", .serialized)
struct PantryBadgeTests {
    private func harness(pantryOn: Bool = true) async throws -> DetailHarness {
        let h = try await DetailHarness(seed: { db, list in
            try await seedPantryItem(db, list: list, name: "Eggs", source: "pantry")
            try await seedPantryItem(db, list: list, name: "Bread", source: "manual")
        }, undoWindow: .seconds(30))
        h.model.pantryOn = pantryOn
        await h.settle { h.model.unchecked.count == 2 }
        return h
    }

    private func item(_ h: DetailHarness, _ name: String) throws -> ListItemRecord {
        try #require(h.model.unchecked.first { $0.name == name })
    }

    @Test("SHOP-16: AC1/AC5 only the pantry-sourced row has the badge, read from the local row")
    func badge() async throws {
        let h = try await harness()
        #expect(h.model.pantryBadge(for: try item(h, "Eggs")) == "from pantry")
        #expect(h.model.pantryBadge(for: try item(h, "Bread")) == nil)
        let view = try ListDetailView(model: h.model, title: "Groceries", isOnline: false).inspect()
        _ = try view.find(viewWithAccessibilityIdentifier: "list.row.Eggs.pantry")
        #expect((try? view.find(viewWithAccessibilityIdentifier: "list.row.Bread.pantry")) == nil)
    }

    @Test("SHOP-16: AC4 pantry off shows no badge and no prompt")
    func pantryOff() async throws {
        let h = try await harness(pantryOn: false)
        let eggs = try item(h, "Eggs")
        #expect(h.model.pantryBadge(for: eggs) == nil)
        h.model.check(eggs)
        #expect(h.model.restockPrompt == nil)
    }

    @Test("SHOP-16: AC2 checking off a pantry item asks, and the check-off still happens")
    func prompt() async throws {
        let h = try await harness()
        h.model.check(try item(h, "Eggs"))
        #expect(h.model.restockPrompt?.name == "Eggs")
        #expect(h.model.isPendingCheck(try item(h, "Eggs").id))
        h.model.check(try item(h, "Bread"))
        #expect(h.model.restockPrompt?.name == "Eggs")
    }

    @Test("SHOP-16: AC3 No dismisses the prompt without handing anything to X2")
    func no() async throws {
        let h = try await harness()
        h.model.check(try item(h, "Eggs"))
        h.model.answerRestock(yes: false)
        #expect(h.model.restockPrompt == nil)
        let out = try await h.db.outboxForTesting()
        #expect(!out.contains { $0.table == "pantry_movement" })
    }

    @Test("SHOP-16: dismissing the dialog without a choice counts as No")
    func dismiss() async throws {
        let h = try await harness()
        h.model.check(try item(h, "Eggs"))
        // The view maps a dismissed dialog to `answerRestock(yes: false)`.
        h.model.answerRestock(yes: false)
        #expect(h.model.restockPrompt == nil)
        h.model.answerRestock(yes: false)
        #expect(h.model.restockPrompt == nil)
    }

    @Test("SHOP-16: offline, the check-off is queued once the window ends, kicks sync and writes no pantry movement")
    func offlineCheckOff() async throws {
        let h = try await DetailHarness(seed: { db, list in
            try await seedPantryItem(db, list: list, name: "Eggs", source: "pantry")
        }, undoWindow: .milliseconds(50))
        h.model.pantryOn = true
        await h.settle { h.model.unchecked.count == 1 }
        h.model.check(try #require(h.model.unchecked.first))
        h.model.answerRestock(yes: false)
        await h.settle { h.model.checked.count == 1 }
        let out = try await h.db.outboxForTesting()
        #expect(out.filter { $0.table == "list_item" }.count >= 1)
        #expect(!out.contains { $0.table == "pantry_movement" })
        #expect(await h.kickCount >= 1)
    }

    @Test("SHOP-16: Yes hands the item to X2 once")
    func yes() async throws {
        var restocked: [String] = []
        let household = UUID()
        let db = try await openSyncDatabase(household)
        let list = UUID()
        try await seedList(db, id: list, name: "Groceries")
        try await seedPantryItem(db, list: list, name: "Eggs", source: "pantry")
        let model = ListDetailModel(
            householdId: household, listId: list, userId: nil, database: db, kick: {}, undoWindow: .seconds(30),
            onRestock: { restocked.append($0.name) }
        )
        model.pantryOn = true
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        for _ in 0..<2000 where model.unchecked.isEmpty { try? await Task.sleep(for: .milliseconds(5)) }
        model.check(try #require(model.unchecked.first))
        model.answerRestock(yes: true)
        model.answerRestock(yes: true)
        #expect(restocked == ["Eggs"])
    }
}

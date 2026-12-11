import Contract
import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Shopping
@testable import Sync
@testable import UI

private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

/// X2 on the screen (DESIGN C2): the "Restock pantry?" prompt follows a tap on the check box only for a pantry-sourced line while the
/// pantry is on. The dialog is read from the model it presents from (`restockPrompt`); the row chip comes from the rendered view.
@MainActor
@Suite("X2 restock gate view", .serialized)
struct RestockGateViewTests {
    private func harness(pantryOn: Bool) async throws -> DetailHarness {
        let h = try await DetailHarness(seed: { db, list in
            for (name, source) in [("Eggs", "pantry"), ("Bread", "manual")] {
                try await db.upsert(table: "list_item", row: [
                    "id": .string(UUID().uuidString.lowercased()), "list_id": .string(list.uuidString.lowercased()), "name": .string(name),
                    "checked": .bool(false), "deleted_at": .null, "created_at": .string("2026-11-01T10:00:00.000Z"), "source": .string(source),
                ])
            }
        }, undoWindow: .seconds(30))
        h.model.pantryOn = pantryOn
        await h.settle { h.model.unchecked.count == 2 }
        return h
    }

    private func tapCheck(_ h: DetailHarness, _ name: String, online: Bool) throws {
        let view = try ListDetailView(model: h.model, title: "Groceries", isOnline: online).inspect()
        try view.find(viewWithAccessibilityIdentifier: "list.row.\(name).check").button().tap()
    }

    @Test("X2: populated, AC1 both modules on: tapping the pantry line's check box asks")
    func populatedAsks() async throws {
        let h = try await harness(pantryOn: true)
        try tapCheck(h, "Eggs", online: true)
        #expect(h.model.restockPrompt?.name == "Eggs")
    }

    @Test("X2: AC2 pantry off: the pantry line has no chip and its check box asks nothing")
    func pantryOffNoPrompt() async throws {
        let h = try await harness(pantryOn: false)
        let view = try ListDetailView(model: h.model, title: "Groceries", isOnline: true).inspect()
        #expect(!has(view, "list.row.Eggs.pantry"))
        try tapCheck(h, "Eggs", online: true)
        #expect(h.model.restockPrompt == nil)
    }

    @Test("X2: AC4 a manual line with both modules on: no chip and no prompt")
    func manualNoPrompt() async throws {
        let h = try await harness(pantryOn: true)
        let view = try ListDetailView(model: h.model, title: "Groceries", isOnline: true).inspect()
        #expect(!has(view, "list.row.Bread.pantry"))
        try tapCheck(h, "Bread", online: true)
        #expect(h.model.restockPrompt == nil)
    }

    @Test("X2: offline state: the prompt is still asked from the local row")
    func offlineAsks() async throws {
        let h = try await harness(pantryOn: true)
        try tapCheck(h, "Eggs", online: false)
        #expect(h.model.restockPrompt?.name == "Eggs")
    }
}

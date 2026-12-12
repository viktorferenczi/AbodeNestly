import SwiftUI
import Testing
import ViewInspector
@testable import Shopping
@testable import Sync
@testable import UI

private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

/// DESIGN C2 "reordering" (SHOP-07). The long-press is a one-line call to `beginReordering()` that ViewInspector cannot
/// drive, and the drag itself belongs to the system's `onMove`; both end in the model calls tested here and in `ReorderTests`.
@MainActor
@Suite("SHOP-07 reorder view", .serialized)
struct ReorderViewTests {
    private func inspect(_ h: DetailHarness) throws -> InspectableView<ViewType.ClassifiedView> {
        try ListDetailView(model: h.model, title: "Groceries", isOnline: true).inspect()
    }

    private func seeded() async throws -> DetailHarness {
        let h = try await DetailHarness(seed: { db, list in
            try await seedItem(db, list: list, name: "Milk", created: "2026-11-01T10:00:01.000Z")
            try await seedItem(db, list: list, name: "Eggs", created: "2026-11-01T10:00:02.000Z")
        })
        await h.settle { h.model.unchecked.count == 2 }
        return h
    }

    @Test("SHOP-07: populated shows no reordering bar")
    func populated() async throws {
        let h = try await seeded()
        let view = try inspect(h)
        #expect(has(view, "list.row.Milk") && !has(view, "list.reorder.bar") && !has(view, "list.reorder.done"))
    }

    @Test("SHOP-07: AC1 once the long-press has started reordering the bar and Done show; Done leaves the state")
    func reordering() async throws {
        let h = try await seeded()
        h.model.beginReordering()
        let view = try inspect(h)
        _ = try view.find(text: "Drag to reorder")
        #expect(has(view, "list.row.Milk") && has(view, "list.row.Eggs"))
        try view.find(viewWithAccessibilityIdentifier: "list.reorder.done").button().tap()
        #expect(!h.model.reordering)
        #expect(!has(try inspect(h), "list.reorder.bar"))
    }

    @Test("SHOP-07: AC2 dropping from the view's handler writes the order (the onMove path)")
    func dropThroughHandler() async throws {
        let h = try await seeded()
        h.model.beginReordering()
        let drop = try #require(AisleOrder.dropIndex(from: IndexSet(integer: 0), to: 2))
        #expect(await h.model.move(from: drop.from, to: drop.to))
        await h.settle { h.model.unchecked.map(\.name) == ["Eggs", "Milk"] }
        #expect(h.model.unchecked.map(\.name) == ["Eggs", "Milk"])
    }
}

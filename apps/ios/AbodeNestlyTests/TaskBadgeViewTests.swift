import SwiftUI
import Testing
import ViewInspector
@testable import Shopping
@testable import Sync

@MainActor
@Suite("SHOP-17 task badge view", .serialized)
struct TaskBadgeViewTests {
    private func harness() async throws -> DetailHarness {
        let task = UUID()
        let h = try await DetailHarness(seed: { db, list in
            try await db.upsert(table: "maint_task", row: ["id": .string(task.uuidString.lowercased()), "title": .string("Boiler service"), "deleted_at": .null])
            try await seedTaskItem(db, list: list, name: "Filter", source: "maintenance", task: task)
            try await seedTaskItem(db, list: list, name: "Bread", source: "manual", task: nil)
        })
        await h.settle { h.model.unchecked.count == 2 && !h.model.snapshot.taskTitles.isEmpty }
        return h
    }

    @Test("SHOP-17: AC1/AC3 the maintenance row shows for: Boiler service and the manual row has no badge")
    func rows() async throws {
        let h = try await harness()
        let view = try ListDetailView(model: h.model, title: "Groceries", isOnline: true).inspect()
        _ = try view.find(text: "for: Boiler service")
        _ = try view.find(viewWithAccessibilityIdentifier: "list.row.Filter.task")
        #expect((try? view.find(viewWithAccessibilityIdentifier: "list.row.Bread.task")) == nil)
    }

    @Test("SHOP-17: AC4 offline the badge still renders from local data")
    func offline() async throws {
        let h = try await harness()
        let view = try ListDetailView(model: h.model, title: "Groceries", isOnline: false).inspect()
        _ = try view.find(text: "for: Boiler service")
    }
}

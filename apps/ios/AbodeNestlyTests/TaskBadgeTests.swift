import Foundation
import Testing
@testable import Shopping
@testable import Sync

private func seedTask(_ db: HouseholdDatabase, id: UUID, title: String, deleted: Bool = false) async throws {
    try await db.upsert(table: "maint_task", row: [
        "id": .string(id.uuidString.lowercased()), "title": .string(title),
        "deleted_at": deleted ? .string("2026-11-02T10:00:00.000Z") : .null,
    ])
}

func seedTaskItem(_ db: HouseholdDatabase, list: UUID, name: String, source: String, task: UUID?) async throws {
    try await db.upsert(table: "list_item", row: [
        "id": .string(UUID().uuidString.lowercased()), "list_id": .string(list.uuidString.lowercased()), "name": .string(name),
        "checked": .bool(false), "deleted_at": .null, "created_at": .string("2026-11-01T10:00:00.000Z"), "source": .string(source),
        "maint_task_id": task.map { .string($0.uuidString.lowercased()) } ?? .null,
    ])
}

private func record(source: String?, task: UUID?) -> ListItemRecord {
    ListItemRecord(id: UUID(), name: "Filter", source: source, maintTaskId: task)
}

@Suite("SHOP-17 task badge rules")
struct TaskBadgeLogicTests {
    private let task = UUID()

    @Test("SHOP-17: AC1 a maintenance-sourced item shows for: plus the task title")
    func badge() {
        #expect(TaskBadge.badge(for: record(source: "maintenance", task: task), titles: [task: "Boiler service"]) == "for: Boiler service")
    }

    @Test("SHOP-17: AC2 the badge follows the title the map has now")
    func rename() {
        #expect(TaskBadge.badge(for: record(source: "maintenance", task: task), titles: [task: "Boiler check"]) == "for: Boiler check")
    }

    @Test("SHOP-17: AC3 a manual item, or any other source, has no badge even with a task id")
    func manual() {
        for source in ["manual", "pantry", "template", "recipe"] {
            #expect(TaskBadge.badge(for: record(source: source, task: task), titles: [task: "Boiler service"]) == nil)
        }
        #expect(TaskBadge.badge(for: record(source: nil, task: task), titles: [task: "Boiler service"]) == nil)
    }

    @Test("SHOP-17: a maintenance row with no task id, or a task this device has not pulled, shows no badge")
    func unknownTask() {
        #expect(TaskBadge.badge(for: record(source: "maintenance", task: nil), titles: [task: "Boiler service"]) == nil)
        #expect(TaskBadge.badge(for: record(source: "maintenance", task: UUID()), titles: [task: "Boiler service"]) == nil)
    }
}

@MainActor
@Suite("SHOP-17 task badge on the list", .serialized)
struct TaskBadgeModelTests {
    private let task = UUID()

    private func harness(deleted: Bool = false) async throws -> DetailHarness {
        let task = task
        let h = try await DetailHarness(seed: { db, list in
            try await seedTask(db, id: task, title: "Boiler service", deleted: deleted)
            try await seedTaskItem(db, list: list, name: "Filter", source: "maintenance", task: task)
            try await seedTaskItem(db, list: list, name: "Bread", source: "manual", task: nil)
        })
        await h.settle { h.model.unchecked.count == 2 && !h.model.snapshot.taskTitles.isEmpty }
        return h
    }

    private func item(_ h: DetailHarness, _ name: String) throws -> ListItemRecord {
        try #require(h.model.unchecked.first { $0.name == name })
    }

    @Test("SHOP-17: AC1/AC3 only the maintenance row has the badge, read from the local rows")
    func badge() async throws {
        let h = try await harness()
        #expect(h.model.taskBadge(for: try item(h, "Filter")) == "for: Boiler service")
        #expect(h.model.taskBadge(for: try item(h, "Bread")) == nil)
    }

    @Test("SHOP-17: AC2 a renamed task shows its new title when the list refreshes")
    func rename() async throws {
        let h = try await harness()
        try await seedTask(h.db, id: task, title: "Boiler check")
        await h.settle { h.model.snapshot.taskTitles[task] == "Boiler check" }
        #expect(h.model.taskBadge(for: try item(h, "Filter")) == "for: Boiler check")
    }

    @Test("SHOP-17: a soft-deleted task still names the job")
    func deletedTask() async throws {
        let h = try await harness(deleted: true)
        #expect(h.model.taskBadge(for: try item(h, "Filter")) == "for: Boiler service")
    }

    @Test("SHOP-17: AC5 the badge does not depend on the pantry or maintenance switches")
    func modulesIgnored() async throws {
        let h = try await harness()
        h.model.pantryOn = false
        #expect(h.model.taskBadge(for: try item(h, "Filter")) == "for: Boiler service")
    }
}

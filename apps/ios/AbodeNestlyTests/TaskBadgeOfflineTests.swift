import Foundation
import Testing
import os
@testable import Core
@testable import Shopping
@testable import Sync

/// TESTING §6, the same steps as `web/e2e/SHOP-17-badge.offline.spec.ts`: the badge comes from local rows, so with the
/// network down it renders, and a kick that fails to reach the server takes nothing away.
@MainActor
@Suite("SHOP-17 offline", .serialized)
struct TaskBadgeOfflineTests {
    @Test("SHOP-17: AC4 offline the badge renders from the local rows and stays after a failed kick")
    func offline() async throws {
        OfflineStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let task = UUID()
        let h = try await DetailHarness(seed: { db, list in
            try await db.upsert(table: "maint_task", row: ["id": .string(task.uuidString.lowercased()), "title": .string("Boiler service"), "deleted_at": .null])
            try await seedTaskItem(db, list: list, name: "Filter", source: "maintenance", task: task)
        })
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: OfflineStubProtocol.self), database: h.db, isOnline: { true })
        await h.settle { h.model.snapshot.taskTitles[task] != nil }
        let filter = try #require(h.model.unchecked.first)
        #expect(h.model.taskBadge(for: filter) == "for: Boiler service")

        await engine.kick()
        #expect(await engine.currentPhase == .offline)
        #expect(h.model.taskBadge(for: try #require(h.model.unchecked.first)) == "for: Boiler service")
    }
}

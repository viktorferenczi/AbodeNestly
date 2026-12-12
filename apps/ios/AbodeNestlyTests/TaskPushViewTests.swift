import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Core
@testable import Sync

private actor OpenedTargets {
    var targets: [Inbox.Target] = []
    func add(_ target: Inbox.Target) { targets.append(target) }
}

/// DESIGN B10, the task-due row (MAINT-08). Web twin: `web/src/maintenance/TaskPush.test.tsx`.
@MainActor
@Suite("MAINT-08 task push view", .serialized)
struct TaskPushViewTests {
    private let household = UUID()

    private func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    @Test("MAINT-08: AC1 tapping a task-due row opens that task")
    func tapOpensTask() async throws {
        let db = try await openSyncDatabase(household)
        let task = UUID()
        try await seedNotices(db, household, [taskNoticeRow(task: task)])
        let model = InboxModel(householdId: household, pantryOn: false, maintenanceOn: true, database: db, kick: {}, now: { inboxNow })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 1 }
        let opened = OpenedTargets()
        let view = try InboxView(model: model, now: { inboxNow }, onOpen: { target in Task { await opened.add(target) } }).inspect()
        try view.find(viewWithAccessibilityIdentifier: "inbox.row.unread").button().tap()
        for _ in 0..<400 where await opened.targets.isEmpty { try? await Task.sleep(for: .milliseconds(5)) }
        #expect(await opened.targets == [.task(task)])
    }

    @Test("MAINT-08: AC4 offline the cached task-due row is still shown with its title and body")
    func offlineRow() async throws {
        let db = try await openSyncDatabase(household)
        try await seedNotices(db, household, [taskNoticeRow(task: UUID(), body: "Boiler service")])
        let model = InboxModel(householdId: household, pantryOn: false, maintenanceOn: true, database: db, kick: {}, now: { inboxNow })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 1 }
        let view = try InboxView(model: model, now: { inboxNow }, onOpen: { _ in }).inspect()
        _ = try view.find(text: "Maintenance due")
        _ = try view.find(text: "Boiler service")
    }
}

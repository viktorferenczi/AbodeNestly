import Contract
import Foundation
import Testing
@testable import Core
@testable import Sync

/// A task-due `notification` row as the daily job inserts it (`data.task_id`).
func taskNoticeRow(
    _ id: UUID = UUID(), task: UUID?, title: String = "Maintenance due", body: String = "Boiler service",
    created: String = "2027-01-15T08:00:00.000Z", read: String? = nil, seq: Int = 1
) -> [String: JSONValue] {
    var row = noticeRow(id, type: "task_due", title: title, body: body, created: created, read: read, seq: seq)
    row["data"] = task.map { .dictionary(["task_id": .string($0.uuidString.lowercased())]) } ?? .dictionary([:])
    return row
}

@Suite("MAINT-08 task push logic")
struct TaskPushLogicTests {
    private func notice(_ type: String = "task_due", task: UUID? = UUID()) -> NoticeRecord {
        NoticeRecord(id: UUID(), type: type, title: "t", body: "b", createdAt: inboxNow, taskId: task)
    }

    @Test("MAINT-08: AC1 a task-due notice opens its task; with Maintenance off or no task it opens nothing")
    func target() {
        let task = UUID()
        #expect(Inbox.target(for: notice(task: task), pantryOn: false, maintenanceOn: true) == .task(task))
        #expect(Inbox.target(for: notice(task: task), pantryOn: true, maintenanceOn: false) == nil)
        #expect(Inbox.target(for: notice(task: nil), pantryOn: false, maintenanceOn: true) == nil)
        #expect(Inbox.target(for: notice("warranty", task: task), pantryOn: true, maintenanceOn: true) == nil)
    }

    @Test("MAINT-08: an eat-soon notice still opens its item and ignores the Maintenance flag")
    func eatSoonUnchanged() {
        let item = UUID()
        let eatSoon = NoticeRecord(id: UUID(), type: "eat_soon", title: "t", body: "b", pantryItemId: item, createdAt: inboxNow)
        #expect(Inbox.target(for: eatSoon, pantryOn: true, maintenanceOn: true) == .pantryItem(item))
        #expect(Inbox.target(for: eatSoon, pantryOn: true) == .pantryItem(item))
    }

    @Test("MAINT-08: the task-due icon is the wrench")
    func symbol() {
        #expect(Inbox.symbol(for: "task_due") == "wrench.and.screwdriver")
    }

    @Test("MAINT-08: AC1 a delivered task-due push names its task, and nothing else does")
    func payload() {
        let task = UUID()
        #expect(PushRouter.task(inPayload: ["type": "task_due", "task_id": task.uuidString.lowercased()]) == task)
        #expect(PushRouter.task(inPayload: ["type": "eat_soon", "task_id": task.uuidString]) == nil)
        #expect(PushRouter.task(inPayload: ["type": "task_due"]) == nil)
        #expect(PushRouter.task(inPayload: ["type": "task_due", "task_id": "nope"]) == nil)
        #expect(PushRouter.pantryItem(inPayload: ["type": "task_due", "task_id": task.uuidString]) == nil)
    }

    @MainActor
    @Test("MAINT-08: the router hands a tapped task over once")
    func router() {
        let router = PushRouter()
        let id = UUID()
        router.openTask(id)
        #expect(router.task == id)
        #expect(router.consumeTask() == id)
        #expect(router.consumeTask() == nil)
        #expect(router.pantryItem == nil)
    }
}

@MainActor
@Suite("MAINT-08 task push inbox", .serialized)
struct TaskPushInboxTests {
    private let household = UUID()

    private func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    @Test("MAINT-08: AC4 a task-due notice pulled earlier is listed offline with its task, and a tap marks it read and returns the task")
    func offlineRow() async throws {
        let db = try await openSyncDatabase(household)
        let task = UUID()
        try await seedNotices(db, household, [taskNoticeRow(task: task)])
        let model = InboxModel(householdId: household, pantryOn: false, maintenanceOn: true, database: db, kick: {}, now: { inboxNow })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 1 }
        #expect(model.rows.first?.taskId == task)
        #expect(model.rows.first?.type == "task_due")
        let target = await model.open(try #require(model.rows.first))
        #expect(target == .task(task))
        await settle { model.unread == 0 }
        #expect(model.unread == 0)
    }

    @Test("MAINT-08: with Maintenance off a tap on a task-due row only marks it read")
    func moduleOff() async throws {
        let db = try await openSyncDatabase(household)
        try await seedNotices(db, household, [taskNoticeRow(task: UUID())])
        let model = InboxModel(householdId: household, pantryOn: true, maintenanceOn: false, database: db, kick: {}, now: { inboxNow })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 1 }
        #expect(await model.open(try #require(model.rows.first)) == nil)
    }

    @Test("MAINT-08: only the notices the server delivered to this member are listed")
    func onlyDelivered() async throws {
        // RLS (notification_self) decides who gets a row; the inbox lists exactly what was pulled, so a task assigned to
        // someone else, or switched off in preferences, is simply absent.
        let db = try await openSyncDatabase(household)
        let mine = UUID()
        try await seedNotices(db, household, [taskNoticeRow(task: mine, body: "Mine")])
        let model = InboxModel(householdId: household, pantryOn: true, maintenanceOn: true, database: db, kick: {}, now: { inboxNow })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 1 }
        #expect(model.rows.map(\.body) == ["Mine"])
    }
}

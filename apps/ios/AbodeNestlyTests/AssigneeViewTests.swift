import SwiftUI
import Testing
import ViewInspector
@testable import Maintenance
@testable import Sync

private let me = UUID()
private let anna = UUID()
private let people = MaintenancePeople(
    meId: me, members: [.init(id: anna, name: "Anna Kovacs"), .init(id: me, name: "Viktor Ferenczi")]
)

@MainActor
private func has(_ view: some View, _ id: String) -> Bool {
    (try? view.inspect().find(viewWithAccessibilityIdentifier: id)) != nil
}

private func today() -> Date { Assets.day("2027-01-15")! }

@MainActor
@Suite("MAINT-15 assignee views", .serialized)
struct AssigneeViewTests {
    @Test("MAINT-15: AC1 the form has an Assignee picker once the household has members, and none before")
    func picker() {
        let none = TaskFormView(today: today()) { _ in true }
        #expect(!has(none, "task.form.assignee"))
        let some = TaskFormView(people: people, today: today()) { _ in true }
        #expect(has(some, "task.form.assignee"))
    }

    @Test("MAINT-15: AC1 an assigned task shows the avatar and name on the detail screen and the avatar on its row")
    func assignedShows() async throws {
        let id = UUID()
        let h = try await TaskHarness(people: { people }, seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(id, title: "Boiler", rrule: "FREQ=MONTHLY", nextDue: "2027-02-01", assignedTo: anna))
        })
        await h.settle { h.model.tasks.count == 1 }
        let detail = TaskDetailView(model: h.model, taskId: id, isOnline: true)
        #expect(has(detail, "task.detail.assignee"))
        _ = try detail.inspect().find(text: "Anna Kovacs")
        _ = try detail.inspect().find(text: "AK")
        let list = TasksView(model: h.model, isOnline: true, onOpen: { _ in })
        #expect(has(list, "tasks.row.assignee"))
        _ = try list.inspect().find(text: "AK")
    }

    @Test("MAINT-15: AC3 the detail screen says the reminder goes only to the assignee, or to everyone")
    func reminderNote() async throws {
        let assigned = UUID()
        let open = UUID()
        let h = try await TaskHarness(people: { people }, seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(assigned, title: "Boiler", rrule: "FREQ=MONTHLY", nextDue: "2027-02-01", assignedTo: anna))
            try await db.upsert(table: "maint_task", row: taskRow(open, title: "Gutters", rrule: "FREQ=YEARLY", nextDue: "2027-09-01"))
        })
        await h.settle { h.model.tasks.count == 2 }
        let mine = TaskDetailView(model: h.model, taskId: assigned, isOnline: true)
        _ = try mine.inspect().find(text: "The reminder goes only to Anna Kovacs.")
        let everyone = TaskDetailView(model: h.model, taskId: open, isOnline: true)
        _ = try everyone.inspect().find(text: "The reminder goes to everyone in the household.")
        #expect(!has(everyone, "task.detail.assignee"))
    }

    @Test("MAINT-15: a task for everyone shows no avatar on its row")
    func unassignedRow() async throws {
        let h = try await TaskHarness(people: { people }, seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(title: "Gutters", rrule: "FREQ=YEARLY", nextDue: "2027-09-01"))
        })
        await h.settle { h.model.tasks.count == 1 }
        #expect(!has(TasksView(model: h.model, isOnline: true, onOpen: { _ in }), "tasks.row.assignee"))
    }

    @Test("MAINT-15: AC4 offline the screen says changes will sync, and an assignment made there is queued")
    func offline() async throws {
        let id = UUID()
        let h = try await TaskHarness(people: { people }, seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(id, title: "Boiler", rrule: "FREQ=MONTHLY", nextDue: "2027-02-01"))
        })
        await h.settle { h.model.tasks.count == 1 }
        #expect(has(TaskDetailView(model: h.model, taskId: id, isOnline: false), "offline-banner"))
        var form = TaskForm(try #require(h.model.task(id)))
        form.assignedTo = me
        #expect(await h.model.save(id: id, form: form))
        #expect(try await h.outbox().count == 1)
    }

    @Test("MAINT-15: Save sends the picked member, and nil when the assignee was cleared")
    func pickAndClear() async throws {
        for (picked, expected) in [(anna, anna), (nil, nil)] as [(UUID?, UUID?)] {
            let saved = SavedForms()
            let draft = TaskFormView.Draft(form: TaskForm(title: "Boiler", assignedTo: picked))
            let view = TaskFormView(draft: draft, people: people, today: today()) { await saved.add($0); return true }
            try view.inspect().find(viewWithAccessibilityIdentifier: "task.form.save").button().tap()
            for _ in 0..<400 where await saved.forms.isEmpty { await Task.yield() }
            #expect(await saved.forms.first?.assignedTo == expected)
        }
    }
}

private actor SavedForms {
    var forms: [TaskForm] = []
    func add(_ form: TaskForm) { forms.append(form) }
}

import SwiftUI
import Testing
import ViewInspector
@testable import Maintenance
@testable import Sync

@MainActor
private func has(_ view: some View, _ id: String) -> Bool {
    (try? view.inspect().find(viewWithAccessibilityIdentifier: id)) != nil
}

private func today() -> Date { Assets.day("2027-01-15")! }

@MainActor
@Suite("MAINT-03 tasks view", .serialized)
struct TasksViewTests {
    @Test("MAINT-03: with no tasks the empty state is shown")
    func empty() async throws {
        let h = try await TaskHarness()
        let view = TasksView(model: h.model, isOnline: true, onOpen: { _ in })
        #expect(has(view, "tasks.empty"))
        #expect(!has(view, "tasks.list"))
    }

    @Test("MAINT-03: a task row shows its title, asset chip and schedule line, and a tap opens it")
    func populated() async throws {
        let id = UUID()
        let asset = UUID()
        let h = try await TaskHarness(seed: { db, _ in
            try await db.upsert(table: "asset", row: assetRow(asset, name: "Boiler"))
            try await db.upsert(table: "maint_task", row: taskRow(id, title: "Boiler service", rrule: "FREQ=MONTHLY;INTERVAL=3", nextDue: "2027-03-12", assetId: asset))
        })
        await h.settle { h.model.tasks.count == 1 && h.model.assets.count == 1 }
        var opened: UUID?
        let view = TasksView(model: h.model, isOnline: true, onOpen: { opened = $0 })
        _ = try view.inspect().find(text: "Boiler service")
        _ = try view.inspect().find(text: "Boiler")
        _ = try view.inspect().find(text: Tasks.schedule(rrule: "FREQ=MONTHLY;INTERVAL=3", nextDue: "2027-03-12"))
        try view.inspect().find(viewWithAccessibilityIdentifier: "tasks.row").button().tap()
        #expect(opened == id)
    }

    @Test("MAINT-03: offline the screen still works and says changes will sync")
    func offline() async throws {
        let h = try await TaskHarness()
        #expect(!has(TasksView(model: h.model, isOnline: true, onOpen: { _ in }), "offline-banner"))
        #expect(has(TasksView(model: h.model, isOnline: false, onOpen: { _ in }), "offline-banner"))
    }
}

@MainActor
@Suite("MAINT-03 task detail view", .serialized)
struct TaskDetailViewTests {
    @Test("MAINT-03: AC3 a recurring task shows Every … and the next date, with no overdue header")
    func recurring() async throws {
        let id = UUID()
        let h = try await TaskHarness(seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(id, title: "Boiler service", rrule: "FREQ=MONTHLY;INTERVAL=3", nextDue: "2027-03-12"))
        })
        await h.settle { h.model.tasks.count == 1 }
        let view = TaskDetailView(model: h.model, taskId: id, isOnline: true)
        _ = try view.inspect().find(text: Tasks.schedule(rrule: "FREQ=MONTHLY;INTERVAL=3", nextDue: "2027-03-12"))
        #expect(Tasks.schedule(rrule: "FREQ=MONTHLY;INTERVAL=3", nextDue: "2027-03-12").hasPrefix("Every 3 months · next "))
        #expect(!has(view, "task.detail.overdue"))
    }

    @Test("MAINT-03: an overdue task has the danger header")
    func overdue() async throws {
        let id = UUID()
        let h = try await TaskHarness(seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(id, title: "Gutters", rrule: "FREQ=YEARLY", nextDue: "2027-01-01"))
        })
        await h.settle { h.model.tasks.count == 1 }
        #expect(has(TaskDetailView(model: h.model, taskId: id, isOnline: true), "task.detail.overdue"))
    }
}

@MainActor
@Suite("MAINT-03 task form view", .serialized)
struct TaskFormViewTests {
    private func form(_ draft: TaskFormView.Draft = .init(), assets: [AssetRow] = []) -> TaskFormView {
        TaskFormView(draft: draft, assets: assets, today: today(), locale: Locale(identifier: "en_US")) { _ in true }
    }

    @Test("MAINT-03: new, Save is off until there is a title, and the next line follows the Monthly default")
    func newState() throws {
        let view = form()
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "task.form.save").button().isDisabled())
        _ = try view.inspect().find(text: "Next: Feb 15, 2027")
    }

    @Test("MAINT-03: AC1 each preset shows its own next date")
    func presets() throws {
        let expected: [(TaskFrequency, String)] = [
            (.weekly, "Next: Jan 22, 2027"), (.monthly, "Next: Feb 15, 2027"), (.quarterly, "Next: Apr 15, 2027"),
            (.twiceYearly, "Next: Jul 15, 2027"), (.yearly, "Next: Jan 15, 2028"),
        ]
        for (frequency, text) in expected {
            let view = form(.init(form: TaskForm(title: "x", frequency: frequency)))
            _ = try view.inspect().find(text: text)
            #expect(try !view.inspect().find(viewWithAccessibilityIdentifier: "task.form.save").button().isDisabled())
        }
    }

    @Test("MAINT-03: AC2 Custom shows the interval and unit, and a bad interval keeps Save off with a message")
    func custom() throws {
        let preset = form(.init(form: TaskForm(title: "x", frequency: .monthly)))
        #expect(!has(preset, "task.form.interval"))
        let good = form(.init(form: TaskForm(title: "x", frequency: .custom, customInterval: "2", customUnit: .week)))
        #expect(has(good, "task.form.interval") && has(good, "task.form.unit"))
        _ = try good.inspect().find(text: "Next: Jan 29, 2027")
        let bad = form(.init(form: TaskForm(title: "x", frequency: .custom, customInterval: "0")))
        _ = try bad.inspect().find(text: "Use a whole number from 1 to 999")
        #expect(try bad.inspect().find(viewWithAccessibilityIdentifier: "task.form.save").button().isDisabled())
    }

    @Test("MAINT-03: the asset picker shows only when the household has an asset")
    func assetPicker() {
        #expect(!has(form(), "task.form.asset"))
        #expect(has(form(assets: [AssetRow(id: UUID(), name: "Boiler")]), "task.form.asset"))
    }

    @Test("MAINT-03: edit opens with the task's values and saves what was typed")
    func edit() async throws {
        let saved = SavedTask()
        let row = MaintTaskRow(id: UUID(), title: "Boiler service", rrule: "FREQ=MONTHLY;INTERVAL=3", nextDue: "2027-03-12")
        let draft = TaskFormView.Draft(form: TaskForm(row))
        let view = TaskFormView(draft: draft, today: today(), locale: Locale(identifier: "en_US")) { await saved.set($0); return true }
        _ = try view.inspect().find(text: "Next: Mar 12, 2027")
        try view.inspect().find(viewWithAccessibilityIdentifier: "task.form.title").textField().setInput("Boiler annual service")
        try view.inspect().find(viewWithAccessibilityIdentifier: "task.form.save").button().tap()
        for _ in 0..<400 where await saved.form == nil { await Task.yield() }
        let result = await saved.form
        #expect(result?.title == "Boiler annual service")
        #expect(result?.frequency == .quarterly)
    }
}

private actor SavedTask {
    var form: TaskForm?
    func set(_ value: TaskForm) { form = value }
}

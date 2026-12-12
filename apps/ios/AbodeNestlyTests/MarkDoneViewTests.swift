import SwiftUI
import Testing
import ViewInspector
@testable import Maintenance
@testable import Sync

@MainActor
private func has(_ view: some View, _ id: String) -> Bool {
    (try? view.inspect().find(viewWithAccessibilityIdentifier: id)) != nil
}

private let viewNow = Date(timeIntervalSince1970: 1_800_000_000)

private var viewCalendar: Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "UTC")!
    return calendar
}

/// DESIGN E4, the Mark done sheet (MAINT-05). Web twin: `web/src/maintenance/MarkDone.test.ts`.
@MainActor
@Suite("MAINT-05 mark done view", .serialized)
struct MarkDoneViewTests {
    private let household = UUID()
    private let enUS = Locale(identifier: "en_US")

    private func model(db: HouseholdDatabase, me: UUID? = UUID(), online: Bool = true) -> MarkDoneModel {
        MarkDoneModel(
            task: MaintTaskRow(id: UUID(), title: "Boiler", rrule: "FREQ=MONTHLY", nextDue: "2027-01-20"), householdId: household,
            me: me, database: db, kick: {}, isOnline: { online }, now: { viewNow }, makeId: { UUID() }, calendar: viewCalendar
        )
    }

    @Test("MAINT-05: AC1 the sheet opens on today and on me, with Save available")
    func defaults() async throws {
        let db = try await openSyncDatabase(household)
        let me = UUID()
        let m = model(db: db, me: me)
        #expect(m.form.doneAt == Assets.day("2027-01-15") && m.form.doneBy == me)
        let view = MarkDoneView(model: m, me: me, isOnline: true, locale: enUS, onClose: {})
        #expect(has(view, "markdone.date") && has(view, "markdone.by") && has(view, "markdone.contractor"))
        #expect(has(view, "markdone.cost") && has(view, "markdone.notes") && has(view, "markdone.save"))
        #expect(!has(view, "markdone.offline") && !has(view, "markdone.saving"))
    }

    @Test("MAINT-05: AC3 offline the sheet says it saves on the device")
    func offlineHint() async throws {
        let db = try await openSyncDatabase(household)
        let view = MarkDoneView(model: model(db: db, online: false), me: nil, isOnline: false, locale: enUS, onClose: {})
        #expect(has(view, "markdone.offline"))
    }

    @Test("MAINT-05: AC2 after a save online it says saved and shows the next due date")
    func savedOnline() async throws {
        let db = try await openSyncDatabase(household)
        let m = model(db: db)
        try await db.upsert(table: "maint_task", row: taskDoneRow(m.task.id, rrule: "FREQ=MONTHLY", nextDue: "2027-01-20"))
        #expect(await m.save())
        let view = MarkDoneView(model: m, me: nil, isOnline: true, locale: enUS, onClose: {})
        #expect(has(view, "markdone.saved") && !has(view, "markdone.queued"))
        _ = try view.inspect().find(text: "Next due: Feb 20, 2027")
    }

    @Test("MAINT-05: AC3 after a save offline the sheet shows offline-queued and the locally computed date")
    func savedOffline() async throws {
        let db = try await openSyncDatabase(household)
        let m = model(db: db, online: false)
        try await db.upsert(table: "maint_task", row: taskDoneRow(m.task.id, rrule: "FREQ=MONTHLY", nextDue: "2027-01-20"))
        #expect(await m.save())
        let view = MarkDoneView(model: m, me: nil, isOnline: false, locale: enUS, onClose: {})
        #expect(has(view, "markdone.queued") && !has(view, "markdone.saved"))
        _ = try view.inspect().find(text: "Next due: Feb 20, 2027")
    }

    @Test("MAINT-05: AC4 the photo control for the new log is shown after the save")
    func photoControl() async throws {
        let db = try await openSyncDatabase(household)
        let m = model(db: db, online: false)
        try await db.upsert(table: "maint_task", row: taskDoneRow(m.task.id, rrule: "FREQ=MONTHLY", nextDue: "2027-01-20"))
        #expect(await m.save())
        guard case .done(let outcome) = m.phase else { Issue.record("not done"); return }
        var asked: UUID?
        let view = MarkDoneView(
            model: m, me: nil, isOnline: false, locale: enUS,
            files: { id in asked = id; return AnyView(Text("files").accessibilityIdentifier("markdone.files")) }, onClose: {}
        )
        #expect(has(view, "markdone.files"))
        #expect(asked == outcome.logId)
    }

    @Test("MAINT-05: AC5 while the write runs the saving state is shown and Save is off")
    func savingState() async throws {
        let db = try await openSyncDatabase(household)
        let m = model(db: db)
        m.setPhaseForTesting(.saving)
        let view = MarkDoneView(model: m, me: nil, isOnline: true, locale: enUS, onClose: {})
        #expect(has(view, "markdone.saving"))
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "markdone.save").button().isDisabled())
    }

    @Test("MAINT-05: a one-off task's saved step shows no next due line")
    func oneOffNoNextDue() async throws {
        let db = try await openSyncDatabase(household)
        let m = MarkDoneModel(
            task: MaintTaskRow(id: UUID(), title: "Sweep", nextDue: "2027-03-12"), householdId: household, me: nil, database: db,
            kick: {}, now: { viewNow }, calendar: viewCalendar
        )
        try await db.upsert(table: "maint_task", row: taskDoneRow(m.task.id, rrule: nil, nextDue: "2027-03-12"))
        #expect(await m.save())
        #expect(!has(MarkDoneView(model: m, me: nil, isOnline: true, locale: enUS, onClose: {}), "markdone.nextdue"))
    }

    @Test("MAINT-05: AC1 the task screen has a Mark done button")
    func detailButton() async throws {
        let id = UUID()
        let h = try await TaskHarness(seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(id, title: "Boiler service", rrule: "FREQ=MONTHLY", nextDue: "2027-03-12"))
        })
        await h.settle { h.model.tasks.count == 1 }
        let view = TaskDetailView(model: h.model, taskId: id, isOnline: true, me: UUID())
        #expect(has(view, "task.detail.markdone"))
    }
}

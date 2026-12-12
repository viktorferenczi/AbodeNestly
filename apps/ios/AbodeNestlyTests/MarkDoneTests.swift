import Contract
import Foundation
import Testing
@testable import Maintenance
@testable import Sync

/// 2027-01-15 08:00 UTC.
private let doneNow = Date(timeIntervalSince1970: 1_800_000_000)

private var doneCalendar: Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "UTC")!
    return calendar
}

private func day(_ text: String) -> Date { Assets.day(text)! }

private actor DoneKicks {
    var count = 0
    func add() { count += 1 }
}

@Suite("MAINT-05 mark done logic")
struct MarkDoneLogicTests {
    @Test("MAINT-05: AC3 a monthly rule rolls to the next month, from the due date")
    func monthly() {
        let rule = Recurrence(unit: .month)
        #expect(rule.nextDue(currentDue: day("2027-01-20"), doneAt: day("2027-01-15")) == day("2027-02-20"))
        // Done a few days late: the next date is the first one still ahead.
        #expect(rule.nextDue(currentDue: day("2027-01-10"), doneAt: day("2027-01-15")) == day("2027-02-10"))
        // Done after a missed month: never a date in the past.
        #expect(rule.nextDue(currentDue: day("2026-11-10"), doneAt: day("2027-01-15")) == day("2027-02-10"))
    }

    @Test("MAINT-05: AC3 a task with no date rolls from the done date; other units step by their interval")
    func units() {
        #expect(Recurrence(unit: .week, interval: 2).nextDue(currentDue: nil, doneAt: day("2027-01-15")) == day("2027-01-29"))
        #expect(Recurrence(unit: .year).nextDue(currentDue: day("2027-03-01"), doneAt: day("2027-01-15")) == day("2028-03-01"))
        #expect(Recurrence(unit: .month, interval: 3).nextDue(currentDue: day("2027-03-12"), doneAt: day("2027-03-12")) == day("2027-06-12"))
    }

    @Test("MAINT-05: a monthly series on the 31st skips the months that have no 31st, like the server's rrule")
    func monthEnd() {
        let rule = Recurrence(unit: .month)
        #expect(rule.nextDue(currentDue: day("2027-01-31"), doneAt: day("2027-01-31")) == day("2027-03-31"))
    }

    @Test("MAINT-05: a one-off keeps its date and a rule the client cannot read leaves it for the server")
    func oneOffAndUnreadable() {
        #expect(MarkDone.rolled(rrule: nil, nextDue: "2027-03-12", doneAt: day("2027-01-15")) == nil)
        #expect(MarkDone.rolled(rrule: "BYDAY=MO", nextDue: "2027-03-12", doneAt: day("2027-01-15")) == nil)
        #expect(MarkDone.rolled(rrule: "FREQ=MONTHLY", nextDue: "2027-03-12", doneAt: day("2027-03-12")) == "2027-04-12")
    }

    @Test("MAINT-05: AC1 the form starts on today and on me")
    func defaults() {
        let me = UUID()
        let form = MarkDoneForm.new(today: day("2027-01-15"), me: me)
        #expect(form.doneAt == day("2027-01-15") && form.doneBy == me && form.contractorId == nil && form.cost.isEmpty)
    }

    @Test("MAINT-05: a cost is a non-negative amount and may use a comma")
    func cost() {
        #expect(MarkDone.problems(MarkDoneForm(doneAt: day("2027-01-15"), cost: "")).isEmpty)
        #expect(MarkDone.problems(MarkDoneForm(doneAt: day("2027-01-15"), cost: "49,90")).isEmpty)
        #expect(MarkDone.problems(MarkDoneForm(doneAt: day("2027-01-15"), cost: "abc")) == [.badCost])
        #expect(MarkDone.problems(MarkDoneForm(doneAt: day("2027-01-15"), cost: "-3")) == [.badCost])
    }

    @Test("MAINT-05: the log row carries the task, asset, contractor, exact cost and notes")
    func row() {
        let task = MaintTaskRow(id: UUID(), title: "Boiler", assetId: UUID(), rrule: "FREQ=MONTHLY", nextDue: "2027-01-20")
        let contractor = UUID()
        let form = MarkDoneForm(doneAt: day("2027-01-15"), doneBy: nil, contractorId: contractor, cost: "49,90", notes: " Flushed ")
        let row = MarkDone.row(id: UUID(), householdId: UUID(), task: task, form: form, now: doneNow)
        #expect(row["task_id"] == .string(task.id.uuidString.lowercased()))
        #expect(row["asset_id"] == .string(task.assetId!.uuidString.lowercased()))
        #expect(row["contractor_id"] == .string(contractor.uuidString.lowercased()))
        #expect(row["done_at"] == .string("2027-01-15"))
        #expect(row["done_by"] == .null)
        #expect(row["cost"] == .double(49.9))
        #expect(row["notes"] == .string("Flushed"))
    }
}

@MainActor
@Suite("MAINT-05 mark done model", .serialized)
struct MarkDoneModelTests {
    private let household = UUID()

    private func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    private func makeModel(
        task: MaintTaskRow, db: HouseholdDatabase, logId: UUID = UUID(), online: Bool = true, kicks: DoneKicks = DoneKicks()
    ) -> MarkDoneModel {
        MarkDoneModel(
            task: task, householdId: household, me: UUID(), database: db, kick: { await kicks.add() }, isOnline: { online },
            now: { doneNow }, makeId: { logId }, calendar: doneCalendar
        )
    }

    @Test("MAINT-05: AC3 offline, the log and the rolled date queue in that order and the sheet says offline-queued")
    func offlineQueue() async throws {
        let db = try await openSyncDatabase(household)
        let id = UUID()
        let logId = UUID()
        try await db.upsert(table: "maint_task", row: taskDoneRow(id, rrule: "FREQ=MONTHLY", nextDue: "2027-01-20"))
        let before = try await db.outboxForTesting().count
        let kicks = DoneKicks()
        let model = makeModel(
            task: MaintTaskRow(id: id, title: "Boiler", rrule: "FREQ=MONTHLY", nextDue: "2027-01-20"), db: db, logId: logId,
            online: false, kicks: kicks
        )
        model.form.cost = "49.90"
        model.form.notes = "Flushed"
        #expect(await model.save())
        #expect(model.phase == .done(MarkDoneOutcome(logId: logId, nextDue: "2027-02-20", queued: true)))
        let queued = try await db.outboxForTesting().dropFirst(before)
        #expect(queued.map { $0.table } == ["maint_log", "maint_task"])
        #expect(queued.map { $0.rowId } == [logId.uuidString.lowercased(), id.uuidString.lowercased()])
        #expect(queued.last?.data.contains(#""next_due":"2027-02-20""#) == true)
        #expect(queued.first?.data.contains(#""done_at":"2027-01-15""#) == true)
        #expect(queued.first?.data.contains(#""notes":"Flushed""#) == true)
        #expect(await kicks.count == 1)
        let tasks = await collect(db.observeMaintTasks(householdId: household))
        #expect(tasks?.first?.nextDue == "2027-02-20")
    }

    @Test("MAINT-05: AC2 online the same local write is made and the sheet says saved")
    func onlineSaved() async throws {
        let db = try await openSyncDatabase(household)
        let id = UUID()
        try await db.upsert(table: "maint_task", row: taskDoneRow(id, rrule: "FREQ=WEEKLY", nextDue: "2027-01-16"))
        let model = makeModel(task: MaintTaskRow(id: id, title: "Gutters", rrule: "FREQ=WEEKLY", nextDue: "2027-01-16"), db: db)
        #expect(await model.save())
        guard case .done(let outcome) = model.phase else { Issue.record("not done"); return }
        #expect(!outcome.queued && outcome.nextDue == "2027-01-23")
    }

    @Test("MAINT-05: a one-off queues only the log and keeps its date")
    func oneOff() async throws {
        let db = try await openSyncDatabase(household)
        let id = UUID()
        try await db.upsert(table: "maint_task", row: taskDoneRow(id, rrule: nil, nextDue: "2027-03-12"))
        let before = try await db.outboxForTesting().count
        let model = makeModel(task: MaintTaskRow(id: id, title: "Sweep", nextDue: "2027-03-12"), db: db)
        #expect(await model.save())
        #expect(try await db.outboxForTesting().dropFirst(before).map { $0.table } == ["maint_log"])
        guard case .done(let outcome) = model.phase else { Issue.record("not done"); return }
        #expect(outcome.nextDue == "2027-03-12")
    }

    @Test("MAINT-05: a bad cost is not written")
    func badCost() async throws {
        let db = try await openSyncDatabase(household)
        let before = try await db.outboxForTesting().count
        let model = makeModel(task: MaintTaskRow(id: UUID(), title: "Gutters"), db: db)
        model.form.cost = "lots"
        #expect(await model.save() == false)
        #expect(model.phase == .new)
        #expect(try await db.outboxForTesting().count == before)
    }

    @Test("MAINT-05: AC4 a photo for the log goes to the upload queue, never the sync outbox, and the log still queues")
    func photoWaitsLogQueues() async throws {
        let db = try await openSyncDatabase(household)
        let id = UUID()
        let logId = UUID()
        try await db.upsert(table: "maint_task", row: taskDoneRow(id, rrule: "FREQ=MONTHLY", nextDue: "2027-01-20"))
        let model = makeModel(task: MaintTaskRow(id: id, title: "Boiler", rrule: "FREQ=MONTHLY", nextDue: "2027-01-20"), db: db, logId: logId, online: false)
        #expect(await model.save())
        let upload = AttachmentUpload(
            id: UUID(), householdId: household, entity: "maint_log", entityId: logId, filename: "boiler.jpg", mime: "image/jpeg", size: 3,
            createdAt: doneNow
        )
        _ = try await db.enqueueAttachmentUpload(upload, bytes: Data([1, 2, 3]))
        let outbox = try await db.outboxForTesting()
        #expect(outbox.contains { $0.table == "maint_log" && $0.rowId == logId.uuidString.lowercased() })
        #expect(!outbox.contains { $0.table == "attachment" })
        #expect(try await db.pendingAttachmentUploads(householdId: household, entity: "maint_log").map(\.entityId) == [logId])
    }

    private func collect(_ stream: AsyncStream<[MaintTaskRow]>) async -> [MaintTaskRow]? {
        for await rows in stream { return rows }
        return nil
    }
}

func taskDoneRow(_ id: UUID, rrule: String?, nextDue: String) -> [String: JSONValue] {
    [
        "id": .string(id.uuidString.lowercased()), "title": .string("Task"), "rrule": rrule.map { JSONValue.string($0) } ?? .null,
        "next_due": .string(nextDue), "asset_id": .null, "description": .null, "deleted_at": .null,
        "created_at": .string("2026-01-01T00:00:00.000Z"),
    ]
}

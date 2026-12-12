import Contract
import Foundation
import Testing
@testable import Maintenance
@testable import Sync

/// 2027-01-15 08:00 UTC.
private let taskNow = Date(timeIntervalSince1970: 1_800_000_000)
private let usEnglish = Locale(identifier: "en_US")

private var utcCalendar: Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "UTC")!
    return calendar
}

private func utcDay(_ text: String) -> Date { Assets.day(text)! }

/// A household database plus a tasks model on it, following the local rows.
@MainActor
final class TaskHarness {
    let household = UUID()
    let db: HouseholdDatabase
    let model: TasksModel
    private let kicks = KickCounter()
    private var followers: [Task<Void, Never>] = []
    private var seededOutbox = 0

    init(
        makeId: @escaping @MainActor () -> UUID = { UUID() }, people: @escaping @MainActor () -> MaintenancePeople = { MaintenancePeople() },
        seed: (HouseholdDatabase, UUID) async throws -> Void = { _, _ in }
    ) async throws {
        let db = try await openSyncDatabase(household)
        self.db = db
        try await seed(db, household)
        seededOutbox = try await db.outboxForTesting().count
        let kicks = kicks
        model = TasksModel(
            householdId: household, database: db, kick: { await kicks.add() }, now: { taskNow }, makeId: makeId, calendar: utcCalendar, people: people
        )
        let model = model
        followers = [Task { await model.start() }, Task { await model.startAssets() }]
        await settle { model.loaded }
    }

    var kickCount: Int { get async { await kicks.count } }

    func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    /// Outbox rows queued after seeding, for the maint_task table.
    func outbox() async throws -> [(op: String, rowId: String, data: String)] {
        try await db.outboxForTesting().dropFirst(seededOutbox).filter { $0.table == "maint_task" }.map { ($0.op, $0.rowId, $0.data) }
    }

    deinit { followers.forEach { $0.cancel() } }
}

func taskRow(_ id: UUID = UUID(), title: String, rrule: String? = nil, nextDue: String? = nil, assetId: UUID? = nil, assignedTo: UUID? = nil) -> [String: JSONValue] {
    [
        "id": .string(id.uuidString.lowercased()), "title": .string(title), "rrule": rrule.map { JSONValue.string($0) } ?? .null,
        "next_due": nextDue.map { JSONValue.string($0) } ?? .null, "asset_id": assetId.map { JSONValue.string($0.uuidString.lowercased()) } ?? .null,
        "assigned_to": assignedTo.map { JSONValue.string($0.uuidString.lowercased()) } ?? .null,
        "description": .null, "deleted_at": .null, "created_at": .string("2026-01-01T00:00:00.000Z"),
    ]
}

@Suite("MAINT-03 recurrence")
struct RecurrenceTests {
    @Test("MAINT-03: AC1 each preset writes its RRULE")
    func presets() {
        let expected: [(TaskFrequency, String)] = [
            (.weekly, "FREQ=WEEKLY"), (.monthly, "FREQ=MONTHLY"), (.quarterly, "FREQ=MONTHLY;INTERVAL=3"),
            (.twiceYearly, "FREQ=MONTHLY;INTERVAL=6"), (.yearly, "FREQ=YEARLY"),
        ]
        for (frequency, rrule) in expected {
            #expect(Tasks.recurrence(TaskForm(title: "x", frequency: frequency))?.rrule == rrule, "\(frequency)")
        }
    }

    @Test("MAINT-03: AC2 Custom turns the interval and unit into the RRULE")
    func custom() {
        let cases: [(String, RecurrenceUnit, String?)] = [
            ("2", .week, "FREQ=WEEKLY;INTERVAL=2"), ("1", .day, "FREQ=DAILY"), ("18", .month, "FREQ=MONTHLY;INTERVAL=18"),
            (" 5 ", .year, "FREQ=YEARLY;INTERVAL=5"), ("0", .month, nil), ("-1", .month, nil), ("two", .month, nil), ("", .month, nil),
            ("1000", .month, nil),
        ]
        for (interval, unit, rrule) in cases {
            let form = TaskForm(title: "x", frequency: .custom, customInterval: interval, customUnit: unit)
            #expect(Tasks.recurrence(form)?.rrule == rrule, "\(interval) \(unit)")
        }
    }

    @Test("MAINT-03: an RRULE reads back to its rule, ignoring parts it does not use, and bad ones give nil")
    func parsing() {
        #expect(Recurrence(rrule: "FREQ=MONTHLY;INTERVAL=3") == Recurrence(unit: .month, interval: 3))
        #expect(Recurrence(rrule: "FREQ=WEEKLY;BYDAY=MO") == Recurrence(unit: .week))
        #expect(Recurrence(rrule: "freq=yearly") == Recurrence(unit: .year))
        for bad in ["", "FREQ=HOURLY", "INTERVAL=2", "FREQ=MONTHLY;INTERVAL=0", "FREQ=MONTHLY;INTERVAL=x", "nonsense"] {
            #expect(Recurrence(rrule: bad) == nil, "\(bad)")
        }
    }

    @Test("MAINT-03: labels and presets")
    func labels() {
        #expect(Recurrence(unit: .month).label == "Every month")
        #expect(Recurrence(unit: .month, interval: 3).label == "Every 3 months")
        #expect(Recurrence(unit: .week, interval: 2).label == "Every 2 weeks")
        #expect(TaskFrequency.matching(Recurrence(unit: .month, interval: 6)) == .twiceYearly)
        #expect(TaskFrequency.matching(Recurrence(unit: .day, interval: 10)) == .custom)
    }

    @Test("MAINT-03: advancing steps by the unit, and a month end clamps to the shorter month")
    func advance() {
        #expect(Assets.dayText(Recurrence(unit: .week).advance(utcDay("2027-01-15"))) == "2027-01-22")
        #expect(Assets.dayText(Recurrence(unit: .month, interval: 3).advance(utcDay("2027-01-15"))) == "2027-04-15")
        #expect(Assets.dayText(Recurrence(unit: .month).advance(utcDay("2027-01-31"))) == "2027-02-28")
        #expect(Assets.dayText(Recurrence(unit: .year).advance(utcDay("2027-01-15"))) == "2028-01-15")
    }
}

@Suite("MAINT-03 task logic")
struct TaskLogicTests {
    @Test("MAINT-03: a title is required and a Custom interval must be a number")
    func validation() {
        #expect(Tasks.problems(TaskForm()) == [.emptyTitle])
        #expect(Tasks.problems(TaskForm(title: "Boiler service")).isEmpty)
        #expect(Tasks.problems(TaskForm(title: "x", frequency: .custom, customInterval: "x")) == [.badInterval])
        #expect(Tasks.problems(TaskForm(frequency: .custom, customInterval: "0")) == [.emptyTitle, .badInterval])
        #expect(TaskProblem.emptyTitle.message == "Give the task a title")
    }

    @Test("MAINT-03: AC1 the first due day is one step after today unless one was picked")
    func firstDue() {
        let today = utcDay("2027-01-15")
        #expect(Tasks.firstDue(TaskForm(title: "x", frequency: .monthly), today: today) == utcDay("2027-02-15"))
        #expect(Tasks.firstDue(TaskForm(title: "x", frequency: .quarterly, nextDue: utcDay("2027-03-01")), today: today) == utcDay("2027-03-01"))
        #expect(Tasks.firstDue(TaskForm(title: "x", frequency: .custom, customInterval: "x"), today: today) == nil)
    }

    @Test("MAINT-03: the fields are written trimmed, with the rule, the asset and the next due day")
    func fields() {
        let asset = UUID()
        let fields = Tasks.fields(
            TaskForm(title: " Boiler service ", description: " Yearly ", assetId: asset, frequency: .yearly), today: utcDay("2027-01-15")
        )
        #expect(fields["title"] == .string("Boiler service"))
        #expect(fields["description"] == .string("Yearly"))
        #expect(fields["asset_id"] == .string(asset.uuidString.lowercased()))
        #expect(fields["rrule"] == .string("FREQ=YEARLY"))
        #expect(fields["next_due"] == .string("2028-01-15"))
        let bare = Tasks.fields(TaskForm(title: "x"), today: utcDay("2027-01-15"))
        #expect(bare["description"] == .null && bare["asset_id"] == .null)
    }

    @Test("MAINT-03: AC3 the schedule line says Every … and the next date")
    func schedule() {
        #expect(Tasks.schedule(rrule: "FREQ=MONTHLY;INTERVAL=3", nextDue: "2027-03-12", locale: usEnglish) == "Every 3 months · next Mar 12, 2027")
        #expect(Tasks.schedule(rrule: "FREQ=WEEKLY", nextDue: nil, locale: usEnglish) == "Every week")
        #expect(Tasks.schedule(rrule: nil, nextDue: "2027-03-12", locale: usEnglish) == "One-off · due Mar 12, 2027")
        #expect(Tasks.schedule(rrule: nil, nextDue: nil, locale: usEnglish) == "One-off")
        #expect(Tasks.schedule(rrule: "FREQ=HOURLY", nextDue: "2027-03-12", locale: usEnglish) == "Repeats · next Mar 12, 2027")
    }

    @Test("MAINT-03: a task is overdue only before today")
    func overdue() {
        let today = utcDay("2027-01-15")
        #expect(Tasks.isOverdue(nextDue: "2027-01-14", today: today))
        #expect(!Tasks.isOverdue(nextDue: "2027-01-15", today: today))
        #expect(!Tasks.isOverdue(nextDue: nil, today: today))
    }

    @Test("MAINT-03: an existing task opens in the form as its preset, or as Custom")
    func formFromRow() {
        let monthly = MaintTaskRow(id: UUID(), title: "A", rrule: "FREQ=MONTHLY;INTERVAL=3", nextDue: "2027-03-12")
        #expect(TaskForm(monthly).frequency == .quarterly)
        #expect(TaskForm(monthly).nextDue == utcDay("2027-03-12"))
        let custom = TaskForm(MaintTaskRow(id: UUID(), title: "B", rrule: "FREQ=DAILY;INTERVAL=10"))
        #expect(custom.frequency == .custom && custom.customInterval == "10" && custom.customUnit == .day)
    }
}

@MainActor
@Suite("MAINT-03 task model", .serialized)
struct TaskModelTests {
    @Test("MAINT-03: AC1 and AC4 offline, a monthly task is stored with its rule and next date and queues exactly one upsert")
    func createOffline() async throws {
        let id = UUID()
        let h = try await TaskHarness(makeId: { id })
        #expect(await h.model.save(id: nil, form: TaskForm(title: "Boiler service", frequency: .monthly)))
        await h.settle { h.model.tasks.count == 1 }
        #expect(h.model.tasks == [MaintTaskRow(id: id, title: "Boiler service", rrule: "FREQ=MONTHLY", nextDue: "2027-02-15")])
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.op == "upsert")
        #expect(queued.first?.rowId == id.uuidString.lowercased())
        #expect(queued.first?.data.contains(#""rrule":"FREQ=MONTHLY""#) == true)
        #expect(queued.first?.data.contains(#""next_due":"2027-02-15""#) == true)
        #expect(await h.kickCount == 1)
    }

    @Test("MAINT-03: AC2 a Custom task keeps its interval and unit as the RRULE")
    func customStored() async throws {
        let h = try await TaskHarness()
        let form = TaskForm(title: "Gutters", frequency: .custom, customInterval: "2", customUnit: .week)
        #expect(await h.model.save(id: nil, form: form))
        await h.settle { h.model.tasks.count == 1 }
        #expect(h.model.tasks.first?.rrule == "FREQ=WEEKLY;INTERVAL=2")
        #expect(h.model.schedule(try #require(h.model.tasks.first)).hasPrefix("Every 2 weeks · next "))
    }

    @Test("MAINT-03: an edit queues only the editable fields and a form with a problem writes nothing")
    func editAndInvalid() async throws {
        let id = UUID()
        let h = try await TaskHarness(seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(id, title: "Old", rrule: "FREQ=MONTHLY", nextDue: "2027-02-01"))
        })
        await h.settle { h.model.tasks.count == 1 }
        #expect(await h.model.save(id: nil, form: TaskForm(title: " ")) == false)
        #expect(await h.model.save(id: id, form: TaskForm(title: "New", frequency: .custom, customInterval: "x")) == false)
        #expect(try await h.outbox().isEmpty)
        var form = TaskForm(try #require(h.model.task(id)))
        form.title = "New"
        #expect(await h.model.save(id: id, form: form))
        await h.settle { h.model.tasks.first?.title == "New" }
        #expect(h.model.tasks.first?.title == "New")
        #expect(try await h.outbox().count == 1)
    }

    @Test("MAINT-03: tasks come soonest due first, undated last, and carry their asset's name")
    func ordering() async throws {
        let asset = UUID()
        let h = try await TaskHarness(seed: { db, _ in
            try await db.upsert(table: "asset", row: assetRow(asset, name: "Boiler"))
            try await db.upsert(table: "maint_task", row: taskRow(title: "Later", rrule: "FREQ=YEARLY", nextDue: "2027-09-01"))
            try await db.upsert(table: "maint_task", row: taskRow(title: "Undated"))
            try await db.upsert(table: "maint_task", row: taskRow(title: "Soon", rrule: "FREQ=MONTHLY", nextDue: "2027-01-20", assetId: asset))
        })
        await h.settle { h.model.tasks.count == 3 && h.model.assets.count == 1 }
        #expect(h.model.tasks.map(\.title) == ["Soon", "Later", "Undated"])
        #expect(h.model.assetName(h.model.tasks.first?.assetId) == "Boiler")
        #expect(h.model.assetName(nil) == nil)
    }

    @Test("MAINT-03: the model's clock decides overdue")
    func overdue() async throws {
        let h = try await TaskHarness(seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(title: "Late", rrule: "FREQ=MONTHLY", nextDue: "2027-01-14"))
            try await db.upsert(table: "maint_task", row: taskRow(title: "Today", rrule: "FREQ=MONTHLY", nextDue: "2027-01-15"))
        })
        await h.settle { h.model.tasks.count == 2 }
        #expect(h.model.tasks.map(h.model.isOverdue) == [true, false])
    }
}

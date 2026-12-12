import Contract
import Foundation
import Testing
@testable import Maintenance
@testable import Sync

private let me = UUID()
private let anna = UUID()
private let people = MaintenancePeople(
    meId: me, members: [.init(id: anna, name: "Anna Kovacs"), .init(id: me, name: "Viktor Ferenczi")]
)

@Suite("MAINT-15 assignee logic")
struct AssigneeTests {
    @Test("MAINT-15: AC1 the chosen member is what assigned_to holds, for a new task and for a patch")
    func fieldsHoldTheMember() {
        let today = Assets.day("2027-01-15")!
        let fields = Tasks.fields(TaskForm(title: "Boiler", assignedTo: anna), today: today)
        #expect(fields["assigned_to"] == .string(anna.uuidString.lowercased()))
        let row = Tasks.row(id: UUID(), householdId: UUID(), form: TaskForm(title: "Boiler", assignedTo: anna), today: today, now: today)
        #expect(row["assigned_to"] == .string(anna.uuidString.lowercased()))
    }

    @Test("MAINT-15: AC2 clearing the assignee writes null")
    func clearWritesNull() {
        let today = Assets.day("2027-01-15")!
        #expect(Tasks.fields(TaskForm(title: "Boiler"), today: today)["assigned_to"] == .null)
        var form = TaskForm(MaintTaskRow(id: UUID(), title: "Boiler", rrule: "FREQ=MONTHLY", assignedTo: anna))
        #expect(form.assignedTo == anna)
        form.assignedTo = nil
        #expect(Tasks.fields(form, today: today)["assigned_to"] == .null)
    }

    @Test("MAINT-15: the picker lists Nobody, Me, then the others; an unnamed current assignee stays a choice")
    func options() {
        #expect(Tasks.assigneeOptions(people: people, current: nil).map(\.label) == ["Nobody", "Me", "Anna Kovacs"])
        #expect(Tasks.assigneeOptions(people: people, current: nil).map(\.id) == [nil, me, anna])
        let gone = UUID()
        let withGone = Tasks.assigneeOptions(people: people, current: gone)
        #expect(withGone.last == AssigneeOption(id: gone, label: "Member"))
    }

    @Test("MAINT-15: the assignee is named, 'Me' for the signed-in member, 'Member' when the cache cannot name them")
    func assignee() {
        #expect(Tasks.assignee(of: nil, people: people) == nil)
        let other = Tasks.assignee(of: anna, people: people)
        #expect(other == Assignee(userId: anna, name: "Anna Kovacs", initials: "AK", isMe: false))
        #expect(other?.label == "Anna Kovacs")
        let mine = Tasks.assignee(of: me, people: people)
        #expect(mine?.label == "Me" && mine?.initials == "VF")
        let unknown = UUID()
        #expect(Tasks.assignee(of: unknown, people: people) == Assignee(userId: unknown, name: "Member", initials: "?", isMe: false))
    }

    @Test("MAINT-15: AC3 the reminder note says who gets it")
    func reminderNote() {
        #expect(Tasks.reminderNote(nil) == "The reminder goes to everyone in the household.")
        #expect(Tasks.reminderNote(Tasks.assignee(of: anna, people: people)) == "The reminder goes only to Anna Kovacs.")
        #expect(Tasks.reminderNote(Tasks.assignee(of: me, people: people)) == "The reminder goes only to you.")
    }

    @Test("MAINT-15: initials of one word, two words and nothing")
    func initials() {
        #expect(Tasks.initials("Anna") == "A")
        #expect(Tasks.initials("anna kovacs") == "AK")
        #expect(Tasks.initials(" ") == "?")
    }
}

@MainActor
@Suite("MAINT-15 assignee model", .serialized)
struct AssigneeModelTests {
    @Test("MAINT-15: AC1 and AC4 offline, assigning a member stores it, queues one patch and the row shows them")
    func assignOffline() async throws {
        let id = UUID()
        let h = try await TaskHarness(people: { people }, seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(id, title: "Boiler", rrule: "FREQ=MONTHLY", nextDue: "2027-02-01"))
        })
        await h.settle { h.model.tasks.count == 1 }
        var form = TaskForm(try #require(h.model.task(id)))
        form.assignedTo = anna
        #expect(await h.model.save(id: id, form: form))
        await h.settle { h.model.task(id)?.assignedTo == anna }
        #expect(h.model.task(id)?.assignedTo == anna)
        #expect(h.model.assignee(try #require(h.model.task(id)))?.initials == "AK")
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.op == "upsert")
        #expect(queued.first?.data.contains(#""assigned_to":"\#(anna.uuidString.lowercased())""#) == true)
        #expect(await h.kickCount == 1)
    }

    @Test("MAINT-15: AC2 clearing the assignee stores null and queues it")
    func clearOffline() async throws {
        let id = UUID()
        let h = try await TaskHarness(people: { people }, seed: { db, _ in
            try await db.upsert(table: "maint_task", row: taskRow(id, title: "Boiler", rrule: "FREQ=MONTHLY", nextDue: "2027-02-01", assignedTo: anna))
        })
        await h.settle { h.model.task(id)?.assignedTo == anna }
        var form = TaskForm(try #require(h.model.task(id)))
        form.assignedTo = nil
        #expect(await h.model.save(id: id, form: form))
        await h.settle { h.model.task(id)?.assignedTo == nil }
        #expect(h.model.task(id)?.assignedTo == nil)
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.data.contains(#""assigned_to":null"#) == true)
    }

    @Test("MAINT-15: a new task can be created already assigned")
    func createAssigned() async throws {
        let id = UUID()
        let h = try await TaskHarness(makeId: { id }, people: { people })
        #expect(await h.model.save(id: nil, form: TaskForm(title: "Smoke alarms", assignedTo: me)))
        await h.settle { h.model.tasks.count == 1 }
        #expect(h.model.tasks.first?.assignedTo == me)
        #expect(h.model.assignee(try #require(h.model.tasks.first))?.isMe == true)
    }
}

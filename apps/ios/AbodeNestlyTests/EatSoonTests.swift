import Contract
import Foundation
import Testing
@testable import Core
@testable import Pantry
@testable import Sync

/// The date the harness's models call today (their clock is `LocationsTests`' fixed instant).
private let harnessToday = PantryItems.todayISO(now: Date(timeIntervalSince1970: 1_800_000_000))

/// `days` after `iso`, as `YYYY-MM-DD`.
private func after(_ iso: String, days: Int) -> String {
    let start = PantryItems.date(iso)!
    return PantryItems.iso(Calendar.current.date(byAdding: .day, value: days, to: start)!)
}

private func decode(_ text: String) throws -> [String: JSONValue] {
    try JSONDecoder().decode([String: JSONValue].self, from: Data(text.utf8))
}

private func item(_ name: String, expires: String?, id: UUID = UUID()) -> PantryItemRow {
    PantryItemRow(id: id, name: name, expiresAt: expires)
}

private func names(_ group: EatSoonGroup?) -> [String] { group?.items.map(\.name) ?? [] }

/// Twin of `web/src/pantry/EatSoon.test.ts`: the grouping is pure and table-tested.
@Suite("PANT-05 eat soon logic")
struct EatSoonLogicTests {
    private let today = "2027-01-15"

    private func groups(_ items: [PantryItemRow], today: String? = nil) -> [EatSoonGroup] {
        PantryItems.eatSoonGroups(items, today: today ?? self.today)
    }

    @Test("PANT-05: AC1 an item expiring tomorrow is under Tomorrow")
    func tomorrow() {
        let result = groups([item("Milk", expires: "2027-01-16")])
        #expect(result.map(\.key) == [.tomorrow] && result.map(\.title) == ["Tomorrow"])
        #expect(names(result.first) == ["Milk"])
    }

    @Test("PANT-05: AC2 day 7 is under This week and day 8 is not listed")
    func window() {
        let result = groups([item("Seven", expires: "2027-01-22"), item("Eight", expires: "2027-01-23")])
        #expect(result.map(\.key) == [.week])
        #expect(names(result.first) == ["Seven"])
        #expect(groups([item("Eight", expires: "2027-01-23")]).isEmpty)
    }

    @Test("PANT-05: today and already expired items are under Today, and the days after tomorrow under This week")
    func todayGroup() {
        let result = groups([
            item("Old", expires: "2026-12-01"), item("Now", expires: "2027-01-15"), item("Soon", expires: "2027-01-17"),
            item("Next", expires: "2027-01-16"),
        ])
        #expect(result.map(\.key) == [.today, .tomorrow, .week])
        #expect(names(result[0]) == ["Old", "Now"] && names(result[1]) == ["Next"] && names(result[2]) == ["Soon"])
    }

    @Test("PANT-05: items with no expiry or an unreadable one are not listed, and empty groups are left out")
    func excluded() {
        #expect(groups([item("Rice", expires: nil), item("Odd", expires: "soon")]).isEmpty)
        #expect(groups([]).isEmpty)
        #expect(groups([item("Milk", expires: "2027-01-15")], today: "not a date").isEmpty)
    }

    @Test("PANT-05: rows are sorted by expiry, then by name ignoring case")
    func order() {
        let result = groups([
            item("banana", expires: "2027-01-18"), item("Cherry", expires: "2027-01-17"), item("apple", expires: "2027-01-18"),
            item("Date", expires: "2027-01-18"),
        ])
        #expect(names(result.first) == ["Cherry", "apple", "banana", "Date"])
    }

    @Test("PANT-05: the day count crosses a month end")
    func monthEnd() {
        let result = groups([item("Milk", expires: "2027-02-01"), item("Eggs", expires: "2027-02-07"), item("Jam", expires: "2027-02-08")], today: "2027-01-31")
        #expect(result.map(\.key) == [.tomorrow, .week])
        #expect(names(result[1]) == ["Eggs"])
    }
}

/// `finishPantryItem` and the model's `finish`: the same write as D1's delete, with the reason of the movement.
@MainActor
@Suite("PANT-05 finish writes", .serialized)
struct EatSoonWriteTests {
    private func seeded(quantity: Double = 2, expires: String? = nil, window: Duration = .seconds(30), _ id: UUID = UUID()) async throws -> LocationsHarness {
        let h = try await LocationsHarness(undoWindow: window, seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk", quantity: quantity, expires: expires))
        })
        await h.settle { h.items.stored.count == 1 }
        return h
    }

    @Test("PANT-05: AC3 finishing as used queues a used movement of what is left, then the delete")
    func usedWrites() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 2.5, id)
        try await h.db.finishPantryItem(householdId: h.household, id: id, reason: "used")
        let rows = try await h.outbox("pantry_item")
        #expect(rows.map(\.op) == ["delta", "delete"])
        #expect(rows[0].data == #"{"delta":-2.5,"field":"quantity","reason":"used"}"#)
        #expect(try decode(rows[0].data)["quantity"] == nil)
    }

    @Test("PANT-05: AC4 finishing as discarded queues a discarded movement, then the delete")
    func discardedWrites() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 2, id)
        try await h.db.finishPantryItem(householdId: h.household, id: id, reason: "discarded")
        let rows = try await h.outbox("pantry_item")
        #expect(rows.map(\.op) == ["delta", "delete"])
        #expect(rows[0].data == #"{"delta":-2,"field":"quantity","reason":"discarded"}"#)
    }

    @Test("PANT-05: at 0 or below only the delete is queued, for either reason")
    func atZero() async throws {
        for reason in ["used", "discarded"] {
            for quantity in [0.0, -1.0] {
                let h = try await seeded(quantity: quantity)
                let row = try #require(h.items.stored.first)
                try await h.db.finishPantryItem(householdId: h.household, id: row.id, reason: reason)
                #expect(try await h.outbox("pantry_item").map(\.op) == ["delete"])
            }
        }
    }

    @Test("PANT-05: a finish for another household than the open one throws and writes nothing")
    func otherHousehold() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 2, id)
        var failed = false
        do { try await h.db.finishPantryItem(householdId: UUID(), id: id, reason: "used") } catch { failed = true }
        #expect(failed)
        #expect(try await h.outbox("pantry_item").isEmpty)
    }

    @Test("PANT-05: used hides the row, and after the window queues a used delta then the delete")
    func modelUsed() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 2, window: .milliseconds(20), id)
        h.items.finish(try #require(h.items.stored.first), reason: .used)
        #expect(h.items.visible.isEmpty)
        await h.settle { h.items.pending.isEmpty && h.items.stored.isEmpty }
        let rows = try await h.outbox("pantry_item")
        #expect(rows.map(\.op) == ["delta", "delete"] && rows.allSatisfy { $0.rowId == id.uuidString.lowercased() })
        #expect(try decode(rows[0].data)["reason"] == .string("used"))
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-05: discard shows Discarded Milk and queues a discarded delta then the delete")
    func modelDiscarded() async throws {
        let h = try await seeded(quantity: 2, window: .milliseconds(20))
        h.items.finish(try #require(h.items.stored.first), reason: .discarded)
        await h.settle { h.items.pending.isEmpty && h.items.stored.isEmpty }
        let rows = try await h.outbox("pantry_item")
        #expect(rows.map(\.op) == ["delta", "delete"])
        #expect(try decode(rows[0].data)["reason"] == .string("discarded"))
        #expect(PendingItemDelete(id: UUID(), name: "Milk", reason: .discarded).message == "Discarded Milk")
    }

    @Test("PANT-05: the toast reads Used Milk and Discarded Milk while the window is open")
    func toasts() async throws {
        let h = try await seeded()
        let row = try #require(h.items.stored.first)
        h.items.finish(row, reason: .used)
        #expect(h.items.toasts.map(\.message) == ["Used Milk"])
        h.items.finish(row, reason: .discarded)
        #expect(h.items.toasts.map(\.message) == ["Discarded Milk"])
        h.items.undo(row.id)
    }

    @Test("PANT-05: Undo inside the window writes nothing and brings the row back")
    func undoWritesNothing() async throws {
        let h = try await seeded()
        let row = try #require(h.items.stored.first)
        h.items.finish(row, reason: .used)
        h.items.undo(row.id)
        #expect(h.items.toasts.isEmpty && h.items.visible.count == 1)
        #expect(try await h.outbox("pantry_item").isEmpty)
        #expect(await h.kickCount == 0)
    }

    @Test("PANT-05: flush writes the waiting finishes, each with its own reason, and kicks once")
    func flushWrites() async throws {
        let a = UUID(), b = UUID()
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(a, name: "Milk", quantity: 1))
            try await db.upsert(table: "pantry_item", row: pantryRow(b, name: "Eggs", quantity: 1))
        })
        await h.settle { h.items.stored.count == 2 }
        h.items.finish(try #require(h.items.stored.first { $0.id == a }), reason: .used)
        h.items.finish(try #require(h.items.stored.first { $0.id == b }), reason: .discarded)
        await h.items.flush()
        #expect(h.items.pending.isEmpty)
        let rows = try await h.outbox("pantry_item")
        #expect(rows.filter { $0.op == "delete" }.count == 2)
        let reasons = try rows.filter { $0.op == "delta" }.map { (id: $0.rowId, reason: try decode($0.data)["reason"]) }
        #expect(reasons.first { $0.id == a.uuidString.lowercased() }?.reason == .string("used"))
        #expect(reasons.first { $0.id == b.uuidString.lowercased() }?.reason == .string("discarded"))
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-05: D1's delete still reads Deleted Milk and queues a discarded movement")
    func deleteUnchanged() async throws {
        let h = try await seeded(window: .milliseconds(20))
        h.items.delete(try #require(h.items.stored.first))
        #expect(h.items.pending.first?.reason == .deleted)
        #expect(PendingItemDelete(id: UUID(), name: "Milk").message == "Deleted Milk")
        await h.settle { h.items.pending.isEmpty && h.items.stored.isEmpty }
        let rows = try await h.outbox("pantry_item")
        #expect(try decode(rows[0].data)["reason"] == .string("discarded"))
    }

    @Test("PANT-05: the model's groups follow the stored items and leave out a finished one")
    func modelGroups() async throws {
        let tomorrow = after(harnessToday, days: 1), far = after(harnessToday, days: 8)
        let milk = UUID()
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(milk, name: "Milk", expires: tomorrow))
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Jam", expires: far))
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Rice"))
        })
        await h.settle { h.items.stored.count == 3 }
        #expect(h.items.eatSoon.map(\.key) == [.tomorrow] && names(h.items.eatSoon.first) == ["Milk"])
        h.items.finish(try #require(h.items.stored.first { $0.id == milk }), reason: .used)
        #expect(h.items.eatSoon.isEmpty)
        h.items.undo(milk)
        #expect(h.items.eatSoon.count == 1)
    }
}

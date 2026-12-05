import Contract
import Foundation
import Testing
@testable import Pantry
@testable import Sync

let usageNow = Date(timeIntervalSince1970: 1_800_000_000)

func usageDaysAgo(_ days: Double) -> Date { usageNow.addingTimeInterval(-days * 86_400) }

private let milk = UUID()
private let rice = UUID()
private let riceTwin = UUID()

private func move(_ item: UUID, _ delta: Double, _ reason: String, daysAgo: Double) -> PantryUsageMovement {
    PantryUsageMovement(itemId: item, delta: delta, reason: reason, date: usageDaysAgo(daysAgo))
}

/// Twin of `web/src/pantry/Usage.test.ts`.
@Suite("PANT-11 usage logic")
struct UsageLogicTests {
    @Test("PANT-11: AC1 under two weeks of movements, or none, is insufficient data")
    func insufficient() {
        let items = [PantryUsageItem(id: milk, name: "Milk", unit: "l")]
        #expect(PantryItems.usage(items: items, movements: [], now: usageNow) == PantryUsageResult(state: .insufficientData, rows: []))
        let young = PantryItems.usage(items: items, movements: [move(milk, -1, "used", daysAgo: 13)], now: usageNow)
        #expect(young.state == .insufficientData && young.rows.isEmpty)
        let old = PantryItems.usage(items: items, movements: [move(milk, -1, "used", daysAgo: 14)], now: usageNow)
        #expect(old.state == .populated)
    }

    @Test("PANT-11: AC2 per week is the used amount over the item's own history, at least 1 and at most 8 weeks")
    func perWeek() {
        let items = [PantryUsageItem(id: milk, name: "Milk", unit: "l")]
        // 14 days of history is 2 weeks: 5 used over 2 weeks is 2.5 a week.
        let two = PantryItems.usage(items: items, movements: [
            move(milk, 10, "added", daysAgo: 14), move(milk, -2, "used", daysAgo: 10), move(milk, -3, "used", daysAgo: 3),
        ], now: usageNow)
        #expect(two.rows.first?.perWeek == 2.5)
        // 70 days of history counts as 8 weeks, and only the last 56 days are consumption.
        let long = PantryItems.usage(items: items, movements: [
            move(milk, 10, "added", daysAgo: 70), move(milk, -4, "used", daysAgo: 60), move(milk, -16, "used", daysAgo: 5),
        ], now: usageNow)
        #expect(long.rows.first?.perWeek == 2)
    }

    @Test("PANT-11: only used movements with a negative delta are consumption")
    func onlyUsed() {
        let items = [PantryUsageItem(id: milk, name: "Milk")]
        let result = PantryItems.usage(items: items, movements: [
            move(milk, 5, "added", daysAgo: 20), move(milk, -1, "discarded", daysAgo: 5), move(milk, -1, "adjusted", daysAgo: 4),
            move(milk, 1, "used", daysAgo: 3), move(milk, -2, "used", daysAgo: 2),
        ], now: usageNow)
        #expect(result.rows.first?.perWeek == (2 / (20.0 / 7) * 100).rounded() / 100)
        #expect(result.rows.first?.bars.reduce(0, +) == 2)
    }

    @Test("PANT-11: AC3 last restocked is the newest positive added or restocked movement; none is nil")
    func lastRestocked() {
        let items = [PantryUsageItem(id: milk, name: "Milk"), PantryUsageItem(id: rice, name: "Rice")]
        let result = PantryItems.usage(items: items, movements: [
            move(milk, 3, "added", daysAgo: 30), move(milk, 2, "restocked", daysAgo: 9), move(milk, -1, "used", daysAgo: 1),
            move(rice, -1, "used", daysAgo: 20), move(rice, 1, "adjusted", daysAgo: 2),
        ], now: usageNow)
        #expect(result.rows.first { $0.nameKey == "milk" }?.lastRestocked == usageDaysAgo(9))
        #expect(result.rows.first { $0.nameKey == "rice" }?.lastRestocked == nil)
    }

    @Test("PANT-11: eight weekly bars, oldest first, put each used amount in its week")
    func bars() {
        let items = [PantryUsageItem(id: milk, name: "Milk")]
        let result = PantryItems.usage(items: items, movements: [
            move(milk, 9, "added", daysAgo: 60), move(milk, -2, "used", daysAgo: 55), move(milk, -3, "used", daysAgo: 10),
            move(milk, -1, "used", daysAgo: 1), move(milk, -4, "used", daysAgo: 70),
        ], now: usageNow)
        // 55 days ago is the oldest week (index 0), 10 days ago the second to last, and 1 day ago the last; 70 days is outside.
        #expect(result.rows.first?.bars == [2, 0, 0, 0, 0, 0, 3, 1])
    }

    @Test("PANT-11: items with the same name are one row, take the non-nil unit, and unused items read 0")
    func grouping() {
        let items = [
            PantryUsageItem(id: rice, name: "Rice"), PantryUsageItem(id: riceTwin, name: " rice ", unit: "kg"),
            PantryUsageItem(id: milk, name: "Milk", unit: "l"),
        ]
        let result = PantryItems.usage(items: items, movements: [
            move(rice, -1, "used", daysAgo: 14), move(riceTwin, -1, "used", daysAgo: 7), move(milk, 5, "added", daysAgo: 7),
        ], now: usageNow)
        #expect(result.rows.map(\.nameKey) == ["rice", "milk"])
        #expect(result.rows.first?.unit == "kg")
        #expect(result.rows.first?.perWeek == 1)
        #expect(result.rows.last?.perWeek == 0)
    }

    @Test("PANT-11: rows sort by per week, then name; no live items is insufficient data; future movements are ignored")
    func sortAndEmpty() {
        let a = UUID(), b = UUID()
        let items = [PantryUsageItem(id: a, name: "Beans"), PantryUsageItem(id: b, name: "Apples")]
        let result = PantryItems.usage(items: items, movements: [
            move(a, -2, "used", daysAgo: 14), move(b, -2, "used", daysAgo: 14), move(b, -9, "used", daysAgo: -1),
        ], now: usageNow)
        #expect(result.rows.map(\.name) == ["Apples", "Beans"])
        #expect(PantryItems.usage(items: [], movements: [move(milk, -1, "used", daysAgo: 20)], now: usageNow).state == .insufficientData)
    }

    @Test("PANT-11: bar heights are shares of the busiest week, and an all-zero row is flat")
    func heights() {
        #expect(PantryItems.usageBarHeights([0, 1, 2, 4, 0, 0, 0, 2]) == [0, 25, 50, 100, 0, 0, 0, 50])
        #expect(PantryItems.usageBarHeights([0, 0, 0, 0, 0, 0, 0, 0]) == [0, 0, 0, 0, 0, 0, 0, 0])
    }

    @Test("PANT-11: the labels")
    func labels() {
        let en = Locale(identifier: "en_GB")
        #expect(PantryItems.perWeekLabel(2.5, unit: "kg", locale: en) == "2.5 kg / week")
        #expect(PantryItems.perWeekLabel(0, unit: nil, locale: en) == "0 / week")
        #expect(PantryItems.perWeekLabel(1.25, unit: " ", locale: en) == "1.25 / week")
        #expect(PantryItems.restockedLabel(nil, locale: en) == "Never restocked")
        #expect(PantryItems.restockedLabel(Date(timeIntervalSince1970: 1_796_000_000), locale: en).hasPrefix("Last restocked "))
    }
}

/// The database read D5 follows.
@Suite("PANT-11 usage source")
struct UsageSourceTests {
    @Test("PANT-11: observePantryUsage returns live items and non-deleted movements, and follows a pull")
    func observes() async throws {
        let household = UUID()
        let db = try await openSyncDatabase(household)
        let itemId = UUID()
        try await db.upsert(table: "pantry_item", row: pantryRow(itemId, name: "Milk", unit: "l"))
        let gone = UUID()
        try await db.upsert(table: "pantry_item", row: pantryRow(gone, name: "Old"))
        try await db.remove(table: "pantry_item", id: gone)

        var stream = await db.observePantryUsage(householdId: household).makeAsyncIterator()
        let first = try #require(await stream.next())
        #expect(first.items.map(\.name) == ["Milk"] && first.items.first?.unit == "l" && first.movements.isEmpty)

        let key = household.uuidString.lowercased()
        func row(_ id: String, deleted: String?) -> [String: JSONValue] {
            [
                "id": .string(id), "household_id": .string(key), "pantry_item_id": .string(itemId.uuidString.lowercased()),
                "delta": .double(-2), "reason": .string("used"), "created_at": .string("2027-01-15T10:00:00.000000+00:00"),
                "deleted_at": deleted.map { JSONValue.string($0) } ?? .null, "sync_seq": .int(3),
            ]
        }
        _ = try await db.applyPull(householdId: household, page: SyncPullPage(
            cursor: 1, hasMore: false,
            changes: ["pantry_movement": [row(UUID().uuidString.lowercased(), deleted: nil), row(UUID().uuidString.lowercased(), deleted: "2027-01-16T00:00:00.000000+00:00")]]
        ))
        var latest = first
        while latest.movements.isEmpty, let next = await stream.next() { latest = next }
        #expect(latest.movements.count == 1)
        #expect(latest.movements.first?.delta == -2 && latest.movements.first?.reason == "used" && latest.movements.first?.itemId == itemId)
    }
}

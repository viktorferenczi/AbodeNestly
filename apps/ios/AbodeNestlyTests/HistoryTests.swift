import Contract
import Foundation
import Testing
@testable import Pantry
@testable import Sync

private let base = Date(timeIntervalSince1970: 1_800_000_000)
private let me = UUID(uuidString: "00000000-0000-0000-0000-00000000000A")!
private let anna = UUID(uuidString: "00000000-0000-0000-0000-00000000000B")!
private let stranger = UUID(uuidString: "00000000-0000-0000-0000-00000000000C")!
private let people = PantryPeople(meId: me, names: [anna: "Anna"])
private let en = Locale(identifier: "en_GB")
private let utc = TimeZone(secondsFromGMT: 0)!

private func at(_ seconds: Double) -> Date { base.addingTimeInterval(seconds) }

private func moved(
    _ id: String, _ seconds: Double, delta: Double = -1, reason: String = "used", actor: UUID? = nil, seq: Int = 1
) -> PantryMovementRecord {
    PantryMovementRecord(id: id, date: at(seconds), delta: delta, reason: reason, actorId: actor?.uuidString.lowercased(), syncSeq: seq)
}

private func queued(_ id: String, _ seconds: Double, delta: Double = -1, reason: String = "used") -> QueuedDeltaRecord {
    QueuedDeltaRecord(id: id, date: at(seconds), delta: delta, reason: reason)
}

/// A pulled `pantry_movement` row as the server sends it.
private func movementRow(
    _ id: String, item: UUID, household: UUID, delta: Double = -1, reason: String = "used", actor: UUID? = nil,
    created: String = "2027-01-15T10:00:00.123456+00:00", seq: Int = 5, deleted: String? = nil
) -> [String: JSONValue] {
    [
        "id": .string(id), "household_id": .string(household.uuidString.lowercased()),
        "pantry_item_id": .string(item.uuidString.lowercased()), "delta": .double(delta), "reason": .string(reason),
        "actor_id": actor.map { JSONValue.string($0.uuidString.lowercased()) } ?? .null, "created_at": .string(created),
        "updated_at": .string(created), "deleted_at": deleted.map { JSONValue.string($0) } ?? .null, "sync_seq": .int(seq),
    ]
}

@Suite("PANT-07 history logic")
struct HistoryLogicTests {
    @Test("PANT-07: AC4 the newest movement comes first, pulled and queued together")
    func newestFirst() {
        let rows = PantryItems.historyRows(
            pulled: [moved("a", 10), moved("c", 30), moved("b", 20)], queued: [queued("q", 40)], people: people
        )
        #expect(rows.map(\.id) == ["q", "c", "b", "a"])
    }

    @Test("PANT-07: a tie on the date goes to the higher sync_seq, a queued row counts as newest, then the higher id")
    func ties() {
        let rows = PantryItems.historyRows(
            pulled: [moved("a", 10, seq: 1), moved("b", 10, seq: 3), moved("c", 10, seq: 3), moved("d", 10, seq: 2)],
            queued: [queued("q", 10)], people: people
        )
        #expect(rows.map(\.id) == ["q", "c", "b", "d", "a"])
    }

    @Test("PANT-07: the date decides, not its text: an earlier instant never outranks a later one")
    func dateNotText() {
        let rows = PantryItems.historyRows(pulled: [moved("old", 0), moved("new", 3600)], queued: [], people: people)
        #expect(rows.map(\.id) == ["new", "old"])
    }

    @Test("PANT-07: AC3 a queued delta shows as pending and by You; a pulled movement with the same id wins and is not pending")
    func queuedAndPulled() {
        let queuedOnly = PantryItems.historyRows(pulled: [], queued: [queued("q", 5, delta: -2, reason: "used")], people: people)
        #expect(queuedOnly.count == 1 && queuedOnly[0].pending && queuedOnly[0].who == "You" && queuedOnly[0].delta == -2)

        let synced = PantryItems.historyRows(
            pulled: [moved("q", 5, delta: -2, actor: anna)], queued: [queued("q", 5, delta: -2)], people: people
        )
        #expect(synced.count == 1 && !synced[0].pending && synced[0].who == "Anna")
    }

    @Test("PANT-07: who is You for my movements, a cached name, or Member")
    func who() {
        let rows = PantryItems.historyRows(
            pulled: [
                moved("a", 4, actor: me), moved("b", 3, actor: anna), moved("c", 2, actor: stranger), moved("d", 1, actor: nil),
            ],
            queued: [], people: people
        )
        #expect(rows.map(\.who) == ["You", "Anna", "Member", "Member"])
        // Without a signed-in user or any names, nobody is "You" and everybody is "Member".
        let blank = PantryItems.historyRows(pulled: [moved("a", 1, actor: me)], queued: [], people: PantryPeople())
        #expect(blank.map(\.who) == ["Member"])
    }

    @Test("PANT-07: the delta label has a real minus sign, at most 3 decimals and the unit when there is one")
    func deltaLabels() {
        let cases: [(Double, String?, String)] = [
            (2, "pcs", "+2 pcs"), (-0.5, "kg", "−0.5 kg"), (-1, nil, "−1"), (1.23456, nil, "+1.235"), (-1, "  ", "−1"),
            (0.1 + 0.2, "l", "+0.3 l"), (-3, " pcs ", "−3 pcs"),
        ]
        for (delta, unit, expected) in cases {
            #expect(PantryItems.deltaLabel(delta, unit: unit, locale: Locale(identifier: "en_US")) == expected)
        }
    }

    @Test("PANT-07: the reason is a word")
    func reasonWords() {
        let cases = [
            ("added", "Added"), ("used", "Used"), ("restocked", "Restocked"), ("discarded", "Discarded"), ("adjusted", "Adjusted"),
        ]
        for (reason, word) in cases { #expect(PantryItems.reasonWord(reason) == word) }
    }

    @Test("PANT-07: the date reads in the given zone: 08:00 UTC is 17:00 in Tokyo")
    func whenZones() {
        let london = PantryItems.historyWhen(at(0), locale: en, timeZone: utc)
        #expect(london.contains("15") && london.contains("Jan") && london.contains("08:00"))
        let tokyo = PantryItems.historyWhen(at(0), locale: en, timeZone: TimeZone(secondsFromGMT: 9 * 3600)!)
        #expect(tokyo.contains("17:00"))
    }
}

@Suite("PANT-07 migration v9 and the local read")
struct HistoryDatabaseTests {
    @Test("PANT-07: v9 creates pantry_movement with the server's columns and resets the cursor")
    func migration() async throws {
        let root = switcherTempRoot()
        let household = UUID()
        let seeded = HouseholdDatabase(rootURL: root)
        try await seeded.openLegacyForTesting(householdId: household, upTo: "v8")
        #expect(try await seeded.queryForTesting("SELECT name FROM sqlite_master WHERE name = 'pantry_movement'").isEmpty)

        let db = HouseholdDatabase(rootURL: root)
        try await db.open(householdId: household)
        #expect(try await db.readCursor() == 0)
        let columns = Set(try await db.queryForTesting("SELECT name FROM pragma_table_info('pantry_movement')").compactMap { $0["name"] })
        #expect(columns == [
            "id", "household_id", "pantry_item_id", "delta", "reason", "actor_id", "created_at", "updated_at", "deleted_at", "sync_seq",
        ])
        let index = try await db.queryForTesting("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'pantry_movement_item_idx'")
        #expect(index.count == 1)
    }

    @Test("PANT-07: a pulled page with movements is stored, its created_at normalised, and the cursor moves")
    func pullStores() async throws {
        let household = UUID(), item = UUID()
        let db = try await openSyncDatabase(household)
        let row = movementRow("m1", item: item, household: household, delta: -0.5, actor: anna)
        #expect(try await db.applyPull(householdId: household, page: SyncPullPage(cursor: 5, hasMore: false, changes: ["pantry_movement": [row]])))
        let stored = try await db.queryForTesting("SELECT delta, reason, actor_id, created_at, sync_seq FROM pantry_movement")
        #expect(stored == [[
            "delta": "-0.5", "reason": "used", "actor_id": anna.uuidString.lowercased(), "created_at": "2027-01-15T10:00:00.123Z",
            "sync_seq": "5",
        ]])
        #expect(try await db.readCursor() == 5)
    }

    @Test("PANT-07: the read returns this item's pulled movements and its queued and failed deltas, nothing else")
    func read() async throws {
        let household = UUID(), item = UUID(), other = UUID()
        let db = try await openSyncDatabase(household)
        let page = SyncPullPage(cursor: 9, hasMore: false, changes: ["pantry_movement": [
            movementRow("m1", item: item, household: household, created: "2027-01-15T10:00:00Z", seq: 3),
            movementRow("m2", item: other, household: household),
            movementRow("m3", item: item, household: household, deleted: "2027-01-16T10:00:00Z"),
        ]])
        #expect(try await db.applyPull(householdId: household, page: page))
        try await db.delta(pantryItemId: item, delta: -2, reason: "used", now: base)
        try await db.delta(pantryItemId: item, delta: 1, reason: "added", now: base.addingTimeInterval(60))
        try await db.delta(pantryItemId: other, delta: 5, reason: "added", now: base)
        // The first delta is rejected by the server: it waits in outbox_failed and still shows.
        let first = try #require(try await db.pendingMutations(householdId: household, tables: ["pantry_item"], limit: 1).first)
        try await db.settle(householdId: household, applied: [], rejected: [(first.seq, .validation, "bad")], now: base)

        let source = try await db.pantryHistory(householdId: household, itemId: item)
        #expect(source.pulled.map(\.id) == ["m1"] && source.pulled[0].syncSeq == 3 && source.pulled[0].delta == -1)
        #expect(source.pulled[0].date == Date(timeIntervalSince1970: 1_800_000_000 + 7200))
        let deltas = source.queued.sorted { $0.date < $1.date }
        #expect(deltas.map(\.delta) == [-2, 1] && deltas.map(\.reason) == ["used", "added"])
        #expect(deltas[0].id == first.mutation.id && deltas[0].date == base)
    }

    @Test("PANT-07: the observation re-emits when a delta is queued")
    func observes() async throws {
        let household = UUID(), item = UUID()
        let db = try await openSyncDatabase(household)
        let stream = await db.observePantryHistory(householdId: household, itemId: item)
        var seen: [Int] = []
        for await source in stream {
            seen.append(source.queued.count)
            if seen.count == 1 { try await db.delta(pantryItemId: item, delta: -1, reason: "used", now: base) }
            if source.queued.count == 1 { break }
        }
        #expect(seen.first == 0 && seen.last == 1)
    }
}

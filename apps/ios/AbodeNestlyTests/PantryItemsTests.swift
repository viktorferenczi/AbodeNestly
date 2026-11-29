import Contract
import Foundation
import Testing
@testable import Pantry
@testable import Sync

private let pantryNow = Date(timeIntervalSince1970: 1_800_000_000)

/// A `pantry_item` row as a pull (or a seed) would deliver it.
func pantryRow(
    _ id: UUID = UUID(), name: String, location: UUID? = nil, quantity: Double = 3, unit: String? = nil,
    added: String = "2027-01-01", expires: String? = nil, note: String? = nil, threshold: Double? = nil, autoAdd: Bool = true
) -> [String: JSONValue] {
    func text(_ value: String?) -> JSONValue { value.map { JSONValue.string($0) } ?? .null }
    return [
        "id": .string(id.uuidString.lowercased()), "name": .string(name), "location_id": text(location?.uuidString.lowercased()),
        "quantity": .double(quantity), "unit": text(unit), "added_at": .string(added), "expires_at": text(expires), "note": text(note),
        "low_threshold": threshold.map { JSONValue.double($0) } ?? .null, "auto_add": .bool(autoAdd), "deleted_at": .null,
    ]
}

func itemFields(
    _ name: String, unit: String? = nil, location: UUID? = nil, added: String = "2027-01-15", expires: String? = nil, note: String? = nil,
    threshold: Double? = nil, autoAdd: Bool = true
) -> PantryItemFields {
    PantryItemFields(
        name: name, unit: unit, locationId: location, addedAt: added, expiresAt: expires, note: note, lowThreshold: threshold,
        autoAdd: autoAdd
    )
}

private func place(_ name: String, _ kind: LocationKind) -> LocationRow { LocationRow(id: UUID(), name: name, kind: kind) }

private func item(_ name: String, in place: UUID? = nil, expires: String? = nil) -> PantryItemRow {
    PantryItemRow(id: UUID(), name: name, locationId: place, expiresAt: expires)
}

@Suite("PANT-02 items logic")
struct PantryItemsLogicTests {
    private let gb = Locale(identifier: "en_GB")

    @Test("PANT-02: items group by place in the D1 order, sorted by name, with No location last")
    func grouping() {
        let fridge = place("Fridge", .fridge), freezer = place("Freezer", .freezer), garage = place("Garage", .other)
        let gone = UUID()
        let items = [
            item("rice", in: garage.id), item("Yoghurt", in: fridge.id), item("apple", in: fridge.id), item("Peas", in: freezer.id),
            item("Loose", in: nil), item("Stray", in: gone),
        ]
        // Scrambled input: the order comes from the places, not from the order given.
        let groups = PantryItems.rows(items: items, locations: [garage, freezer, fridge], selected: nil)
        #expect(groups.map(\.name) == ["Fridge", "Freezer", "Garage", "No location"])
        #expect(groups[0].items.map(\.name) == ["apple", "Yoghurt"])
        #expect(groups[3].items.map(\.name) == ["Loose", "Stray"])
        #expect(groups[3].id == nil)
    }

    @Test("PANT-02: under All a place with no items has no heading; a selected place is shown even when empty")
    func emptyGroups() {
        let fridge = place("Fridge", .fridge), freezer = place("Freezer", .freezer)
        let items = [item("Milk", in: fridge.id), item("Loose")]
        #expect(PantryItems.rows(items: items, locations: [fridge, freezer], selected: nil).map(\.name) == ["Fridge", "No location"])
        let selected = PantryItems.rows(items: items, locations: [fridge, freezer], selected: freezer.id)
        #expect(selected.map(\.name) == ["Freezer"] && selected[0].items.isEmpty)
        // An item without a place is only under All.
        #expect(PantryItems.rows(items: items, locations: [fridge, freezer], selected: fridge.id).flatMap(\.items).map(\.name) == ["Milk"])
        #expect(PantryItems.rows(items: [], locations: [fridge], selected: nil).isEmpty)
    }

    @Test("PANT-02: expiry state is soon from today to 7 days ahead and expired before today", arguments: [
        (nil as String?, "2026-12-01", nil as ExpiryState?),
        ("2026-11-30", "2026-12-01", .expired),
        ("2026-12-01", "2026-12-01", .soon),
        ("2026-12-08", "2026-12-01", .soon),
        ("2026-12-09", "2026-12-01", nil),
        ("2027-01-04", "2026-12-28", .soon),
        ("2027-01-05", "2026-12-28", nil),
        ("2024-03-01", "2024-02-28", .soon),
        ("not a date", "2026-12-01", nil),
    ])
    func state(expires: String?, today: String, expected: ExpiryState?) {
        #expect(PantryItems.expiryState(expires, today: today) == expected)
    }

    @Test("PANT-02: AC2 the caption says the date in words, with soon and expired spelled out")
    func caption() {
        let today = "2026-12-01"
        #expect(PantryItems.expiryCaption(nil, today: today, locale: gb) == nil)
        #expect(PantryItems.expiryCaption("junk", today: today, locale: gb) == nil)
        #expect(PantryItems.expiryCaption("2026-12-20", today: today, locale: gb) == "Expires 20 Dec")
        #expect(PantryItems.expiryCaption("2026-12-03", today: today, locale: gb) == "Expires 3 Dec · soon")
        #expect(PantryItems.expiryCaption("2026-12-01", today: today, locale: gb) == "Expires 1 Dec · soon")
        #expect(PantryItems.expiryCaption("2026-11-30", today: today, locale: gb) == "Expired 30 Nov")
    }

    @Test("PANT-02: names validate trimmed; the message is Enter a name")
    func validation() {
        #expect(PantryItems.validate(name: "") == .empty)
        #expect(PantryItems.validate(name: " \n ") == .empty)
        #expect(PantryItems.validate(name: " Milk ") == nil)
        #expect(ItemProblem.empty.message == "Enter a name")
    }

    @Test("PANT-02: the filtered-empty title names the place")
    func filteredTitle() {
        #expect(PantryItems.filteredEmptyTitle(place: "Freezer") == "Nothing in Freezer yet")
        #expect(PantryItems.filteredEmptyTitle(place: nil) == "Nothing in this place yet")
    }

    @Test("PANT-02: quantity reads as a number with its unit")
    func quantity() {
        #expect(PantryItems.quantityLabel(1, unit: nil) == "1")
        #expect(PantryItems.quantityLabel(1, unit: "") == "1")
        #expect(PantryItems.quantityLabel(3, unit: "kg") == "3 kg")
    }

    @Test("PANT-02: a date round-trips through the picker's day and bad dates are refused")
    func dates() throws {
        #expect(PantryItems.iso(try #require(PantryItems.date("2026-12-03"))) == "2026-12-03")
        #expect(PantryItems.iso(try #require(PantryItems.date("2028-02-29"))) == "2028-02-29")
        #expect(PantryItems.date("2026-13-01") == nil)
        #expect(PantryItems.date("tomorrow") == nil)
        #expect(PantryItems.todayISO(now: pantryNow).count == 10)
    }

    @Test("PANT-02: a non-Gregorian calendar still gives a Gregorian ISO year and round-trips")
    func gregorianIso() throws {
        var buddhist = Calendar(identifier: .buddhist)
        buddhist.timeZone = TimeZone(secondsFromGMT: 0) ?? .gmt
        let date = try #require(PantryItems.date("2026-12-03", calendar: buddhist))
        #expect(PantryItems.iso(date, calendar: buddhist) == "2026-12-03")
    }

    @Test("PANT-02: changes names only the columns that differ, in the server's names")
    func changes() {
        let place = UUID()
        let before = PantryItemRow(
            id: UUID(), name: "Milk", locationId: place, quantity: 3, unit: "l", addedAt: "2027-01-01", expiresAt: "2027-01-20", note: "Open"
        )
        func fields(_ edit: (inout PantryItemFields) -> Void) -> PantryItemFields {
            var value = itemFields("Milk", unit: "l", location: place, added: "2027-01-01", expires: "2027-01-20", note: "Open")
            edit(&value)
            return value
        }
        #expect(PantryItems.changes(from: before, to: fields { _ in }).isEmpty)
        #expect(PantryItems.changes(from: before, to: fields { $0.name = "Oat milk" }) == ["name": .string("Oat milk")])
        #expect(PantryItems.changes(from: before, to: fields { $0.expiresAt = nil }) == ["expires_at": .null])
        #expect(PantryItems.changes(from: before, to: fields { $0.unit = nil; $0.note = nil }) == ["unit": .null, "note": .null])
        #expect(PantryItems.changes(from: before, to: fields { $0.locationId = nil }) == ["location_id": .null])
        #expect(PantryItems.changes(from: before, to: fields { $0.addedAt = "2027-01-02" }) == ["added_at": .string("2027-01-02")])
        let moved = UUID()
        #expect(PantryItems.changes(from: before, to: fields { $0.locationId = moved }) == ["location_id": .string(moved.uuidString.lowercased())])
    }
}

@Suite("PANT-02 sync tables")
struct PantryItemSyncTests {
    @Test("PANT-02: AC5 quantity is never sent in a pantry_item write, and other tables keep theirs")
    func neverSendsQuantity() {
        let row: [String: JSONValue] = ["id": .string("p1"), "name": .string("Milk"), "quantity": .int(3), "note": .null]
        #expect(Set(SyncTables.sendable(table: "pantry_item", fields: row).keys) == ["name", "note"])
        #expect(SyncTables.sendable(table: "list_item", fields: row)["quantity"] == .int(3))
    }

    @Test("PANT-02: the loop sends pantry_item writes, as the server accepts them")
    func pushable() {
        #expect(SyncTables.pushable.contains("pantry_item"))
    }

    @Test("PANT-02: a date column keeps its YYYY-MM-DD form; a timestamp is still normalized")
    func dateColumns() {
        #expect(HouseholdDatabase.normalized(timestamp: "2026-12-03") == "2026-12-03")
        #expect(HouseholdDatabase.normalized(timestamp: "2026-12-03T10:00:00Z") == "2026-12-03T10:00:00.000Z")
    }
}

@Suite("PANT-02 migration v8")
struct PantryItemMigrationTests {
    @Test("PANT-02: v8 widens pantry_item, keeps an existing row with the defaults and resets the cursor")
    func widens() async throws {
        let root = switcherTempRoot()
        let household = UUID()
        let seeded = HouseholdDatabase(rootURL: root)
        try await seeded.openLegacyForTesting(householdId: household, upTo: "v7")

        let db = HouseholdDatabase(rootURL: root)
        try await db.open(householdId: household)
        #expect(try await db.readCursor() == 0)
        let columns = Set(try await db.queryForTesting("SELECT name FROM pragma_table_info('pantry_item')").compactMap { $0["name"] })
        let server: Set<String> = [
            "id", "household_id", "name", "name_key", "location_id", "category_id", "quantity", "unit", "low_threshold", "auto_add",
            "barcode", "added_at", "expires_at", "note", "created_at", "updated_at", "deleted_at", "sync_seq",
        ]
        #expect(columns == server)
        let rows = try await db.queryForTesting("SELECT name, quantity, auto_add, expires_at FROM pantry_item")
        #expect(rows.count == 1 && rows[0]["name"] == "Rice" && rows[0]["expires_at"] == "NULL")
        #expect(Double(rows[0]["quantity"] ?? "") == 1 && rows[0]["auto_add"] == "1")
        let index = try await db.queryForTesting("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'pantry_item_location_idx'")
        #expect(index.count == 1)
    }

    @Test("PANT-02: a pulled pantry_item keeps its server quantity and its date columns as sent")
    func pullStores() async throws {
        let household = UUID()
        let db = try await openSyncDatabase(household)
        var row = pantryRow(name: "Rice", quantity: 2.5, unit: "kg", added: "2026-12-01", expires: "2026-12-30")
        row["household_id"] = .string(household.uuidString.lowercased())
        row["sync_seq"] = .int(9)
        row["updated_at"] = .string("2026-12-01T10:00:00.123456+00:00")
        #expect(try await db.applyPull(householdId: household, page: SyncPullPage(cursor: 9, hasMore: false, changes: ["pantry_item": [row]])))
        let stored = try await db.queryForTesting("SELECT quantity, added_at, expires_at, updated_at FROM pantry_item")
        #expect(stored == [["quantity": "2.5", "added_at": "2026-12-01", "expires_at": "2026-12-30", "updated_at": "2026-12-01T10:00:00.123Z"]])
    }
}

@MainActor
@Suite("PANT-02 items model", .serialized)
struct PantryItemsModelTests {
    private func queued(_ h: LocationsHarness) async throws -> [(op: String, rowId: String, data: String)] {
        try await h.outbox("pantry_item")
    }

    private func decode(_ text: String) throws -> [String: JSONValue] {
        try JSONDecoder().decode([String: JSONValue].self, from: Data(text.utf8))
    }

    @Test("PANT-02: AC1 and AC4 create stores the row and queues one upsert with no quantity and auto_add true")
    func create() async throws {
        let id = UUID()
        let h = try await LocationsHarness(makeId: { id }, seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        let freezer = try #require(h.model.rows.dropFirst().first)
        #expect(await h.items.create(itemFields("  Peas ", unit: "bag", location: freezer.id, expires: "2027-03-01", note: "Frozen")))
        await h.settle { h.items.stored.count == 1 }
        let stored = try #require(h.items.stored.first)
        #expect(stored.name == "Peas" && stored.locationId == freezer.id && stored.expiresAt == "2027-03-01" && stored.addedAt == "2027-01-15")
        // The local row shows the server default until a pull brings the real quantity.
        #expect(stored.quantity == 1)

        let rows = try await queued(h)
        #expect(rows.count == 1 && rows[0].op == "upsert" && rows[0].rowId == id.uuidString.lowercased())
        let data = try decode(rows[0].data)
        #expect(data["quantity"] == nil && data["id"] == nil && data["household_id"] == nil)
        #expect(data["auto_add"] == .bool(true))
        #expect(data["name"] == .string("Peas") && data["unit"] == .string("bag") && data["note"] == .string("Frozen"))
        #expect(data["location_id"] == .string(freezer.id.uuidString.lowercased()) && data["expires_at"] == .string("2027-03-01"))
        #expect(data["added_at"] == .string("2027-01-15"))
        #expect(await h.kickCount == 1)
        // The place now counts the item.
        await h.settle { h.model.rows.dropFirst().first?.items == 1 }
        #expect(h.model.rows.dropFirst().first?.items == 1)
    }

    @Test("PANT-02: a blank name writes nothing, and a second create while one runs writes once")
    func createGuards() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        #expect(await h.items.create(itemFields("  ")) == false)
        #expect(try await queued(h).isEmpty)
        async let first = h.items.create(itemFields("Milk"))
        async let second = h.items.create(itemFields("Milk"))
        let results = await [first, second]
        #expect(results.filter { $0 }.count == 1)
        #expect(try await queued(h).count == 1)
    }

    @Test("PANT-02: AC4 an edit queues only the changed columns and never quantity; the row reads back changed")
    func edit() async throws {
        let id = UUID()
        let h = try await LocationsHarness(seed: { db, household in
            try await seedDefaultLocations(db, household)
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk", unit: "l", expires: "2027-01-20"))
        })
        await h.settle { h.items.stored.count == 1 }
        let before = try #require(h.items.stored.first)
        #expect(before.quantity == 3)
        let after = itemFields("Oat milk", unit: "l", added: before.addedAt, expires: "2027-01-20")
        #expect(await h.items.save(before, after))
        await h.settle { h.items.stored.first?.name == "Oat milk" }
        #expect(h.items.stored.first?.name == "Oat milk" && h.items.stored.first?.quantity == 3)
        let rows = try await queued(h)
        #expect(rows.count == 1 && rows[0].op == "upsert")
        #expect(rows[0].data == #"{"name":"Oat milk"}"#)
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-02: clearing the expiry queues a null, and an unchanged save writes nothing and does not kick")
    func editClearAndUnchanged() async throws {
        let id = UUID()
        let h = try await LocationsHarness(seed: { db, household in
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk", expires: "2027-01-20"))
        })
        await h.settle { h.items.stored.count == 1 }
        let before = try #require(h.items.stored.first)
        let same = itemFields("Milk", added: before.addedAt, expires: "2027-01-20")
        #expect(await h.items.save(before, same))
        #expect(try await queued(h).isEmpty)
        #expect(await h.kickCount == 0)
        #expect(await h.items.save(before, itemFields("  ", added: before.addedAt)) == false)

        #expect(await h.items.save(before, itemFields("Milk", added: before.addedAt, expires: nil)))
        let rows = try await queued(h)
        #expect(rows.count == 1 && rows[0].data == #"{"expires_at":null}"#)
    }

    @Test("PANT-02: the sheet keeps the row as it opened, so a later pull cannot make the save revert another column")
    func snapshot() async throws {
        let id = UUID()
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk", note: "Open"))
        })
        await h.settle { h.items.stored.count == 1 }
        let opened = try #require(h.items.stored.first)
        h.items.open(opened)
        // Another device changes the note while the sheet is open.
        try await h.db.patch(table: "pantry_item", id: id, fields: ["note": .string("Remote")])
        await h.settle { h.items.stored.first?.note == "Remote" }
        #expect(h.items.sheet == .edit(opened))
        let seeded = try await queued(h).count
        // Saving what the sheet shows changes nothing against its snapshot, so the remote note is not written back.
        #expect(await h.items.save(opened, itemFields("Milk", added: opened.addedAt, note: "Open")))
        #expect(try await queued(h).count == seeded)
        #expect(h.items.stored.first?.note == "Remote")
    }

    @Test("PANT-02: the sheet closes when a pull soft-deletes its item, and stays for another item's delete")
    func closesOnRemoteDelete() async throws {
        let id = UUID(), other = UUID()
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk"))
            try await db.upsert(table: "pantry_item", row: pantryRow(other, name: "Rice"))
        })
        await h.settle { h.items.stored.count == 2 }
        h.items.open(try #require(h.items.stored.first { $0.id == id }))
        try await h.db.remove(table: "pantry_item", id: other)
        await h.settle { h.items.stored.count == 1 }
        #expect(h.items.sheet != nil)
        try await h.db.remove(table: "pantry_item", id: id)
        await h.settle { h.items.sheet == nil }
        #expect(h.items.sheet == nil)
    }

    @Test("PANT-02: Add item opens a new sheet in the selected place, or the first default under All")
    func openNew() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        let rows = h.model.rows
        h.items.openNew(selected: nil)
        #expect(h.items.sheet == .new(locationId: rows[0].id))
        h.items.openNew(selected: rows[2].id)
        #expect(h.items.sheet == .new(locationId: rows[2].id))
        h.items.closeSheet()
        #expect(h.items.sheet == nil)
    }

    @Test("PANT-02: AC3 delete hides the row and shows the toast; Undo inside the window writes nothing")
    func deleteUndo() async throws {
        let id = UUID()
        let h = try await LocationsHarness(seed: { db, _ in try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk")) })
        await h.settle { h.items.stored.count == 1 }
        let row = try #require(h.items.stored.first)
        h.items.open(row)
        h.items.delete(row)
        #expect(h.items.sheet == nil)
        #expect(h.items.visible.isEmpty && h.items.toasts.map(\.message) == ["Deleted Milk"])
        h.items.undo(id)
        #expect(h.items.toasts.isEmpty && h.items.visible.count == 1)
        #expect(try await queued(h).isEmpty)
        #expect(await h.kickCount == 0)
    }

    @Test("PANT-02: AC3 once the window ends the item is soft-deleted with one queued delete, after the PANT-03 discarded movement")
    func deleteCommits() async throws {
        let id = UUID()
        let h = try await LocationsHarness(undoWindow: .milliseconds(20), seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk"))
        })
        await h.settle { h.items.stored.count == 1 }
        h.items.delete(try #require(h.items.stored.first))
        await h.settle { h.items.pending.isEmpty && h.items.stored.isEmpty }
        let rows = try await queued(h)
        #expect(rows.map(\.op) == ["delta", "delete"] && rows.allSatisfy { $0.rowId == id.uuidString.lowercased() })
        let local = try await h.db.queryForTesting("SELECT deleted_at FROM pantry_item")
        #expect(local[0]["deleted_at"] != "NULL")
        #expect(await h.kickCount == 1)
        // Undo after the write has begun does nothing.
        h.items.undo(id)
        #expect(h.items.stored.isEmpty)
    }

    @Test("PANT-02: flush writes a delete still inside its window; a delete that cannot be written is swallowed")
    func flushAndFailure() async throws {
        let id = UUID()
        let h = try await LocationsHarness(seed: { db, _ in try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk")) })
        await h.settle { h.items.stored.count == 1 }
        h.items.delete(try #require(h.items.stored.first))
        // A row the database does not have: the write throws, which only ends the toast.
        h.items.delete(PantryItemRow(id: UUID(), name: "Ghost"))
        await h.items.flush()
        #expect(h.items.pending.isEmpty && h.items.toasts.isEmpty)
        let rows = try await queued(h)
        #expect(rows.filter { $0.op == "delete" }.map(\.rowId) == [id.uuidString.lowercased()])
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-02: flush writes every waiting delete locally and kicks once")
    func flushBatches() async throws {
        let a = UUID(), b = UUID()
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(a, name: "Milk"))
            try await db.upsert(table: "pantry_item", row: pantryRow(b, name: "Eggs"))
        })
        await h.settle { h.items.stored.count == 2 }
        for row in h.items.stored { h.items.delete(row) }
        await h.items.flush()
        #expect(h.items.pending.isEmpty && h.items.toasts.isEmpty)
        let rows = try await queued(h)
        #expect(Set(rows.filter { $0.op == "delete" }.map(\.rowId)) == [a.uuidString.lowercased(), b.uuidString.lowercased()])
        let local = try await h.db.queryForTesting("SELECT deleted_at FROM pantry_item")
        #expect(local.count == 2 && local.allSatisfy { $0["deleted_at"] != "NULL" })
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-02: a delete still inside its window is committed to its own household when the flush runs before the switch")
    func flushBeforeSwitch() async throws {
        let id = UUID(), other = UUID()
        let h = try await LocationsHarness(seed: { db, _ in try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk")) })
        await h.settle { h.items.stored.count == 1 }
        h.items.delete(try #require(h.items.stored.first))

        // The switcher awaits this before `session.switchTo` opens the next household.
        await h.items.flush()
        try await h.db.open(householdId: other)

        // Back in the original household the delete is stored and queued, and nothing was written to the other one.
        try await h.db.open(householdId: h.household)
        let local = try await h.db.queryForTesting("SELECT deleted_at FROM pantry_item")
        #expect(local.count == 1 && local[0]["deleted_at"] != "NULL")
        let rows = try await queued(h)
        #expect(rows.filter { $0.op == "delete" }.map(\.rowId) == [id.uuidString.lowercased()])
        try await h.db.open(householdId: other)
        #expect(try await h.db.outboxForTesting().isEmpty)
    }

    @Test("PANT-02: a delete scoped to household A never touches household B's database, even for the same row id")
    func deleteIsScopedToItsHousehold() async throws {
        let id = UUID(), other = UUID()
        let h = try await LocationsHarness(seed: { db, _ in try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk")) })
        await h.settle { h.items.stored.count == 1 }
        try await h.db.open(householdId: other)
        try await h.db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk"))
        let queuedBefore = try await h.db.outboxForTesting().count

        // The late write: the model's household is not the open one.
        h.items.delete(PantryItemRow(id: id, name: "Milk"))
        await h.items.flush()
        var thrown: HouseholdDatabaseError?
        do { try await h.db.deletePantryItem(householdId: h.household, id: id) } catch { thrown = error as? HouseholdDatabaseError }
        #expect(thrown == .notOpen)
        let local = try await h.db.queryForTesting("SELECT deleted_at FROM pantry_item")
        #expect(local.count == 1 && local[0]["deleted_at"] == "NULL")
        #expect(try await h.db.outboxForTesting().count == queuedBefore)
    }
}

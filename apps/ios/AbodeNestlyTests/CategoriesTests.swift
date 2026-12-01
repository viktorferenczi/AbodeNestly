import Contract
import Foundation
import Testing
@testable import Pantry
@testable import Sync

/// What `create_household` seeds (PANT-08-db), as the pull delivers it.
let seededCategories: [(name: String, days: Int?)] = [
    ("Dairy", 7), ("Meat", 3), ("Fish", 2), ("Fruit & veg", 5), ("Bakery", 4), ("Frozen", 90), ("Dry goods", nil),
    ("Tins & jars", nil), ("Drinks", nil), ("Other", nil),
]

func categoryJSON(_ id: UUID = UUID(), name: String, days: Int? = nil) -> [String: JSONValue] {
    ["id": .string(id.uuidString.lowercased()), "name": .string(name), "default_shelf_days": days.map { JSONValue.int($0) } ?? .null]
}

func seedDefaultCategories(_ db: HouseholdDatabase, _ household: UUID) async throws {
    try await seedDefaultLocations(db, household)
    for seed in seededCategories { try await db.upsert(table: "category", row: categoryJSON(name: seed.name, days: seed.days)) }
}

/// Decodes the `data` of an outbox row.
func outboxData(_ text: String) throws -> [String: JSONValue] {
    try JSONDecoder().decode([String: JSONValue].self, from: Data(text.utf8))
}

private func category(_ name: String, days: Int? = nil, deleted: Bool = false, id: UUID = UUID()) -> CategoryRow {
    CategoryRow(id: id, name: name, defaultShelfDays: days, isDeleted: deleted)
}

private let defaultRows = seededCategories.map { category($0.name, days: $0.days) }

@Suite("PANT-08 categories logic")
struct CategoriesLogicTests {
    @Test("PANT-08: AC1 Suggest adds the shelf days to Added, across a month end, a year end, a leap day and a DST change")
    func suggest() {
        let cases: [(String, Int, String)] = [
            ("2027-01-15", 5, "2027-01-20"), ("2027-01-30", 5, "2027-02-04"), ("2027-12-30", 5, "2028-01-04"),
            ("2028-02-27", 3, "2028-03-01"), ("2027-03-13", 2, "2027-03-15"), ("2027-10-30", 2, "2027-11-01"),
            ("2027-03-27", 1, "2027-03-28"), ("2027-01-01", 3650, "2036-12-29"),
        ]
        for (added, days, expected) in cases {
            #expect(Categories.suggestExpiry(added: added, shelfDays: days) == expected, "\(added) + \(days)")
        }
    }

    @Test("PANT-08: AC2 no shelf life, or a date that does not exist, suggests nothing")
    func suggestNothing() {
        #expect(Categories.suggestExpiry(added: "2027-01-15", shelfDays: nil) == nil)
        for bad in ["", "x", "2027-02-30", "2027-13-01", "2027-1", "2027-01-15-1"] {
            #expect(Categories.suggestExpiry(added: bad, shelfDays: 3) == nil, "\(bad)")
        }
    }

    @Test("PANT-08: the shelf life is empty, or whole days from 1 to 3650")
    func parse() {
        #expect(Categories.parseShelfDays("") == .none)
        #expect(Categories.parseShelfDays("   ") == .none)
        #expect(Categories.parseShelfDays("7") == .days(7))
        #expect(Categories.parseShelfDays(" 12 ") == .days(12))
        #expect(Categories.parseShelfDays("1") == .days(1))
        #expect(Categories.parseShelfDays("3650") == .days(3650))
        for bad in ["0", "3651", "-1", "1.5", "7d", "1e2", "1,5", "٣", "99999999999999999999"] {
            #expect(Categories.parseShelfDays(bad) == .invalid, "\(bad)")
        }
    }

    @Test("PANT-08: a name must be there and not twin a live category, ignoring case; its own name is fine")
    func validation() {
        let dairy = category("Dairy", days: 7)
        let gone = category("Leftovers", deleted: true)
        let rows = [dairy, gone]
        #expect(Categories.validate(name: "", existing: rows) == .empty)
        #expect(Categories.validate(name: "  ", existing: rows) == .empty)
        #expect(Categories.validate(name: " dairy ", existing: rows) == .duplicate("dairy"))
        #expect(Categories.validate(name: "Dairy", existing: rows, exceptId: dairy.id) == nil)
        // A deleted category does not block its name.
        #expect(Categories.validate(name: "leftovers", existing: rows) == nil)
        #expect(CategoryNameProblem.empty.message == "Enter a name")
        #expect(CategoryNameProblem.duplicate("dairy").message == "You already have a category called dairy")
    }

    @Test("PANT-08: rows are the live categories by name ignoring case, each with its label")
    func rowsAndLabels() {
        let rows = Categories.rows([category("zest"), category("Apples", days: 1), category("bread", days: 4), category("Old", deleted: true)])
        #expect(rows.map(\.name) == ["Apples", "bread", "zest"])
        #expect(Categories.shelfLabel(7) == "7 days")
        #expect(Categories.shelfLabel(1) == "1 day")
        #expect(Categories.shelfLabel(nil) == "No shelf life")
    }

    @Test("PANT-08: defaults-only is exactly the ten seeded names")
    func defaultsOnly() {
        #expect(Categories.isDefaultsOnly(defaultRows))
        #expect(!Categories.isDefaultsOnly(defaultRows + [category("Leftovers", days: 3)]))
        #expect(!Categories.isDefaultsOnly(Array(defaultRows.dropFirst())))
        #expect(!Categories.isDefaultsOnly([]))
        // Renaming one of the ten makes the list custom.
        #expect(!Categories.isDefaultsOnly(Array(defaultRows.dropFirst()) + [category("Milk", days: 7)]))
        // A deleted extra does not.
        #expect(Categories.isDefaultsOnly(defaultRows + [category("Leftovers", deleted: true)]))
    }

    @Test("PANT-08: the Suggest hint and shelf life follow the chosen category")
    func hints() {
        let five = category("Dairy", days: 5), one = category("Egg", days: 1), none = category("Drinks")
        let deletedWith = category("Old", days: 2, deleted: true), deletedWithout = category("Older", deleted: true)
        let all = [five, one, none, deletedWith, deletedWithout]
        #expect(Categories.suggestHint(of: nil, in: all) == "Pick a category first")
        #expect(Categories.suggestHint(of: five.id, in: all) == "Sets Expires 5 days after Added")
        #expect(Categories.suggestHint(of: one.id, in: all) == "Sets Expires 1 day after Added")
        #expect(Categories.suggestHint(of: none.id, in: all) == "This category has no shelf life")
        // A deleted category that is still known with a shelf life keeps working.
        #expect(Categories.suggestHint(of: deletedWith.id, in: all) == "Sets Expires 2 days after Added")
        #expect(Categories.shelfDays(of: deletedWith.id, in: all) == 2)
        #expect(Categories.suggestHint(of: deletedWithout.id, in: all) == "This category was deleted")
        #expect(Categories.suggestHint(of: UUID(), in: all) == "This category was deleted")
        #expect(Categories.shelfDays(of: nil, in: all) == nil && Categories.shelfDays(of: none.id, in: all) == nil)
    }

    @Test("PANT-08: a category that is not live stays selectable, named when known")
    func orphans() {
        let live = category("Dairy", days: 7), gone = category("Old", deleted: true)
        #expect(!Categories.isOrphan(nil, in: [live]))
        #expect(!Categories.isOrphan(live.id, in: [live, gone]))
        #expect(Categories.isOrphan(gone.id, in: [live, gone]))
        #expect(Categories.isOrphan(UUID(), in: [live]))
        #expect(Categories.orphanLabel(gone.id, in: [live, gone]) == "Old (deleted)")
        #expect(Categories.orphanLabel(UUID(), in: [live]) == "(deleted)")
    }
}

@Suite("PANT-08 migration v10 and the local store")
struct CategoriesDatabaseTests {
    @Test("PANT-08: v10 creates category with the server's columns and resets the cursor")
    func migration() async throws {
        let root = switcherTempRoot()
        let household = UUID()
        let seeded = HouseholdDatabase(rootURL: root)
        try await seeded.openLegacyForTesting(householdId: household, upTo: "v9")

        let db = HouseholdDatabase(rootURL: root)
        try await db.open(householdId: household)
        #expect(try await db.readCursor() == 0)
        let columns = Set(try await db.queryForTesting("SELECT name FROM pragma_table_info('category')").compactMap { $0["name"] })
        #expect(columns == ["id", "household_id", "name", "default_shelf_days", "created_at", "updated_at", "deleted_at", "sync_seq"])
        #expect(SyncTables.pushable.contains("category"))
    }

    @Test("PANT-08: a pulled page with categories is stored, with a null shelf life kept null, and the cursor moves")
    func pullStores() async throws {
        let household = UUID()
        let db = try await openSyncDatabase(household)
        let dairy = UUID(), drinks = UUID()
        let page = SyncPullPage(cursor: 11, hasMore: false, changes: ["category": [
            jsonRow(["id": dairy.uuidString.lowercased(), "household_id": household.uuidString.lowercased(), "name": "Dairy",
                     "default_shelf_days": 7, "sync_seq": 10, "deleted_at": NSNull()]),
            jsonRow(["id": drinks.uuidString.lowercased(), "household_id": household.uuidString.lowercased(), "name": "Drinks",
                     "default_shelf_days": NSNull(), "sync_seq": 11]),
        ]])
        #expect(try await db.applyPull(householdId: household, page: page))
        let rows = try await db.queryForTesting("SELECT name, default_shelf_days, sync_seq FROM category ORDER BY name")
        #expect(rows == [
            ["name": "Dairy", "default_shelf_days": "7", "sync_seq": "10"],
            ["name": "Drinks", "default_shelf_days": "NULL", "sync_seq": "11"],
        ])
        #expect(try await db.readCursor() == 11)
        #expect(try await db.outboxForTesting().isEmpty)

        var seen: [CategoryRow] = []
        for await rows in await db.observeCategories(householdId: household) {
            seen = rows
            break
        }
        #expect(seen.sorted { $0.name < $1.name } == [
            CategoryRow(id: dairy, name: "Dairy", defaultShelfDays: 7), CategoryRow(id: drinks, name: "Drinks", defaultShelfDays: nil),
        ])
    }
}

@MainActor
@Suite("PANT-08 category writes", .serialized)
struct CategoriesWriteTests {
    @Test("PANT-08: AC3 a created category is stored and queued as one upsert with its name and shelf life")
    func create() async throws {
        let id = UUID()
        let h = try await LocationsHarness(makeId: { id }, seed: seedDefaultCategories)
        await h.settle { h.model.categoryRows.count == 10 }
        #expect(h.model.categoriesDefaultsOnly)
        #expect(await h.model.createCategory(name: "  Leftovers ", shelfDays: 3) == id)
        await h.settle { h.model.categoryRows.count == 11 }
        let stored = try #require(h.model.categoryRows.first { $0.id == id })
        #expect(stored.name == "Leftovers" && stored.defaultShelfDays == 3)
        #expect(!h.model.categoriesDefaultsOnly)
        let queued = try await h.outbox("category")
        #expect(queued.count == 1 && queued[0].op == "upsert" && queued[0].rowId == id.uuidString.lowercased())
        let data = try outboxData(queued[0].data)
        #expect(data["name"] == .string("Leftovers") && data["default_shelf_days"] == .int(3))
        #expect(data["id"] == nil && data["updated_at"] == nil && data["sync_seq"] == nil)
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-08: the model is not loaded until locations and categories have both been read")
    func loadedWaitsForCategories() async throws {
        let household = UUID()
        let db = try await openSyncDatabase(household)
        try await seedDefaultCategories(db, household)
        let model = PantrySettingsModel(householdId: household, database: db, kick: {})
        #expect(!model.loaded)
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        for _ in 0..<2000 where !model.loaded { try? await Task.sleep(for: .milliseconds(5)) }
        #expect(model.loaded)
        #expect(model.categoryRows.count == 10)
    }

    @Test("PANT-08: a bad name or shelf life writes nothing")
    func createInvalid() async throws {
        let h = try await LocationsHarness(seed: seedDefaultCategories)
        await h.settle { h.model.categoryRows.count == 10 }
        #expect(await h.model.createCategory(name: "dairy", shelfDays: 3) == nil)
        #expect(await h.model.createCategory(name: " ", shelfDays: nil) == nil)
        #expect(await h.model.createCategory(name: "Leftovers", shelfDays: 0) == nil)
        #expect(await h.model.createCategory(name: "Leftovers", shelfDays: 3651) == nil)
        #expect(try await h.outbox("category").isEmpty)
        #expect(await h.kickCount == 0)
    }

    @Test("PANT-08: an edit queues only the columns that changed, and an unchanged save writes and kicks nothing")
    func update() async throws {
        let h = try await LocationsHarness(seed: seedDefaultCategories)
        await h.settle { h.model.categoryRows.count == 10 }
        let dairy = try #require(h.model.categoryRows.first { $0.name == "Dairy" })

        #expect(await h.model.updateCategory(id: dairy.id, name: "Dairy", shelfDays: 7))
        #expect(try await h.outbox("category").isEmpty)
        #expect(await h.kickCount == 0)

        #expect(await h.model.updateCategory(id: dairy.id, name: " Milk products ", shelfDays: 7))
        await h.settle { h.model.categoryRows.contains { $0.name == "Milk products" } }
        #expect(try await h.outbox("category").map { try outboxData($0.data) } == [["name": .string("Milk products")]])

        #expect(await h.model.updateCategory(id: dairy.id, name: "Milk products", shelfDays: nil))
        await h.settle { h.model.categoryRows.first { $0.id == dairy.id }?.defaultShelfDays == nil }
        let queued = try await h.outbox("category")
        #expect(queued.count == 2 && queued.allSatisfy { $0.op == "upsert" && $0.rowId == dairy.id.uuidString.lowercased() })
        #expect(try outboxData(queued[1].data) == ["default_shelf_days": .null])
        #expect(await h.kickCount == 2)

        // Another category's name is a duplicate; an unknown id saves nothing.
        #expect(await h.model.updateCategory(id: dairy.id, name: "meat", shelfDays: nil) == false)
        #expect(await h.model.updateCategory(id: UUID(), name: "Whatever", shelfDays: nil) == false)
    }

    @Test("PANT-08: delete is a soft delete: the row leaves the list, stays stored as deleted and queues a delete")
    func softDelete() async throws {
        let h = try await LocationsHarness(seed: seedDefaultCategories)
        await h.settle { h.model.categoryRows.count == 10 }
        let drinks = try #require(h.model.categoryRows.first { $0.name == "Drinks" })
        #expect(await h.model.deleteCategory(id: drinks.id))
        await h.settle { h.model.categoryRows.count == 9 }
        #expect(!h.model.categoryRows.contains { $0.id == drinks.id })
        #expect(h.model.storedCategories.first { $0.id == drinks.id }?.isDeleted == true)
        #expect(!h.model.categoriesDefaultsOnly)
        let queued = try await h.outbox("category")
        #expect(queued.count == 1 && queued[0].op == "delete" && queued[0].rowId == drinks.id.uuidString.lowercased())
        // A second delete of the same row finds nothing live.
        #expect(await h.model.deleteCategory(id: drinks.id) == false)
        // The name is free again.
        #expect(await h.model.createCategory(name: "Drinks", shelfDays: nil) != nil)
    }

    @Test("PANT-08: an item save queues category_id, on create and as a changed column on edit")
    func itemCategory() async throws {
        let h = try await LocationsHarness(seed: seedDefaultCategories)
        await h.settle { h.model.categoryRows.count == 10 && h.items.isReady }
        let dairy = try #require(h.model.categoryRows.first { $0.name == "Dairy" })
        let meat = try #require(h.model.categoryRows.first { $0.name == "Meat" })
        func fields(_ category: UUID?) -> PantryItemFields {
            PantryItemFields(
                name: "Milk", unit: nil, locationId: nil, addedAt: "2027-01-15", expiresAt: nil, note: nil, categoryId: category
            )
        }
        #expect(await h.items.create(fields(dairy.id)))
        await h.settle { h.items.stored.count == 1 }
        let created = try #require(h.items.stored.first)
        #expect(created.categoryId == dairy.id)
        let first = try await h.outbox("pantry_item")
        #expect(first.count == 1)
        #expect(try outboxData(first[0].data)["category_id"] == .string(dairy.id.uuidString.lowercased()))

        // Unchanged: nothing. Changed category: only category_id.
        #expect(await h.items.save(created, fields(dairy.id)))
        #expect(try await h.outbox("pantry_item").count == 1)
        #expect(PantryItems.changes(from: created, to: fields(meat.id)) == ["category_id": .string(meat.id.uuidString.lowercased())])
        #expect(PantryItems.changes(from: created, to: fields(nil)) == ["category_id": .null])
        #expect(await h.items.save(created, fields(meat.id)))
        await h.settle { h.items.stored.first?.categoryId == meat.id }
        let second = try await h.outbox("pantry_item")
        #expect(try outboxData(second[1].data) == ["category_id": .string(meat.id.uuidString.lowercased())])
    }
}

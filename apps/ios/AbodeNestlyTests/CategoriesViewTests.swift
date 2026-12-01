import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

private let today = "2027-01-15"

@MainActor
private func settings(_ h: LocationsHarness) throws -> InspectableView<ViewType.ClassifiedView> {
    try PantrySettingsView(model: h.model, isOnline: true).inspect()
}

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

private actor SavedCategory {
    var name: String?
    var days: Int??
    var deleted = 0
    func set(_ name: String, _ days: Int?) {
        self.name = name
        self.days = .some(days)
    }
    func delete() { deleted += 1 }
}

@MainActor
private func itemSheet(
    _ categories: [CategoryRow], item: PantryItemRow? = nil, draft: PantryItemSheet.Draft
) -> PantryItemSheet {
    PantryItemSheet(
        item: item, locations: [], categories: categories, defaultLocationId: nil, today: today, draft: draft,
        onSave: { _ in true }, onClose: {}
    )
}

@MainActor
private func newDraft(_ item: PantryItemRow? = nil) -> PantryItemSheet.Draft {
    PantryItemSheet.Draft(item: item, defaultLocationId: nil, today: today, places: [])
}

private func row(_ name: String, days: Int?, deleted: Bool = false) -> CategoryRow {
    CategoryRow(id: UUID(), name: name, defaultShelfDays: days, isDeleted: deleted)
}

@MainActor
private func pickerTexts(_ view: PantryItemSheet) throws -> [String] {
    try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.category").findAll(ViewType.Text.self).map { try $0.string() }
}

@MainActor
@Suite("PANT-08 categories view", .serialized)
struct CategoriesViewTests {
    @Test("PANT-08: D4 defaults-only lists the ten seeded categories by name with their shelf life and the caption")
    func defaultsOnly() async throws {
        let h = try await LocationsHarness(seed: seedDefaultCategories)
        await h.settle { h.model.categoryRows.count == 10 }
        _ = try settings(h).find(text: "Categories")
        _ = try settings(h).find(text: "Add a category like Leftovers, with how long it usually keeps.")
        let view = try settings(h)
        let names = try view.findAll(ViewType.Button.self) { try $0.accessibilityIdentifier() == "pantrysettings.category" }
            .map { try $0.labelView().find(ViewType.Text.self).string() }
        #expect(names == ["Bakery", "Dairy", "Drinks", "Dry goods", "Fish", "Frozen", "Fruit & veg", "Meat", "Other", "Tins & jars"])
        let labels = try view.findAll(ViewType.Text.self) { try $0.accessibilityIdentifier() == "pantrysettings.category.shelf" }
            .map { try $0.string() }
        #expect(labels == [
            "4 days", "7 days", "No shelf life", "No shelf life", "2 days", "90 days", "5 days", "3 days", "No shelf life",
            "No shelf life",
        ])
        let add = try view.find(viewWithAccessibilityIdentifier: "pantrysettings.addCategory")
        #expect(try add.accessibilityLabel().string() == "Add category")
    }

    @Test("PANT-08: AC3 a category added on settings shows in the list without the caption and in the item sheet's picker")
    func addedShowsEverywhere() async throws {
        let h = try await LocationsHarness(seed: seedDefaultCategories)
        await h.settle { h.model.categoryRows.count == 10 }
        #expect(try pickerTexts(itemSheet(h.items.categories, draft: newDraft())).contains("Dairy"))
        #expect(!(try pickerTexts(itemSheet(h.items.categories, draft: newDraft())).contains("Leftovers")))

        #expect(await h.model.createCategory(name: "Leftovers", shelfDays: 1) != nil)
        await h.settle { h.model.categoryRows.count == 11 && h.items.categories.count == 11 }
        _ = try settings(h).find(text: "Leftovers")
        _ = try settings(h).find(text: "1 day")
        #expect(!has(try settings(h), "pantrysettings.categoriesCaption"))
        let texts = try pickerTexts(itemSheet(h.items.categories, draft: newDraft()))
        #expect(texts.contains("Leftovers") && texts.contains("No category"))
    }

    @Test("PANT-08: the picker offers No category first, then live categories by name, and marks a deleted current one")
    func picker() throws {
        let milk = row("Milk", days: 7), apples = row("apples", days: 5), old = row("Old", days: 2, deleted: true)
        let texts = try pickerTexts(itemSheet([milk, apples, old], draft: newDraft()))
        #expect(texts.filter { $0 != "Category" } == ["No category", "apples", "Milk"])

        // An item that still names a deleted category keeps it selectable, marked.
        let item = PantryItemRow(id: UUID(), name: "Soup", addedAt: today, categoryId: old.id)
        let draft = newDraft(item)
        #expect(draft.categoryId == old.id)
        #expect(try pickerTexts(itemSheet([milk, old], item: item, draft: draft)).contains("Old (deleted)"))
        // One that is no longer known locally reads "(deleted)".
        let unknown = PantryItemRow(id: UUID(), name: "Soup", addedAt: today, categoryId: UUID())
        #expect(try pickerTexts(itemSheet([milk], item: unknown, draft: newDraft(unknown))).contains("(deleted)"))
        // Saving keeps it.
        #expect(draft.fields(offering: []).categoryId == old.id)
    }

    @Test("PANT-08: AC1 Suggest turns Expires on and sets Added plus the shelf days; the hint says so")
    func suggestEnabled() throws {
        let dairy = row("Dairy", days: 5)
        let draft = newDraft()
        draft.categoryId = dairy.id
        let sheet = itemSheet([dairy], draft: draft)
        let button = try sheet.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.suggest")
        #expect(try button.button().isDisabled() == false)
        #expect(try button.accessibilityHint().string() == "Sets Expires 5 days after Added")
        _ = try sheet.inspect().find(text: "Sets Expires 5 days after Added")
        #expect(!draft.hasExpiry)
        try button.button().tap()
        #expect(draft.hasExpiry)
        #expect(PantryItems.iso(draft.expires) == "2027-01-20")
        #expect(draft.fields(offering: []).expiresAt == "2027-01-20")

        // It counts from the Added date as it stands, across a month end.
        draft.added = try #require(PantryItems.date("2027-01-30"))
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.suggest").button().tap()
        #expect(PantryItems.iso(draft.expires) == "2027-02-04")
    }

    @Test("PANT-08: AC2 Suggest is off, with its hint, and leaves Expires alone with no category, no shelf life or a deleted one")
    func suggestDisabled() throws {
        let drinks = row("Drinks", days: nil), old = row("Old", days: nil, deleted: true)
        let cases: [(UUID?, String)] = [
            (nil, "Pick a category first"), (drinks.id, "This category has no shelf life"), (old.id, "This category was deleted"),
            (UUID(), "This category was deleted"),
        ]
        for (chosen, hint) in cases {
            let item = PantryItemRow(id: UUID(), name: "Tea", addedAt: today, expiresAt: "2027-03-01", categoryId: chosen)
            let draft = newDraft(item)
            let sheet = itemSheet([drinks, old], item: item, draft: draft)
            let button = try sheet.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.suggest")
            #expect(try button.button().isDisabled(), "\(hint)")
            #expect(try button.accessibilityHint().string() == hint)
            _ = try sheet.inspect().find(text: hint)
            #expect(draft.hasExpiry && PantryItems.iso(draft.expires) == "2027-03-01")
        }
    }

    @Test("PANT-08: Suggest works on a category deleted elsewhere while it is still known with a shelf life")
    func suggestDeletedKnown() throws {
        let old = row("Old", days: 2, deleted: true)
        let draft = newDraft()
        draft.categoryId = old.id
        let sheet = itemSheet([old], draft: draft)
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.suggest").button().tap()
        #expect(PantryItems.iso(draft.expires) == "2027-01-17")
    }

    @Test("PANT-08: the category sheet blocks an empty or duplicate name and a bad shelf life, inline, with Save off")
    func sheetProblems() throws {
        let rows = [row("Dairy", days: 7)]
        let draft = CategorySheet.Draft()
        let sheet = CategorySheet(categories: rows, draft: draft) { _, _ in true } onClose: {}
        #expect(!has(try sheet.inspect(), "categorysheet.problem"))
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.save").button().isDisabled())
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.name").callOnSubmit()
        _ = try sheet.inspect().find(text: "Enter a name")

        try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.name").textField().setInput("dairy")
        _ = try sheet.inspect().find(text: "You already have a category called dairy")
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.save").button().isDisabled())

        try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.name").textField().setInput("Leftovers")
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.save").button().isDisabled() == false)
        #expect(!has(try sheet.inspect(), "categorysheet.daysProblem"))
        for bad in ["0", "3651", "2.5", "abc"] {
            try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.days").textField().setInput(bad)
            _ = try sheet.inspect().find(text: "Enter whole days from 1 to 3650, or leave it empty")
            #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.save").button().isDisabled(), "\(bad)")
        }
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.days").textField().setInput("")
        #expect(!has(try sheet.inspect(), "categorysheet.daysProblem"))
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.save").button().isDisabled() == false)
    }

    @Test("PANT-08: Save sends the name and the shelf days, or nil when empty; new has no Delete, edit has it")
    func sheetSavesAndDeletes() async throws {
        let saved = SavedCategory()
        let draft = CategorySheet.Draft()
        let sheet = CategorySheet(categories: [], draft: draft) { name, days in
            await saved.set(name, days)
            return true
        } onClose: {}
        #expect(!has(try sheet.inspect(), "categorysheet.delete"))
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.name").textField().setInput("Leftovers")
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.days").textField().setInput("3")
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.save").button().tap()
        for _ in 0..<400 where await saved.name == nil { await Task.yield() }
        #expect(await saved.name == "Leftovers")
        #expect(await saved.days == .some(3))

        let existing = row("Dairy", days: 7)
        let editDraft = CategorySheet.Draft(editing: existing)
        #expect(editDraft.name == "Dairy" && editDraft.days == "7")
        let editing = CategorySheet(
            categories: [existing], editing: existing, draft: editDraft,
            onSave: { name, days in
                await saved.set(name, days)
                return true
            },
            onDelete: {
                await saved.delete()
                return true
            },
            onClose: {}
        )
        // Keeping its own name is not a duplicate.
        #expect(try editing.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.save").button().isDisabled() == false)
        try editing.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.days").textField().setInput("")
        try editing.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.save").button().tap()
        for _ in 0..<400 where await saved.days != .some(nil) { await Task.yield() }
        #expect(await saved.days == .some(nil))

        for _ in 0..<400 where editDraft.busy { await Task.yield() }
        let delete = try editing.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.delete")
        try delete.button().tap()
        for _ in 0..<400 where await saved.deleted == 0 { await Task.yield() }
        #expect(await saved.deleted == 1)
    }

    @Test("PANT-08: a failed save keeps the sheet and says so")
    func sheetFails() async throws {
        let draft = CategorySheet.Draft()
        let sheet = CategorySheet(categories: [], draft: draft) { _, _ in false } onClose: {}
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.name").textField().setInput("Leftovers")
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "categorysheet.save").button().tap()
        for _ in 0..<400 where !draft.failed { await Task.yield() }
        #expect(draft.failed)
        _ = try sheet.inspect().find(text: "Could not save the category. Try again.")
    }
}

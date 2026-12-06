import Contract
import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

@MainActor
private final class RecipesHarness {
    let db: HouseholdDatabase
    let model: RecipesModel
    private var follower: Task<Void, Never>?

    /// Pantry items as (name, quantity, unit); recipes as (name, ingredients of (name, quantity, unit)).
    init(
        pantry: [(String, Double, String?)] = [], recipes: [(String, String?, [(String, Double?, String?)])] = [],
        lists: [String] = [], shoppingOn: Bool = true
    ) async throws {
        let household = UUID()
        let db = try await openSyncDatabase(household)
        self.db = db
        for item in pantry { try await db.upsert(table: "pantry_item", row: pantryRow(name: item.0, quantity: item.1, unit: item.2)) }
        for (index, name) in lists.enumerated() {
            try await db.upsert(table: "shopping_list", row: [
                "id": .string(UUID().uuidString.lowercased()), "name": .string(name),
                "created_at": .string("2027-01-0\(index + 1)T00:00:00.000Z"), "deleted_at": .null,
            ])
        }
        for recipe in recipes {
            let id = UUID()
            _ = try await db.saveRecipe(
                id: id, before: nil, existing: [], name: recipe.0, instructions: recipe.1,
                ingredients: recipe.2.map { RecipeIngredientInput(name: $0.0, quantity: $0.1, unit: $0.2) }
            )
        }
        model = RecipesModel(householdId: household, database: db, shoppingOn: shoppingOn)
        let model = model
        follower = Task { await model.start() }
        await settle { model.loaded && model.source.recipes.count == recipes.count }
    }

    func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    func list() throws -> InspectableView<ViewType.ClassifiedView> {
        try RecipesView(model: model, isOnline: true, onOpen: { _ in }).inspect()
    }

    func detail(_ name: String, online: Bool = true) throws -> InspectableView<ViewType.ClassifiedView> {
        let id = try #require(model.summaries.first { $0.recipe.name == name }?.id)
        return try RecipeDetailView(model: model, recipeId: id, isOnline: online, onClose: {}).inspect()
    }

    deinit { follower?.cancel() }
}

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

@MainActor
private func texts(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) throws -> [String] {
    try view.findAll(ViewType.Text.self) { try $0.accessibilityIdentifier() == id }.map { try $0.string() }
}

private let soup: (String, String?, [(String, Double?, String?)]) = ("Leek soup", "Boil the leeks.", [("Leek", 2, nil), ("Cream", 1, "dl")])
private let pancakes: (String, String?, [(String, Double?, String?)]) = ("Pancakes", nil, [("Flour", 200, "g"), ("Egg", 2, nil)])

/// Twin of `web/src/pantry/Recipes.test.tsx`.
@MainActor
@Suite("PANT-12 recipes view", .serialized)
struct RecipesViewTests {
    @Test("PANT-12: AC5 no recipes shows the empty state with the first action")
    func empty() async throws {
        let h = try await RecipesHarness()
        let view = try h.list()
        _ = try view.find(text: "No recipes yet")
        #expect(has(view, "recipes.empty") && has(view, "recipes.first") && !has(view, "recipes.list"))
    }

    @Test("PANT-12: AC1 and AC6 rows show \"n of m in stock\" and Can make keeps only the complete recipes, from local stock")
    func populated() async throws {
        let h = try await RecipesHarness(pantry: [("Leek", 3, nil), ("Cream", 2, "dl"), ("Flour", 500, "g")], recipes: [soup, pancakes])
        let view = try h.list()
        #expect(try texts(view, "recipes.row.name") == ["Leek soup", "Pancakes"])
        #expect(try texts(view, "recipes.row.stock") == ["2 of 2 in stock", "1 of 2 in stock"])
        h.model.filter = .canMake
        #expect(try texts(h.list(), "recipes.row.name") == ["Leek soup"])
    }

    @Test("PANT-12: can-make-empty shows its message when nothing is complete")
    func canMakeEmpty() async throws {
        let h = try await RecipesHarness(recipes: [soup, pancakes])
        h.model.filter = .canMake
        let view = try h.list()
        _ = try view.find(text: "Nothing to cook right now")
        #expect(has(view, "recipes.canMakeEmpty") && !has(view, "recipes.list"))
    }

    @Test("PANT-12: AC2 missing-some marks the missing ingredients and checks the others, and shows the instructions")
    func missingSome() async throws {
        let h = try await RecipesHarness(pantry: [("Leek", 3, nil)], recipes: [soup], lists: ["Groceries"])
        let view = try h.detail("Leek soup")
        #expect(try texts(view, "recipe.ingredient.label") == ["2 Leek", "1 dl Cream"])
        #expect(try texts(view, "recipe.ingredient.inStock") == ["In stock"])
        #expect(try texts(view, "recipe.ingredient.missing") == ["Missing"])
        #expect(try texts(view, "recipe.caption") == ["1 of 2 in stock"])
        #expect(try texts(view, "recipe.instructions") == ["Boil the leeks."])
        #expect(has(view, "recipe.addMissing"))
    }

    @Test("PANT-12: all-in-stock says so and offers no Add missing")
    func allInStock() async throws {
        let h = try await RecipesHarness(pantry: [("Leek", 3, nil), ("Cream", 1, "dl")], recipes: [soup], lists: ["Groceries"])
        let view = try h.detail("Leek soup")
        #expect(try texts(view, "recipe.caption") == ["You have everything"])
        #expect(!has(view, "recipe.addMissing"))
    }

    @Test("PANT-12: AC4 Add missing is hidden when shopping is off")
    func shoppingOff() async throws {
        let h = try await RecipesHarness(recipes: [soup], lists: ["Groceries"], shoppingOn: false)
        let view = try h.detail("Leek soup")
        #expect(try texts(view, "recipe.ingredient.label").count == 2)
        #expect(!has(view, "recipe.addMissing") && !has(view, "recipe.noList"))
    }

    @Test("PANT-12: with shopping on but no list it explains instead of showing the button")
    func noList() async throws {
        let h = try await RecipesHarness(recipes: [soup])
        let view = try h.detail("Leek soup")
        #expect(has(view, "recipe.noList") && !has(view, "recipe.addMissing"))
    }

    @Test("PANT-12: AC3 tapping Add missing writes the missing items to the oldest list and says so")
    func addMissing() async throws {
        let h = try await RecipesHarness(pantry: [("Leek", 3, nil)], recipes: [soup], lists: ["Groceries", "Later"])
        let before = try await h.db.outboxForTesting().count
        try h.detail("Leek soup").find(viewWithAccessibilityIdentifier: "recipe.addMissing").button().tap()
        await h.settle { h.model.notice != nil }
        #expect(h.model.notice == "Added 1 item to Groceries")
        let queued = try await h.db.outboxForTesting().dropFirst(before)
        #expect(queued.map(\.table) == ["list_item"])
        #expect(queued.first?.data.contains("\"name\":\"Cream\"") == true)
    }

    @Test("PANT-12: AC6 offline the detail still computes from local quantities and shows the banner")
    func offline() async throws {
        let h = try await RecipesHarness(pantry: [("Leek", 3, nil), ("Cream", 1, "dl")], recipes: [soup])
        let view = try h.detail("Leek soup", online: false)
        #expect(try texts(view, "recipe.caption") == ["You have everything"])
        _ = try view.find(text: "Offline — changes will sync when you're back online")
    }

    @Test("PANT-12: the edit sheet lists the saved ingredients and Delete recipe, and a new recipe has no Delete")
    func editSheet() async throws {
        let h = try await RecipesHarness(recipes: [soup])
        let summary = try #require(h.model.summaries.first)
        let edit = try RecipeSheet(editing: summary, onSave: { _, _, _ in true }, onDelete: { true }, onClose: {}).inspect()
        #expect(try edit.findAll(ViewType.TextField.self) { (try? $0.accessibilityIdentifier()) == "recipesheet.ingredient.name" }.count == 2)
        #expect(has(edit, "recipesheet.delete"))
        let fresh = try RecipeSheet(onSave: { _, _, _ in true }, onClose: {}).inspect()
        #expect(!has(fresh, "recipesheet.delete"))
        #expect(try fresh.findAll(ViewType.TextField.self) { (try? $0.accessibilityIdentifier()) == "recipesheet.ingredient.name" }.count == 1)
    }

    @Test("PANT-12: saving a new recipe through the model stores it and its ingredients")
    func saveNew() async throws {
        let h = try await RecipesHarness()
        let id = await h.model.save(
            editing: nil, name: "Toast", instructions: "", rows: [RecipeIngredientDraft(name: "Bread", quantity: "2"), RecipeIngredientDraft()]
        )
        #expect(id != nil)
        await h.settle { h.model.source.recipes.count == 1 && h.model.source.ingredients.count == 1 }
        #expect(h.model.source.recipes.first?.name == "Toast")
        #expect(h.model.source.ingredients.first?.quantity == 2)
        let blocked = await h.model.save(editing: nil, name: " ", instructions: "", rows: [])
        #expect(blocked == nil)
    }
}

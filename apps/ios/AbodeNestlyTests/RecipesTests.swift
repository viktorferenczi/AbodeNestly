import Contract
import Foundation
import Testing
@testable import Pantry
@testable import Sync

private let us = Locale(identifier: "en_US")

private func ing(_ name: String, _ quantity: Double? = nil, _ unit: String? = nil, recipe: UUID = UUID()) -> RecipeIngredientRecord {
    RecipeIngredientRecord(id: UUID(), recipeId: recipe, name: name, quantity: quantity, unit: unit)
}

private func stocked(_ name: String, _ quantity: Double = 1, _ unit: String? = nil) -> RecipeStockItem {
    RecipeStockItem(name: name, quantity: quantity, unit: unit)
}

private func flags(_ ingredients: [RecipeIngredientRecord], _ stock: [RecipeStockItem]) -> [Bool] {
    PantryRecipes.lines(ingredients: ingredients, stock: stock).map(\.inStock)
}

/// Twin of `web/src/pantry/Recipes.test.ts`.
@Suite("PANT-12 recipes logic")
struct RecipesLogicTests {
    @Test("PANT-12: AC2 an ingredient without an amount needs any positive stock of the name, ignoring case and spaces")
    func noAmount() {
        #expect(flags([ing("Salt"), ing("Pepper")], [stocked("salt "), stocked("Pepper", 0)]) == [true, false])
    }

    @Test("PANT-12: with an amount the stock in the same unit must cover it")
    func sameUnit() {
        let stock = [stocked("Flour", 500, "g")]
        #expect(flags([ing("Flour", 500, "G")], stock) == [true])
        #expect(flags([ing("Flour", 600, "g")], stock) == [false])
    }

    @Test("PANT-12: stock of one name and unit is summed, and so are repeated ingredient lines")
    func sums() {
        #expect(flags([ing("Sugar", 200, "g")], [stocked("Sugar", 100, "g"), stocked("sugar", 150, "g")]) == [true])
        #expect(flags([ing("Sugar", 150, "g"), ing("Sugar", 150, "g")], [stocked("Sugar", 250, "g")]) == [false, false])
    }

    @Test("PANT-12: float drift does not turn an exact match into missing")
    func drift() {
        #expect(flags([ing("Milk", 0.8, "l")], [stocked("Milk", 0.7, "l"), stocked("milk", 0.1, "l")]) == [true])
    }

    @Test("PANT-12: with no stock in that unit, any positive stock of the name counts")
    func otherUnit() {
        #expect(flags([ing("Milk", 2, "cup")], [stocked("Milk", 1, "l")]) == [true])
        #expect(flags([ing("Eggs", 3)], [stocked("Eggs", 6, "pcs")]) == [true])
    }

    @Test("PANT-12: AC1 and AC6 summaries sort by name, count stocked ingredients and Can make keeps only complete recipes")
    func summaries() {
        let pie = RecipeRecord(id: UUID(), name: "Apple pie")
        let bread = RecipeRecord(id: UUID(), name: "bread")
        let empty = RecipeRecord(id: UUID(), name: "Empty")
        let ingredients = [ing("Apple", recipe: pie.id), ing("Flour", recipe: pie.id), ing("Flour", recipe: bread.id), ing("Yeast", recipe: bread.id)]
        let rows = PantryRecipes.summaries(
            recipes: [bread, pie, empty], ingredients: ingredients, stock: [stocked("Apple", 3), stocked("Flour"), stocked("Yeast")]
        )
        #expect(rows.map(\.recipe.name) == ["Apple pie", "bread", "Empty"])
        #expect(rows.map(\.have) == [2, 2, 0] && rows.map(\.total) == [2, 2, 0])
        #expect(rows.map(\.canMake) == [true, true, false])
        #expect(PantryRecipes.filter(rows, .canMake).map(\.recipe.name) == ["Apple pie", "bread"])
        #expect(PantryRecipes.filter(rows, .all).count == 3)
        let short = PantryRecipes.summaries(recipes: [bread, pie, empty], ingredients: ingredients, stock: [stocked("Apple")])
        #expect(PantryRecipes.filter(short, .canMake).isEmpty)
    }

    @Test("PANT-12: labels read \"7 of 9 in stock\", \"2 kg flour\", \"3 eggs\" and \"salt\"")
    func labels() {
        #expect(PantryRecipes.stockLabel(have: 7, total: 9) == "7 of 9 in stock")
        #expect(PantryRecipes.ingredientLabel(ing("flour", 2, "kg"), locale: us) == "2 kg flour")
        #expect(PantryRecipes.ingredientLabel(ing("eggs", 3), locale: us) == "3 eggs")
        #expect(PantryRecipes.ingredientLabel(ing("salt"), locale: us) == "salt")
        #expect(PantryRecipes.addedMessage(count: 1, listName: "Groceries") == "Added 1 item to Groceries")
        #expect(PantryRecipes.addedMessage(count: 2, listName: "Groceries") == "Added 2 items to Groceries")
    }

    @Test("PANT-12: AC3 missing to add is once per name and unit, with the shortfall as the amount")
    func missing() {
        let lines = PantryRecipes.lines(
            ingredients: [ing("Milk"), ing("Flour", 500, "g"), ing("Butter"), ing("butter"), ing("Eggs", 3)],
            stock: [stocked("Flour", 200, "g"), stocked("Eggs", 3)]
        )
        let add = PantryRecipes.missingToAdd(lines: lines)
        #expect(add.map(\.name) == ["Milk", "Flour", "Butter"])
        #expect(add.map(\.quantity) == [nil, 300, nil])
        #expect(add[1].unit == "g")
    }

    @Test("PANT-12: another unit counts through the household's conversions")
    func conversions() {
        let kgToG = [UnitConversionRow(fromUnit: "kg", toUnit: "g", factor: 1000)]
        let need = [ing("Flour", 500, "g")]
        #expect(PantryRecipes.lines(ingredients: need, stock: [stocked("Flour", 1, "kg")], conversions: kgToG).map(\.inStock) == [true])
        #expect(PantryRecipes.lines(ingredients: need, stock: [stocked("Flour", 0.4, "kg")], conversions: kgToG).map(\.shortfall) == [100])
        // No conversion: the units cannot be compared, so any positive stock counts.
        #expect(PantryRecipes.lines(ingredients: need, stock: [stocked("Flour", 1, "kg")]).map(\.inStock) == [true])
    }

    @Test("PANT-12: a repeated line is part of the first line's shortfall")
    func repeats() {
        let lines = PantryRecipes.lines(ingredients: [ing("Sugar", 150, "g"), ing("Sugar", 150, "g")], stock: [stocked("Sugar", 100, "g")])
        #expect(lines.map(\.shortfall) == [200, 0] && lines.map(\.isRepeat) == [false, true])
    }

    @Test("PANT-12: parseQuantity: empty is none, a number above 0 is kept, the rest is invalid")
    func quantity() {
        #expect(PantryRecipes.parseQuantity("") == .none)
        #expect(PantryRecipes.parseQuantity(" 2,5 ") == .value(2.5))
        for bad in ["0", "-1", "abc", "1e3", "1.2.3"] { #expect(PantryRecipes.parseQuantity(bad) == .invalid) }
    }

    @Test("PANT-12: validate needs a name, ignores blank new rows and flags a row with an amount but no name")
    func validate() {
        let ok = PantryRecipes.validate(
            name: "Soup", rows: [RecipeIngredientDraft(name: "Leek", quantity: "2", unit: " pcs "), RecipeIngredientDraft()]
        )
        #expect(ok.isValid)
        #expect(ok.ingredients == [RecipeIngredientInput(id: nil, name: "Leek", quantity: 2, unit: "pcs")])
        let bad = PantryRecipes.validate(
            name: " ", rows: [RecipeIngredientDraft(name: "", quantity: "3"), RecipeIngredientDraft(name: "X", quantity: "zz")]
        )
        #expect(!bad.isValid && bad.nameEmpty)
        #expect(bad.issues == [RecipeIngredientIssue(nameEmpty: true), RecipeIngredientIssue(quantityInvalid: true)])
    }
}

/// The writes, against a real database.
@Suite("PANT-12 recipes writes")
struct RecipesWriteTests {
    @Test("PANT-12: creating a recipe queues it before its ingredients")
    func create() async throws {
        let db = try await openSyncDatabase()
        let id = UUID()
        _ = try await db.saveRecipe(
            id: id, before: nil, existing: [], name: " Soup ", instructions: " Boil ",
            ingredients: [RecipeIngredientInput(name: "Leek", quantity: 2, unit: "pcs"), RecipeIngredientInput(name: "Salt")]
        )
        let queued = try await db.outboxForTesting()
        #expect(queued.map(\.table) == ["recipe", "recipe_ingredient", "recipe_ingredient"])
        #expect(queued.first?.rowId == id.uuidString.lowercased())
    }

    @Test("PANT-12: saving an existing recipe queues the changed columns, new ingredients and soft deletes")
    func update() async throws {
        let household = UUID()
        let db = try await openSyncDatabase(household)
        let id = UUID()
        _ = try await db.saveRecipe(
            id: id, before: nil, existing: [], name: "Soup", instructions: nil,
            ingredients: [RecipeIngredientInput(name: "Leek", quantity: 2, unit: "pcs"), RecipeIngredientInput(name: "Old")]
        )
        var source: RecipesSource?
        for await value in await db.observeRecipes(householdId: household) {
            source = value
            break
        }
        let recipe = try #require(source?.recipes.first)
        let existing = try #require(source?.ingredients)
        #expect(existing.count == 2)
        let leek = try #require(existing.first { $0.name == "Leek" })
        let before = try await db.outboxForTesting().count
        _ = try await db.saveRecipe(
            id: recipe.id, before: recipe, existing: existing, name: "Leek soup", instructions: nil,
            ingredients: [RecipeIngredientInput(id: leek.id, name: "Leek", quantity: 3, unit: "pcs"), RecipeIngredientInput(name: "Cream")]
        )
        let queued = try await db.outboxForTesting().dropFirst(before)
        #expect(queued.map { "\($0.table):\($0.op)" } == [
            "recipe:upsert", "recipe_ingredient:upsert", "recipe_ingredient:upsert", "recipe_ingredient:delete",
        ])
    }

    @Test("PANT-12: AC3 Add missing writes manual list items through the outbox")
    func addMissing() async throws {
        let db = try await openSyncDatabase()
        let list = UUID()
        let count = try await db.addRecipeItems(
            to: list, lines: [RecipeIngredientInput(name: "Flour", quantity: 500, unit: "g")], userId: nil
        )
        #expect(count == 1)
        let queued = try await db.outboxForTesting()
        #expect(queued.map(\.table) == ["list_item"])
        #expect(queued.first?.data.contains("\"source\":\"manual\"") == true)
        #expect(try await db.addRecipeItems(to: list, lines: [], userId: nil) == 0)
    }

    @Test("PANT-12: recipe and recipe_ingredient are pushable")
    func pushable() {
        #expect(SyncTables.pushable.contains("recipe") && SyncTables.pushable.contains("recipe_ingredient"))
    }
}

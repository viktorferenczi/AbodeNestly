import Foundation
import Sync

/// One ingredient of a recipe with its stock status.
public struct RecipeLine: Sendable, Equatable, Identifiable {
    public var ingredient: RecipeIngredientRecord
    public var inStock: Bool
    /// What is still needed in the ingredient's own unit, or `nil` when it has no amount.
    public var shortfall: Double?
    /// A second line of the same ingredient and unit: its amount is already part of the first line's shortfall.
    public var isRepeat: Bool

    public var id: UUID { ingredient.id }
}

/// One D6 row: the recipe, its live ingredients and how many of them are in stock.
public struct RecipeSummary: Sendable, Equatable, Identifiable {
    public var recipe: RecipeRecord
    public var lines: [RecipeLine]
    public var have: Int
    public var total: Int
    /// All ingredients in stock. A recipe with no ingredients is never makeable.
    public var canMake: Bool

    public var id: UUID { recipe.id }
}

public enum RecipeFilter: Sendable, Equatable {
    case all
    case canMake
}

/// A quantity field: empty is no amount, otherwise a number above 0.
public enum RecipeQuantity: Sendable, Equatable {
    case none
    case value(Double)
    case invalid
}

/// An ingredient row of the edit form, as text. `existingId` is set when the row is a saved ingredient.
public struct RecipeIngredientDraft: Sendable, Equatable, Identifiable {
    public var id = UUID()
    public var existingId: UUID?
    public var name: String
    public var quantity: String
    public var unit: String

    public init(existingId: UUID? = nil, name: String = "", quantity: String = "", unit: String = "") {
        self.existingId = existingId
        self.name = name
        self.quantity = quantity
        self.unit = unit
    }
}

public struct RecipeIngredientIssue: Sendable, Equatable {
    public var nameEmpty = false
    public var quantityInvalid = false

    public init(nameEmpty: Bool = false, quantityInvalid: Bool = false) {
        self.nameEmpty = nameEmpty
        self.quantityInvalid = quantityInvalid
    }

    public var isClean: Bool { !nameEmpty && !quantityInvalid }
}

/// What a draft is worth: its problems, and the ingredients to save when there are none.
public struct RecipeDraftCheck: Sendable, Equatable {
    public var nameEmpty: Bool
    /// One entry per draft row, in order; a row left entirely blank is clean and ignored.
    public var issues: [RecipeIngredientIssue]
    public var ingredients: [RecipeIngredientInput]

    public var isValid: Bool { !nameEmpty && issues.allSatisfy(\.isClean) }
}

/// DESIGN D6 and D7 (PANT-12), computed on the device from the local pantry; never `GET /pantry/can-make`, so it works
/// offline. The same in-stock rule as the route (`api/_lib/canMake.ts`) and the web twin (`web/src/pantry/Recipes.ts`): an
/// ingredient matches live pantry items by name key, counting other units through the household's conversions. Without a quantity it needs any stock above 0. With one, the stock in
/// the same unit (ignoring case and spaces; no unit is a unit of its own) must cover it, adding up the recipe's repeated
/// lines of that name and unit; if nothing is held in that unit the amounts cannot be compared before unit conversion, so
/// any positive stock of the name counts.
public enum PantryRecipes {
    static func unitKey(_ unit: String?) -> String { (unit ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }

    /// Three decimals, like the quantities the server stores, so `0.7 + 0.1` still covers `0.8`.
    static func round3(_ value: Double) -> Double { (value * 1000).rounded() / 1000 }

    /// How much of `unit` the live items named `key` hold, counting other units through the conversions. `comparable` is
    /// `false` when none of them could be compared; `any` is whether any of that name holds something.
    private static func stockOf(
        _ stock: [RecipeStockItem], key: String, unit: String?, conversions: [UnitConversionRow]
    ) -> (total: Double, comparable: Bool, any: Bool) {
        var total = 0.0
        var comparable = false
        var any = false
        for item in stock where NameKey.make(item.name) == key {
            if item.quantity > 0 { any = true }
            if unit == nil || item.unit == nil || unitKey(item.unit) == unitKey(unit) {
                total += item.quantity
                comparable = true
                continue
            }
            let figures = Units.convertedFigures(quantity: item.quantity, unit: item.unit, rows: conversions)
            if let figure = figures.first(where: { Units.key($0.unit) == unitKey(unit) }) {
                total += figure.quantity
                comparable = true
            }
        }
        return (round3(total), comparable, any)
    }

    /// The ingredients in the order written, each marked in stock or not. Same rule as the web `matchRecipe`.
    public static func lines(
        ingredients: [RecipeIngredientRecord], stock: [RecipeStockItem], conversions: [UnitConversionRow] = []
    ) -> [RecipeLine] {
        // Repeated lines (sugar for the dough and for the glaze) need their amounts added up.
        func group(_ ingredient: RecipeIngredientRecord) -> String { "\(NameKey.make(ingredient.name))\u{0}\(unitKey(ingredient.unit))" }
        var needed: [String: Double] = [:]
        var first: [String: UUID] = [:]
        for ingredient in ingredients {
            let key = group(ingredient)
            if first[key] == nil { first[key] = ingredient.id }
            if let quantity = ingredient.quantity { needed[key, default: 0] += quantity }
        }
        return ingredients.map { ingredient in
            let key = group(ingredient)
            let isRepeat = first[key] != ingredient.id
            let have = stockOf(stock, key: NameKey.make(ingredient.name), unit: ingredient.unit, conversions: conversions)
            guard let amount = needed[key] else {
                return RecipeLine(ingredient: ingredient, inStock: have.any, shortfall: nil, isRepeat: isRepeat)
            }
            if !have.comparable {
                let shortfall = have.any || isRepeat ? 0 : amount
                return RecipeLine(ingredient: ingredient, inStock: have.any, shortfall: shortfall, isRepeat: isRepeat)
            }
            let missing = round3(amount - have.total)
            return RecipeLine(
                ingredient: ingredient, inStock: missing <= 0, shortfall: missing > 0 ? (isRepeat ? 0 : missing) : 0, isRepeat: isRepeat
            )
        }
    }

    /// One summary per recipe, by name.
    public static func summaries(
        recipes: [RecipeRecord], ingredients: [RecipeIngredientRecord], stock: [RecipeStockItem],
        conversions: [UnitConversionRow] = []
    ) -> [RecipeSummary] {
        let byRecipe = Dictionary(grouping: ingredients, by: \.recipeId)
        return recipes
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
            .map { recipe in
                let lines = lines(ingredients: byRecipe[recipe.id] ?? [], stock: stock, conversions: conversions)
                let have = lines.filter(\.inStock).count
                return RecipeSummary(recipe: recipe, lines: lines, have: have, total: lines.count, canMake: !lines.isEmpty && have == lines.count)
            }
    }

    public static func filter(_ rows: [RecipeSummary], _ filter: RecipeFilter) -> [RecipeSummary] {
        filter == .canMake ? rows.filter(\.canMake) : rows
    }

    /// "7 of 9 in stock".
    public static func stockLabel(have: Int, total: Int) -> String { "\(have) of \(total) in stock" }

    /// "2 kg flour", "3 eggs", or just "salt" when no amount is given.
    public static func ingredientLabel(_ ingredient: RecipeIngredientRecord, locale: Locale = .current) -> String {
        guard let quantity = ingredient.quantity else { return ingredient.name }
        let amount = quantity.formatted(.number.precision(.fractionLength(0...3)).locale(locale))
        let unit = ingredient.unit?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return unit.isEmpty ? "\(amount) \(ingredient.name)" : "\(amount) \(unit) \(ingredient.name)"
    }

    /// The lines "Add missing to list" writes: every missing ingredient once (a repeated line is part of the first), with the
    /// shortfall as the amount, or the written amount when there is no shortfall to name.
    public static func missingToAdd(lines: [RecipeLine]) -> [RecipeIngredientInput] {
        lines.filter { !$0.inStock && !$0.isRepeat }.map { line in
            let amount = (line.shortfall ?? 0) > 0 ? line.shortfall : line.ingredient.quantity
            return RecipeIngredientInput(name: line.ingredient.name, quantity: amount, unit: line.ingredient.unit)
        }
    }

    /// "Added 2 items to Groceries".
    public static func addedMessage(count: Int, listName: String) -> String {
        "Added \(count) \(count == 1 ? "item" : "items") to \(listName)"
    }

    // MARK: The edit form

    public static func parseQuantity(_ text: String) -> RecipeQuantity {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: ",", with: ".")
        if trimmed.isEmpty { return .none }
        guard trimmed.range(of: #"^\d*\.?\d+$"#, options: .regularExpression) != nil, let value = Double(trimmed), value > 0 else {
            return .invalid
        }
        return .value(round3(value))
    }

    /// A blank new row is ignored; a row with an amount or unit needs a name; an amount must be above 0 or empty.
    public static func validate(name: String, rows: [RecipeIngredientDraft]) -> RecipeDraftCheck {
        var issues: [RecipeIngredientIssue] = []
        var parsed: [RecipeIngredientInput] = []
        for row in rows {
            let rowName = row.name.trimmingCharacters(in: .whitespacesAndNewlines)
            let blank = rowName.isEmpty
                && row.quantity.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                && row.unit.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            if blank, row.existingId == nil {
                issues.append(RecipeIngredientIssue())
                continue
            }
            let quantity = parseQuantity(row.quantity)
            let issue = RecipeIngredientIssue(nameEmpty: rowName.isEmpty, quantityInvalid: quantity == .invalid)
            issues.append(issue)
            guard issue.isClean else { continue }
            var amount: Double?
            if case .value(let value) = quantity { amount = value }
            let unit = row.unit.trimmingCharacters(in: .whitespacesAndNewlines)
            parsed.append(RecipeIngredientInput(id: row.existingId, name: rowName, quantity: amount, unit: unit.isEmpty ? nil : unit))
        }
        let nameEmpty = name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        return RecipeDraftCheck(nameEmpty: nameEmpty, issues: issues, ingredients: parsed)
    }

    /// The form rows of a saved recipe.
    public static func drafts(for ingredients: [RecipeIngredientRecord]) -> [RecipeIngredientDraft] {
        ingredients.map { ingredient in
            RecipeIngredientDraft(
                existingId: ingredient.id, name: ingredient.name,
                quantity: ingredient.quantity.map { $0.formatted(.number.precision(.fractionLength(0...3)).locale(Locale(identifier: "en_US_POSIX")).grouping(.never)) } ?? "",
                unit: ingredient.unit ?? ""
            )
        }
    }
}

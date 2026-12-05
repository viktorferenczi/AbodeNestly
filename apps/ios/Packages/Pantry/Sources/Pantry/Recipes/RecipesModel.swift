import Foundation
import Observation
import Sync

/// State of D6 and D7: follows the household's recipes, ingredients, pantry stock and target list, and recomputes the
/// in-stock match on every change. Reads only the local database, so it works offline. Web twin: `useRecipeData` in
/// `web/src/pantry/Recipes.tsx`.
@Observable
@MainActor
public final class RecipesModel {
    public private(set) var source = RecipesSource()
    /// `false` until the first read, so the empty state does not flash.
    public private(set) var loaded = false
    public var filter: RecipeFilter = .all
    /// Set after Add missing to list; cleared when another screen of the recipes opens.
    public private(set) var notice: String?
    /// Set when a write could not be stored locally.
    public private(set) var writeFailed = false
    /// The shopping module is on: D7 offers Add missing to list. The app updates it when the module is toggled.
    public var shoppingOn: Bool

    @ObservationIgnored private var following = false
    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let userId: UUID?
    @ObservationIgnored private let kick: @Sendable () async -> Void
    @ObservationIgnored private let makeId: @MainActor () -> UUID
    @ObservationIgnored private let now: @Sendable () -> Date

    public init(
        householdId: UUID, database: HouseholdDatabase, userId: UUID? = nil, shoppingOn: Bool,
        kick: @escaping @Sendable () async -> Void = {}, makeId: @escaping @MainActor () -> UUID = { UUID() },
        now: @escaping @Sendable () -> Date = { Date() }
    ) {
        self.householdId = householdId
        self.database = database
        self.userId = userId
        self.shoppingOn = shoppingOn
        self.kick = kick
        self.makeId = makeId
        self.now = now
    }

    /// Follows the database until it closes. A second call while one is running returns at once, so the list and a recipe
    /// pushed above it share one observation.
    public func start() async {
        guard !following else { return }
        following = true
        defer { following = false }
        for await value in await database.observeRecipes(householdId: householdId) {
            source = value
            loaded = true
        }
        loaded = true
    }

    public var summaries: [RecipeSummary] {
        PantryRecipes.summaries(
            recipes: source.recipes, ingredients: source.ingredients, stock: source.stock, conversions: source.conversions
        )
    }

    /// D6's rows for the selected segment.
    public var rows: [RecipeSummary] { PantryRecipes.filter(summaries, filter) }

    public func summary(id: UUID) -> RecipeSummary? { summaries.first { $0.id == id } }

    /// What Add missing to list would write now.
    public func toAdd(for summary: RecipeSummary) -> [RecipeIngredientInput] {
        PantryRecipes.missingToAdd(lines: summary.lines)
    }

    public func clearNotice() { notice = nil }

    /// Saves the form (creates when `editing` is `nil`) and returns the recipe's id, or `nil` when it could not be stored.
    public func save(editing: RecipeSummary?, name: String, instructions: String, rows: [RecipeIngredientDraft]) async -> UUID? {
        let check = PantryRecipes.validate(name: name, rows: rows)
        guard check.isValid else { return nil }
        writeFailed = false
        let id = editing?.id ?? makeId()
        let ingredientIds = check.ingredients.map { _ in makeId() }
        do {
            let saved = try await database.saveRecipe(
                id: id, before: editing?.recipe, existing: editing?.lines.map(\.ingredient) ?? [], name: name,
                instructions: instructions, ingredients: check.ingredients, newIds: ingredientIds, now: now()
            )
            await kick()
            return saved
        } catch {
            writeFailed = true
            return nil
        }
    }

    public func delete(_ id: UUID) async -> Bool {
        do {
            try await database.deleteRecipe(id: id, now: now())
            await kick()
            return true
        } catch {
            writeFailed = true
            return false
        }
    }

    /// DESIGN D7 "Add missing to list". Returns how many items were added (0 when nothing was left to add).
    @discardableResult
    public func addMissing(_ summary: RecipeSummary) async -> Int {
        guard shoppingOn, let list = source.list else { return 0 }
        let lines = toAdd(for: summary)
        guard !lines.isEmpty else { return 0 }
        do {
            let count = try await database.addRecipeItems(to: list.id, lines: lines, userId: userId, now: now())
            notice = PantryRecipes.addedMessage(count: count, listName: list.name)
            await kick()
            return count
        } catch {
            writeFailed = true
            return 0
        }
    }
}

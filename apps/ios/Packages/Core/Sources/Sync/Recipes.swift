import Contract
import Foundation
import GRDB

/// A live `recipe` row (PANT-12).
public struct RecipeRecord: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var name: String
    public var instructions: String?

    public init(id: UUID, name: String, instructions: String? = nil) {
        self.id = id
        self.name = name
        self.instructions = instructions
    }
}

/// A live `recipe_ingredient` row. `quantity` is `nil` for "some", the unit for a plain count.
public struct RecipeIngredientRecord: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var recipeId: UUID
    public var name: String
    public var quantity: Double?
    public var unit: String?

    public init(id: UUID, recipeId: UUID, name: String, quantity: Double? = nil, unit: String? = nil) {
        self.id = id
        self.recipeId = recipeId
        self.name = name
        self.quantity = quantity
        self.unit = unit
    }
}

/// A live pantry item as the in-stock match reads it (quantity may be 0).
public struct RecipeStockItem: Sendable, Equatable {
    public var name: String
    public var quantity: Double
    public var unit: String?

    public init(name: String, quantity: Double, unit: String? = nil) {
        self.name = name
        self.quantity = quantity
        self.unit = unit
    }
}

/// The list "Add missing to list" writes to: the oldest live list that is neither archived nor a template (D7).
public struct RecipeTargetList: Sendable, Equatable {
    public var id: UUID
    public var name: String

    public init(id: UUID, name: String) {
        self.id = id
        self.name = name
    }
}

/// An ingredient as the form hands it to a save: `id` is set when it already exists.
public struct RecipeIngredientInput: Sendable, Equatable {
    public var id: UUID?
    public var name: String
    public var quantity: Double?
    public var unit: String?

    public init(id: UUID? = nil, name: String, quantity: Double? = nil, unit: String? = nil) {
        self.id = id
        self.name = name
        self.quantity = quantity
        self.unit = unit
    }
}

/// Everything D6 and D7 are built from, in one read so the tables never disagree.
public struct RecipesSource: Sendable, Equatable {
    public var recipes: [RecipeRecord]
    public var ingredients: [RecipeIngredientRecord]
    /// Live pantry items, including those with a quantity of 0 (the match ignores them).
    public var stock: [RecipeStockItem]
    public var list: RecipeTargetList?
    /// The household's unit conversions, so another unit of the same item still counts (PANT-13).
    public var conversions: [UnitConversionRow]

    public init(
        recipes: [RecipeRecord] = [], ingredients: [RecipeIngredientRecord] = [], stock: [RecipeStockItem] = [],
        list: RecipeTargetList? = nil, conversions: [UnitConversionRow] = []
    ) {
        self.recipes = recipes
        self.ingredients = ingredients
        self.stock = stock
        self.list = list
        self.conversions = conversions
    }
}

extension HouseholdDatabase {
    /// The household's live recipes and ingredients, the pantry stock and the list to add to, re-emitted whenever any of
    /// them changes. Finishes at once when the household is not open.
    public func observeRecipes(householdId: UUID) -> AsyncStream<RecipesSource> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> RecipesSource in
            let recipes = try Row.fetchAll(
                db, sql: "SELECT id, name, instructions FROM recipe WHERE household_id = ? AND deleted_at IS NULL", arguments: [key]
            ).compactMap { row -> RecipeRecord? in
                guard let id = UUID(uuidString: row["id"]) else { return nil }
                let name: String = row["name"]
                let instructions: String? = row["instructions"]
                return RecipeRecord(id: id, name: name, instructions: instructions)
            }
            let ingredients = try Row.fetchAll(
                db,
                sql: """
                    SELECT id, recipe_id, name, quantity, unit FROM recipe_ingredient
                    WHERE household_id = ? AND deleted_at IS NULL ORDER BY created_at, id
                    """,
                arguments: [key]
            ).compactMap { row -> RecipeIngredientRecord? in
                guard let id = UUID(uuidString: row["id"]), let recipeId = UUID(uuidString: row["recipe_id"]) else { return nil }
                let name: String = row["name"]
                let quantity: Double? = row["quantity"]
                let unit: String? = row["unit"]
                return RecipeIngredientRecord(id: id, recipeId: recipeId, name: name, quantity: quantity, unit: unit)
            }
            let stock = try Row.fetchAll(
                db,
                sql: "SELECT name, quantity, unit FROM pantry_item WHERE household_id = ? AND deleted_at IS NULL",
                arguments: [key]
            ).map { row -> RecipeStockItem in
                let name: String = row["name"]
                let quantity: Double? = row["quantity"]
                let unit: String? = row["unit"]
                return RecipeStockItem(name: name, quantity: quantity ?? 0, unit: unit)
            }
            let target = try Row.fetchOne(
                db,
                sql: """
                    SELECT id, name FROM shopping_list
                    WHERE household_id = ? AND deleted_at IS NULL AND archived_at IS NULL AND COALESCE(is_template, 0) = 0
                    ORDER BY COALESCE(created_at, ''), id LIMIT 1
                    """,
                arguments: [key]
            )
            var list: RecipeTargetList?
            if let target, let listId = UUID(uuidString: target["id"]) {
                let name: String = target["name"]
                list = RecipeTargetList(id: listId, name: name)
            }
            let conversions = try Row.fetchAll(
                db, sql: "SELECT from_unit, to_unit, factor FROM unit_conversion WHERE household_id = ?", arguments: [key]
            ).map { UnitConversionRow(fromUnit: $0["from_unit"], toUnit: $0["to_unit"], factor: $0["factor"]) }
            return RecipesSource(recipes: recipes, ingredients: ingredients, stock: stock, list: list, conversions: conversions)
        }
        return AsyncStream { continuation in
            let task = Task {
                do {
                    for try await value in observation.values(in: pool) { continuation.yield(value) }
                } catch {
                    // A closed pool ends the observation; the screen keeps its last value.
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    private static func recipeStamp(_ now: Date) -> String {
        now.formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
    }

    private static func ingredientRow(id: UUID, recipeId: UUID, input: RecipeIngredientInput, stamp: String) -> [String: JSONValue] {
        let name = input.name.trimmingCharacters(in: .whitespacesAndNewlines)
        return [
            "id": .string(id.uuidString.lowercased()), "recipe_id": .string(recipeId.uuidString.lowercased()),
            "name": .string(name), "name_key": .string(NameKey.make(name)),
            "quantity": input.quantity.map { JSONValue.double($0) } ?? .null,
            "unit": input.unit.map { JSONValue.string($0) } ?? .null,
            "deleted_at": .null, "created_at": .string(stamp), "updated_at": .string(stamp), "sync_seq": .int(0),
        ]
    }

    /// Creates a recipe (`before` is `nil`) or saves the changes of one, and returns its id. The recipe is queued first, so
    /// its ingredients never reach the server before it. For an existing recipe only the changed columns are queued, each
    /// new ingredient is an upsert, and every live ingredient the form dropped gets a soft delete. The caller kicks sync
    /// afterwards. `newIds` are the ids for new ingredients, in order (a fresh one is made when they run out).
    @discardableResult
    public func saveRecipe(
        id: UUID, before: RecipeRecord?, existing: [RecipeIngredientRecord], name: String, instructions: String?,
        ingredients: [RecipeIngredientInput], newIds: [UUID] = [], now: Date = Date()
    ) throws -> UUID {
        var spare = newIds.makeIterator()
        // One millisecond apart, so the ingredients keep the order they were written in (the list reads by `created_at`).
        var written = 0
        func ingredientStamp() -> String {
            defer { written += 1 }
            return Self.recipeStamp(now.addingTimeInterval(Double(written) / 1000 + 0.0005))
        }
        let stamp = Self.recipeStamp(now)
        let cleanName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmed = instructions?.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanInstructions: String? = (trimmed?.isEmpty ?? true) ? nil : trimmed
        let instructionsValue: JSONValue = cleanInstructions.map { JSONValue.string($0) } ?? .null

        guard let before else {
            try upsert(
                table: "recipe",
                row: [
                    "id": .string(id.uuidString.lowercased()), "name": .string(cleanName), "name_key": .string(NameKey.make(cleanName)),
                    "instructions": instructionsValue, "deleted_at": .null, "created_at": .string(stamp),
                    "updated_at": .string(stamp), "sync_seq": .int(0),
                ],
                now: now
            )
            for input in ingredients {
                try upsert(table: "recipe_ingredient", row: Self.ingredientRow(id: spare.next() ?? UUID(), recipeId: id, input: input, stamp: ingredientStamp()), now: now)
            }
            return id
        }

        var changed: [String: JSONValue] = [:]
        if cleanName != before.name { changed["name"] = .string(cleanName) }
        if cleanInstructions != before.instructions { changed["instructions"] = instructionsValue }
        if !changed.isEmpty {
            try patch(table: "recipe", id: before.id, fields: changed, localOnly: changed["name"] == nil ? [:] : ["name_key": .string(NameKey.make(cleanName))], now: now)
        }

        var kept: Set<UUID> = []
        for input in ingredients {
            guard let ingredientId = input.id, let old = existing.first(where: { $0.id == ingredientId }) else {
                try upsert(table: "recipe_ingredient", row: Self.ingredientRow(id: spare.next() ?? UUID(), recipeId: before.id, input: input, stamp: ingredientStamp()), now: now)
                continue
            }
            kept.insert(old.id)
            let newName = input.name.trimmingCharacters(in: .whitespacesAndNewlines)
            var fields: [String: JSONValue] = [:]
            if newName != old.name { fields["name"] = .string(newName) }
            if input.quantity != old.quantity { fields["quantity"] = input.quantity.map { JSONValue.double($0) } ?? .null }
            if input.unit != old.unit { fields["unit"] = input.unit.map { JSONValue.string($0) } ?? .null }
            if !fields.isEmpty {
                // The server derives name_key from name; keep the local copy in step until the next pull.
                try patch(
                    table: "recipe_ingredient", id: old.id, fields: fields,
                    localOnly: fields["name"] == nil ? [:] : ["name_key": .string(NameKey.make(newName))], now: now
                )
            }
        }
        for old in existing where !kept.contains(old.id) {
            try remove(table: "recipe_ingredient", id: old.id, now: now)
        }
        return before.id
    }

    /// Soft delete of the recipe; its ingredients stay and go with it.
    public func deleteRecipe(id: UUID, now: Date = Date()) throws {
        try remove(table: "recipe", id: id, now: now)
    }

    /// DESIGN D7 "Add missing to list": one manual `list_item` per line (the caller picks the amount, the shortfall), in one transaction. Returns
    /// how many were added; nothing is written for no lines. The caller kicks sync once afterwards.
    @discardableResult
    public func addRecipeItems(
        to listId: UUID, lines: [RecipeIngredientInput], userId: UUID?, makeId: () -> UUID = { UUID() }, now: Date = Date()
    ) throws -> Int {
        guard !lines.isEmpty else { return 0 }
        let stamp = Self.recipeStamp(now)
        let rows = lines.map { line -> [String: JSONValue] in
            let name = line.name.trimmingCharacters(in: .whitespacesAndNewlines)
            return [
                "id": .string(makeId().uuidString.lowercased()), "list_id": .string(listId.uuidString.lowercased()),
                "name": .string(name), "name_key": .string(NameKey.make(name)),
                "quantity": line.quantity.map { JSONValue.double($0) } ?? .null,
                "unit": line.unit.map { JSONValue.string($0) } ?? .null, "note": .null, "barcode": .null,
                "checked": .bool(false), "checked_at": .null, "checked_by": .null, "manual_position": .null,
                "source": .string("manual"), "pantry_item_id": .null, "maint_task_id": .null,
                "created_by": userId.map { JSONValue.string($0.uuidString.lowercased()) } ?? .null,
                "deleted_at": .null, "created_at": .string(stamp), "updated_at": .string(stamp), "sync_seq": .int(0),
            ]
        }
        try upsertAll(table: "list_item", rows: rows, now: now)
        return rows.count
    }
}

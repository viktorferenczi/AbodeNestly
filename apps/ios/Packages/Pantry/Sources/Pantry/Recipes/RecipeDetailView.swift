import SwiftUI
import Sync
import UI

/// DESIGN D7, a recipe (PANT-12): the ingredients with a check mark and "In stock", or a highlighted "Missing", then the
/// instructions. "Add missing to list" shows only with shopping on and something missing. Edit opens the
/// form. The match is computed from the local pantry, so it works offline. Web twin: `RecipeDetail` in
/// `web/src/pantry/Recipes.tsx`.
public struct RecipeDetailView: View {
    private let model: RecipesModel
    private let recipeId: UUID
    private let isOnline: Bool
    private let onClose: () -> Void
    @State private var editing = false

    public init(model: RecipesModel, recipeId: UUID, isOnline: Bool, onClose: @escaping () -> Void) {
        self.model = model
        self.recipeId = recipeId
        self.isOnline = isOnline
        self.onClose = onClose
    }

    public var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if let summary = model.summary(id: recipeId) {
                content(summary)
            } else if model.loaded {
                notFound
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle(model.summary(id: recipeId)?.recipe.name ?? "Recipe")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                if model.summary(id: recipeId) != nil {
                    Button("Edit") { editing = true }.accessibilityIdentifier("recipe.edit")
                }
            }
        }
        .sheet(isPresented: $editing) {
            if let summary = model.summary(id: recipeId) {
                RecipeSheet(
                    editing: summary,
                    onSave: { name, instructions, rows in
                        guard await model.save(editing: summary, name: name, instructions: instructions, rows: rows) != nil else { return false }
                        editing = false
                        return true
                    },
                    onDelete: {
                        guard await model.delete(summary.id) else { return false }
                        editing = false
                        onClose()
                        return true
                    },
                    onClose: { editing = false }
                )
            }
        }
        .task { await model.start() }
        .onAppear { model.clearNotice() }
        .accessibilityIdentifier("recipe.screen")
    }

    private func content(_ summary: RecipeSummary) -> some View {
        let missing = summary.lines.filter { !$0.inStock }
        return List {
            Section {
                Text(caption(summary, missing: missing.count))
                    .foregroundStyle(Tokens.text2)
                    .accessibilityIdentifier("recipe.caption")
            }
            if !summary.lines.isEmpty {
                Section("Ingredients") {
                    ForEach(summary.lines) { line in ingredientRow(line) }
                }
            }
            if let instructions = summary.recipe.instructions, !instructions.isEmpty {
                Section("Instructions") {
                    Text(instructions).accessibilityIdentifier("recipe.instructions")
                }
            }
            if model.shoppingOn, !missing.isEmpty {
                Section {
                    if model.source.list != nil {
                        Button("Add missing to list") { Task { await model.addMissing(summary) } }
                            .accessibilityIdentifier("recipe.addMissing")
                    } else {
                        Text("Create a shopping list to add what is missing.")
                            .foregroundStyle(Tokens.text2)
                            .accessibilityIdentifier("recipe.noList")
                    }
                    if let notice = model.notice {
                        Text(notice).foregroundStyle(Tokens.text2).accessibilityIdentifier("recipe.notice")
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
    }

    private func caption(_ summary: RecipeSummary, missing: Int) -> String {
        if summary.total == 0 { return "No ingredients yet" }
        if missing == 0 { return "You have everything" }
        return PantryRecipes.stockLabel(have: summary.have, total: summary.total)
    }

    private func ingredientRow(_ line: RecipeLine) -> some View {
        HStack {
            Image(systemName: line.inStock ? "checkmark.circle.fill" : "exclamationmark.circle.fill")
                .foregroundStyle(line.inStock ? Tokens.accent : Tokens.warn)
                .accessibilityHidden(true)
            Text(PantryRecipes.ingredientLabel(line.ingredient))
                .fontWeight(line.inStock ? .regular : .semibold)
                .foregroundStyle(line.inStock ? Tokens.text : Tokens.warn)
                .accessibilityIdentifier("recipe.ingredient.label")
            Spacer()
            Text(line.inStock ? "In stock" : "Missing")
                .font(.footnote)
                .foregroundStyle(Tokens.text2)
                .accessibilityIdentifier(line.inStock ? "recipe.ingredient.inStock" : "recipe.ingredient.missing")
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("recipe.ingredient")
    }

    private var notFound: some View {
        VStack(spacing: 12) {
            Text("Recipe not found")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("It may have been deleted on another device.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("recipe.notFound")
    }
}

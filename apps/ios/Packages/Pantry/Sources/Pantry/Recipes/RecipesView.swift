import SwiftUI
import Sync
import UI

/// DESIGN D6, "Recipes" (PANT-12), pushed on the Pantry stack from D1. An All / Can make segment, rows of the name and
/// "7 of 9 in stock", and "+" for a new recipe. `empty` offers the first recipe; `can-make-empty` says nothing is
/// complete yet. The match is computed from the local pantry, so it works offline. Web twin: `RecipeList` in
/// `web/src/pantry/Recipes.tsx`.
public struct RecipesView: View {
    private let model: RecipesModel
    private let isOnline: Bool
    private let onOpen: (UUID) -> Void
    @State private var creating = false

    public init(model: RecipesModel, isOnline: Bool, onOpen: @escaping (UUID) -> Void) {
        self.model = model
        self.isOnline = isOnline
        self.onOpen = onOpen
    }

    public var body: some View {
        @Bindable var model = model
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if model.loaded {
                if model.summaries.isEmpty {
                    emptyState
                } else {
                    Picker("Show", selection: $model.filter) {
                        Text("All").tag(RecipeFilter.all)
                        Text("Can make").tag(RecipeFilter.canMake)
                    }
                    .pickerStyle(.segmented)
                    .padding(Tokens.screenPadding)
                    .accessibilityIdentifier("recipes.filter")
                    if model.rows.isEmpty { canMakeEmptyState } else { list }
                }
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("Recipes")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { creating = true } label: { Image(systemName: "plus") }
                    .accessibilityLabel("Add recipe")
                    .accessibilityIdentifier("recipes.add")
            }
        }
        .sheet(isPresented: $creating) {
            RecipeSheet(
                onSave: { name, instructions, rows in
                    guard let id = await model.save(editing: nil, name: name, instructions: instructions, rows: rows) else { return false }
                    creating = false
                    onOpen(id)
                    return true
                },
                onClose: { creating = false }
            )
        }
        .task { await model.start() }
        .accessibilityIdentifier("recipes.screen")
    }

    private var list: some View {
        List {
            ForEach(model.rows) { row in
                Button { onOpen(row.id) } label: {
                    HStack {
                        Text(row.recipe.name).foregroundStyle(Tokens.text).accessibilityIdentifier("recipes.row.name")
                        Spacer()
                        Text(PantryRecipes.stockLabel(have: row.have, total: row.total))
                            .foregroundStyle(row.canMake ? Tokens.accent : Tokens.text2)
                            .accessibilityIdentifier("recipes.row.stock")
                    }
                }
                .accessibilityIdentifier("recipes.row")
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .accessibilityLabel("Recipes")
        .accessibilityIdentifier("recipes.list")
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Text("No recipes yet")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("Save the recipes you cook, and see which ones you can make from what is in your pantry.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
            Button("Add your first recipe") { creating = true }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("recipes.first")
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("recipes.empty")
    }

    private var canMakeEmptyState: some View {
        VStack(spacing: 12) {
            Text("Nothing to cook right now")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("You are missing something for every recipe. Pick All to see what each one needs.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("recipes.canMakeEmpty")
    }
}

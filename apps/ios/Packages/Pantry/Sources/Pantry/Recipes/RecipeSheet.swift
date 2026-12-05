import Observation
import SwiftUI
import Sync
import UI

/// DESIGN D7 edit state and D6 "+": Name, Instructions and ingredient rows (Name, Amount, Unit, remove) with "Add
/// ingredient", and "Delete recipe" when editing. `onSave` and `onDelete` return whether the change was stored; the sheet
/// stays open with a message when it was not. A row left blank is ignored; an amount must be above 0 or empty. Web twin:
/// `web/src/pantry/RecipeSheet.tsx`.
struct RecipeSheet: View {
    /// The fields live in an object so a component test can fill them in (a `@State` outside a hosted view is a constant).
    @Observable
    @MainActor
    final class Draft {
        var name: String
        var instructions: String
        var rows: [RecipeIngredientDraft]
        var busy = false
        var failed = false
        /// Problems show once Save was pressed or something was typed.
        var dirty: Bool

        init(editing: RecipeSummary? = nil) {
            name = editing?.recipe.name ?? ""
            instructions = editing?.recipe.instructions ?? ""
            let rows = PantryRecipes.drafts(for: editing?.lines.map(\.ingredient) ?? [])
            self.rows = rows.isEmpty ? [RecipeIngredientDraft()] : rows
            dirty = false
        }
    }

    let editing: RecipeSummary?
    let onSave: (String, String, [RecipeIngredientDraft]) async -> Bool
    let onDelete: (() async -> Bool)?
    let onClose: () -> Void
    /// `@State` so what is being typed survives the parent re-rendering.
    @State private var draft: Draft

    init(
        editing: RecipeSummary? = nil, draft: Draft? = nil, onSave: @escaping (String, String, [RecipeIngredientDraft]) async -> Bool,
        onDelete: (() async -> Bool)? = nil, onClose: @escaping () -> Void
    ) {
        self.editing = editing
        _draft = State(initialValue: draft ?? Draft(editing: editing))
        self.onSave = onSave
        self.onDelete = onDelete
        self.onClose = onClose
    }

    private var check: RecipeDraftCheck { PantryRecipes.validate(name: draft.name, rows: draft.rows) }

    var body: some View {
        @Bindable var draft = draft
        NavigationStack {
            Form {
                Section {
                    TextField("Name", text: $draft.name)
                        .onChange(of: draft.name) { _, _ in draft.dirty = true }
                        .accessibilityIdentifier("recipesheet.name")
                    if draft.dirty, check.nameEmpty {
                        Text("Enter a name")
                            .font(.footnote)
                            .foregroundStyle(Tokens.danger)
                            .accessibilityIdentifier("recipesheet.nameProblem")
                    }
                    TextField("Instructions", text: $draft.instructions, axis: .vertical)
                        .lineLimit(3...8)
                        .accessibilityIdentifier("recipesheet.instructions")
                }
                Section("Ingredients") {
                    ForEach($draft.rows) { $row in
                        ingredientRow(index: draft.rows.firstIndex { $0.id == row.id } ?? 0, row: $row)
                    }
                    Button("Add ingredient") { draft.rows.append(RecipeIngredientDraft()) }
                        .accessibilityIdentifier("recipesheet.addIngredient")
                }
                if draft.failed {
                    Text("Could not save the recipe. Try again.")
                        .foregroundStyle(Tokens.danger)
                        .accessibilityIdentifier("recipesheet.error")
                }
                if editing != nil, onDelete != nil {
                    Section {
                        Button("Delete recipe", role: .destructive) { delete() }
                            .disabled(draft.busy)
                            .accessibilityIdentifier("recipesheet.delete")
                    }
                }
            }
            .navigationTitle(editing == nil ? "New recipe" : "Edit recipe")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", action: onClose).accessibilityIdentifier("recipesheet.cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { submit() }
                        .disabled(draft.busy || (draft.dirty && !check.isValid))
                        .accessibilityIdentifier("recipesheet.save")
                }
            }
        }
    }

    @ViewBuilder
    private func ingredientRow(index: Int, row: Binding<RecipeIngredientDraft>) -> some View {
        let number = index + 1
        let issue = draft.dirty && index < check.issues.count ? check.issues[index] : RecipeIngredientIssue()
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                TextField("Name", text: row.name)
                    .accessibilityLabel("Ingredient \(number) name")
                    .accessibilityIdentifier("recipesheet.ingredient.name")
                TextField("Amount", text: row.quantity)
                    .keyboardType(.decimalPad)
                    .frame(maxWidth: 80)
                    .accessibilityLabel("Ingredient \(number) amount")
                    .accessibilityIdentifier("recipesheet.ingredient.quantity")
                TextField("Unit", text: row.unit)
                    .frame(maxWidth: 64)
                    .accessibilityLabel("Ingredient \(number) unit")
                    .accessibilityIdentifier("recipesheet.ingredient.unit")
                Button {
                    draft.rows.removeAll { $0.id == row.wrappedValue.id }
                } label: {
                    Image(systemName: "minus.circle")
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Remove ingredient \(number)")
                .accessibilityIdentifier("recipesheet.ingredient.remove")
            }
            if issue.nameEmpty {
                Text("Enter a name for ingredient \(number)")
                    .font(.footnote)
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("recipesheet.ingredient.nameProblem")
            }
            if issue.quantityInvalid {
                Text("Enter an amount above 0 for ingredient \(number), or leave it empty")
                    .font(.footnote)
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("recipesheet.ingredient.quantityProblem")
            }
        }
    }

    private func submit() {
        draft.dirty = true
        guard check.isValid, !draft.busy else { return }
        draft.busy = true
        draft.failed = false
        Task {
            let saved = await onSave(draft.name, draft.instructions, draft.rows)
            draft.busy = false
            draft.failed = !saved
        }
    }

    private func delete() {
        guard onDelete != nil, !draft.busy else { return }
        draft.busy = true
        draft.failed = false
        Task {
            let deleted = await onDelete?() ?? false
            draft.busy = false
            draft.failed = !deleted
        }
    }
}

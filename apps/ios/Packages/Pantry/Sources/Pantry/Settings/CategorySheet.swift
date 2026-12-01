import Observation
import SwiftUI
import Sync
import UI

/// DESIGN D4 category sheet: a Name field and an optional "Shelf life (days)", with "Delete category" when editing.
/// `onSave` and `onDelete` return whether the change was stored; the sheet stays open with a message when it was not.
/// Empty and duplicate names, and a shelf life that is not whole days from 1 to 3650, show their message inline and
/// block Save. Web twin: `web/src/pantry/CategorySheet.tsx`.
struct CategorySheet: View {
    /// The fields and the save state live in an object so a component test can fill them in (a `@State` outside a
    /// hosted view is a constant).
    @Observable
    @MainActor
    final class Draft {
        var name: String
        var days: String
        var busy = false
        var failed = false
        /// "Enter a name" waits until something was typed or Return was pressed.
        var dirty: Bool

        init(editing: CategoryRow? = nil) {
            name = editing?.name ?? ""
            days = editing?.defaultShelfDays.map { String($0) } ?? ""
            dirty = !(editing?.name ?? "").isEmpty
        }
    }

    let categories: [CategoryRow]
    let editing: CategoryRow?
    let onSave: (String, Int?) async -> Bool
    let onDelete: (() async -> Bool)?
    let onClose: () -> Void
    /// `@State` so what is being typed survives the parent re-rendering.
    @State private var draft: Draft

    init(
        categories: [CategoryRow], editing: CategoryRow? = nil, draft: Draft? = nil,
        onSave: @escaping (String, Int?) async -> Bool, onDelete: (() async -> Bool)? = nil, onClose: @escaping () -> Void
    ) {
        self.categories = categories
        self.editing = editing
        _draft = State(initialValue: draft ?? Draft(editing: editing))
        self.onSave = onSave
        self.onDelete = onDelete
        self.onClose = onClose
    }

    private var problem: CategoryNameProblem? {
        Categories.validate(name: draft.name, existing: categories, exceptId: editing?.id)
    }

    private var message: String? {
        guard let problem else { return nil }
        if problem == .empty && !draft.dirty { return nil }
        return problem.message
    }

    private var parsedDays: ShelfDaysParse { Categories.parseShelfDays(draft.days) }

    private var badDays: Bool { parsedDays == .invalid }

    var body: some View {
        @Bindable var draft = draft
        NavigationStack {
            Form {
                Section {
                    TextField("Name", text: $draft.name)
                        .onSubmit { submit() }
                        .onChange(of: draft.name) { _, _ in draft.dirty = true }
                        .accessibilityIdentifier("categorysheet.name")
                    if let message {
                        Text(message)
                            .font(.footnote)
                            .foregroundStyle(Tokens.danger)
                            .accessibilityIdentifier("categorysheet.problem")
                    }
                    TextField("Shelf life (days)", text: $draft.days)
                        .keyboardType(.numberPad)
                        .accessibilityIdentifier("categorysheet.days")
                    if badDays {
                        Text(Categories.shelfProblem)
                            .font(.footnote)
                            .foregroundStyle(Tokens.danger)
                            .accessibilityIdentifier("categorysheet.daysProblem")
                    }
                }
                if draft.failed {
                    Text("Could not save the category. Try again.")
                        .foregroundStyle(Tokens.danger)
                        .accessibilityIdentifier("categorysheet.error")
                }
                if editing != nil, onDelete != nil {
                    Section {
                        Button("Delete category", role: .destructive) { delete() }
                            .disabled(draft.busy)
                            .accessibilityIdentifier("categorysheet.delete")
                    }
                }
            }
            .navigationTitle(editing == nil ? "New category" : "Edit category")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", action: onClose).accessibilityIdentifier("categorysheet.cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { submit() }
                        .disabled(problem != nil || badDays || draft.busy)
                        .accessibilityIdentifier("categorysheet.save")
                }
            }
        }
        .presentationDetents([.medium])
    }

    /// Return and Save: a bad name shows its message instead of saving, an empty one included.
    private func submit() {
        if problem != nil { draft.dirty = true }
        guard problem == nil, !badDays, !draft.busy else { return }
        let shelfDays: Int?
        if case .days(let value) = parsedDays { shelfDays = value } else { shelfDays = nil }
        draft.busy = true
        draft.failed = false
        Task {
            let saved = await onSave(draft.name, shelfDays)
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

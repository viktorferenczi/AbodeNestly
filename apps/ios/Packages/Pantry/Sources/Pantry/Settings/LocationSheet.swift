import Observation
import SwiftUI
import Sync
import UI

/// DESIGN D4 sheet: a Name field and, for a new location only, a Kind picker. `editing` is set to rename (the kind of
/// an existing place is not editable). `onSave` returns whether it was stored; the sheet stays open with a message
/// when it was not. Empty and duplicate names show their message inline and block Save.
struct LocationSheet: View {
    /// The fields and the save state live in an object so a component test can fill them in (a `@State` outside a
    /// hosted view is a constant).
    @Observable
    @MainActor
    final class Draft {
        var name: String
        var kind: LocationKind = .other
        var busy = false
        var failed = false
        /// "Enter a name" waits until something was typed or Return was pressed.
        var dirty: Bool

        init(name: String = "") {
            self.name = name
            dirty = !name.isEmpty
        }
    }

    let locations: [LocationRow]
    let editing: LocationRow?
    let onSave: (String, LocationKind) async -> Bool
    let onClose: () -> Void
    /// `@State` so a name being typed survives the parent re-rendering.
    @State private var draft: Draft

    init(
        locations: [LocationRow], editing: LocationRow? = nil, draft: Draft? = nil,
        onSave: @escaping (String, LocationKind) async -> Bool, onClose: @escaping () -> Void
    ) {
        self.locations = locations
        self.editing = editing
        _draft = State(initialValue: draft ?? Draft(name: editing?.name ?? ""))
        self.onSave = onSave
        self.onClose = onClose
    }

    private var problem: LocationNameProblem? {
        Locations.validate(name: draft.name, existing: locations, exceptId: editing?.id)
    }

    private var message: String? {
        guard let problem else { return nil }
        if problem == .empty && !draft.dirty { return nil }
        return problem.message
    }

    var body: some View {
        @Bindable var draft = draft
        NavigationStack {
            Form {
                TextField("Name", text: $draft.name)
                    .autocorrectionDisabled()
                    .onSubmit { submit() }
                    .onChange(of: draft.name) { _, _ in draft.dirty = true }
                    .accessibilityIdentifier("locationsheet.name")
                if editing == nil {
                    Picker("Kind", selection: $draft.kind) {
                        ForEach(LocationKind.allCases, id: \.self) { kind in Text(Locations.label(kind)).tag(kind) }
                    }
                    .accessibilityIdentifier("locationsheet.kind")
                }
                if let message {
                    Text(message)
                        .foregroundStyle(Tokens.danger)
                        .accessibilityIdentifier("locationsheet.problem")
                }
                if draft.failed {
                    Text("Could not save the location. Try again.")
                        .foregroundStyle(Tokens.danger)
                        .accessibilityIdentifier("locationsheet.error")
                }
            }
            .navigationTitle(editing == nil ? "New location" : "Rename location")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", action: onClose).accessibilityIdentifier("locationsheet.cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { submit() }
                        .disabled(problem != nil || draft.busy)
                        .accessibilityIdentifier("locationsheet.save")
                }
            }
        }
        .presentationDetents([.medium])
    }

    /// Return and Save: a bad name shows its message instead of saving, an empty one included.
    private func submit() {
        if problem != nil { draft.dirty = true }
        guard problem == nil, !draft.busy else { return }
        draft.busy = true
        draft.failed = false
        Task {
            let saved = await onSave(draft.name, draft.kind)
            draft.busy = false
            draft.failed = !saved
        }
    }
}

import Observation
import SwiftUI
import Sync
import UI

/// The E12 fields. `onSave` returns whether the house was stored; the form stays with a message when it was not.
/// An empty name is not nagged about until something was typed; Save stays off while a problem remains.
public struct HouseFormView: View {
    /// The fields and the save state live in an object so a component test can fill them in (a `@State` outside a
    /// hosted view is a constant).
    @Observable
    @MainActor
    public final class Draft {
        public var form: HouseForm
        public var busy = false
        public var failed = false

        public init(form: HouseForm = HouseForm()) { self.form = form }
    }

    private let onSave: (HouseForm) async -> Bool
    @State private var draft: Draft

    public init(draft: Draft = Draft(), onSave: @escaping (HouseForm) async -> Bool) {
        _draft = State(initialValue: draft)
        self.onSave = onSave
    }

    private var problems: [HouseProblem] { Houses.problems(draft.form) }

    private var shownProblems: [HouseProblem] {
        problems.filter { $0 != .emptyName || !draft.form.name.isEmpty }
    }

    public var body: some View {
        @Bindable var draft = draft
        Form {
            Section {
                TextField("Name", text: $draft.form.name).accessibilityIdentifier("house.form.name")
                TextField("Address", text: $draft.form.address).accessibilityIdentifier("house.form.address")
                TextField("Build year", text: $draft.form.buildYear)
                    .keyboardType(.numberPad)
                    .accessibilityIdentifier("house.form.year")
                TextField("Notes", text: $draft.form.notes, axis: .vertical)
                    .lineLimit(3...6)
                    .accessibilityIdentifier("house.form.notes")
            }
            ForEach(shownProblems, id: \.message) { problem in
                Text(problem.message)
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("house.form.problem")
            }
            if draft.failed {
                Text("Could not save the house. Try again.")
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("house.form.error")
            }
            Section {
                Button("Save") {
                    guard problems.isEmpty, !draft.busy else { return }
                    draft.busy = true
                    draft.failed = false
                    Task {
                        let saved = await onSave(draft.form)
                        draft.busy = false
                        draft.failed = !saved
                    }
                }
                .disabled(!problems.isEmpty || draft.busy)
                .frame(minHeight: Tokens.minTouchTarget)
                .accessibilityIdentifier("house.form.save")
            }
        }
        .scrollContentBackground(.hidden)
    }
}

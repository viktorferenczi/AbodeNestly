import Observation
import SwiftUI
import Sync
import UI

/// The contractor fields. `onSave` returns whether the contractor was stored; the form stays with a message when it was
/// not. An empty name is not nagged about until something was typed; Save stays off while a problem remains.
public struct ContractorFormView: View {
    /// The fields and the save state live in an object so a component test can fill them in (a `@State` outside a
    /// hosted view is a constant).
    @Observable
    @MainActor
    public final class Draft {
        public var form: ContractorForm
        public var busy = false
        public var failed = false

        public init(form: ContractorForm = ContractorForm()) { self.form = form }
    }

    private let onSave: (ContractorForm) async -> Bool
    @State private var draft: Draft

    public init(draft: Draft = Draft(), onSave: @escaping (ContractorForm) async -> Bool) {
        _draft = State(initialValue: draft)
        self.onSave = onSave
    }

    private var problems: [ContractorProblem] { Contractors.problems(draft.form) }

    private var shownProblems: [ContractorProblem] {
        problems.filter { $0 != .emptyName || !draft.form.name.isEmpty }
    }

    public var body: some View {
        @Bindable var draft = draft
        Form {
            Section {
                TextField("Name", text: $draft.form.name).accessibilityIdentifier("contractor.form.name")
                TextField("Trade (plumber, electrician…)", text: $draft.form.trade).accessibilityIdentifier("contractor.form.trade")
                TextField("Phone", text: $draft.form.phone)
                    .keyboardType(.phonePad)
                    .accessibilityIdentifier("contractor.form.phone")
                TextField("Email", text: $draft.form.email)
                    .keyboardType(.emailAddress)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("contractor.form.email")
                TextField("Notes", text: $draft.form.notes, axis: .vertical)
                    .lineLimit(3...6)
                    .accessibilityIdentifier("contractor.form.notes")
            }
            ForEach(shownProblems, id: \.message) { problem in
                Text(problem.message)
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("contractor.form.problem")
            }
            if draft.failed {
                Text("Could not save the contractor. Try again.")
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("contractor.form.error")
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
                .accessibilityIdentifier("contractor.form.save")
            }
        }
        .scrollContentBackground(.hidden)
    }
}

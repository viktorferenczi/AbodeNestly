import Observation
import SwiftUI
import Sync
import UI

/// DESIGN D4 conversion sheet: "1 [From unit] = [Equals] [To unit]". A row tap (`editing`) fixes the units, as they are the
/// row's key, and changes only the factor. Offline the sheet says so and Save stays off: the table is written straight to
/// the server (SPEC §7). `onSave` returns whether it was stored; the sheet stays open with a message when it was not.
/// Web twin: `web/src/pantry/UnitSheet.tsx`.
struct UnitSheet: View {
    /// The fields and the save state live in an object so a component test can fill them in (a `@State` outside a
    /// hosted view is a constant).
    @Observable
    @MainActor
    final class Draft {
        var from: String
        var to: String
        var factor: String
        var busy = false
        var failed = false
        /// Bumped on every failed save, so VoiceOver announces a repeat failure again.
        var failureCount = 0
        /// Messages other than "Choose two different units" wait until something was typed or Save was pressed.
        var dirty = false

        init(editing: UnitConversionRow? = nil) {
            from = editing?.fromUnit ?? ""
            to = editing?.toUnit ?? ""
            factor = editing.map { Units.formatFactor($0.factor) } ?? ""
        }
    }

    let editing: UnitConversionRow?
    let isOnline: Bool
    let onSave: (String, String, Double) async -> Bool
    let onClose: () -> Void
    /// `@State` so what is being typed survives the parent re-rendering.
    @State private var draft: Draft

    init(
        editing: UnitConversionRow? = nil, isOnline: Bool, draft: Draft? = nil,
        onSave: @escaping (String, String, Double) async -> Bool, onClose: @escaping () -> Void
    ) {
        self.editing = editing
        self.isOnline = isOnline
        _draft = State(initialValue: draft ?? Draft(editing: editing))
        self.onSave = onSave
        self.onClose = onClose
    }

    private var parsed: FactorParse { Units.parseFactor(draft.factor) }
    private var problem: ConversionProblem? { Units.validate(from: draft.from, to: draft.to, factor: parsed) }

    private var message: String? {
        guard let problem else { return nil }
        return problem == .same || draft.dirty ? problem.message : nil
    }

    var body: some View {
        @Bindable var draft = draft
        NavigationStack {
            Form {
                if !isOnline {
                    Text(Units.offlineNote)
                        .foregroundStyle(Tokens.text2)
                        .accessibilityIdentifier("unitsheet.offline")
                }
                Section {
                    TextField("From unit (1 of)", text: $draft.from)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .disabled(editing != nil)
                        .onChange(of: draft.from) { _, _ in draft.dirty = true }
                        .accessibilityIdentifier("unitsheet.from")
                    TextField("Equals", text: $draft.factor)
                        .keyboardType(.decimalPad)
                        .onChange(of: draft.factor) { _, _ in draft.dirty = true }
                        .accessibilityIdentifier("unitsheet.factor")
                    TextField("To unit", text: $draft.to)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .disabled(editing != nil)
                        .onChange(of: draft.to) { _, _ in draft.dirty = true }
                        .accessibilityIdentifier("unitsheet.to")
                    if let message {
                        Text(message)
                            .font(.footnote)
                            .foregroundStyle(Tokens.danger)
                            .accessibilityIdentifier("unitsheet.problem")
                    }
                }
                if draft.failed {
                    Text("Could not save the conversion. Try again.")
                        .foregroundStyle(Tokens.danger)
                        .accessibilityIdentifier("unitsheet.error")
                        .id(draft.failureCount)
                }
            }
            .navigationTitle(editing == nil ? "New conversion" : "Edit conversion")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", action: onClose).accessibilityIdentifier("unitsheet.cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { submit() }
                        .disabled(problem != nil || !isOnline || draft.busy)
                        .accessibilityIdentifier("unitsheet.save")
                }
            }
        }
        .presentationDetents([.medium])
    }

    private func submit() {
        draft.dirty = true
        guard isOnline, problem == nil, !draft.busy, case .value(let factor) = parsed else { return }
        draft.busy = true
        draft.failed = false
        Task {
            let saved = await onSave(draft.from.trimmingCharacters(in: .whitespacesAndNewlines),
                                     draft.to.trimmingCharacters(in: .whitespacesAndNewlines), factor)
            draft.busy = false
            draft.failed = !saved
            if !saved { draft.failureCount += 1 }
        }
    }
}

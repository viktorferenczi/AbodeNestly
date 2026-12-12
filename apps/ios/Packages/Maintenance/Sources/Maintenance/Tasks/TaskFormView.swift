import Foundation
import Observation
import SwiftUI
import Sync
import UI

/// The E5 fields with the RRulePicker (DESIGN): presets and Custom (interval + unit), and the first due day. `onSave`
/// returns whether the task was stored; the form stays with a message when it was not. An empty title is not nagged
/// about until something was typed; Save stays off while a problem remains.
public struct TaskFormView: View {
    /// The fields and the save state live in an object so a component test can fill them in (a `@State` outside a
    /// hosted view is a constant).
    @Observable
    @MainActor
    public final class Draft {
        public var form: TaskForm
        public var busy = false
        public var failed = false

        public init(form: TaskForm = TaskForm()) { self.form = form }
    }

    private let assets: [AssetRow]
    private let people: MaintenancePeople
    private let today: Date
    private let locale: Locale
    private let onSave: (TaskForm) async -> Bool
    @State private var draft: Draft

    public init(
        draft: Draft = Draft(), assets: [AssetRow] = [], people: MaintenancePeople = MaintenancePeople(), today: Date = Assets.localToday(), locale: Locale = .current,
        onSave: @escaping (TaskForm) async -> Bool
    ) {
        _draft = State(initialValue: draft)
        self.assets = assets
        self.people = people
        self.today = today
        self.locale = locale
        self.onSave = onSave
    }

    private var problems: [TaskProblem] { Tasks.problems(draft.form) }

    private var shownProblems: [TaskProblem] {
        problems.filter { $0 != .emptyTitle || !draft.form.title.isEmpty }
    }

    /// "Next: Mar 12, 2027", from the local rule; empty while the interval is not valid.
    private var nextLine: String? {
        Tasks.firstDue(draft.form, today: today).map { "Next: \(Assets.display(day: $0, locale: locale))" }
    }

    public var body: some View {
        @Bindable var draft = draft
        Form {
            Section {
                TextField("Title", text: $draft.form.title).accessibilityIdentifier("task.form.title")
                TextField("Description", text: $draft.form.description, axis: .vertical)
                    .lineLimit(2...5)
                    .accessibilityIdentifier("task.form.description")
                if !assets.isEmpty {
                    Picker("Asset", selection: $draft.form.assetId) {
                        Text("None").tag(UUID?.none)
                        ForEach(assets) { asset in Text(asset.name).tag(Optional(asset.id)) }
                    }
                    .accessibilityIdentifier("task.form.asset")
                }
                if !people.members.isEmpty {
                    Picker("Assignee", selection: $draft.form.assignedTo) {
                        ForEach(Tasks.assigneeOptions(people: people, current: draft.form.assignedTo)) { option in
                            Text(option.label).tag(option.id)
                        }
                    }
                    .accessibilityIdentifier("task.form.assignee")
                }
            }
            Section("Repeats") {
                Picker("Repeats", selection: $draft.form.frequency) {
                    ForEach(TaskFrequency.allCases) { frequency in Text(frequency.title).tag(frequency) }
                }
                .accessibilityIdentifier("task.form.frequency")
                if draft.form.frequency == .custom {
                    HStack {
                        Text("Every")
                        TextField("1", text: $draft.form.customInterval)
                            .keyboardType(.numberPad)
                            .multilineTextAlignment(.trailing)
                            .accessibilityIdentifier("task.form.interval")
                        Picker("Unit", selection: $draft.form.customUnit) {
                            ForEach(RecurrenceUnit.allCases, id: \.self) { unit in Text(unit.noun).tag(unit) }
                        }
                        .labelsHidden()
                        .accessibilityIdentifier("task.form.unit")
                    }
                }
                OptionalDayField(title: "First due", day: $draft.form.nextDue, id: "task.form.due")
                if let nextLine {
                    Text(nextLine)
                        .foregroundStyle(Tokens.text2)
                        .accessibilityIdentifier("task.form.next")
                }
            }
            ForEach(shownProblems, id: \.message) { problem in
                Text(problem.message)
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("task.form.problem")
            }
            if draft.failed {
                Text("Could not save the task. Try again.")
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("task.form.error")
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
                .accessibilityIdentifier("task.form.save")
            }
        }
        .scrollContentBackground(.hidden)
    }
}

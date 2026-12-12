import SwiftUI
import Sync
import UI

/// DESIGN E4: the done date (today), who (me), the contractor, the cost, the notes, then the saved step with "Next due" and
/// the photos of the log it made. States `new`, `saving` and `offline-queued`. `files` builds the CORE-11 photo control for
/// the log id (the app passes it in); it is shown after the save, once the log exists on this device, and waits offline.
public struct MarkDoneView: View {
    @Bindable private var model: MarkDoneModel
    private let me: UUID?
    private let isOnline: Bool
    private let locale: Locale
    private let files: (UUID) -> AnyView
    private let onClose: () -> Void
    @State private var touched = false

    public init(
        model: MarkDoneModel, me: UUID?, isOnline: Bool, locale: Locale = .current,
        files: @escaping (UUID) -> AnyView = { _ in AnyView(EmptyView()) }, onClose: @escaping () -> Void
    ) {
        self.model = model
        self.me = me
        self.isOnline = isOnline
        self.locale = locale
        self.files = files
        self.onClose = onClose
    }

    public var body: some View {
        Group {
            if case .done(let outcome) = model.phase {
                saved(outcome)
            } else {
                form
            }
        }
        .scrollContentBackground(.hidden)
        .background(Tokens.bg)
        .accessibilityIdentifier("markdone")
    }

    private var saving: Bool { model.phase == .saving }

    private var form: some View {
        Form {
            Section {
                DatePicker("Date", selection: $model.form.doneAt, displayedComponents: .date)
                    .environment(\.timeZone, TimeZone(identifier: "UTC") ?? .gmt)
                    .accessibilityIdentifier("markdone.date")
                Picker("Done by", selection: $model.form.doneBy) {
                    if let me { Text("Me").tag(UUID?.some(me)) }
                    Text("Nobody").tag(UUID?.none)
                }
                .accessibilityIdentifier("markdone.by")
                Picker("Contractor", selection: $model.form.contractorId) {
                    Text("None").tag(UUID?.none)
                    ForEach(model.contractors) { contractor in Text(contractor.name).tag(UUID?.some(contractor.id)) }
                }
                .accessibilityIdentifier("markdone.contractor")
                TextField("Cost", text: $model.form.cost)
                    .keyboardType(.decimalPad)
                    .accessibilityIdentifier("markdone.cost")
                TextField("Notes", text: $model.form.notes, axis: .vertical)
                    .lineLimit(3...6)
                    .accessibilityIdentifier("markdone.notes")
            }
            if touched, let problem = model.problems.first {
                Text(problem.message).foregroundStyle(Tokens.danger).accessibilityIdentifier("markdone.problem")
            }
            if !isOnline {
                Text("You are offline. This will be saved on this device and synced later.")
                    .foregroundStyle(Tokens.text2)
                    .accessibilityIdentifier("markdone.offline")
            }
            if model.failed {
                Text("Could not save. Try again.").foregroundStyle(Tokens.danger).accessibilityIdentifier("markdone.error")
            }
            Section {
                Button {
                    touched = true
                    Task { await model.save() }
                } label: {
                    if saving {
                        HStack { ProgressView(); Text("Saving…") }.accessibilityIdentifier("markdone.saving")
                    } else {
                        Text("Save")
                    }
                }
                .disabled(saving)
                .frame(minHeight: Tokens.minTouchTarget)
                .accessibilityIdentifier("markdone.save")
            }
        }
    }

    private func saved(_ outcome: MarkDoneOutcome) -> some View {
        List {
            Section {
                Text(outcome.queued ? "Saved on this device. It will sync when you are online." : "Saved.")
                    .accessibilityIdentifier(outcome.queued ? "markdone.queued" : "markdone.saved")
                if model.task.rrule != nil, let due = outcome.nextDue, let day = Assets.day(due) {
                    Text("Next due: \(Assets.display(day: day, locale: locale))").accessibilityIdentifier("markdone.nextdue")
                }
            }
            Section("Photos") {
                files(outcome.logId)
            }
            Section {
                Button("Close", action: onClose)
                    .frame(minHeight: Tokens.minTouchTarget)
                    .accessibilityIdentifier("markdone.close")
            }
        }
    }
}

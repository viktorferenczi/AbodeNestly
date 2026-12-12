import SwiftUI
import Sync
import UI

/// DESIGN E3: the title, its asset, the schedule line ("Every 3 months · next Mar 12, 2027"), the description, with Edit
/// opening E5. State `overdue` has a danger header. Mark done, history and consumables are MAINT-05, MAINT-06 and MAINT-16.
/// Fully offline.
public struct TaskDetailView: View {
    @Bindable private var model: TasksModel
    private let taskId: UUID
    private let isOnline: Bool
    @State private var editing = false

    public init(model: TasksModel, taskId: UUID, isOnline: Bool) {
        self.model = model
        self.taskId = taskId
        self.isOnline = isOnline
    }

    public var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if let row = model.task(taskId) {
                content(row)
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle(model.task(taskId)?.title ?? "Task")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if model.task(taskId) != nil {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Edit") { editing = true }.accessibilityIdentifier("task.detail.edit")
                }
            }
        }
        .sheet(isPresented: $editing) {
            if let row = model.task(taskId) {
                NavigationStack {
                    TaskFormView(draft: TaskFormView.Draft(form: TaskForm(row)), assets: model.assets, people: model.people, today: model.today) { form in
                        let saved = await model.save(id: row.id, form: form)
                        if saved { editing = false }
                        return saved
                    }
                    .navigationTitle("Edit task")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Cancel") { editing = false }.accessibilityIdentifier("task.sheet.cancel")
                        }
                    }
                }
            }
        }
        .accessibilityIdentifier("task.detail")
    }

    private func content(_ row: MaintTaskRow) -> some View {
        List {
            if model.isOverdue(row) {
                Text("Overdue")
                    .font(.headline)
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("task.detail.overdue")
            }
            Section {
                Text(model.schedule(row))
                    .foregroundStyle(model.isOverdue(row) ? Tokens.danger : Tokens.text)
                    .accessibilityIdentifier("task.detail.schedule")
                if let asset = model.assetName(row.assetId) {
                    HStack {
                        Text("Asset").foregroundStyle(Tokens.text2)
                        Spacer()
                        Text(asset).foregroundStyle(Tokens.text).accessibilityIdentifier("task.detail.asset")
                    }
                }
                let assignee = model.assignee(row)
                if let assignee {
                    HStack(spacing: 8) {
                        Text("Assignee").foregroundStyle(Tokens.text2)
                        Spacer()
                        AvatarView(initials: assignee.initials, size: 28)
                        Text(assignee.label).foregroundStyle(Tokens.text)
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("task.detail.assignee")
                }
                Text(Tasks.reminderNote(assignee))
                    .font(.footnote)
                    .foregroundStyle(Tokens.text2)
                    .accessibilityIdentifier("task.detail.reminder")
            }
            if let description = row.description, !description.isEmpty {
                Section("Description") {
                    Text(description).accessibilityIdentifier("task.detail.description")
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
    }
}

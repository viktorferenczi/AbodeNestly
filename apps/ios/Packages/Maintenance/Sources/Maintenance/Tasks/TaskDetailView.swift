import SwiftUI
import Sync
import UI

/// DESIGN E3: the title, its asset, the schedule line ("Every 3 months · next Mar 12, 2027"), the description, with Edit
/// opening E5. State `overdue` has a danger header. Mark done opens E4 (MAINT-05); history and consumables are MAINT-06 and MAINT-16.
/// Fully offline.
public struct TaskDetailView: View {
    @Bindable private var model: TasksModel
    private let taskId: UUID
    private let isOnline: Bool
    private let me: UUID?
    private let files: (UUID) -> AnyView
    @State private var editing = false
    @State private var markDone: MarkDoneModel?

    public init(
        model: TasksModel, taskId: UUID, isOnline: Bool, me: UUID? = nil,
        files: @escaping (UUID) -> AnyView = { _ in AnyView(EmptyView()) }
    ) {
        self.model = model
        self.taskId = taskId
        self.isOnline = isOnline
        self.me = me
        self.files = files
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
                    TaskFormView(draft: TaskFormView.Draft(form: TaskForm(row)), assets: model.assets, today: model.today) { form in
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
        .sheet(item: $markDone) { done in
            NavigationStack {
                MarkDoneView(model: done, me: me, isOnline: isOnline, files: files) { markDone = nil }
                    .task { await done.startContractors() }
                    .navigationTitle("Mark done")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Cancel") { markDone = nil }.accessibilityIdentifier("markdone.cancel")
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
            }
            if let description = row.description, !description.isEmpty {
                Section("Description") {
                    Text(description).accessibilityIdentifier("task.detail.description")
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .safeAreaInset(edge: .bottom) {
            Button {
                markDone = model.markDoneModel(for: row, me: me, isOnline: { isOnline })
            } label: {
                Text("Mark done").frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget)
            }
            .buttonStyle(.borderedProminent)
            .padding(Tokens.screenPadding)
            .accessibilityIdentifier("task.detail.markdone")
        }
    }
}

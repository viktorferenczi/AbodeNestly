import SwiftUI
import Sync
import UI

/// DESIGN E2: the tasks, soonest due first, each with its asset chip and schedule; "+" adds one. Filters come with
/// MAINT-04, MAINT-07 and MAINT-15. Fully offline: it only reads and writes the local database.
public struct TasksView: View {
    @Bindable private var model: TasksModel
    private let isOnline: Bool
    private let onOpen: (UUID) -> Void
    @State private var creating = false

    public init(model: TasksModel, isOnline: Bool, onOpen: @escaping (UUID) -> Void) {
        self.model = model
        self.isOnline = isOnline
        self.onOpen = onOpen
    }

    public var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if model.loaded {
                if model.tasks.isEmpty { emptyState } else { list }
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("Tasks")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { creating = true } label: { Image(systemName: "plus") }
                    .accessibilityLabel("New task")
                    .accessibilityIdentifier("tasks.new")
            }
        }
        .sheet(isPresented: $creating) {
            NavigationStack {
                TaskFormView(assets: model.assets, people: model.people, today: model.today) { form in
                    let saved = await model.save(id: nil, form: form)
                    if saved { creating = false }
                    return saved
                }
                .navigationTitle("New task")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { creating = false }.accessibilityIdentifier("task.sheet.cancel")
                    }
                }
            }
        }
        .task { await model.start() }
        .task { await model.startAssets() }
        .accessibilityIdentifier("tasks.screen")
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Text("No tasks yet")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("Add the jobs that come back: the boiler service, the gutters, the smoke alarms.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
            Button("Add your first task") { creating = true }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("tasks.first")
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("tasks.empty")
    }

    private var list: some View {
        List {
            ForEach(model.tasks) { row in
                Button { onOpen(row.id) } label: {
                    HStack(spacing: 8) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(row.title).foregroundStyle(Tokens.text)
                            if let asset = model.assetName(row.assetId) {
                                Text(asset)
                                    .font(.caption)
                                    .foregroundStyle(Tokens.maintenance)
                                    .accessibilityIdentifier("tasks.row.asset")
                            }
                            Text(model.schedule(row))
                                .font(.footnote)
                                .foregroundStyle(model.isOverdue(row) ? Tokens.danger : Tokens.text2)
                                .accessibilityIdentifier("tasks.row.schedule")
                        }
                        Spacer(minLength: 0)
                        if let assignee = model.assignee(row) {
                            AvatarView(initials: assignee.initials, size: 28)
                                .accessibilityIdentifier("tasks.row.assignee")
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                // The avatar is hidden from VoiceOver, so the assignee is read as the row's value.
                .accessibilityValue(model.assignee(row).map { "Assigned to \($0.label)" } ?? "")
                .accessibilityIdentifier("tasks.row")
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .accessibilityIdentifier("tasks.list")
    }
}

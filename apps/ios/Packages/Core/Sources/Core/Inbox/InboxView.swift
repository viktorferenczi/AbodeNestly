import Sync
import SwiftUI
import UI

/// DESIGN B10. States: empty, populated. Unread rows are bold; "Mark all read" in the toolbar; a tap marks the row read and
/// opens what it names.
public struct InboxView: View {
    @Bindable private var model: InboxModel
    private let now: () -> Date
    private let onOpen: (Inbox.Target) -> Void

    public init(model: InboxModel, now: @escaping () -> Date = { Date() }, onOpen: @escaping (Inbox.Target) -> Void) {
        self.model = model
        self.now = now
        self.onOpen = onOpen
    }

    public var body: some View {
        VStack(spacing: 0) {
            if model.permission == .notDetermined {
                Button("Turn on notifications") { Task { await model.turnOnNotifications() } }
                    .buttonStyle(.bordered)
                    .frame(minHeight: Tokens.minTouchTarget)
                    .padding(.top, Tokens.screenPadding)
                    .accessibilityIdentifier("inbox.enable")
            }
            if model.loaded {
                if model.rows.isEmpty { emptyState } else { list }
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Mark all read") { Task { await model.markAllRead() } }
                    .disabled(model.unread == 0)
                    .accessibilityIdentifier("inbox.markAll")
            }
        }
        .task { await model.start() }
    }

    private var emptyState: some View {
        VStack(spacing: 4) {
            Text("No notifications").font(.headline).foregroundStyle(Tokens.text)
            Text("Reminders, like food that expires soon, show up here.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("inbox.empty")
    }

    private var list: some View {
        List {
            ForEach(model.rows) { notice in
                Button {
                    Task {
                        if let target = await model.open(notice) { onOpen(target) }
                    }
                } label: {
                    HStack(alignment: .top, spacing: 12) {
                        Image(systemName: Inbox.symbol(for: notice.type)).foregroundStyle(Tokens.accent).accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(notice.title)
                                .fontWeight(notice.isUnread ? .bold : .regular)
                                .foregroundStyle(Tokens.text)
                            Text(notice.body).font(.subheadline).foregroundStyle(Tokens.text2)
                        }
                        Spacer(minLength: 8)
                        Text(Inbox.timeText(notice.createdAt, now: now()))
                            .font(.footnote).foregroundStyle(Tokens.text2)
                    }
                    .frame(minHeight: Tokens.minTouchTarget)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(notice.isUnread ? "Unread. " : "")\(notice.title). \(notice.body)")
                .accessibilityIdentifier(notice.isUnread ? "inbox.row.unread" : "inbox.row")
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
    }
}

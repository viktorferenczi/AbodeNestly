import SwiftUI
import Sync
import UI

/// DESIGN D3, "Eat soon" (PANT-05), pushed on the Pantry stack from D1. Items expiring within 7 days under Today,
/// Tomorrow and This week, each with Used and Discard. Both finish the item as D1's delete does: the row hides at once,
/// the shared `UndoToast` shows, and the movement and soft delete are written when the window ends or the screen is left.
/// Reads only the local database, so it works offline. A row is not tappable: D2's sheet belongs to D1 and a second sheet
/// binding here would compete with it. Web twin: `web/src/pantry/EatSoon.tsx`.
public struct EatSoonView: View {
    @Bindable private var model: PantryItemsModel
    private let isOnline: Bool

    public init(model: PantryItemsModel, isOnline: Bool) {
        self.model = model
        self.isOnline = isOnline
    }

    public var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if model.isReady {
                if groups.isEmpty { emptyState } else { list }
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("Eat soon")
        .navigationBarTitleDisplayMode(.inline)
        .overlay(alignment: .bottom) {
            VStack(spacing: 8) {
                ForEach(model.toasts) { finish in
                    UndoToast(message: finish.message) { model.undo(finish.id) }
                }
            }
        }
        .task { await model.start() }
        // Leaving the screen writes what is still waiting rather than dropping it.
        .onDisappear { Task { await model.flush() } }
        .accessibilityIdentifier("eatsoon.screen")
    }

    private var groups: [EatSoonGroup] { model.eatSoon }

    private var list: some View {
        List {
            ForEach(groups) { group in
                Section {
                    ForEach(group.items) { item in row(item) }
                } header: {
                    Text(group.title)
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .accessibilityIdentifier("eatsoon.list")
    }

    private func row(_ item: PantryItemRow) -> some View {
        let today = model.today
        let state = PantryItems.expiryState(item.expiresAt, today: today)
        return VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.name).foregroundStyle(Tokens.text)
                    if let caption = PantryItems.expiryCaption(item.expiresAt, today: today) {
                        // Words as well as colour (DESIGN Part G).
                        Text(caption)
                            .font(.footnote)
                            .foregroundStyle(state == .expired ? Tokens.danger : state == .soon ? Tokens.warn : Tokens.text2)
                            .accessibilityIdentifier("eatsoon.row.expiry")
                    }
                }
                Spacer()
                Text(PantryItems.quantityLabel(max(0, item.quantity), unit: item.unit))
                    .foregroundStyle(Tokens.text2)
                    .accessibilityIdentifier("eatsoon.row.quantity")
            }
            HStack(spacing: 8) {
                Button { model.finish(item, reason: .used) } label: {
                    Text("Used").frame(minWidth: Tokens.minTouchTarget, minHeight: Tokens.minTouchTarget)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Used \(item.name)")
                .accessibilityIdentifier("eatsoon.row.used")
                Button { model.finish(item, reason: .discarded) } label: {
                    Text("Discard").frame(minWidth: Tokens.minTouchTarget, minHeight: Tokens.minTouchTarget)
                }
                .buttonStyle(.borderless)
                .tint(Tokens.danger)
                .accessibilityLabel("Discard \(item.name)")
                .accessibilityIdentifier("eatsoon.row.discard")
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityAction(named: "Used") { model.finish(item, reason: .used) }
        .accessibilityAction(named: "Discard") { model.finish(item, reason: .discarded) }
        .accessibilityIdentifier("eatsoon.row")
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Text("Nothing expiring this week")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("Items that expire within 7 days show up here.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("eatsoon.empty")
    }
}

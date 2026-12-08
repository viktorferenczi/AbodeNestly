import SwiftUI
import Sync
import UI

/// DESIGN C5. States: empty ("Nothing learned yet"), learned stops in walking order (drag to move, or the Move up and
/// Move down actions), offline (a note: moving and resetting need the network), confirm-reset. Web twin:
/// `web/src/shopping/StoreDetail.tsx`.
public struct StoreDetailView: View {
    @Bindable private var model: StoreDetailModel
    private let name: String
    private let isOnline: Bool

    public init(model: StoreDetailModel, name: String, isOnline: Bool) {
        self.model = model
        self.name = name
        self.isOnline = isOnline
    }

    public var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — moving stops and resetting need a connection")
                    .padding(.horizontal, Tokens.screenPadding)
                    .accessibilityIdentifier("storeDetail.offline")
            }
            if model.writeFailed {
                Text(isOnline ? "Could not save the change. Try again." : "You're offline. Try again when you're back online.")
                    .font(.subheadline)
                    .foregroundStyle(Tokens.danger)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, Tokens.screenPadding)
                    .accessibilityIdentifier("storeDetail.error")
            }
            if model.loaded {
                if model.rows.isEmpty { emptyState } else { populated }
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle(name)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Reset learning", role: .destructive) { model.confirmingReset = true }
                    .disabled(model.rows.isEmpty)
                    .accessibilityIdentifier("storeDetail.reset")
            }
        }
        .confirmationDialog("Forget the learned order for \(name)?", isPresented: $model.confirmingReset, titleVisibility: .visible) {
            Button("Reset learning", role: .destructive) { Task { await model.resetLearning() } }
                .accessibilityIdentifier("storeDetail.reset.confirm")
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Lists for this store go back to oldest first until it is learned again.")
        }
        .task { await model.start() }
        .accessibilityIdentifier("storeDetail.screen")
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Text("Nothing learned yet")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("Check items off at this store and the order you walk it is learned here.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("storeDetail.empty")
    }

    private var populated: some View {
        List {
            ForEach(Array(model.rows.enumerated()), id: \.element.id) { index, row in
                HStack {
                    Text(row.name).foregroundStyle(Tokens.text)
                    Spacer()
                    Text("\(index + 1)").font(.footnote).foregroundStyle(Tokens.text2)
                }
                .frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget, alignment: .leading)
                .accessibilityElement(children: .combine)
                // Only the moves that exist: the first stop cannot go up, the last cannot go down.
                .accessibilityActions {
                    if index > 0 { Button("Move up") { Task { await model.move(from: index, to: index - 1) } } }
                    if index + 1 < model.rows.count { Button("Move down") { Task { await model.move(from: index, to: index + 1) } } }
                }
                .accessibilityIdentifier("storeDetail.row")
            }
            .onMove { source, destination in
                guard let from = source.first else { return }
                // SwiftUI's destination is an insertion point before the row at that index.
                let to = destination > from ? destination - 1 : destination
                Task { await model.move(from: from, to: to) }
            }
        }
        .environment(\.editMode, .constant(.active))
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
    }
}

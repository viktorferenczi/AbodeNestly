import SwiftUI
import Sync
import UI

/// DESIGN D1, location part only (PANT-01). The Pantry tab root: a gear to Pantry settings (D4), the location
/// segment (All, then the locations) and, until PANT-02 adds items, the `empty` state. The selection is held in
/// `@SceneStorage`, so it survives a relaunch; an id that names no live location falls back to All. Items, the
/// summary chips, search and quick add arrive with PANT-02, -05 and -06.
public struct PantryOverviewView: View {
    @Bindable private var model: PantrySettingsModel
    private let isOnline: Bool
    private let onOpenSettings: () -> Void
    @SceneStorage("pantry.location") private var stored = ""

    public init(model: PantrySettingsModel, isOnline: Bool, onOpenSettings: @escaping () -> Void) {
        self.model = model
        self.isOnline = isOnline
        self.onOpenSettings = onOpenSettings
    }

    public var body: some View {
        PantryOverviewContent(
            model: model, isOnline: isOnline, selected: Locations.selection(stored, in: model.rows),
            onSelect: { stored = $0?.uuidString ?? "" }, onOpenSettings: onOpenSettings
        )
    }
}

/// The overview without its scene storage, so a component test can set the selection directly.
struct PantryOverviewContent: View {
    @Bindable var model: PantrySettingsModel
    let isOnline: Bool
    let selected: UUID?
    let onSelect: (UUID?) -> Void
    let onOpenSettings: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if model.loaded {
                segments
                emptyState
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("Pantry")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button(action: onOpenSettings) { Image(systemName: "gearshape") }
                    .accessibilityLabel("Pantry settings")
                    .accessibilityIdentifier("pantry.settings")
            }
        }
        .task { await model.start() }
        .accessibilityIdentifier("pantry.screen")
    }

    /// A scrolling row of capsule buttons rather than a segmented `Picker`: a household can add any number of places,
    /// and a segmented control truncates their names past about four.
    private var segments: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                segment(nil, name: "All")
                ForEach(model.rows) { row in segment(row.id, name: row.name) }
            }
            .padding(.horizontal, Tokens.screenPadding)
            .padding(.vertical, 8)
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Location")
        .accessibilityIdentifier("pantry.segments")
    }

    private func segment(_ id: UUID?, name: String) -> some View {
        let isSelected = selected == id
        return Button { onSelect(id) } label: {
            Text(name)
                .font(.subheadline.weight(isSelected ? .semibold : .regular))
                .foregroundStyle(isSelected ? Tokens.accent : Tokens.text)
                .padding(.horizontal, 16)
                .frame(minWidth: Tokens.minTouchTarget, minHeight: Tokens.minTouchTarget)
                .background(isSelected ? Tokens.accentBg : Tokens.surface2, in: Capsule())
                .overlay(Capsule().stroke(isSelected ? Tokens.accent : Tokens.line, lineWidth: 1))
        }
        .accessibilityValue(isSelected ? "Selected" : "")
        .accessibilityIdentifier("pantry.segment")
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Text("Add what's in your fridge")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("Keep track of what you have at home, and what is about to run out.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("pantry.empty")
    }
}

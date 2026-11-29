import SwiftUI
import Sync
import UI

/// DESIGN D1, locations and items (PANT-01, PANT-02). The Pantry tab root: "+" (Add item) and a gear to Pantry
/// settings (D4), the location segment (All, then the locations) and the items grouped by place, or the `empty` and
/// `filtered-empty` states. The selection is held in `@SceneStorage`, so it survives a relaunch; an id that names no
/// live location falls back to All. The summary chips, search and quick add arrive with PANT-05 and -06.
public struct PantryOverviewView: View {
    @Bindable private var model: PantryItemsModel
    private let isOnline: Bool
    private let shoppingOn: Bool
    private let onOpenSettings: () -> Void
    @SceneStorage("pantry.location") private var stored = ""

    /// `shoppingOn` is the household's shopping module flag: with it off the item sheet hides the auto-add switch.
    public init(model: PantryItemsModel, isOnline: Bool, shoppingOn: Bool, onOpenSettings: @escaping () -> Void) {
        self.model = model
        self.isOnline = isOnline
        self.shoppingOn = shoppingOn
        self.onOpenSettings = onOpenSettings
    }

    public var body: some View {
        PantryOverviewContent(
            model: model, isOnline: isOnline, selected: Locations.selection(stored, in: model.locationRows),
            onSelect: { stored = $0?.uuidString ?? "" }, onOpenSettings: onOpenSettings, shoppingOn: shoppingOn
        )
    }
}

/// The overview without its scene storage, so a component test can set the selection directly.
struct PantryOverviewContent: View {
    @Bindable var model: PantryItemsModel
    let isOnline: Bool
    let selected: UUID?
    let onSelect: (UUID?) -> Void
    let onOpenSettings: () -> Void
    /// Last, with a default, so a test that does not care leaves it off.
    var shoppingOn = false

    var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if model.isReady {
                segments
                if model.visible.isEmpty {
                    emptyState
                } else if groups.allSatisfy({ $0.items.isEmpty }) {
                    filteredEmptyState
                } else {
                    itemList
                }
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("Pantry")
        .navigationBarTitleDisplayMode(.inline)
        .overlay(alignment: .bottom) {
            VStack(spacing: 8) {
                ForEach(model.toasts) { delete in
                    UndoToast(message: delete.message) { model.undo(delete.id) }
                }
            }
        }
        .sheet(item: $model.sheet) { state in
            switch state {
            case .new(let locationId):
                PantryItemSheet(
                    item: nil, locations: model.locationRows, defaultLocationId: locationId, today: model.today, shoppingOn: shoppingOn,
                    onSave: { fields in
                        guard await model.create(fields) else { return false }
                        model.closeSheet()
                        return true
                    },
                    onClose: { model.closeSheet() }
                )
            case .edit(let snapshot):
                PantryItemSheet(
                    item: snapshot, locations: model.locationRows, defaultLocationId: nil, today: model.today, shoppingOn: shoppingOn,
                    onSave: { fields in
                        guard await model.save(snapshot, fields) else { return false }
                        model.closeSheet()
                        return true
                    },
                    onDelete: { model.delete(snapshot) },
                    onClose: { model.closeSheet() }
                )
            }
        }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { model.openNew(selected: selected) } label: { Image(systemName: "plus") }
                    .accessibilityLabel("Add item")
                    .accessibilityIdentifier("pantry.add")
            }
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
                ForEach(model.locationRows) { row in segment(row.id, name: row.name) }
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

    private var groups: [ItemGroup] { model.groups(selected: selected) }

    /// DESIGN D1 `populated`: a section per place under All, or just the selected place's rows.
    private var itemList: some View {
        List {
            ForEach(groups, id: \.key) { group in
                Section {
                    ForEach(group.items) { item in row(item) }
                } header: {
                    if selected == nil { Text(group.name) }
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .accessibilityIdentifier("pantry.list")
    }

    private func row(_ item: PantryItemRow) -> some View {
        let today = model.today
        let state = PantryItems.expiryState(item.expiresAt, today: today)
        return Button { model.open(item) } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.name).foregroundStyle(Tokens.text)
                    if let caption = PantryItems.expiryCaption(item.expiresAt, today: today) {
                        // Words as well as colour (DESIGN Part G).
                        Text(caption)
                            .font(.footnote)
                            .foregroundStyle(state == .expired ? Tokens.danger : state == .soon ? Tokens.warn : Tokens.text2)
                            .accessibilityIdentifier("pantry.row.expiry")
                    }
                }
                Spacer()
                Text(PantryItems.quantityLabel(item.quantity, unit: item.unit))
                    .foregroundStyle(Tokens.text2)
                    .accessibilityIdentifier("pantry.row.quantity")
            }
            .frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget, alignment: .leading)
            .contentShape(Rectangle())
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            Button("Delete", role: .destructive) { model.delete(item) }
                .accessibilityIdentifier("pantry.row.delete")
        }
        .accessibilityAction(named: "Delete") { model.delete(item) }
        .accessibilityIdentifier("pantry.row")
    }

    private var filteredEmptyState: some View {
        VStack(spacing: 12) {
            Text(PantryItems.filteredEmptyTitle(place: model.locationRows.first { $0.id == selected }?.name))
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("Add an item here, or pick another place.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("pantry.filteredEmpty")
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

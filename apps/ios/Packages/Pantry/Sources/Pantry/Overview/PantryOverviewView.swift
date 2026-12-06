import SwiftUI
import Sync
import UI

/// DESIGN D1, locations and items (PANT-01, PANT-02). The Pantry tab root: "+" (Add item) and a gear to Pantry
/// settings (D4), the location segment (All, then the locations) and the items grouped by place, or the `empty` and
/// `filtered-empty` states. The selection is held in `@SceneStorage`, so it survives a relaunch; an id that names no
/// live location falls back to All. An "Eat soon" button opens D3 (PANT-05). A native search field filters by name (PANT-06);
/// its text is held in `@SceneStorage` too. The summary chips and quick add arrive later.
public struct PantryOverviewView: View {
    @Bindable private var model: PantryItemsModel
    private let isOnline: Bool
    private let shoppingOn: Bool
    private let onOpenSettings: () -> Void
    private let onOpenEatSoon: () -> Void
    private let onOpenUsage: () -> Void
    private let onOpenRecipes: () -> Void
    private let makeScanner: (@MainActor (_ selected: UUID?) -> BarcodeScannerModel)?
    private let photo: ((PantryItemRow) -> AnyView)?
    @SceneStorage("pantry.location") private var stored = ""
    @SceneStorage("pantry.query") private var storedQuery = ""

    /// `shoppingOn` is the household's shopping module flag: with it off the item sheet hides the auto-add switch.
    public init(
        model: PantryItemsModel, isOnline: Bool, shoppingOn: Bool, onOpenSettings: @escaping () -> Void,
        onOpenEatSoon: @escaping () -> Void, makeScanner: (@MainActor (_ selected: UUID?) -> BarcodeScannerModel)? = nil,
        photo: ((PantryItemRow) -> AnyView)? = nil, onOpenUsage: @escaping () -> Void = {},
        onOpenRecipes: @escaping () -> Void = {}
    ) {
        self.model = model
        self.photo = photo
        self.makeScanner = makeScanner
        self.onOpenEatSoon = onOpenEatSoon
        self.onOpenUsage = onOpenUsage
        self.onOpenRecipes = onOpenRecipes
        self.isOnline = isOnline
        self.shoppingOn = shoppingOn
        self.onOpenSettings = onOpenSettings
    }

    public var body: some View {
        PantryOverviewContent(
            model: model, isOnline: isOnline, selected: Locations.selection(stored, in: model.locationRows),
            onSelect: { stored = $0?.uuidString ?? "" }, onOpenSettings: onOpenSettings, shoppingOn: shoppingOn,
            onOpenEatSoon: onOpenEatSoon, makeScanner: makeScanner, photo: photo,
            onOpenUsage: onOpenUsage, onOpenRecipes: onOpenRecipes
        )
        .onAppear { if model.searchText.isEmpty { model.searchText = storedQuery } }
        .onChange(of: model.searchText) { _, text in storedQuery = text }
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
    /// Also last and defaulted, for the same reason (DESIGN D3, PANT-05).
    var onOpenEatSoon: () -> Void = {}
    /// PANT-09: shows the "Scan barcode" button (DESIGN C7); without it there is none. It gets the selected place.
    var makeScanner: (@MainActor (_ selected: UUID?) -> BarcodeScannerModel)?
    /// PANT-10: the CORE-11 photo control the app supplies for the item sheet; without it the sheet has no photo area.
    var photo: ((PantryItemRow) -> AnyView)?
    /// Opens D5 (PANT-11); last and defaulted like `onOpenEatSoon`.
    var onOpenUsage: () -> Void = {}
    /// Opens D6 (PANT-12); last and defaulted like `onOpenUsage`.
    var onOpenRecipes: () -> Void = {}
    @State var scanner: BarcodeScannerModel? = nil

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
        .modifier(PantrySearch(text: $model.searchText, enabled: model.showsSearch))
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
                    item: nil, locations: model.locationRows, categories: model.categories, conversions: model.conversions, defaultLocationId: locationId,
                    today: model.today, shoppingOn: shoppingOn, photo: photo,
                    onSave: { fields in
                        guard await model.create(fields) else { return false }
                        model.closeSheet()
                        return true
                    },
                    onClose: { model.closeSheet() }
                )
            case .edit(let snapshot):
                PantryItemSheet(
                    item: snapshot, locations: model.locationRows, categories: model.categories, conversions: model.conversions, defaultLocationId: nil,
                    today: model.today, shoppingOn: shoppingOn,
                    history: model.historyModel(for: snapshot), photo: photo,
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
        .fullScreenCover(isPresented: Binding(get: { scanner != nil }, set: { if !$0 { scanner = nil } })) {
            if let scanner {
                BarcodeScannerView(model: scanner, onClose: { self.scanner = nil })
            }
        }
        .toolbar {
            // The condition sits inside the item (not around it) so a component test can see through it.
            ToolbarItem(placement: .topBarTrailing) {
                if let makeScanner {
                    Button { scanner = makeScanner(selected) } label: { Image(systemName: "barcode.viewfinder") }
                        .accessibilityLabel("Scan barcode")
                        .accessibilityIdentifier("pantry.scan")
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button { model.openNew(selected: selected) } label: { Image(systemName: "plus") }
                    .accessibilityLabel("Add item")
                    .accessibilityIdentifier("pantry.add")
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button(action: onOpenEatSoon) { Image(systemName: "clock.badge.exclamationmark") }
                    .accessibilityLabel("Eat soon")
                    .accessibilityIdentifier("pantry.eatsoon")
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button(action: onOpenRecipes) { Image(systemName: "fork.knife") }
                    .accessibilityLabel("Recipes")
                    .accessibilityIdentifier("pantry.recipes")
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button(action: onOpenUsage) { Image(systemName: "chart.bar") }
                    .accessibilityLabel("Usage")
                    .accessibilityIdentifier("pantry.usage")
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
        let open = model.adjusting == item.id
        return Group {
            if open {
                // No wrapping button while the stepper is open: its buttons are the only targets, so a tap on one cannot
                // also open D2.
                rowContent(item, open: true)
                    .accessibilityAdjustableAction { direction in
                        switch direction {
                        case .increment: Task { await model.addOne(item) }
                        case .decrement: Task { await model.consumeOne(item) }
                        @unknown default: break
                        }
                    }
            } else {
                Button { model.open(item) } label: { rowContent(item, open: false) }
            }
        }
        .swipeActions(edge: .leading, allowsFullSwipe: false) {
            Button("Adjust") { model.toggleAdjust(item.id) }
                .tint(Tokens.pantry)
                .accessibilityIdentifier("pantry.row.adjust")
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            Button("Delete", role: .destructive) { model.delete(item) }
                .accessibilityIdentifier("pantry.row.delete")
        }
        .accessibilityAction(named: "Adjust quantity") { model.toggleAdjust(item.id) }
        .accessibilityAction(named: "Delete") { model.delete(item) }
        .accessibilityIdentifier("pantry.row")
    }

    private func rowContent(_ item: PantryItemRow, open: Bool) -> some View {
        let today = model.today
        let state = PantryItems.expiryState(item.expiresAt, today: today)
        return HStack(spacing: 12) {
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
            if open {
                stepper(item)
            } else {
                Text(PantryItems.quantityLabel(max(0, item.quantity), unit: item.unit))
                    .foregroundStyle(Tokens.text2)
                    .accessibilityIdentifier("pantry.row.quantity")
            }
        }
        .frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget, alignment: .leading)
        .contentShape(Rectangle())
    }

    /// DESIGN D1 row stepper: a compact − quantity + in place of the quantity. Borderless, so a tap on a button does not
    /// also open D2 through the row's own button; each at least 44 pt. Minus is off at 0 or less, and a quantity below 0
    /// from the server shows as 0.
    private func stepper(_ item: PantryItemRow) -> some View {
        HStack(spacing: 4) {
            Button { Task { await model.consumeOne(item) } } label: {
                Image(systemName: "minus").frame(width: Tokens.minTouchTarget, height: Tokens.minTouchTarget)
            }
            .buttonStyle(.borderless)
            .disabled(item.quantity <= 0)
            .accessibilityLabel("Use one \(item.name)")
            .accessibilityIdentifier("pantry.row.minus")
            Text(PantryItems.quantityLabel(max(0, item.quantity), unit: item.unit))
                .foregroundStyle(Tokens.text)
                .monospacedDigit()
                .accessibilityLabel(PantryItems.quantityLabel(max(0, item.quantity), unit: item.unit))
                .accessibilityIdentifier("pantry.row.quantity")
            Button { Task { await model.addOne(item) } } label: {
                Image(systemName: "plus").frame(width: Tokens.minTouchTarget, height: Tokens.minTouchTarget)
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("Add one \(item.name)")
            .accessibilityIdentifier("pantry.row.plus")
        }
    }

    private var filteredEmptyState: some View {
        let searching = !model.query.isEmpty
        return VStack(spacing: 12) {
            Text(
                searching
                    ? PantryItems.noMatchTitle(query: model.query)
                    : PantryItems.filteredEmptyTitle(place: model.locationRows.first { $0.id == selected }?.name)
            )
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text(searching ? "Try another name or place." : "Add an item here, or pick another place.")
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

/// The native search field (DESIGN D1, PANT-06), applied only while the household has items.
private struct PantrySearch: ViewModifier {
    @Binding var text: String
    let enabled: Bool

    func body(content: Content) -> some View {
        if enabled {
            content.searchable(text: $text, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search pantry")
        } else {
            content
        }
    }
}

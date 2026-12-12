import SwiftUI
import Sync
import UI

/// DESIGN E8. Assets grouped by room with a warranty caption (warn within 30 days); "+" adds one. Fully offline: it only
/// reads and writes the local database. "Scan QR" is MAINT-14.
public struct AssetsView: View {
    @Bindable private var model: AssetsModel
    private let isOnline: Bool
    private let onOpen: (UUID) -> Void
    @State private var creating = false

    public init(model: AssetsModel, isOnline: Bool, onOpen: @escaping (UUID) -> Void) {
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
                if model.assets.isEmpty { emptyState } else { list }
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("Assets")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { creating = true } label: { Image(systemName: "plus") }
                    .accessibilityLabel("New asset")
                    .accessibilityIdentifier("assets.new")
            }
        }
        .sheet(isPresented: $creating) {
            NavigationStack {
                AssetFormView(houses: model.houses) { form in
                    let saved = await model.save(id: nil, form: form)
                    if saved { creating = false }
                    return saved
                }
                .navigationTitle("New asset")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { creating = false }.accessibilityIdentifier("asset.sheet.cancel")
                    }
                }
            }
        }
        .task { await model.start() }
        .task { await model.startHouses() }
        .accessibilityIdentifier("assets.screen")
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Text("No assets yet")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("Add the boiler, the roof, the washing machine: anything with a warranty or a manual.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
            Button("Add your first asset") { creating = true }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("assets.first")
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("assets.empty")
    }

    private var list: some View {
        List {
            ForEach(model.groups) { group in
                Section(group.room) {
                    ForEach(group.rows) { row in
                        AssetRowView(row: row, warranty: model.warranty(row)) { onOpen(row.id) }
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .accessibilityIdentifier("assets.list")
    }
}

/// One E8 row: the kind icon, the name, kind and make, and the warranty caption in warn (expiring) or danger (ended).
struct AssetRowView: View {
    let row: AssetRow
    let warranty: WarrantyStatus
    let onTap: () -> Void

    var body: some View {
        Button(action: onTap) { content }
            .buttonStyle(.plain)
            .accessibilityIdentifier("assets.row")
    }

    private var content: some View {
        HStack(spacing: 12) {
            Image(systemName: Assets.icon(kind: row.kind))
                .foregroundStyle(Tokens.maintenance)
                .frame(width: 28)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(row.name).foregroundStyle(Tokens.text)
                if let subtitle = Assets.subtitle(row) {
                    Text(subtitle).font(.footnote).foregroundStyle(Tokens.text2)
                }
                if let caption = warranty.caption {
                    Text(caption)
                        .font(.footnote)
                        .foregroundStyle(WarrantyColor.of(warranty))
                        .accessibilityIdentifier(WarrantyColor.identifier(warranty))
                }
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget, alignment: .leading)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

/// The caption colour per state, and an identifier a component test can find it by.
enum WarrantyColor {
    static func of(_ status: WarrantyStatus) -> Color {
        switch status {
        case .none, .active: Tokens.text2
        case .expiring: Tokens.warn
        case .expired: Tokens.danger
        }
    }

    static func identifier(_ status: WarrantyStatus) -> String {
        switch status {
        case .none: "warranty.none"
        case .active: "warranty.active"
        case .expiring: "warranty.expiring"
        case .expired: "warranty.expired"
        }
    }
}

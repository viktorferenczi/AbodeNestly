import SwiftUI
import Sync
import UI

/// DESIGN D4, locations part (PANT-01). States: `defaults-only` (Fridge, Freezer, Pantry and a caption), `custom`,
/// offline (a note; the screen works the same). "+" opens the new-location sheet, a row tap opens it to rename. There
/// is no delete: items reference locations (PANT-02). Categories and conversions arrive with PANT-08 and PANT-13.
public struct PantrySettingsView: View {
    private enum SheetMode: Identifiable {
        case new
        case rename(LocationRow)

        var id: String {
            switch self {
            case .new: "new"
            case .rename(let row): row.id.uuidString
            }
        }
    }

    @Bindable private var model: PantrySettingsModel
    private let isOnline: Bool
    @State private var sheet: SheetMode?

    public init(model: PantrySettingsModel, isOnline: Bool) {
        self.model = model
        self.isOnline = isOnline
    }

    public var body: some View {
        VStack(spacing: 0) {
            if model.writeFailed {
                Text("Could not save the change. Try again.")
                    .font(.subheadline)
                    .foregroundStyle(Tokens.danger)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, Tokens.screenPadding)
                    .accessibilityIdentifier("pantrysettings.error")
            }
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if model.loaded { locations } else { Spacer() }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("Pantry settings")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { sheet = .new } label: { Image(systemName: "plus") }
                    .accessibilityLabel("Add location")
                    .accessibilityIdentifier("pantrysettings.add")
            }
        }
        .sheet(item: $sheet) { sheet in
            switch sheet {
            case .new:
                LocationSheet(locations: model.rows) { name, kind in
                    guard await model.create(name: name, kind: kind) != nil else { return false }
                    self.sheet = nil
                    return true
                } onClose: {
                    self.sheet = nil
                }
            case .rename(let row):
                LocationSheet(locations: model.rows, editing: row) { name, _ in
                    guard await model.rename(id: row.id, name: name) else { return false }
                    self.sheet = nil
                    return true
                } onClose: {
                    self.sheet = nil
                }
            }
        }
        .task { await model.start() }
        .accessibilityIdentifier("pantrysettings.screen")
    }

    private var locations: some View {
        List {
            Section {
                ForEach(model.rows) { row in
                    Button { sheet = .rename(row) } label: {
                        HStack(spacing: 12) {
                            Image(systemName: Locations.symbol(row.kind))
                                .foregroundStyle(Tokens.accent)
                                .frame(width: 28)
                                .accessibilityLabel(Locations.label(row.kind))
                            VStack(alignment: .leading, spacing: 2) {
                                Text(row.name).foregroundStyle(Tokens.text)
                                if let count = Locations.itemsLabel(row.items) {
                                    Text(count)
                                        .font(.footnote)
                                        .foregroundStyle(Tokens.text2)
                                        .accessibilityIdentifier("pantrysettings.row.items")
                                }
                            }
                            Spacer()
                        }
                        .frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget, alignment: .leading)
                        .contentShape(Rectangle())
                    }
                    .accessibilityIdentifier("pantrysettings.row")
                }
            } header: {
                Text("Locations")
            } footer: {
                if model.isDefaultsOnly {
                    Text("Add a place like the garage shelf or the wine fridge.")
                        .accessibilityIdentifier("pantrysettings.caption")
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
    }
}

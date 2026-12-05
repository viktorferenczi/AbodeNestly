import SwiftUI
import Sync
import UI

/// DESIGN D4, locations (PANT-01) and categories (PANT-08). States: `defaults-only` (Fridge, Freezer, Pantry and a
/// caption; the ten seeded categories and their own caption), `custom`, offline (a note; the screen works the same).
/// "+" opens the new-location sheet, a row tap opens it to rename. There is no location delete: items reference
/// locations (PANT-02). The Categories section's "+" and a category row tap open `CategorySheet`, which can also
/// delete; it closes when a pull deletes the category being edited. Unit conversions (PANT-13) follow: a row tap or "+" opens `UnitSheet`; there is no delete.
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

    private enum CategorySheetMode: Identifiable {
        case new
        case edit(CategoryRow)

        var id: String {
            switch self {
            case .new: "new"
            case .edit(let row): row.id.uuidString
            }
        }
    }

    private enum UnitSheetMode: Identifiable {
        case new
        case edit(UnitConversionRow)

        var id: String {
            switch self {
            case .new: "new"
            case .edit(let row): "\(row.fromUnit)\u{0}\(row.toUnit)"
            }
        }
    }

    @Bindable private var model: PantrySettingsModel
    private let isOnline: Bool
    @State private var sheet: SheetMode?
    @State private var categorySheet: CategorySheetMode?
    @State private var unitSheet: UnitSheetMode?

    public init(model: PantrySettingsModel, isOnline: Bool) {
        self.model = model
        self.isOnline = isOnline
    }

    public var body: some View {
        VStack(spacing: 0) {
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
                                .accessibilityHidden(Locations.kindIsRedundant(row))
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
            categories
            conversions
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .sheet(item: $categorySheet) { mode in
            switch mode {
            case .new:
                CategorySheet(categories: model.storedCategories) { name, days in
                    guard await model.createCategory(name: name, shelfDays: days) != nil else { return false }
                    categorySheet = nil
                    return true
                } onClose: {
                    categorySheet = nil
                }
            case .edit(let row):
                CategorySheet(
                    categories: model.storedCategories, editing: row,
                    onSave: { name, days in
                        guard await model.updateCategory(id: row.id, name: name, shelfDays: days) else { return false }
                        categorySheet = nil
                        return true
                    },
                    onDelete: {
                        guard await model.deleteCategory(id: row.id) else { return false }
                        categorySheet = nil
                        return true
                    },
                    onClose: { categorySheet = nil }
                )
            }
        }
        .sheet(item: $unitSheet) { mode in
            switch mode {
            case .new:
                UnitSheet(isOnline: isOnline) { from, to, factor in
                    guard await model.saveConversion(from: from, to: to, factor: factor) else { return false }
                    unitSheet = nil
                    return true
                } onClose: {
                    unitSheet = nil
                }
            case .edit(let row):
                UnitSheet(editing: row, isOnline: isOnline) { from, to, factor in
                    guard await model.saveConversion(from: from, to: to, factor: factor) else { return false }
                    unitSheet = nil
                    return true
                } onClose: {
                    unitSheet = nil
                }
            }
        }
        // The category was deleted elsewhere (a pull) while its sheet was open: drop the sheet so Save cannot patch a dead row.
        .onChange(of: model.storedCategories) { _, rows in
            if case .edit(let row)? = categorySheet, !rows.contains(where: { $0.id == row.id && !$0.isDeleted }) {
                categorySheet = nil
            }
        }
    }

    private var categories: some View {
        Section {
            ForEach(model.categoryRows) { row in
                Button { categorySheet = .edit(row) } label: {
                    HStack {
                        Text(row.name).foregroundStyle(Tokens.text)
                        Spacer()
                        Text(Categories.shelfLabel(row.defaultShelfDays))
                            .font(.footnote)
                            .foregroundStyle(Tokens.text2)
                            .accessibilityIdentifier("pantrysettings.category.shelf")
                    }
                    .frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .accessibilityIdentifier("pantrysettings.category")
            }
        } header: {
            HStack {
                Text("Categories")
                Spacer()
                Button { categorySheet = .new } label: {
                    Image(systemName: "plus")
                        .frame(minWidth: Tokens.minTouchTarget, minHeight: Tokens.minTouchTarget)
                }
                .accessibilityLabel("Add category")
                .accessibilityIdentifier("pantrysettings.addCategory")
            }
        } footer: {
            if model.categoriesDefaultsOnly {
                Text(Categories.defaultsCaption)
                    .accessibilityIdentifier("pantrysettings.categoriesCaption")
            }
        }
    }

    private var conversions: some View {
        Section {
            ForEach(model.conversionRows, id: \.self) { row in
                Button { unitSheet = .edit(row) } label: {
                    HStack {
                        Text(Units.label(row)).foregroundStyle(Tokens.text)
                        Spacer()
                    }
                    .frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .accessibilityIdentifier("pantrysettings.conversion")
            }
        } header: {
            HStack {
                Text("Unit conversions")
                Spacer()
                Button { unitSheet = .new } label: {
                    Image(systemName: "plus")
                        .frame(minWidth: Tokens.minTouchTarget, minHeight: Tokens.minTouchTarget)
                }
                .accessibilityLabel("Add conversion")
                .accessibilityIdentifier("pantrysettings.addConversion")
            }
        } footer: {
            if model.conversionsDefaultsOnly {
                Text(Units.defaultsCaption)
                    .accessibilityIdentifier("pantrysettings.conversionsCaption")
            }
        }
    }
}

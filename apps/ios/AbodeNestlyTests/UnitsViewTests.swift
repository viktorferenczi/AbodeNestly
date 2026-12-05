import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

private let today = "2027-01-15"

@MainActor
private func settings(_ h: LocationsHarness) throws -> InspectableView<ViewType.ClassifiedView> {
    try PantrySettingsView(model: h.model, isOnline: true).inspect()
}

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

@MainActor
private func itemSheet(_ conversions: [UnitConversionRow], item: PantryItemRow, draft: PantryItemSheet.Draft) -> PantryItemSheet {
    PantryItemSheet(
        item: item, locations: [], conversions: conversions, locale: Locale(identifier: "en_US"), defaultLocationId: nil, today: today, draft: draft,
        onSave: { _ in true }, onClose: {}
    )
}

@MainActor
@Suite("PANT-13 unit conversions view", .serialized)
struct UnitsViewTests {
    @Test("PANT-13: D4 with no conversion shows the heading, the Add conversion button and the caption")
    func defaultsOnly() async throws {
        let h = try await LocationsHarness()
        _ = try settings(h).find(text: "Unit conversions")
        _ = try settings(h).find(text: "Add a conversion like 1 kg = 1000 g to see amounts in another unit.")
        let add = try settings(h).find(viewWithAccessibilityIdentifier: "pantrysettings.addConversion")
        #expect(try add.accessibilityLabel().string() == "Add conversion")
    }

    @Test("PANT-13: D4 lists conversions by from-unit and drops the caption once one exists")
    func listed() async throws {
        let h = try await LocationsHarness()
        try await h.db.putUnitConversion(householdId: h.household, UnitConversionRow(fromUnit: "oz", toUnit: "g", factor: 28.35))
        try await h.db.putUnitConversion(householdId: h.household, UnitConversionRow(fromUnit: "kg", toUnit: "g", factor: 1000))
        await h.settle { h.model.conversionRows.count == 2 }
        let view = try settings(h)
        let labels = try view.findAll(ViewType.Button.self) { try $0.accessibilityIdentifier() == "pantrysettings.conversion" }
            .map { try $0.labelView().find(ViewType.Text.self).string() }
        #expect(labels == ["1 kg = 1000 g", "1 oz = 28.35 g"])
        #expect(!has(view, "pantrysettings.conversionsCaption"))
    }

    @Test("PANT-13: the sheet saves once both units differ and the factor is above 0, and Save is off offline")
    func sheetSave() throws {
        let draft = UnitSheet.Draft()
        let sheet = UnitSheet(isOnline: true, draft: draft, onSave: { _, _, _ in true }, onClose: {})
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "unitsheet.save").button().isDisabled())
        draft.from = "kg"
        draft.to = "g"
        draft.factor = "1000"
        #expect(try !sheet.inspect().find(viewWithAccessibilityIdentifier: "unitsheet.save").button().isDisabled())
        draft.to = "KG"
        _ = try sheet.inspect().find(text: "Choose two different units")
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "unitsheet.save").button().isDisabled())
        draft.to = "g"
        draft.factor = "0"
        draft.dirty = true
        _ = try sheet.inspect().find(text: "Enter a number above 0")

        let offline = UnitSheet(isOnline: false, draft: draft, onSave: { _, _, _ in true }, onClose: {})
        draft.factor = "1000"
        _ = try offline.inspect().find(text: "Needs a connection to add a conversion")
        #expect(try offline.inspect().find(viewWithAccessibilityIdentifier: "unitsheet.save").button().isDisabled())
    }

    @Test("PANT-13: a row tap opens the sheet with the units fixed and the factor filled in")
    func sheetEditing() throws {
        let row = UnitConversionRow(fromUnit: "kg", toUnit: "g", factor: 1000)
        let draft = UnitSheet.Draft(editing: row)
        #expect(draft.from == "kg" && draft.to == "g" && draft.factor == "1000")
        let sheet = UnitSheet(editing: row, isOnline: true, draft: draft, onSave: { _, _, _ in true }, onClose: {})
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "unitsheet.from").textField().isDisabled())
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "unitsheet.to").textField().isDisabled())
        #expect(try !sheet.inspect().find(viewWithAccessibilityIdentifier: "unitsheet.factor").textField().isDisabled())
    }

    @Test("PANT-13: AC3 D2 shows the converted figure beside the quantity, in either direction, and none without a match")
    func itemFigure() throws {
        let rows = [UnitConversionRow(fromUnit: "kg", toUnit: "g", factor: 1000)]
        let kg = PantryItemRow(id: UUID(), name: "Flour", quantity: 2, unit: "g", addedAt: today)
        let draft = PantryItemSheet.Draft(item: kg, defaultLocationId: nil, today: today, places: [])
        let sheet = itemSheet(rows, item: kg, draft: draft)
        let figures = try sheet.inspect().findAll(ViewType.Text.self) { try $0.accessibilityIdentifier() == "itemsheet.converted" }
            .map { try $0.string() }
        #expect(figures == ["= 0.002 kg"])
        // The unit as typed decides it.
        draft.unit = "kg"
        let typed = try sheet.inspect().findAll(ViewType.Text.self) { try $0.accessibilityIdentifier() == "itemsheet.converted" }
            .map { try $0.string() }
        #expect(typed == ["= 2,000 g"])
        draft.unit = "bunch"
        #expect(try sheet.inspect().findAll(ViewType.Text.self) { try $0.accessibilityIdentifier() == "itemsheet.converted" }.isEmpty)
    }
}

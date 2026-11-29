import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

@MainActor
private func settings(_ h: LocationsHarness, online: Bool = true) throws -> InspectableView<ViewType.ClassifiedView> {
    try PantrySettingsView(model: h.model, isOnline: online).inspect()
}

@MainActor
private func overview(
    _ h: LocationsHarness, selected: UUID? = nil, online: Bool = true, onSelect: @escaping (UUID?) -> Void = { _ in },
    opened: @escaping () -> Void = {}
) throws -> InspectableView<ViewType.ClassifiedView> {
    try PantryOverviewContent(model: h.items, isOnline: online, selected: selected, onSelect: onSelect, onOpenSettings: opened).inspect()
}

/// Collects what `onSelect` was called with; `nil` inside means All.
@MainActor
private final class Picked {
    var ids: [UUID?] = []
}

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

private actor SavedLocation {
    var name: String?
    var kind: LocationKind?
    func set(_ name: String, _ kind: LocationKind) {
        self.name = name
        self.kind = kind
    }
}

@MainActor
@Suite("PANT-01 locations view", .serialized)
struct LocationsViewTests {
    @Test("PANT-01: AC1 defaults only shows Fridge, Freezer and Pantry with the caption")
    func defaultsOnly() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        for name in ["Fridge", "Freezer", "Pantry"] { _ = try settings(h).find(text: name) }
        _ = try settings(h).find(text: "Add a place like the garage shelf or the wine fridge.")
        _ = try settings(h).find(text: "Locations")
        // No items yet, so no count caption.
        #expect(!has(try settings(h), "pantrysettings.row.items"))
    }

    @Test("PANT-01: AC2 an added location shows in the list without the caption and in the segment")
    func addShows() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        #expect(await h.model.create(name: "Garage shelf", kind: .other) != nil)
        await h.settle { h.model.rows.count == 4 }
        _ = try settings(h).find(text: "Garage shelf")
        #expect(!has(try settings(h), "pantrysettings.caption"))
        _ = try overview(h).find(viewWithAccessibilityIdentifier: "pantry.segments").find(text: "Garage shelf")
    }

    @Test("PANT-01: AC3 a rename shows on the list row and on the segment")
    func renameShows() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        let fridge = try #require(h.model.rows.first)
        #expect(await h.model.rename(id: fridge.id, name: "Big fridge"))
        await h.settle { h.model.rows.first?.name == "Big fridge" }
        _ = try settings(h).find(text: "Big fridge")
        _ = try overview(h).find(text: "Big fridge")
        #expect((try? overview(h).find(text: "Fridge")) == nil)
    }

    @Test("PANT-01: the segment lists All first, then defaults in kind order, and marks the selection")
    func segments() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        let freezer = try #require(h.model.rows.dropFirst().first)
        let view = try overview(h, selected: freezer.id)
        let labels = try view.findAll(ViewType.Button.self) { try $0.accessibilityIdentifier() == "pantry.segment" }
            .map { try $0.labelView().text().string() }
        #expect(labels == ["All", "Fridge", "Freezer", "Pantry"])

        // Only the selected segment says so to VoiceOver.
        let buttons = try view.findAll(ViewType.Button.self) { try $0.accessibilityIdentifier() == "pantry.segment" }
        let values = try buttons.map { try $0.accessibilityValue().string() }
        #expect(values == ["", "", "Selected", ""])

        // Tapping a segment reports its id, and All reports nil.
        let picked = Picked()
        let tappable = try overview(h, onSelect: { picked.ids.append($0) })
            .findAll(ViewType.Button.self) { try $0.accessibilityIdentifier() == "pantry.segment" }
        try tappable[2].tap()
        try tappable[0].tap()
        #expect(picked.ids == [freezer.id, nil])
    }

    @Test("PANT-01: until PANT-02 the Pantry body is the empty state and the gear opens settings")
    func overviewEmptyAndGear() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.loaded }
        var opened = 0
        let view = try overview(h, opened: { opened += 1 })
        _ = try view.find(text: "Add what's in your fridge")
        try view.find(viewWithAccessibilityIdentifier: "pantry.settings").button().tap()
        #expect(opened == 1)
    }

    @Test("PANT-01: offline the screens still work and say changes will sync")
    func offline() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        #expect(!has(try settings(h), "offline-banner"))
        #expect(has(try settings(h, online: false), "offline-banner"))
        #expect(!has(try overview(h), "offline-banner"))
        #expect(has(try overview(h, online: false), "offline-banner"))
    }

    @Test("PANT-01: the sheet blocks a duplicate with an inline message and disables Save")
    func sheetDuplicate() async throws {
        let rows = [LocationRow(id: UUID(), name: "Fridge", kind: .fridge)]
        let draft = LocationSheet.Draft()
        let sheet = LocationSheet(locations: rows, draft: draft) { _, _ in true } onClose: {}
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "locationsheet.save").button().isDisabled())
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "locationsheet.name").textField().setInput("fridge")
        // The message names the place that already exists, as it is stored.
        _ = try sheet.inspect().find(text: "You already have a location called Fridge")
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "locationsheet.save").button().isDisabled())
    }

    @Test("PANT-01: an empty name shows no message until typed or submitted, and Return shows Enter a name")
    func sheetEmpty() async throws {
        let draft = LocationSheet.Draft()
        let sheet = LocationSheet(locations: [], draft: draft) { _, _ in true } onClose: {}
        #expect(!has(try sheet.inspect(), "locationsheet.problem"))
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "locationsheet.name").callOnSubmit()
        _ = try sheet.inspect().find(text: "Enter a name")
        #expect(try sheet.inspect().find(viewWithAccessibilityIdentifier: "locationsheet.save").button().isDisabled())
    }

    @Test("PANT-01: Save sends the trimmed-in name with the chosen kind; the kind picker is only for a new place")
    func sheetSaves() async throws {
        let saved = SavedLocation()
        let draft = LocationSheet.Draft()
        draft.kind = .freezer
        let sheet = LocationSheet(locations: [], draft: draft) { name, kind in
            await saved.set(name, kind)
            return true
        } onClose: {}
        _ = try sheet.inspect().find(viewWithAccessibilityIdentifier: "locationsheet.kind")
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "locationsheet.name").textField().setInput("Garage shelf")
        try sheet.inspect().find(viewWithAccessibilityIdentifier: "locationsheet.save").button().tap()
        for _ in 0..<400 where await saved.name == nil { await Task.yield() }
        #expect(await saved.name == "Garage shelf")
        #expect(await saved.kind == .freezer)

        let existing = LocationRow(id: UUID(), name: "Fridge", kind: .fridge)
        let renaming = LocationSheet(locations: [existing], editing: existing) { _, _ in true } onClose: {}
        #expect(!has(try renaming.inspect(), "locationsheet.kind"))
        // Keeping its own name is not a duplicate.
        #expect(try renaming.inspect().find(viewWithAccessibilityIdentifier: "locationsheet.save").button().isDisabled() == false)
    }
}

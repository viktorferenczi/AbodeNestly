import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

@MainActor
private func overview(
    _ h: LocationsHarness, selected: UUID? = nil
) throws -> InspectableView<ViewType.ClassifiedView> {
    try PantryOverviewContent(model: h.items, isOnline: true, selected: selected, onSelect: { _ in }, onOpenSettings: {}).inspect()
}

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

@MainActor
private func names(_ view: InspectableView<ViewType.ClassifiedView>) -> [String] {
    view.findAll(ViewType.Section.self).flatMap { section in
        (try? section.findAll(ViewType.Text.self).compactMap { try? $0.string() }) ?? []
    }
}

/// PANT-06 on D1, through the model and the rendered rows (`.searchable` has no ViewInspector support, so the field is
/// covered by `showsSearch`). Beside `PantryItemViewTests` in `AbodeNestlyTests/`.
@MainActor
@Suite("PANT-06 filter view", .serialized)
struct PantryFilterViewTests {
    private func harness() async throws -> LocationsHarness {
        let h = try await LocationsHarness(searchDebounce: .milliseconds(30), seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        let fridge = h.model.rows[0], freezer = h.model.rows[1]
        #expect(await h.items.create(itemFields("Milk", location: fridge.id)))
        #expect(await h.items.create(itemFields("Peas", location: freezer.id)))
        #expect(await h.items.create(itemFields("Oat milk", location: freezer.id)))
        await h.settle { h.items.stored.count == 3 }
        return h
    }

    @Test("PANT-06: AC1 only the rows matching the query render, and groups with no match are left out")
    func matchingRows() async throws {
        let h = try await harness()
        h.items.searchText = "milk"
        await h.settle { h.items.query == "milk" }
        let view = try overview(h)
        let shown = names(view)
        #expect(shown.contains("Milk") && shown.contains("Oat milk") && !shown.contains("Peas"))
        let sections = view.findAll(ViewType.Section.self)
        #expect(sections.count == 2)
    }

    @Test("PANT-06: AC2 a place and a query together show only that place's matches")
    func placeAndQuery() async throws {
        let h = try await harness()
        h.items.searchText = "milk"
        await h.settle { h.items.query == "milk" }
        let freezer = h.model.rows[1]
        let shown = names(try overview(h, selected: freezer.id))
        #expect(shown.contains("Oat milk") && !shown.contains("Milk") && !shown.contains("Peas"))
    }

    @Test("PANT-06: AC3 a query that matches nothing shows No items match, with its hint")
    func filteredEmptyForQuery() async throws {
        let h = try await harness()
        h.items.searchText = "  zzz "
        await h.settle { h.items.query == "zzz" }
        let view = try overview(h)
        _ = try view.find(text: "No items match \"zzz\"")
        _ = try view.find(text: "Try another name or place.")
        #expect(has(view, "pantry.filteredEmpty") && !has(view, "pantry.empty") && !has(view, "pantry.list"))
    }

    @Test("PANT-06: AC3 a place with no items and no query keeps Nothing in <place> yet")
    func filteredEmptyForPlace() async throws {
        let h = try await harness()
        let pantry = h.model.rows[2]
        let view = try overview(h, selected: pantry.id)
        _ = try view.find(text: "Nothing in Pantry yet")
        _ = try view.find(text: "Add an item here, or pick another place.")
    }

    @Test("PANT-06: clearing the query brings every row back")
    func clearing() async throws {
        let h = try await harness()
        h.items.searchText = "zzz"
        await h.settle { h.items.query == "zzz" }
        h.items.searchText = ""
        let view = try overview(h)
        #expect(has(view, "pantry.list") && !has(view, "pantry.filteredEmpty"))
        #expect(view.findAll(ViewType.Section.self).count == 2)
    }

    @Test("PANT-06: the search field is hidden when the household has no items, and offered once it has some")
    func hiddenWhenEmpty() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        #expect(!h.items.showsSearch)
        _ = try overview(h).find(text: "Add what's in your fridge")
        #expect(await h.items.create(itemFields("Milk")))
        await h.settle { h.items.stored.count == 1 }
        #expect(h.items.showsSearch)
    }
}

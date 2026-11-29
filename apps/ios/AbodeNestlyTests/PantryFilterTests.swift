import Foundation
import Testing
@testable import Pantry
@testable import Sync

private func row(_ name: String, in place: UUID? = nil) -> PantryItemRow {
    PantryItemRow(id: UUID(), name: name, locationId: place, expiresAt: nil)
}

/// PANT-06 logic and the model's debounce. Web twin: `web/src/pantry/PantryFilter.test.ts`. Lives here, beside the other
/// pantry suites in `AbodeNestlyTests/`.
@Suite("PANT-06 filter logic")
struct PantryFilterLogicTests {
    private let items = [row("Milk"), row("Crème fraîche"), row("Peas"), row("Oat MILK")]

    @Test("PANT-06: AC1 matches a name as a substring, ignoring case")
    func caseInsensitive() {
        #expect(PantryItems.filter(items, query: "milk").map(\.name) == ["Milk", "Oat MILK"])
        #expect(PantryItems.filter(items, query: "PEA").map(\.name) == ["Peas"])
    }

    @Test("PANT-06: AC1 matches ignoring accents, in both directions")
    func accentInsensitive() {
        #expect(PantryItems.filter(items, query: "creme").map(\.name) == ["Crème fraîche"])
        #expect(PantryItems.filter([row("Creme")], query: "crème").count == 1)
    }

    @Test("PANT-06: AC1 trims the query, and an empty or blank query keeps every item")
    func trimAndEmpty() {
        #expect(PantryItems.filter(items, query: "  peas ").map(\.name) == ["Peas"])
        #expect(PantryItems.filter(items, query: "").count == 4)
        #expect(PantryItems.filter(items, query: "   ").count == 4)
    }

    @Test("PANT-06: AC3 a query that matches nothing returns nothing, and its title quotes the query")
    func noMatch() {
        #expect(PantryItems.filter(items, query: "zzz").isEmpty)
        #expect(PantryItems.noMatchTitle(query: "zzz") == "No items match \"zzz\"")
    }

    @Test("PANT-06: AC2 the location selection drops the other places")
    func locationFilter() {
        let fridge = LocationRow(id: UUID(), name: "Fridge", kind: .fridge)
        let freezer = LocationRow(id: UUID(), name: "Freezer", kind: .freezer)
        let all = [row("Milk", in: fridge.id), row("Peas", in: freezer.id)]
        let groups = PantryItems.rows(items: all, locations: [fridge, freezer], selected: fridge.id)
        #expect(groups.flatMap(\.items).map(\.name) == ["Milk"])
    }

    @Test("PANT-06: a query and a place combine; under All, groups with no match are left out")
    func combined() {
        let fridge = LocationRow(id: UUID(), name: "Fridge", kind: .fridge)
        let freezer = LocationRow(id: UUID(), name: "Freezer", kind: .freezer)
        let all = [row("Milk", in: fridge.id), row("Oat milk", in: freezer.id), row("Peas", in: freezer.id)]
        let matching = PantryItems.filter(all, query: "milk")
        let inFridge = PantryItems.rows(items: matching, locations: [fridge, freezer], selected: fridge.id)
        #expect(inFridge.flatMap(\.items).map(\.name) == ["Milk"])
        let underAll = PantryItems.rows(items: PantryItems.filter(all, query: "peas"), locations: [fridge, freezer], selected: nil)
        #expect(underAll.map(\.name) == ["Freezer"])
    }
}

@MainActor
@Suite("PANT-06 filter model", .serialized)
struct PantryFilterModelTests {
    @Test("PANT-06: AC1 the query changes only after the debounce, then the groups filter")
    func debounce() async throws {
        let h = try await LocationsHarness(searchDebounce: .milliseconds(60), seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Milk"))
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Peas"))
        })
        await h.settle { h.items.stored.count == 2 }
        h.items.searchText = "mil"
        #expect(h.items.query == "")
        #expect(h.items.groups(selected: nil).flatMap(\.items).count == 2)
        await h.settle { h.items.query == "mil" }
        #expect(h.items.groups(selected: nil).flatMap(\.items).map(\.name) == ["Milk"])
    }

    @Test("PANT-06: typing again restarts the debounce, and the query is the trimmed text")
    func restarts() async throws {
        let h = try await LocationsHarness(searchDebounce: .milliseconds(60))
        h.items.searchText = "pe"
        h.items.searchText = " peas "
        await h.settle { h.items.query == "peas" }
        #expect(h.items.query == "peas")
    }

    @Test("PANT-06: clearing the field applies at once")
    func clearing() async throws {
        let h = try await LocationsHarness(searchDebounce: .milliseconds(30))
        h.items.searchText = "milk"
        await h.settle { h.items.query == "milk" }
        h.items.searchText = ""
        #expect(h.items.query == "")
    }

    @Test("PANT-06: an open stepper stays open unless the filter hides its row")
    func stepper() async throws {
        let h = try await LocationsHarness(searchDebounce: .milliseconds(30), seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Milk"))
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Peas"))
        })
        await h.settle { h.items.stored.count == 2 }
        let milk = try #require(h.items.stored.first { $0.name == "Milk" })
        h.items.toggleAdjust(milk.id)
        h.items.searchText = "mil"
        await h.settle { h.items.query == "mil" }
        #expect(h.items.adjusting == milk.id)
        h.items.searchText = "peas"
        await h.settle { h.items.query == "peas" }
        #expect(h.items.adjusting == nil)
    }

    @Test("PANT-06: Eat soon is not filtered by the query")
    func eatSoonUnfiltered() async throws {
        let h = try await LocationsHarness(searchDebounce: .milliseconds(30))
        let soon = PantryItems.iso(try #require(PantryItems.date(h.items.today)))
        #expect(await h.items.create(itemFields("Milk", expires: soon)))
        await h.settle { h.items.stored.count == 1 }
        h.items.searchText = "zzz"
        await h.settle { h.items.query == "zzz" }
        #expect(h.items.eatSoon.flatMap(\.items).count == 1)
    }
}

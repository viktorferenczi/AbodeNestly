import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

private let today = "2027-01-15"

@MainActor
private func overview(
    _ h: LocationsHarness, selected: UUID? = nil, online: Bool = true
) throws -> InspectableView<ViewType.ClassifiedView> {
    try PantryOverviewContent(model: h.items, isOnline: online, selected: selected, onSelect: { _ in }, onOpenSettings: {}).inspect()
}

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

private actor Saved {
    var fields: [PantryItemFields] = []
    func add(_ value: PantryItemFields) { fields.append(value) }
}

private let defaults = [
    LocationRow(id: UUID(), name: "Fridge", kind: .fridge), LocationRow(id: UUID(), name: "Freezer", kind: .freezer),
    LocationRow(id: UUID(), name: "Pantry", kind: .pantry),
]

@MainActor
private func sheet(
    item: PantryItemRow? = nil, places: [LocationRow] = defaults, defaultLocation: UUID? = nil, draft: PantryItemSheet.Draft? = nil,
    saved: Saved = Saved(), result: Bool = true, onDelete: (() -> Void)? = nil
) -> PantryItemSheet {
    PantryItemSheet(
        item: item, locations: places, defaultLocationId: defaultLocation, today: today, draft: draft,
        onSave: { fields in
            await saved.add(fields)
            return result
        },
        onDelete: onDelete, onClose: {}
    )
}

/// A date `days` from the model's today, as the overview computes it.
@MainActor
private func relative(_ h: LocationsHarness, days: Int) throws -> String {
    let start = try #require(PantryItems.date(h.items.today))
    return PantryItems.iso(try #require(Calendar.current.date(byAdding: .day, value: days, to: start)))
}

@MainActor
@Suite("PANT-02 items view", .serialized)
struct PantryItemViewTests {
    @Test("PANT-02: AC1 an item added in Freezer shows under the Freezer section")
    func underFreezer() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        let freezer = try #require(h.model.rows.dropFirst().first)
        #expect(await h.items.create(itemFields("Peas", location: freezer.id)))
        await h.settle { h.items.stored.count == 1 }
        let sections = try overview(h).findAll(ViewType.Section.self)
        let section = try #require(sections.first { (try? $0.header().find(text: "Freezer")) != nil })
        _ = try section.find(text: "Peas")
        #expect(!sections.contains { (try? $0.header().find(text: "Fridge")) != nil })
        // The empty states are gone.
        let view = try overview(h)
        #expect(!has(view, "pantry.empty") && !has(view, "pantry.filteredEmpty"))
    }

    @Test("PANT-02: a selected place shows its rows without a heading")
    func selectedPlace() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        let freezer = try #require(h.model.rows.dropFirst().first)
        #expect(await h.items.create(itemFields("Peas", location: freezer.id)))
        #expect(await h.items.create(itemFields("Milk", location: h.model.rows[0].id)))
        await h.settle { h.items.stored.count == 2 }
        let view = try overview(h, selected: freezer.id)
        _ = try view.find(text: "Peas")
        #expect((try? view.find(text: "Milk")) == nil)
        for section in try view.findAll(ViewType.Section.self) { #expect((try? section.header().find(text: "Freezer")) == nil) }
    }

    @Test("PANT-02: AC2 the caption shows the expiry date in words: far, soon and expired")
    func captions() async throws {
        let cases: [(days: Int, expected: (String) -> Bool)] = [
            (30, { $0.hasPrefix("Expires ") && !$0.contains("soon") }),
            (3, { $0.hasPrefix("Expires ") && $0.hasSuffix("· soon") }),
            (-2, { $0.hasPrefix("Expired ") }),
        ]
        for (days, expected) in cases {
            let h = try await LocationsHarness()
            let when = try relative(h, days: days)
            #expect(await h.items.create(itemFields("Milk", added: today, expires: when)))
            await h.settle { h.items.stored.count == 1 }
            let caption = try overview(h).find(viewWithAccessibilityIdentifier: "pantry.row.expiry").text().string()
            #expect(expected(caption))
            #expect(caption == PantryItems.expiryCaption(when, today: h.items.today))
        }
    }

    @Test("PANT-02: a row with no expiry has no caption, and shows its quantity with the unit")
    func noCaption() async throws {
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Rice", quantity: 2, unit: "kg"))
        })
        await h.settle { h.items.stored.count == 1 }
        let view = try overview(h)
        #expect(!has(view, "pantry.row.expiry"))
        #expect(try view.find(viewWithAccessibilityIdentifier: "pantry.row.quantity").text().string() == "2 kg")
        // An item whose place is gone or unset trails under No location.
        let orphans = try #require(view.findAll(ViewType.Section.self).first { (try? $0.header().find(text: "No location")) != nil })
        _ = try orphans.find(text: "Rice")
    }

    @Test("PANT-02: empty says what the tab is for; an empty place says Nothing in it yet")
    func emptyStates() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        await h.settle { h.model.rows.count == 3 }
        _ = try overview(h).find(text: "Add what's in your fridge")
        let fridge = h.model.rows[0], freezer = h.model.rows[1]
        #expect(await h.items.create(itemFields("Milk", location: fridge.id)))
        await h.settle { h.items.stored.count == 1 }
        let view = try overview(h, selected: freezer.id)
        _ = try view.find(text: "Nothing in Freezer yet")
        #expect(has(view, "pantry.filteredEmpty") && !has(view, "pantry.empty"))
    }

    @Test("PANT-02: a delete hides the row and, with nothing left, shows the empty state again; Undo brings it back")
    func deleteHides() async throws {
        let h = try await LocationsHarness(seed: { db, _ in try await db.upsert(table: "pantry_item", row: pantryRow(name: "Milk")) })
        await h.settle { h.items.stored.count == 1 }
        #expect(has(try overview(h), "pantry.row"))
        h.items.delete(try #require(h.items.stored.first))
        #expect(!has(try overview(h), "pantry.row"))
        _ = try overview(h).find(text: "Add what's in your fridge")
        h.items.undo(try #require(h.items.pending.first).id)
        #expect(has(try overview(h), "pantry.row"))
    }

    @Test("PANT-02: tapping a row opens it for editing and Add item opens a new sheet in the selected place")
    func taps() async throws {
        let h = try await LocationsHarness(seed: { db, household in
            try await seedDefaultLocations(db, household)
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Milk"))
        })
        await h.settle { h.items.stored.count == 1 && h.model.rows.count == 3 }
        try overview(h).find(viewWithAccessibilityIdentifier: "pantry.row").find(ViewType.Button.self).tap()
        #expect(h.items.sheet == .edit(try #require(h.items.stored.first)))
        h.items.closeSheet()
        let freezer = h.model.rows[1]
        try overview(h, selected: freezer.id).find(viewWithAccessibilityIdentifier: "pantry.add").button().tap()
        #expect(h.items.sheet == .new(locationId: freezer.id))
    }

    @Test("PANT-02: offline the overview still lists items and says changes will sync")
    func offline() async throws {
        let h = try await LocationsHarness(seed: { db, _ in try await db.upsert(table: "pantry_item", row: pantryRow(name: "Milk")) })
        await h.settle { h.items.stored.count == 1 }
        let view = try overview(h, online: false)
        #expect(has(view, "offline-banner") && has(view, "pantry.row"))
    }

    // MARK: D2

    @Test("PANT-02: AC5 the sheet has no quantity field: only name, unit, note and the threshold take text, and quantity reads as text")
    func noQuantityField() throws {
        let milk = PantryItemRow(id: UUID(), name: "Milk", quantity: 2, unit: "l")
        let view = try sheet(item: milk).inspect()
        let fields = try view.findAll(ViewType.TextField.self).map { try $0.accessibilityIdentifier() }
        // The threshold stepper's field (PANT-04) is the only other one, and it is never the quantity.
        #expect(Set(fields) == ["itemsheet.name", "itemsheet.unit", "itemsheet.note", "stepper.field"])
        #expect(try view.find(viewWithAccessibilityIdentifier: "itemsheet.quantity").text().string() == "2 l")
        #expect(try sheet().inspect().find(viewWithAccessibilityIdentifier: "itemsheet.quantity").text().string() == "1")
    }

    @Test("PANT-02: the location picker offers the places in the D1 order, then No location")
    func pickerOrder() throws {
        let scrambled = [defaults[2], LocationRow(id: UUID(), name: "Garage", kind: .other), defaults[1], defaults[0]]
        let picker = try sheet(places: scrambled).inspect().find(ViewType.Picker.self)
        let labels = try picker.findAll(ViewType.Text.self).map { try $0.string() }.filter { $0 != "Location" }
        #expect(labels == ["Fridge", "Freezer", "Pantry", "Garage", "No location"])
    }

    @Test("PANT-02: states new, edit and expired: the title, Delete and the Expired line")
    func states() throws {
        let fresh = try sheet().inspect()
        #expect(!has(fresh, "itemsheet.delete") && !has(fresh, "itemsheet.expired"))
        let milk = PantryItemRow(id: UUID(), name: "Milk", addedAt: "2027-01-01", expiresAt: "2027-02-01")
        var deleted = 0
        let edit = try sheet(item: milk, onDelete: { deleted += 1 }).inspect()
        try edit.find(viewWithAccessibilityIdentifier: "itemsheet.delete").button().tap()
        #expect(deleted == 1 && !has(edit, "itemsheet.expired"))
        let old = PantryItemRow(id: UUID(), name: "Milk", addedAt: "2027-01-01", expiresAt: "2027-01-10")
        let expired = try sheet(item: old).inspect()
        #expect(try expired.find(viewWithAccessibilityIdentifier: "itemsheet.expired").text().string() == "Expired")
        // Expiring today is not yet expired.
        let edge = PantryItemRow(id: UUID(), name: "Milk", addedAt: "2027-01-01", expiresAt: today)
        #expect(!has(try sheet(item: edge).inspect(), "itemsheet.expired"))
    }

    @Test("PANT-02: Save is disabled with a blank name, Return shows Enter a name, and no message shows before that")
    func blankName() throws {
        let draft = PantryItemSheet.Draft(item: nil, defaultLocationId: nil, today: today, places: defaults)
        let view = sheet(draft: draft)
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.save").button().isDisabled())
        #expect(!has(try view.inspect(), "itemsheet.problem"))
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.name").callOnSubmit()
        _ = try view.inspect().find(text: "Enter a name")
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.save").button().isDisabled())
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.name").textField().setInput("Milk")
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.save").button().isDisabled() == false)
    }

    @Test("PANT-02: Save sends trimmed fields in the chosen place and Return in the name field submits the same")
    func saves() async throws {
        let saved = Saved()
        let fridge = defaults[0]
        let draft = PantryItemSheet.Draft(item: nil, defaultLocationId: fridge.id, today: today, places: defaults)
        let view = sheet(defaultLocation: fridge.id, draft: draft, saved: saved)
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.name").textField().setInput(" Milk ")
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.unit").textField().setInput(" l ")
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.save").button().tap()
        for _ in 0..<400 where await saved.fields.isEmpty { await Task.yield() }
        #expect(await saved.fields == [itemFields("Milk", unit: "l", location: fridge.id, added: today)])
        for _ in 0..<400 where draft.busy { await Task.yield() }

        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.name").callOnSubmit()
        for _ in 0..<400 where await saved.fields.count < 2 { await Task.yield() }
        #expect(await saved.fields.count == 2)
    }

    @Test("PANT-02: a failed save keeps the sheet and the input and shows the message inside it")
    func failedSave() async throws {
        let saved = Saved()
        let draft = PantryItemSheet.Draft(item: nil, defaultLocationId: nil, today: today, places: defaults)
        let view = sheet(draft: draft, saved: saved, result: false)
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.name").textField().setInput("Milk")
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.save").button().tap()
        for _ in 0..<400 where await saved.fields.isEmpty || draft.busy { await Task.yield() }
        #expect(draft.failed && draft.name == "Milk")
        _ = try view.inspect().find(text: "Could not save the item. Try again.")
    }

    @Test("PANT-02: an edit starts from the row: the place that is gone reads No location and an expiry turns the toggle on")
    func editStart() {
        let gone = PantryItemRow(id: UUID(), name: "Milk", locationId: UUID(), addedAt: "2027-01-02", expiresAt: "2027-02-03", note: "Open")
        let draft = PantryItemSheet.Draft(item: gone, defaultLocationId: defaults[0].id, today: today, places: defaults)
        #expect(draft.locationId == nil && draft.hasExpiry && draft.name == "Milk" && draft.note == "Open")
        #expect(draft.fields(offering: defaults) == itemFields("Milk", added: "2027-01-02", expires: "2027-02-03", note: "Open"))
        // An unchanged edit therefore diffs to nothing, except the vanished place, which reads No location.
        #expect(PantryItems.changes(from: gone, to: draft.fields(offering: defaults)) == ["location_id": .null])
        let plain = PantryItemSheet.Draft(item: PantryItemRow(id: UUID(), name: "Rice", addedAt: "2027-01-02"), defaultLocationId: nil, today: today, places: defaults)
        #expect(!plain.hasExpiry && plain.fields(offering: defaults).expiresAt == nil)
    }
}

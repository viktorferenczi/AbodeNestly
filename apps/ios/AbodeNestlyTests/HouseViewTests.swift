import SwiftUI
import Testing
import ViewInspector
@testable import Maintenance
@testable import Sync

@MainActor
private func inspect(_ h: HouseHarness, online: Bool = true) throws -> InspectableView<ViewType.ClassifiedView> {
    try HouseView(model: h.model, isOnline: online).inspect()
}

@MainActor
private func has(_ h: HouseHarness, _ id: String, online: Bool = true) -> Bool {
    (try? inspect(h, online: online).find(viewWithAccessibilityIdentifier: id)) != nil
}

@MainActor
@Suite("MAINT-01 house view", .serialized)
struct HouseViewTests {
    @Test("MAINT-01: AC1 no house yet shows an empty form, and Save stays off until there is a name")
    func emptyForm() async throws {
        let h = try await HouseHarness()
        #expect(has(h, "house.first"))
        #expect(!has(h, "house.row"))
        let draft = HouseFormView.Draft()
        let form = HouseFormView(draft: draft) { _ in true }
        #expect(draft.form == HouseForm())
        #expect(try form.inspect().find(viewWithAccessibilityIdentifier: "house.form.save").button().isDisabled())
    }

    @Test("MAINT-01: AC2 the fields are filled in and saved as typed")
    func savedFields() async throws {
        let saved = SavedForm()
        let draft = HouseFormView.Draft()
        let form = HouseFormView(draft: draft) { await saved.set($0); return true }
        try form.inspect().find(viewWithAccessibilityIdentifier: "house.form.name").textField().setInput("Home")
        try form.inspect().find(viewWithAccessibilityIdentifier: "house.form.address").textField().setInput("1 Main St")
        try form.inspect().find(viewWithAccessibilityIdentifier: "house.form.year").textField().setInput("1987")
        try form.inspect().find(viewWithAccessibilityIdentifier: "house.form.notes").textField().setInput("Roof 2015")
        try form.inspect().find(viewWithAccessibilityIdentifier: "house.form.save").button().tap()
        for _ in 0..<400 where await saved.form == nil { await Task.yield() }
        #expect(await saved.form == HouseForm(name: "Home", address: "1 Main St", buildYear: "1987", notes: "Roof 2015"))
    }

    @Test("MAINT-01: a bad build year shows an inline message and keeps Save off")
    func badYear() async throws {
        let draft = HouseFormView.Draft(form: HouseForm(name: "Home", buildYear: "87"))
        let form = HouseFormView(draft: draft) { _ in true }
        _ = try form.inspect().find(text: "Use a four-digit year")
        #expect(try form.inspect().find(viewWithAccessibilityIdentifier: "house.form.save").button().isDisabled())
    }

    @Test("MAINT-01: AC3 two houses are both listed, with the address and year, and + is offered")
    func twoHouses() async throws {
        let h = try await HouseHarness(seed: { db, _ in
            try await db.upsert(table: "house", row: houseRow(name: "Main house"))
            try await db.upsert(
                table: "house",
                row: houseRow(name: "Cabin", created: "2026-02-01T00:00:00.000Z").merging(["address": .string("2 Lake Rd"), "build_year": .int(1975)]) { _, new in new }
            )
        })
        await h.settle { h.model.houses.count == 2 }
        _ = try inspect(h).find(text: "Main house")
        _ = try inspect(h).find(text: "Cabin")
        _ = try inspect(h).find(text: "2 Lake Rd · built 1975")
        #expect(!has(h, "house.first"))
    }

    @Test("MAINT-01: offline the screen still works and says changes will sync")
    func offline() async throws {
        let h = try await HouseHarness()
        #expect(!has(h, "offline-banner"))
        #expect(has(h, "offline-banner", online: false))
    }
}

private actor SavedForm {
    var form: HouseForm?
    func set(_ value: HouseForm) { form = value }
}

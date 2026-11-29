import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

private let today = "2027-01-15"

private actor LowSaved {
    var fields: [PantryItemFields] = []
    func add(_ value: PantryItemFields) { fields.append(value) }
}

@MainActor
private func lowSheet(
    item: PantryItemRow? = nil, shoppingOn: Bool = true, draft: PantryItemSheet.Draft? = nil, saved: LowSaved = LowSaved()
) -> PantryItemSheet {
    PantryItemSheet(
        item: item, locations: [], defaultLocationId: nil, today: today, shoppingOn: shoppingOn, draft: draft,
        onSave: { fields in
            await saved.add(fields)
            return true
        },
        onClose: {}
    )
}

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

@MainActor
private func newDraft(_ item: PantryItemRow? = nil) -> PantryItemSheet.Draft {
    PantryItemSheet.Draft(item: item, defaultLocationId: nil, today: today, places: [])
}

/// A stored row that is low: 1 left against a threshold of 2.
private func lowRow(autoAdd: Bool = true, threshold: Double? = 2, quantity: Double = 1) -> PantryItemRow {
    PantryItemRow(id: UUID(), name: "Milk", quantity: quantity, addedAt: "2027-01-01", lowThreshold: threshold, autoAdd: autoAdd)
}

@MainActor
@Suite("PANT-04 item sheet", .serialized)
struct LowStockViewTests {
    @Test("PANT-04: the threshold stepper is on the sheet, named for the field, with its helper line")
    func stepper() throws {
        let view = try lowSheet().inspect()
        #expect(try view.find(viewWithAccessibilityIdentifier: "stepper.field").accessibilityLabel().string() == "Low stock threshold")
        #expect(try view.find(viewWithAccessibilityIdentifier: "stepper.minus").accessibilityLabel().string() == "Decrease low stock threshold")
        #expect(try view.find(viewWithAccessibilityIdentifier: "stepper.plus").accessibilityLabel().string() == "Increase low stock threshold")
        #expect(try view.find(viewWithAccessibilityIdentifier: "itemsheet.thresholdHint").text().string() == "Leave empty to never add it automatically")
    }

    @Test("PANT-04: the stepper walks from 0: + gives 1, - gives 0, - from 0 clears")
    func stepping() throws {
        let draft = newDraft()
        let view = lowSheet(draft: draft)
        try view.inspect().find(viewWithAccessibilityIdentifier: "stepper.plus").button().tap()
        #expect(draft.lowThreshold == "1")
        try view.inspect().find(viewWithAccessibilityIdentifier: "stepper.minus").button().tap()
        #expect(draft.lowThreshold == "0")
        try view.inspect().find(viewWithAccessibilityIdentifier: "stepper.minus").button().tap()
        #expect(draft.lowThreshold == "")
    }

    @Test("PANT-04: AC1 and AC2 a threshold of 1 with the switch off saves low_threshold 1 and auto_add false")
    func saves() async throws {
        let saved = LowSaved()
        let draft = newDraft()
        let view = lowSheet(draft: draft, saved: saved)
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.name").textField().setInput("Milk")
        try view.inspect().find(viewWithAccessibilityIdentifier: "stepper.field").textField().setInput("1")
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.autoAdd").toggle().tap()
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.save").button().tap()
        for _ in 0..<400 where await saved.fields.isEmpty { await Task.yield() }
        let fields = try #require(await saved.fields.first)
        #expect(fields.lowThreshold == 1 && fields.autoAdd == false)
    }

    @Test("PANT-04: the switch shows with shopping on and, with no threshold, still works and says why it does nothing yet")
    func switchShown() throws {
        let view = try lowSheet().inspect()
        let toggle = try view.find(viewWithAccessibilityIdentifier: "itemsheet.autoAdd")
        _ = try view.find(text: "Add to shopping list automatically")
        #expect(try toggle.toggle().isDisabled() == false)
        #expect(try toggle.toggle().isOn())
        #expect(try toggle.accessibilityHint().string() == "Set a threshold to use this")
        #expect(try view.find(viewWithAccessibilityIdentifier: "itemsheet.autoAddHint").text().string() == "Set a threshold to use this")
        // With a threshold the caption and the hint go.
        let draft = newDraft(lowRow())
        let set = try lowSheet(item: lowRow(), draft: draft).inspect()
        #expect(!has(set, "itemsheet.autoAddHint"))
        #expect(try set.find(viewWithAccessibilityIdentifier: "itemsheet.autoAdd").accessibilityHint().string() == "")
    }

    @Test("PANT-04: AC3 with shopping off the switch is hidden, the threshold stays, and the stored auto_add is not in the save")
    func shoppingOff() throws {
        let view = try lowSheet(item: lowRow(autoAdd: false), shoppingOn: false).inspect()
        #expect(!has(view, "itemsheet.autoAdd") && !has(view, "itemsheet.autoAddHint"))
        #expect(try view.find(viewWithAccessibilityIdentifier: "stepper.field").textField().input() == "2")
        let stored = lowRow(autoAdd: false)
        let draft = newDraft(stored)
        #expect(draft.autoAdd == false && draft.lowThreshold == "2")
        #expect(PantryItems.changes(from: stored, to: draft.fields(offering: [])).isEmpty)
    }

    @Test("PANT-04: the low banner is judged on the stored row, in both wordings, and is absent when not low")
    func lowBanner() throws {
        let on = try lowSheet(item: lowRow(autoAdd: true)).inspect()
        #expect(try on.find(viewWithAccessibilityIdentifier: "itemsheet.low").text().string() == "Below threshold — on the Groceries list")
        let off = try lowSheet(item: lowRow(autoAdd: false)).inspect()
        #expect(try off.find(viewWithAccessibilityIdentifier: "itemsheet.low").text().string() == "Below threshold")
        let shoppingOff = try lowSheet(item: lowRow(autoAdd: true), shoppingOn: false).inspect()
        #expect(try shoppingOff.find(viewWithAccessibilityIdentifier: "itemsheet.low").text().string() == "Below threshold")
        #expect(!has(try lowSheet(item: lowRow(quantity: 3)).inspect(), "itemsheet.low"))
        #expect(!has(try lowSheet(item: lowRow(threshold: nil)).inspect(), "itemsheet.low"))
        #expect(!has(try lowSheet().inspect(), "itemsheet.low"))
        // Typing a new threshold does not move the banner until it is saved.
        let draft = newDraft(lowRow(quantity: 3))
        draft.lowThreshold = "5"
        #expect(!has(try lowSheet(item: lowRow(quantity: 3), draft: draft).inspect(), "itemsheet.low"))
    }

    @Test("PANT-04: a threshold that is not a number shows the message and turns Save off; fixing it turns Save on")
    func badThreshold() throws {
        let draft = newDraft()
        let view = lowSheet(draft: draft)
        try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.name").textField().setInput("Milk")
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.save").button().isDisabled() == false)
        try view.inspect().find(viewWithAccessibilityIdentifier: "stepper.field").textField().setInput("abc")
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.thresholdProblem").text().string() == "Enter a number, or leave it empty")
        #expect(!has(try view.inspect(), "itemsheet.thresholdHint"))
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.save").button().isDisabled())
        try view.inspect().find(viewWithAccessibilityIdentifier: "stepper.field").textField().setInput("0,5")
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "itemsheet.save").button().isDisabled() == false)
        #expect(draft.fields(offering: []).lowThreshold == 0.5)
    }

    @Test("PANT-04: an edit starts from the stored threshold and switch, so an untouched save diffs to nothing")
    func editStart() {
        let stored = lowRow(autoAdd: false, threshold: 0)
        let draft = newDraft(stored)
        #expect(draft.lowThreshold == "0" && draft.autoAdd == false)
        #expect(draft.fields(offering: []).lowThreshold == 0)
        #expect(PantryItems.changes(from: stored, to: draft.fields(offering: [])).isEmpty)
        #expect(newDraft().lowThreshold == "" && newDraft().autoAdd)
    }
}

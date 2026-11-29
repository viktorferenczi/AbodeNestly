import Contract
import Foundation
import Testing
@testable import Pantry
@testable import Sync
@testable import UI

/// A JSON number as a `Double`: the outbox text "1" decodes as an integer and "0.5" as a double.
func jsonNumber(_ value: JSONValue?) -> Double? {
    switch value {
    case .int(let number)?: return Double(number)
    case .double(let number)?: return number
    default: return nil
    }
}

@Suite("PANT-04 low-stock logic")
struct LowStockLogicTests {
    @Test("PANT-04: parseThreshold reads blank as none, accepts 0 and a decimal comma, and rejects the rest", arguments: [
        ("1", QuantityText.Parse.valid(1)), ("0,5", .valid(0.5)), ("0.5", .valid(0.5)), ("0", .valid(0)), ("", .valid(nil)),
        ("  ", .valid(nil)), ("-1", .invalid), ("abc", .invalid), ("1,2345", .invalid), ("1e3", .invalid),
    ])
    func parseThreshold(text: String, expected: QuantityText.Parse) {
        #expect(PantryItems.parseThreshold(text) == expected)
    }

    @Test("PANT-04: a bad threshold says Enter a number, or leave it empty; a blank one is fine")
    func validate() {
        #expect(PantryItems.validate(threshold: "abc")?.message == "Enter a number, or leave it empty")
        #expect(PantryItems.validate(threshold: "") == nil && PantryItems.validate(threshold: "0") == nil)
    }

    @Test("PANT-04: the stepper from zero: + from 0 gives 1, - from 1 gives 0, - from 0 clears, - from empty stays empty", arguments: [
        ("0", 1, "1"), ("1", -1, "0"), ("0", -1, ""), ("", -1, ""), ("", 1, "1"), ("0,5", -1, "0"), ("2", -1, "1"), ("abc", 1, "abc"),
    ])
    func stepAllowZero(text: String, direction: Int, expected: String) {
        #expect(QuantityText.step(text, by: direction, allowZero: true) == expected)
    }

    @Test("PANT-04: without allowZero the quantity stepper is unchanged: 0 is not a value and - from 1 clears", arguments: [
        ("1", -1, ""), ("", 1, "1"), ("0.5", -1, ""), ("2", -1, "1"), ("0", 1, "0"), ("0", -1, "0"),
    ])
    func stepDefault(text: String, direction: Int, expected: String) {
        #expect(QuantityText.step(text, by: direction) == expected)
        #expect(QuantityText.parse("0") == .invalid)
    }

    @Test("PANT-04: isLow is quantity <= threshold, and never with no threshold")
    func isLow() {
        func row(_ quantity: Double, _ threshold: Double?) -> PantryItemRow {
            PantryItemRow(id: UUID(), name: "Milk", quantity: quantity, lowThreshold: threshold)
        }
        #expect(PantryItems.isLow(row(1, 1)))
        #expect(PantryItems.isLow(row(0.5, 1)))
        #expect(!PantryItems.isLow(row(1.001, 1)))
        #expect(PantryItems.isLow(row(0, 0)))
        #expect(!PantryItems.isLow(row(1, 0)))
        #expect(!PantryItems.isLow(row(0, nil)))
    }

    @Test("PANT-04: the low banner names the list only with shopping on and auto-add on")
    func lowBanner() {
        func row(autoAdd: Bool, threshold: Double? = 5) -> PantryItemRow {
            PantryItemRow(id: UUID(), name: "Milk", quantity: 1, lowThreshold: threshold, autoAdd: autoAdd)
        }
        #expect(PantryItems.lowBanner(row(autoAdd: true), shoppingOn: true) == "Below threshold — on the Groceries list")
        #expect(PantryItems.lowBanner(row(autoAdd: false), shoppingOn: true) == "Below threshold")
        #expect(PantryItems.lowBanner(row(autoAdd: true), shoppingOn: false) == "Below threshold")
        #expect(PantryItems.lowBanner(row(autoAdd: true, threshold: nil), shoppingOn: true) == nil)
        #expect(PantryItems.lowBanner(row(autoAdd: true, threshold: 0.5), shoppingOn: true) == nil)
    }

    @Test("PANT-04: changes names low_threshold and auto_add only when they differ, and never quantity")
    func changes() {
        let before = PantryItemRow(id: UUID(), name: "Milk", quantity: 3, addedAt: "2027-01-15", lowThreshold: 2, autoAdd: true)
        func fields(_ edit: (inout PantryItemFields) -> Void) -> PantryItemFields {
            var value = itemFields("Milk", added: "2027-01-15", threshold: 2, autoAdd: true)
            edit(&value)
            return value
        }
        #expect(PantryItems.changes(from: before, to: fields { _ in }).isEmpty)
        #expect(PantryItems.changes(from: before, to: fields { $0.lowThreshold = 1 }) == ["low_threshold": .double(1)])
        #expect(PantryItems.changes(from: before, to: fields { $0.lowThreshold = nil }) == ["low_threshold": .null])
        #expect(PantryItems.changes(from: before, to: fields { $0.lowThreshold = 0 }) == ["low_threshold": .double(0)])
        #expect(PantryItems.changes(from: before, to: fields { $0.autoAdd = false }) == ["auto_add": .bool(false)])
        let both = PantryItems.changes(from: before, to: fields { $0.lowThreshold = 1; $0.autoAdd = false })
        #expect(Set(both.keys) == ["low_threshold", "auto_add"] && both["quantity"] == nil)
    }
}

@MainActor
@Suite("PANT-04 low-stock model", .serialized)
struct LowStockModelTests {
    private func queued(_ h: LocationsHarness) async throws -> [(op: String, rowId: String, data: String)] {
        try await h.outbox("pantry_item")
    }

    private func decode(_ text: String) throws -> [String: JSONValue] {
        try JSONDecoder().decode([String: JSONValue].self, from: Data(text.utf8))
    }

    private func harness(_ id: UUID, threshold: Double? = nil, autoAdd: Bool = true) async throws -> LocationsHarness {
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk", threshold: threshold, autoAdd: autoAdd))
        })
        await h.settle { h.items.stored.count == 1 }
        return h
    }

    @Test("PANT-04: AC1 a threshold of 1 patches exactly low_threshold: 1, with no quantity, and reads back")
    func threshold() async throws {
        let id = UUID()
        let h = try await harness(id)
        let before = try #require(h.items.stored.first)
        #expect(before.lowThreshold == nil && before.autoAdd)
        #expect(await h.items.save(before, itemFields("Milk", added: before.addedAt, threshold: 1)))
        await h.settle { h.items.stored.first?.lowThreshold == 1 }
        #expect(h.items.stored.first?.lowThreshold == 1 && h.items.stored.first?.quantity == 3)
        let rows = try await queued(h)
        #expect(rows.count == 1 && rows[0].op == "upsert" && rows[0].rowId == id.uuidString.lowercased())
        let data = try decode(rows[0].data)
        #expect(Set(data.keys) == ["low_threshold"] && jsonNumber(data["low_threshold"]) == 1)
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-04: a threshold of 0 is stored as 0, and clearing it queues a null")
    func zeroAndClear() async throws {
        let h = try await harness(UUID(), threshold: 2)
        let before = try #require(h.items.stored.first)
        #expect(before.lowThreshold == 2)
        #expect(await h.items.save(before, itemFields("Milk", added: before.addedAt, threshold: 0)))
        await h.settle { h.items.stored.first?.lowThreshold == 0 }
        let zero = try #require(h.items.stored.first)
        #expect(zero.lowThreshold == 0)
        #expect(await h.items.save(zero, itemFields("Milk", added: before.addedAt)))
        await h.settle { h.items.stored.first?.lowThreshold == nil }
        #expect(h.items.stored.first?.lowThreshold == nil)
        let rows = try await queued(h)
        #expect(rows.count == 2)
        #expect(try decode(rows[1].data) == ["low_threshold": .null])
    }

    @Test("PANT-04: AC2 turning auto-add off patches exactly auto_add: false")
    func autoAddOff() async throws {
        let h = try await harness(UUID(), threshold: 1)
        let before = try #require(h.items.stored.first)
        #expect(await h.items.save(before, itemFields("Milk", added: before.addedAt, threshold: 1, autoAdd: false)))
        await h.settle { h.items.stored.first?.autoAdd == false }
        #expect(h.items.stored.first?.autoAdd == false)
        let rows = try await queued(h)
        #expect(rows.count == 1)
        #expect(try decode(rows[0].data) == ["auto_add": .bool(false)])
    }

    @Test("PANT-04: an unchanged save writes nothing and does not kick sync")
    func unchanged() async throws {
        let h = try await harness(UUID(), threshold: 1, autoAdd: false)
        let before = try #require(h.items.stored.first)
        #expect(await h.items.save(before, itemFields("Milk", added: before.addedAt, threshold: 1, autoAdd: false)))
        #expect(try await queued(h).isEmpty)
        #expect(await h.kickCount == 0)
    }

    @Test("PANT-04: creating takes the threshold and the switch from the form, so a new item can start with it off")
    func create() async throws {
        let id = UUID()
        let h = try await LocationsHarness(makeId: { id }, seed: seedDefaultLocations)
        #expect(await h.items.create(itemFields("Rice", threshold: 0.5, autoAdd: false)))
        await h.settle { h.items.stored.count == 1 }
        #expect(h.items.stored.first?.lowThreshold == 0.5 && h.items.stored.first?.autoAdd == false)
        let rows = try await queued(h)
        #expect(rows.count == 1)
        let data = try decode(rows[0].data)
        #expect(data["auto_add"] == .bool(false) && jsonNumber(data["low_threshold"]) == 0.5 && data["quantity"] == nil)
    }

    @Test("PANT-04: creating with no threshold carries a null threshold and auto_add true, as before")
    func createDefaults() async throws {
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        #expect(await h.items.create(itemFields("Rice")))
        let data = try decode(try #require(try await queued(h).first).data)
        #expect(data["low_threshold"] == .null && data["auto_add"] == .bool(true))
    }
}

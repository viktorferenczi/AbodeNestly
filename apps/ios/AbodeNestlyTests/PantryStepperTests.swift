import Contract
import Foundation
import SwiftUI
import Testing
import ViewInspector
import os
@testable import Core
@testable import Pantry
@testable import Sync

/// The same stub as the other pantry offline suites, with its own handler so the suites can run side by side.
final class PantryStepperStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

private func decode(_ text: String) throws -> [String: JSONValue] {
    try JSONDecoder().decode([String: JSONValue].self, from: Data(text.utf8))
}

/// A whole number decodes as `.int` and a fraction as `.double`, so read either.
private func number(_ value: JSONValue?) -> Double {
    switch value {
    case .int(let whole)?: Double(whole)
    case .double(let fraction)?: fraction
    default: .nan
    }
}

/// The queued `delta` values, oldest first.
private func deltas(_ rows: [(op: String, rowId: String, data: String)]) throws -> [Double] {
    try rows.filter { $0.op == "delta" }.map { number(try decode($0.data)["delta"]) }
}

@MainActor
private func overview(_ h: LocationsHarness) throws -> InspectableView<ViewType.ClassifiedView> {
    try PantryOverviewContent(model: h.items, isOnline: true, selected: nil, onSelect: { _ in }, onOpenSettings: {}).inspect()
}

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

/// Twin of the PANT-03 tests in `web/src/pantry/Items.test.ts`. The unit tests of `PantryStepperLogicTests` use the
/// database directly; the model ones go through `PantryItemsModel` as the row's buttons do. Placed here, not under the
/// issue's `PantryItemsTests`/`PantryItemViewTests` names, so the PANT-03 cases sit together.
@MainActor
@Suite("PANT-03 stepper writes", .serialized)
struct PantryStepperTests {
    private func seeded(quantity: Double, _ id: UUID, name: String = "Milk") async throws -> LocationsHarness {
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: name, quantity: quantity))
        })
        await h.settle { h.items.stored.count == 1 }
        return h
    }

    @Test("PANT-03: AC2 minus at 2 queues one -1 used delta, the local quantity drops to 1 and sync is kicked")
    func minus() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 2, id)
        await h.items.consumeOne(try #require(h.items.stored.first))
        await h.settle { h.items.stored.first?.quantity == 1 }
        #expect(h.items.stored.first?.quantity == 1)
        let rows = try await h.outbox("pantry_item")
        #expect(rows.count == 1 && rows[0].op == "delta" && rows[0].rowId == id.uuidString.lowercased())
        #expect(rows[0].data == #"{"delta":-1,"field":"quantity","reason":"used"}"#)
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-03: AC3 plus queues one +1 added delta and the quantity rises")
    func plus() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 2, id)
        await h.items.addOne(try #require(h.items.stored.first))
        await h.settle { h.items.stored.first?.quantity == 3 }
        #expect(h.items.stored.first?.quantity == 3)
        let rows = try await h.outbox("pantry_item")
        #expect(rows.count == 1 && rows[0].data == #"{"delta":1,"field":"quantity","reason":"added"}"#)
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-03: minus at 0.5 queues -0.5 and leaves 0; at 0 it writes nothing and does not kick")
    func minusFraction() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 0.5, id)
        let row = try #require(h.items.stored.first)
        await h.items.consumeOne(row)
        await h.settle { h.items.stored.first?.quantity == 0 }
        #expect(h.items.stored.first?.quantity == 0)
        #expect(try deltas(try await h.outbox("pantry_item")) == [-0.5])
        #expect(await h.kickCount == 1)
        await h.items.consumeOne(row)
        #expect(try await h.outbox("pantry_item").count == 1)
        #expect(await h.kickCount == 1)
    }

    @Test("PANT-03: minus on a negative quantity from the server writes nothing")
    func minusNegative() async throws {
        let h = try await seeded(quantity: -2, UUID())
        await h.items.consumeOne(try #require(h.items.stored.first))
        #expect(try await h.outbox("pantry_item").isEmpty)
        #expect(await h.kickCount == 0)
    }

    @Test("PANT-03: 1.3 minus twice queues -1 then -0.3 and leaves exactly 0")
    func rounding() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 1.3, id)
        let row = try #require(h.items.stored.first)
        await h.items.consumeOne(row)
        await h.settle { h.items.stored.first?.quantity == 0.3 }
        await h.items.consumeOne(row)
        await h.settle { h.items.stored.first?.quantity == 0 }
        #expect(h.items.stored.first?.quantity == 0)
        #expect(try deltas(try await h.outbox("pantry_item")) == [-1, -0.3])
    }

    @Test("PANT-03: plus rounds the local quantity to 3 decimals")
    func plusRounding() async throws {
        let h = try await seeded(quantity: 0.1, UUID())
        let row = try #require(h.items.stored.first)
        for _ in 0..<2 { await h.items.addOne(row) }
        await h.settle { h.items.stored.first?.quantity == 2.1 }
        #expect(h.items.stored.first?.quantity == 2.1)
    }

    @Test("PANT-03: two concurrent minus taps at 1 write one movement, and the second returns false")
    func concurrentMinus() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 1, id)
        let household = h.household, db = h.db
        async let first = db.consumePantryItem(householdId: household, id: id)
        async let second = db.consumePantryItem(householdId: household, id: id)
        let results = try await [first, second]
        #expect(results.filter { $0 }.count == 1)
        #expect(try deltas(try await h.outbox("pantry_item")) == [-1])
        await h.settle { h.items.stored.first?.quantity == 0 }
        #expect(h.items.stored.first?.quantity == 0)
    }

    @Test("PANT-03: delete queues the discarded movement of what is left, then the delete, and no quantity key is ever queued")
    func deleteDiscards() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 2.5, id)
        try await h.db.deletePantryItem(householdId: h.household, id: id)
        let rows = try await h.outbox("pantry_item")
        #expect(rows.map(\.op) == ["delta", "delete"])
        #expect(rows[0].data == #"{"delta":-2.5,"field":"quantity","reason":"discarded"}"#)
        for row in rows { #expect(try decode(row.data)["quantity"] == nil) }
    }

    @Test("PANT-03: delete at 0 or below queues only the delete")
    func deleteAtZero() async throws {
        for quantity in [0.0, -1.0] {
            let h = try await seeded(quantity: quantity, UUID())
            let row = try #require(h.items.stored.first)
            try await h.db.deletePantryItem(householdId: h.household, id: row.id)
            #expect(try await h.outbox("pantry_item").map(\.op) == ["delete"])
        }
    }

    @Test("PANT-03: Undo inside the window queues neither the movement nor the delete")
    func undoWritesNothing() async throws {
        let h = try await seeded(quantity: 2, UUID())
        let row = try #require(h.items.stored.first)
        h.items.delete(row)
        h.items.undo(row.id)
        #expect(try await h.outbox("pantry_item").isEmpty)
    }

    @Test("PANT-03: a minus or plus for another household than the open one throws and writes nothing")
    func scopedToHousehold() async throws {
        let id = UUID()
        let h = try await seeded(quantity: 2, id)
        var failures = 0
        do { try await h.db.consumePantryItem(householdId: UUID(), id: id) } catch { failures += 1 }
        do { try await h.db.addPantryItem(householdId: UUID(), id: id) } catch { failures += 1 }
        #expect(failures == 2)
        #expect(try await h.outbox("pantry_item").isEmpty)
    }

    @Test("PANT-03: the adjust toggle opens one row at a time, a second toggle closes it, and delete closes it")
    func adjustToggle() async throws {
        let a = UUID(), b = UUID()
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(a, name: "Milk"))
            try await db.upsert(table: "pantry_item", row: pantryRow(b, name: "Eggs"))
        })
        await h.settle { h.items.stored.count == 2 }
        h.items.toggleAdjust(a)
        #expect(h.items.adjusting == a)
        h.items.toggleAdjust(b)
        #expect(h.items.adjusting == b)
        h.items.toggleAdjust(b)
        #expect(h.items.adjusting == nil)
        h.items.toggleAdjust(a)
        h.items.delete(try #require(h.items.stored.first { $0.id == a }))
        #expect(h.items.adjusting == nil)
    }
}

@MainActor
@Suite("PANT-03 stepper view", .serialized)
struct PantryStepperViewTests {
    private func seeded(quantity: Double, unit: String? = nil) async throws -> (LocationsHarness, PantryItemRow) {
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Milk", quantity: quantity, unit: unit))
        })
        await h.settle { h.items.stored.count == 1 }
        return (h, try #require(h.items.stored.first))
    }

    @Test("PANT-03: AC1 a closed row shows only its quantity; with the stepper open it shows Use one Milk, the quantity and Add one Milk")
    func opens() async throws {
        let (h, row) = try await seeded(quantity: 2, unit: "l")
        let closed = try overview(h)
        #expect(!has(closed, "pantry.row.minus") && !has(closed, "pantry.row.plus"))
        #expect(try closed.find(viewWithAccessibilityIdentifier: "pantry.row.quantity").text().string() == "2 l")
        h.items.toggleAdjust(row.id)
        let view = try overview(h)
        #expect(try view.find(viewWithAccessibilityIdentifier: "pantry.row.minus").accessibilityLabel().string() == "Use one Milk")
        #expect(try view.find(viewWithAccessibilityIdentifier: "pantry.row.plus").accessibilityLabel().string() == "Add one Milk")
        #expect(try view.find(viewWithAccessibilityIdentifier: "pantry.row.quantity").text().string() == "2 l")
    }

    @Test("PANT-03: tapping minus and plus in the open row changes the quantity and queues the deltas")
    func taps() async throws {
        let (h, row) = try await seeded(quantity: 2)
        h.items.toggleAdjust(row.id)
        try overview(h).find(viewWithAccessibilityIdentifier: "pantry.row.minus").button().tap()
        await h.settle { h.items.stored.first?.quantity == 1 }
        try overview(h).find(viewWithAccessibilityIdentifier: "pantry.row.plus").button().tap()
        await h.settle { h.items.stored.first?.quantity == 2 }
        #expect(try deltas(try await h.outbox("pantry_item")) == [-1, 1])
        // The row's own tap (D2) never fired.
        #expect(h.items.sheet == nil)
    }

    @Test("PANT-03: minus is disabled at 0, and a negative quantity from the server shows as 0")
    func disabledAtZero() async throws {
        for quantity in [0.0, -3.0] {
            let (h, row) = try await seeded(quantity: quantity)
            h.items.toggleAdjust(row.id)
            let view = try overview(h)
            #expect(try view.find(viewWithAccessibilityIdentifier: "pantry.row.minus").button().isDisabled())
            #expect(try view.find(viewWithAccessibilityIdentifier: "pantry.row.quantity").text().string() == "0")
            #expect(try view.find(viewWithAccessibilityIdentifier: "pantry.row.plus").button().isDisabled() == false)
        }
        // A closed row clamps too.
        let (h, _) = try await seeded(quantity: -3)
        #expect(try overview(h).find(viewWithAccessibilityIdentifier: "pantry.row.quantity").text().string() == "0")
    }

    @Test("PANT-03: the stepper is open for one row only")
    func oneRow() async throws {
        let a = UUID(), b = UUID()
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(a, name: "Milk"))
            try await db.upsert(table: "pantry_item", row: pantryRow(b, name: "Eggs"))
        })
        await h.settle { h.items.stored.count == 2 }
        h.items.toggleAdjust(a)
        h.items.toggleAdjust(b)
        let view = try overview(h)
        #expect(try view.findAll(ViewType.Button.self).filter { (try? $0.accessibilityIdentifier()) == "pantry.row.minus" }.count == 1)
        #expect(try view.find(viewWithAccessibilityIdentifier: "pantry.row.minus").accessibilityLabel().string() == "Use one Eggs")
    }
}

/// TESTING §6: the same steps as `web/e2e/PANT-03-quick-adjust.offline.spec.ts`, through the model. There is no UITest
/// for this story: UITests do not run in CI (as for PANT-02/04-ios).
@MainActor
@Suite("PANT-03 offline", .serialized)
struct PantryStepperOfflineTests {
    @Test("PANT-03: AC4 plus and minus offline change the local quantity at once and are pushed as deltas when the network returns")
    func offlineThenOnline() async throws {
        let id = UUID()
        let bodies = OSAllocatedUnfairLock<[Data]>(initialState: [])
        PantryStepperStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk", quantity: 2))
        })
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: PantryStepperStubProtocol.self), database: h.db, isOnline: { true })
        let settings = PantrySettingsModel(householdId: h.household, database: h.db, kick: { await engine.kick() })
        let model = PantryItemsModel(householdId: h.household, database: h.db, locations: settings, kick: { await engine.kick() })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await h.settle { model.isReady && model.stored.count == 1 }
        let row = try #require(model.stored.first)

        await model.addOne(row)
        #expect(await engine.currentPhase == .offline)
        await h.settle { model.stored.first?.quantity == 3 }
        #expect(model.stored.first?.quantity == 3)
        await model.consumeOne(row)
        await model.consumeOne(row)
        await h.settle { model.stored.first?.quantity == 1 }
        #expect(model.stored.first?.quantity == 1)
        let queued = try await h.outbox("pantry_item")
        #expect(queued.count == 3 && queued.allSatisfy { $0.op == "delta" && $0.rowId == id.uuidString.lowercased() })

        PantryStepperStubProtocol.own.withLock {
            $0 = { request in
                if request.httpMethod == "POST" {
                    let body = bodyData(of: request)
                    bodies.withLock { $0.append(body) }
                    let ids = ((try? JSONDecoder().decode(SyncPushBody.self, from: body))?.mutations.map(\.id)) ?? []
                    return (200, try JSONEncoder().encode(SyncPushResult(applied: ids)))
                }
                return (200, Data(#"{"cursor":1,"has_more":false,"changes":{}}"#.utf8))
            }
        }
        await engine.kick()
        let pushed = try #require(bodies.withLock { $0.first })
        let all = try JSONDecoder().decode(SyncPushBody.self, from: pushed).mutations.filter { $0.table == "pantry_item" }
        // The seeded item's own upsert rides in the same batch, ahead of the deltas.
        #expect(all.first?.op == "upsert")
        let mine = all.filter { $0.op == "delta" }
        #expect(mine.count == 3)
        #expect(mine.map { $0.data?["reason"] } == [.string("added"), .string("used"), .string("used")])
        #expect(mine.map { number($0.data?["delta"]) } == [1, -1, -1])
        #expect(mine.allSatisfy { $0.data?["quantity"] == nil })
        #expect(try await h.outbox("pantry_item").isEmpty)
        #expect(await engine.currentPhase == .idle)
    }
}

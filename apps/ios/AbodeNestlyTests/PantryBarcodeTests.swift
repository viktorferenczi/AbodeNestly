import Contract
import Foundation
import Testing
@testable import Pantry
@testable import Sync

/// A scanner over a seeded pantry, with a fake camera, a scripted lookup and its own `UserDefaults` suite (PANT-09).
@MainActor
final class PantryBarcodeHarness {
    let pantry: LocationsHarness
    let device: FakeScannerDevice
    let script: BarcodeLookupScript
    let suite: String
    let model: BarcodeScannerModel
    let fridge: UUID

    init(
        device: FakeScannerDevice = FakeScannerDevice(), online: Bool = true, results: [ProductLookupResult] = [.notFound],
        selected: UUID? = nil
    ) async throws {
        let fridge = UUID()
        let pantry = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "location", row: locationRow(fridge, name: "Fridge", kind: "fridge"))
            try await db.upsert(table: "location", row: locationRow(name: "Freezer", kind: "freezer"))
        })
        let suite = "abodenestly.tests.\(UUID().uuidString)"
        let script = BarcodeLookupScript(results)
        self.pantry = pantry
        self.device = device
        self.script = script
        self.suite = suite
        self.fridge = fridge
        model = pantry.items.makeScanner(
            selected: selected, device: device, lookup: { await script.lookup($0) }, isOnline: { online },
            store: BarcodeStore(suite: suite)
        )
    }

    var store: BarcodeStore { BarcodeStore(suite: suite) }

    /// The queued `pantry_item` writes, decoded.
    func queued() async throws -> [(op: String, data: [String: JSONValue])] {
        try await pantry.outbox("pantry_item").map { ($0.op, try JSONDecoder().decode([String: JSONValue].self, from: Data($0.data.utf8))) }
    }

    deinit { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }
}

@MainActor
@Suite("PANT-09 barcode scan for a pantry item")
struct PantryBarcodeTests {
    private let code = "3017620422003"

    @Test("PANT-09: AC1 a found product is added with its name and barcode, in the first place, added today")
    func found() async throws {
        let h = try await PantryBarcodeHarness(results: [.found(barcodeProduct(code))])
        await h.model.handle(code)
        #expect(await h.model.addFound())
        await h.pantry.settle { h.pantry.items.stored.count == 1 }
        let item = try #require(h.pantry.items.stored.first)
        #expect(item.name == "Nutella" && item.addedAt == h.pantry.items.today)
        #expect(item.locationId == h.pantry.items.locationRows.first?.id)
        let queued = try await h.queued()
        #expect(queued.count == 1 && queued[0].op == "upsert")
        #expect(queued[0].data["barcode"] == .string(code) && queued[0].data["name"] == .string("Nutella"))
        #expect(try await h.pantry.outbox("list_item").isEmpty)
    }

    @Test("PANT-09: the item goes to the selected place")
    func selectedPlace() async throws {
        let freezer = UUID()
        let h = try await PantryBarcodeHarness(results: [.found(barcodeProduct(code))])
        let model = h.pantry.items.makeScanner(
            selected: freezer, device: FakeScannerDevice(), lookup: { _ in .found(barcodeProduct(code)) }, isOnline: { true },
            store: h.store
        )
        await model.handle(code)
        #expect(await model.addFound())
        await h.pantry.settle { h.pantry.items.stored.count == 1 }
        #expect(h.pantry.items.stored.first?.locationId == freezer)
    }

    @Test("PANT-09: AC2 a 404 lets me type a name; the item has no barcode and the name is remembered")
    func notFound() async throws {
        let h = try await PantryBarcodeHarness(results: [.notFound])
        await h.model.handle("12345678")
        #expect(h.model.state == .notFound("12345678"))
        h.model.name = "  Oat bar "
        #expect(await h.model.addNamed())
        await h.pantry.settle { h.pantry.items.stored.count == 1 }
        #expect(h.pantry.items.stored.first?.name == "Oat bar")
        let queued = try await h.queued()
        #expect(queued.count == 1 && (queued[0].data["barcode"] ?? .null) == .null)
        #expect(h.store.cachedName("12345678") == "Oat bar")
    }

    @Test("PANT-09: AC3 offline adds the code as the name, with no barcode, and queues one pantry lookup")
    func offline() async throws {
        let h = try await PantryBarcodeHarness(online: false)
        await h.model.handle(code)
        #expect(h.model.state == .queued(code))
        await h.pantry.settle { h.pantry.items.stored.count == 1 }
        let item = try #require(h.pantry.items.stored.first)
        #expect(item.name == code)
        let queued = try await h.queued()
        #expect(queued.count == 1 && (queued[0].data["barcode"] ?? .null) == .null)
        #expect(h.script.codes.isEmpty)
        #expect(h.store.pending() == [PendingLookup(householdId: h.pantry.household, itemId: item.id, code: code, table: "pantry_item")])
    }

    @Test("PANT-09: AC4 camera permission denied still allows a manual code")
    func permissionDenied() async throws {
        let h = try await PantryBarcodeHarness(device: FakeScannerDevice(authorization: .denied), results: [.found(barcodeProduct(code))])
        await h.model.startCamera()
        #expect(h.model.state == .permissionDenied)
        h.model.code = code
        await h.model.submitCode()
        #expect(h.model.state == .found(barcodeProduct(code)))
    }

    @Test("PANT-09: a drain renames a pantry item and sets its barcode, once")
    func drainRenames() async throws {
        let h = try await PantryBarcodeHarness(online: false)
        await h.model.handle(code)
        await h.pantry.settle { h.pantry.items.stored.count == 1 }
        let kicks = KickCounter()
        try await BarcodeLookupDrainer().drain(BarcodeLookupDrainer.Request(
            database: h.pantry.db, householdId: h.pantry.household, lookup: { _ in .found(barcodeProduct(code)) },
            isOnline: { true }, store: h.store, onRenamed: { await kicks.add() }
        ))
        await h.pantry.settle { h.pantry.items.stored.first?.name == "Nutella" }
        #expect(h.pantry.items.stored.first?.name == "Nutella")
        let patch = try await h.queued().last
        #expect(patch?.data["name"] == .string("Nutella") && patch?.data["barcode"] == .string(code))
        #expect(await kicks.count == 1)
        #expect(h.store.pending().isEmpty)
    }

    @Test("PANT-09: a drain leaves a pantry item the person renamed")
    func drainKeepsRename() async throws {
        let h = try await PantryBarcodeHarness(online: false)
        await h.model.handle(code)
        await h.pantry.settle { h.pantry.items.stored.count == 1 }
        let item = try #require(h.pantry.items.stored.first)
        _ = try await h.pantry.db.updatePantryItem(id: item.id, changes: ["name": .string("Hazelnut spread")])
        try await BarcodeLookupDrainer().drain(BarcodeLookupDrainer.Request(
            database: h.pantry.db, householdId: h.pantry.household, lookup: { _ in .found(barcodeProduct(code)) },
            isOnline: { true }, store: h.store
        ))
        await h.pantry.settle { h.pantry.items.stored.first?.name == "Hazelnut spread" }
        #expect(h.pantry.items.stored.first?.name == "Hazelnut spread")
        #expect(h.store.pending().isEmpty)
    }

    @Test("PANT-09: a drain skips the tables of modules that are off and keeps their entries queued")
    func drainSkipsOffModules() async throws {
        let h = try await PantryBarcodeHarness(online: false)
        await h.model.handle(code)
        await h.pantry.settle { h.pantry.items.stored.count == 1 }
        let outboxBefore = try await h.queued().count
        let looked = KickCounter()
        try await BarcodeLookupDrainer().drain(BarcodeLookupDrainer.Request(
            database: h.pantry.db, householdId: h.pantry.household, lookup: { _ in
                await looked.add()
                return .found(barcodeProduct(code))
            },
            isOnline: { true }, store: h.store, tables: ["list_item"]
        ))
        #expect(await looked.count == 0)
        #expect(h.store.pending().count == 1)
        #expect(h.pantry.items.stored.first?.name == code)
        #expect(try await h.queued().count == outboxBefore)
    }

    @Test("PANT-09: a queued lookup stored by SHOP-10 (no table) still decodes and means list_item")
    func legacyEntry() throws {
        let json = #"[{"householdId":"\#(UUID().uuidString)","itemId":"\#(UUID().uuidString)","code":"3017620422003"}]"#
        let list = try JSONDecoder().decode([PendingLookup].self, from: Data(json.utf8))
        #expect(list.count == 1 && list[0].table == nil)
        let encoded = try JSONEncoder().encode(PendingLookup(householdId: UUID(), itemId: UUID(), code: code))
        #expect(!String(decoding: encoded, as: UTF8.self).contains("table"))
    }
}

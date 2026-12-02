import Contract
import Foundation
import Testing
import os
@testable import Core
@testable import Pantry
@testable import Sync

/// Like the other offline suites' stubs, with its own handler so the suites can run side by side.
final class PantryBarcodeStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

/// TESTING §6, the same steps as web's `PANT-09` offline test: scan while the network throws, the item shows with the code
/// as its name and a lookup is queued; then the network returns and a drain renames it and the push carries the patch with
/// `name` and `barcode`.
@MainActor
@Suite("PANT-09 offline", .serialized)
struct PantryBarcodeOfflineTests {
    private let code = "3017620422003"

    @Test("PANT-09: AC3 a code entered offline shows as the item name with a queued lookup, then resolves after the network returns")
    func offlineThenOnline() async throws {
        let bodies = OSAllocatedUnfairLock<[Data]>(initialState: [])
        PantryBarcodeStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let service = makeSyncHttpService(stub: PantryBarcodeStubProtocol.self)
        let household = UUID()
        let db = try await openSyncDatabase(household)
        try await seedDefaultLocations(db, household)
        let engine = LiveSyncEngine(transport: service, database: db, isOnline: { true })
        let settings = PantrySettingsModel(householdId: household, database: db, kick: { await engine.kick() })
        let items = PantryItemsModel(householdId: household, database: db, locations: settings, kick: { await engine.kick() })
        let followers = [Task { await settings.start() }, Task { await items.start() }]
        defer { followers.forEach { $0.cancel() } }
        for _ in 0..<2000 where !(settings.loaded && items.isReady) { try await Task.sleep(for: .milliseconds(5)) }

        let suite = "abodenestly.tests.\(UUID().uuidString)"
        defer { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }
        let store = BarcodeStore(suite: suite)
        // The device believes it is online, so the lookup is attempted; the URLProtocol makes it fail like a dead network.
        let scanner = items.makeScanner(
            selected: nil, device: FakeScannerDevice(), lookup: { await service.product(barcode: $0) }, isOnline: { true }, store: store
        )

        scanner.code = code
        await scanner.submitCode()
        #expect(scanner.state == .queued(code))
        for _ in 0..<2000 where items.stored.count != 1 { try await Task.sleep(for: .milliseconds(5)) }
        #expect(items.stored.map(\.name) == [code])
        #expect(store.pending().count == 1 && store.pending().first?.table == "pantry_item")
        for _ in 0..<400 where await engine.currentPhase != .offline { try await Task.sleep(for: .milliseconds(5)) }
        #expect(await engine.currentPhase == .offline)

        PantryBarcodeStubProtocol.own.withLock {
            $0 = { request in
                if request.url?.path.hasPrefix("/products/") == true {
                    return (200, Data(#"{"barcode":"3017620422003","name":"Nutella","brand":"Ferrero","category":null,"image_url":null,"default_unit":null}"#.utf8))
                }
                if request.httpMethod == "POST" {
                    let body = bodyData(of: request)
                    bodies.withLock { $0.append(body) }
                    let ids = ((try? JSONDecoder().decode(SyncPushBody.self, from: body))?.mutations.map(\.id)) ?? []
                    return (200, try JSONEncoder().encode(SyncPushResult(applied: ids)))
                }
                return (200, Data(#"{"cursor":1,"has_more":false,"changes":{}}"#.utf8))
            }
        }
        // A kick that reached the server, then the drain it triggers.
        await engine.kick()
        try await BarcodeLookupDrainer().drain(BarcodeLookupDrainer.Request(
            database: db, householdId: household, lookup: { await service.product(barcode: $0) }, isOnline: { true },
            store: store, onRenamed: { await engine.kick() }
        ))
        for _ in 0..<2000 where items.stored.first?.name != "Nutella" { try await Task.sleep(for: .milliseconds(5)) }
        #expect(items.stored.map(\.name) == ["Nutella"])
        #expect(store.pending().isEmpty)

        let pushes = try bodies.withLock { $0 }.map { try JSONDecoder().decode(SyncPushBody.self, from: $0) }
        let itemId = try #require(items.stored.first?.id).uuidString.lowercased()
        let patch = pushes.flatMap(\.mutations).filter { $0.table == "pantry_item" && $0.rowId == itemId }.last
        #expect(patch?.data?["name"] == .string("Nutella"))
        #expect(patch?.data?["barcode"] == .string(code))
        #expect(try await db.outboxForTesting().isEmpty)
        #expect(await engine.currentPhase == .idle)
    }
}

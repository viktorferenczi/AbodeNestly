import Contract
import Foundation
import Testing
import os
@testable import Core
@testable import Pantry
@testable import Sync

/// Like the other offline suites' stubs, with its own handler so the suites can run side by side.
final class PantryItemStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

/// TESTING §6, the same steps as `web/e2e/PANT-02-items.offline.spec.ts` (and `LocationsOfflineTests`): add and edit an
/// item while the network throws, each shows at once with an outbox row; `kick()` fails without losing a row; then the
/// network returns and the next kick pushes both, with no `quantity` in either.
@MainActor
@Suite("PANT-02 offline", .serialized)
struct PantryItemOfflineTests {
    @Test("PANT-02: AC4 an item added and edited offline shows at once and is pushed, without quantity, once the network returns")
    func offlineThenOnline() async throws {
        let bodies = OSAllocatedUnfairLock<[Data]>(initialState: [])
        PantryItemStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: PantryItemStubProtocol.self), database: h.db, isOnline: { true })
        let settings = PantrySettingsModel(householdId: h.household, database: h.db, kick: { await engine.kick() })
        let model = PantryItemsModel(householdId: h.household, database: h.db, locations: settings, kick: { await engine.kick() })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await h.settle { model.isReady && model.locationRows.count == 3 }
        let freezer = try #require(model.locationRows.dropFirst().first)

        #expect(await model.create(itemFields("Peas", location: freezer.id, added: "2027-01-15")))
        #expect(await engine.currentPhase == .offline)
        await h.settle { model.stored.count == 1 && h.items.stored.count == 1 }
        let created = try #require(model.stored.first)
        #expect(created.name == "Peas" && created.locationId == freezer.id)
        #expect(try await h.outbox("pantry_item").count == 1)

        #expect(await model.save(created, itemFields("Peas", location: freezer.id, added: "2027-01-15", expires: "2027-03-01")))
        #expect(await engine.currentPhase == .offline)
        await h.settle { model.stored.first?.expiresAt == "2027-03-01" }
        #expect(model.stored.first?.expiresAt == "2027-03-01")
        let queued = try await h.outbox("pantry_item")
        #expect(queued.count == 2 && queued.allSatisfy { $0.rowId == created.id.uuidString.lowercased() })

        PantryItemStubProtocol.own.withLock {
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
        let body = try JSONDecoder().decode(SyncPushBody.self, from: pushed)
        let mine = body.mutations.filter { $0.table == "pantry_item" }
        #expect(mine.count == 2 && mine.allSatisfy { $0.op == "upsert" })
        #expect(mine[0].data?["name"] == .string("Peas") && mine[0].data?["auto_add"] == .bool(true))
        #expect(mine[1].data == ["expires_at": .string("2027-03-01")])
        #expect(mine.allSatisfy { $0.data?["quantity"] == nil })
        #expect(try await h.outbox("pantry_item").isEmpty)
        #expect(await engine.currentPhase == .idle)
    }
}

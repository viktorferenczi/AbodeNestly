import Contract
import Foundation
import Testing
import os
@testable import Core
@testable import Pantry
@testable import Sync

/// Like the other offline suites' stubs, with its own handler so the suites can run side by side.
final class LocationStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

/// TESTING §6, the same steps as `web/e2e/PANT-01-locations.offline.spec.ts`: add a location while the network throws,
/// it shows at once and an outbox row exists; `kick()` fails without losing the row; then the network returns and the
/// next kick pushes it.
@MainActor
@Suite("PANT-01 offline", .serialized)
struct LocationsOfflineTests {
    @Test("PANT-01: AC4 a location added offline appears at once and is pushed by the first kick after the network returns")
    func offlineThenOnline() async throws {
        let bodies = OSAllocatedUnfairLock<[Data]>(initialState: [])
        LocationStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: LocationStubProtocol.self), database: h.db, isOnline: { true })
        let model = PantrySettingsModel(householdId: h.household, database: h.db, kick: { await engine.kick() })
        // This model writes, so it follows the seeded rows too: its duplicate check must see the defaults.
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await h.settle { h.model.rows.count == 3 && model.rows.count == 3 }
        #expect(model.rows.count == 3)

        let id = try #require(await model.create(name: "Garage shelf", kind: .other))
        #expect(await engine.currentPhase == .offline)
        await h.settle { h.model.rows.count == 4 }
        #expect(h.model.rows.map(\.name).contains("Garage shelf"))
        let queued = try await h.outbox()
        #expect(queued.count == 1)
        #expect(queued.first?.rowId == id.uuidString.lowercased())

        LocationStubProtocol.own.withLock {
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
        // The seed's three upserts were queued before the harness counted, so they travel too.
        #expect(body.mutations.filter { $0.table == "location" && $0.rowId == id.uuidString.lowercased() }.count == 1)
        let mine = try #require(body.mutations.first { $0.rowId == id.uuidString.lowercased() })
        #expect(mine.data?["name"] == .string("Garage shelf"))
        #expect(mine.data?["kind"] == .string("other"))
        #expect(try await h.outbox().isEmpty)
        #expect(await engine.currentPhase == .idle)
    }
}

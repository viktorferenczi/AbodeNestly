import Contract
import Foundation
import Testing
import os
@testable import Core
@testable import Pantry
@testable import Sync

/// Its own handler so this suite can run beside the other offline suites.
final class LowStockStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

/// TESTING §6, the same steps as the web PANT-04 offline spec: change the threshold while the network throws; it shows at
/// once with an outbox row; `kick()` fails without losing the row; then the network returns and the next kick pushes it,
/// with no `quantity`.
@MainActor
@Suite("PANT-04 offline", .serialized)
struct LowStockOfflineTests {
    @Test("PANT-04: AC4 a threshold changed offline shows at once, is queued, and is pushed without quantity once online")
    func offlineThenOnline() async throws {
        let bodies = OSAllocatedUnfairLock<[Data]>(initialState: [])
        LowStockStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let h = try await LocationsHarness(seed: seedDefaultLocations)
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: LowStockStubProtocol.self), database: h.db, isOnline: { true })
        let settings = PantrySettingsModel(householdId: h.household, database: h.db, kick: { await engine.kick() })
        let model = PantryItemsModel(householdId: h.household, database: h.db, locations: settings, kick: { await engine.kick() })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await h.settle { model.isReady && model.locationRows.count == 3 }

        #expect(await model.create(itemFields("Peas", added: "2027-01-15")))
        await h.settle { model.stored.count == 1 }
        let created = try #require(model.stored.first)
        #expect(created.lowThreshold == nil)

        #expect(await model.save(created, itemFields("Peas", added: "2027-01-15", threshold: 1)))
        #expect(await engine.currentPhase == .offline)
        await h.settle { model.stored.first?.lowThreshold == 1 }
        #expect(model.stored.first?.lowThreshold == 1)
        let queued = try await h.outbox("pantry_item")
        #expect(queued.count == 2 && queued.allSatisfy { $0.rowId == created.id.uuidString.lowercased() })

        LowStockStubProtocol.own.withLock {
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
        #expect(mine.count == 2)
        #expect(Set((mine[1].data ?? [:]).keys) == ["low_threshold"] && jsonNumber(mine[1].data?["low_threshold"]) == 1)
        #expect(mine.allSatisfy { $0.data?["quantity"] == nil })
        #expect(try await h.outbox("pantry_item").isEmpty)
        #expect(await engine.currentPhase == .idle)
    }
}

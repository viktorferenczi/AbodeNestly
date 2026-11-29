import Contract
import Foundation
import ViewInspector
import Testing
import os
@testable import Core
@testable import Pantry
@testable import Sync

/// Like the other pantry offline suites' stubs, with its own handler so the suites can run side by side.
final class EatSoonStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

/// TESTING §6, the same steps as `web/e2e/PANT-05-eat-soon.offline.spec.ts` (and `PantryItemOfflineTests`): the network
/// throws, D3 still renders its groups from the local database, Used shows and queues its rows at once, `kick()` fails
/// without losing a row, and once the network returns the next kick pushes the movement and then the delete.
@MainActor
@Suite("PANT-05 offline", .serialized)
struct EatSoonOfflineTests {
    @Test("PANT-05: AC6 offline the groups render, Used queues a used movement and the delete, and both are pushed once the network returns")
    func offlineThenOnline() async throws {
        let bodies = OSAllocatedUnfairLock<[Data]>(initialState: [])
        EatSoonStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let tomorrow = PantryItems.iso(Calendar.current.date(byAdding: .day, value: 1, to: Date(timeIntervalSince1970: 1_800_000_000))!)
        let id = UUID()
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk", quantity: 2, expires: tomorrow))
        })
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: EatSoonStubProtocol.self), database: h.db, isOnline: { true })
        let settings = PantrySettingsModel(householdId: h.household, database: h.db, kick: { await engine.kick() })
        let model = PantryItemsModel(
            householdId: h.household, database: h.db, locations: settings, kick: { await engine.kick() },
            now: { Date(timeIntervalSince1970: 1_800_000_000) }, undoWindow: .milliseconds(20)
        )
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await h.settle { model.isReady }

        // The groups come from the local database while the network throws.
        #expect(model.eatSoon.map(\.key) == [.tomorrow])
        let view = try EatSoonView(model: model, isOnline: false).inspect()
        _ = try view.find(text: "Milk")

        model.finish(try #require(model.stored.first), reason: .used)
        #expect(model.visible.isEmpty && model.eatSoon.isEmpty)
        await h.settle { model.pending.isEmpty && model.stored.isEmpty }
        #expect(await engine.currentPhase == .offline)
        let queued = try await h.outbox("pantry_item")
        #expect(queued.map(\.op) == ["delta", "delete"] && queued.allSatisfy { $0.rowId == id.uuidString.lowercased() })

        EatSoonStubProtocol.own.withLock {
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
        let mine = try JSONDecoder().decode(SyncPushBody.self, from: pushed).mutations.filter { $0.table == "pantry_item" }
        #expect(mine.map(\.op) == ["delta", "delete"])
        #expect(mine[0].data?["reason"] == .string("used") && mine[0].data?["field"] == .string("quantity"))
        #expect(try await h.outbox("pantry_item").isEmpty)
        #expect(await engine.currentPhase == .idle)
    }
}

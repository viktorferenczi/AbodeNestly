import Contract
import Foundation
import Testing
import os
@testable import Core
@testable import Shopping
@testable import Sync

/// TESTING §6, the same steps as the web gate: check off a pantry-sourced line and answer Yes while the network throws; the
/// outbox holds the `restocked` delta and the local quantity moved. Then the network returns and the next kick pushes it.
@MainActor
@Suite("X2 offline", .serialized)
struct RestockGateOfflineTests {
    @Test("X2: a restock accepted offline is queued, then pushed once the network returns")
    func offlineThenOnline() async throws {
        let pantry = UUID()
        let bodies = OSAllocatedUnfairLock<[Data]>(initialState: [])
        OfflineStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let h = try await DetailHarness(seed: { db, list in
            try await db.upsert(table: "pantry_item", row: pantryRow(pantry, name: "Eggs", quantity: 3))
            try await db.upsert(table: "list_item", row: [
                "id": .string(UUID().uuidString.lowercased()), "list_id": .string(list.uuidString.lowercased()), "name": .string("Eggs"),
                "checked": .bool(false), "deleted_at": .null, "created_at": .string("2026-11-01T10:00:00.000Z"), "source": .string("pantry"),
                "pantry_item_id": .string(pantry.uuidString.lowercased()), "quantity": .double(2),
            ])
        })
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: OfflineStubProtocol.self), database: h.db, isOnline: { true })
        let model = ListDetailModel(
            householdId: h.household, listId: h.list, userId: h.user, database: h.db, kick: { await engine.kick() },
            undoWindow: .milliseconds(100)
        )
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        model.pantryOn = true
        await h.settle { model.unchecked.count == 1 }

        model.check(try #require(model.unchecked.first))
        await model.answerRestock(yes: true).value
        let queued = try await h.db.outboxForTesting().filter { $0.table == "pantry_item" && $0.op == "delta" }
        #expect(queued.count == 1)
        #expect(try await h.db.pantryQuantityForTesting(id: pantry) == 5)
        for _ in 0..<400 where await engine.currentPhase != .offline { try await Task.sleep(for: .milliseconds(5)) }
        #expect(await engine.currentPhase == .offline)

        OfflineStubProtocol.own.withLock {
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
        let delta = body.mutations.first { $0.table == "pantry_item" && $0.op == "delta" }
        #expect(delta?.rowId == pantry.uuidString.lowercased())
        #expect(delta?.data?["reason"] == .string("restocked"))
        #expect(try await h.db.outboxForTesting().filter { $0.table == "pantry_item" }.isEmpty)
        #expect(await engine.currentPhase == .idle)
    }
}

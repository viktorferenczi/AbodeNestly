import Contract
import Foundation
import Testing
import os
@testable import Core
@testable import Pantry
@testable import Sync

final class RecipesStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

/// TESTING §6, the same steps as the web `PANT-12-recipes.offline.spec.ts`: with the network throwing, a recipe is added, the
/// match comes from the local stock and Add missing queues one list item; then the network returns and one kick pushes the
/// recipe before its ingredients and the list item.
@MainActor
@Suite("PANT-12 offline", .serialized)
struct RecipesOfflineTests {
    @Test("PANT-12: AC6 a recipe added and used offline is matched from local stock, and everything is pushed once the network returns")
    func offlineThenOnline() async throws {
        let bodies = OSAllocatedUnfairLock<[Data]>(initialState: [])
        RecipesStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let household = UUID()
        let db = try await openSyncDatabase(household)
        try await db.upsert(table: "pantry_item", row: pantryRow(name: "Leek", quantity: 3))
        let list = UUID()
        try await db.upsert(table: "shopping_list", row: [
            "id": .string(list.uuidString.lowercased()), "name": .string("Groceries"), "created_at": .string("2027-01-01T00:00:00.000Z"),
            "deleted_at": .null,
        ])
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: RecipesStubProtocol.self), database: db, isOnline: { true })
        let model = RecipesModel(householdId: household, database: db, shoppingOn: true, kick: { await engine.kick() })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        for _ in 0..<2000 where !model.loaded { try? await Task.sleep(for: .milliseconds(5)) }
        let seeded = try await db.outboxForTesting().count

        let id = try #require(await model.save(
            editing: nil, name: "Leek soup", instructions: "",
            rows: [RecipeIngredientDraft(name: "Leek", quantity: "2"), RecipeIngredientDraft(name: "Cream", quantity: "1", unit: "dl")]
        ))
        #expect(await engine.currentPhase == .offline)
        for _ in 0..<2000 where model.source.ingredients.count != 2 { try? await Task.sleep(for: .milliseconds(5)) }
        let summary = try #require(model.summary(id: id))
        #expect(summary.have == 1 && summary.total == 2 && !summary.canMake)

        #expect(await model.addMissing(summary) == 1)
        let queued = try await db.outboxForTesting().dropFirst(seeded)
        #expect(queued.map(\.table) == ["recipe", "recipe_ingredient", "recipe_ingredient", "list_item"])

        RecipesStubProtocol.own.withLock {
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
        let mine = body.mutations.filter { ["recipe", "recipe_ingredient", "list_item"].contains($0.table) }
        #expect(mine.map(\.table) == ["recipe", "recipe_ingredient", "recipe_ingredient", "list_item"])
        #expect(mine.first?.data?["name"] == .string("Leek soup"))
        #expect(mine.last?.data?["source"] == .string("manual"))
        #expect(mine.last?.data?["name"] == .string("Cream"))
        #expect(try await db.outboxForTesting().dropFirst(seeded).isEmpty)
        #expect(await engine.currentPhase == .idle)
    }
}

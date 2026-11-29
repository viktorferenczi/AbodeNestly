import Foundation
import Testing
import os
@testable import Core
@testable import Pantry
@testable import Sync

/// Own stub handler, so the suites can run side by side.
final class PantryFilterStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

/// TESTING §6, PANT-06 AC4: with the network throwing, a failed `kick()` leaves search working on the local rows. Rows
/// seeded through the harness may be queued in the outbox, so the test asserts only on the filtered rows and the phase.
@MainActor
@Suite("PANT-06 offline", .serialized)
struct PantryFilterOfflineTests {
    @Test("PANT-06: AC4 offline, the search still filters the local rows")
    func offlineSearch() async throws {
        PantryFilterStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let h = try await LocationsHarness(searchDebounce: .milliseconds(30), seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Milk"))
            try await db.upsert(table: "pantry_item", row: pantryRow(name: "Peas"))
        })
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: PantryFilterStubProtocol.self), database: h.db, isOnline: { true })
        await h.settle { h.items.stored.count == 2 }

        await engine.kick()
        #expect(await engine.currentPhase == .offline)

        h.items.searchText = "pea"
        await h.settle { h.items.query == "pea" }
        #expect(h.items.groups(selected: nil).flatMap(\.items).map(\.name) == ["Peas"])
        h.items.searchText = "zzz"
        await h.settle { h.items.query == "zzz" }
        #expect(h.items.groups(selected: nil).flatMap(\.items).isEmpty)
        #expect(h.items.stored.count == 2)
    }
}

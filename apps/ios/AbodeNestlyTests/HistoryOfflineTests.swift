import Contract
import Foundation
import SwiftUI
import Testing
import ViewInspector
import os
@testable import Core
@testable import Pantry
@testable import Sync

/// Like the other pantry offline suites' stubs, with its own handler so the suites can run side by side.
final class HistoryStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

/// TESTING §6 for PANT-07, with the same steps as `PantryItemOfflineTests`: the network throws, a stepper minus queues a
/// `used` delta, and D2's History shows it at once as a pending row by You. The sheet reads the local database only.
@MainActor
@Suite("PANT-07 offline", .serialized)
struct HistoryOfflineTests {
    @Test("PANT-07: AC3 a delta queued while offline shows in History as Used, by You, waiting to sync")
    func queuedOffline() async throws {
        HistoryStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let id = UUID()
        let me = UUID()
        let h = try await LocationsHarness(seed: { db, _ in
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk", quantity: 2, unit: "pcs"))
        })
        let engine = LiveSyncEngine(transport: makeSyncHttpService(stub: HistoryStubProtocol.self), database: h.db, isOnline: { true })
        let settings = PantrySettingsModel(householdId: h.household, database: h.db, kick: { await engine.kick() })
        let model = PantryItemsModel(
            householdId: h.household, database: h.db, locations: settings, kick: { await engine.kick() },
            now: { Date(timeIntervalSince1970: 1_800_000_000) }, people: { PantryPeople(meId: me) }
        )
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await h.settle { model.isReady && model.stored.count == 1 }
        let item = try #require(model.stored.first)

        // Opened before the tap, so the row also proves the history follows the database live.
        let history = model.historyModel(for: item)
        let historyFollower = Task { await history.start() }
        defer { historyFollower.cancel() }
        await h.settle { history.loaded }
        #expect(history.rows.isEmpty)

        await model.consumeOne(item)
        // The commit's own kick may not have run yet; a kick of ours fails the same way, so the phase is settled either way.
        await engine.kick()
        for _ in 0..<400 where await engine.currentPhase != .offline { try? await Task.sleep(for: .milliseconds(5)) }
        #expect(await engine.currentPhase == .offline)
        await h.settle { history.rows.count == 1 }

        let row = try #require(history.rows.first)
        #expect(history.rows.count == 1 && row.pending && row.reason == "used" && row.delta == -1 && row.who == "You")
        #expect(model.historyModel(for: item) === history)

        let sheet = PantryItemSheet(
            item: item, locations: [], defaultLocationId: nil, today: "2027-01-15", history: history,
            onSave: { _ in true }, onClose: {}
        )
        let view = try sheet.inspect()
        let section = try #require(view.findAll(ViewType.Section.self).first { (try? $0.header().find(text: "History")) != nil })
        _ = try section.find(text: "Used")
        _ = try section.find(text: "−1 pcs")
        _ = try section.find(text: "You")
        _ = try section.find(text: "Waiting to sync")
    }
}

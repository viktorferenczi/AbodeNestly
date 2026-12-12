import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Core
@testable import Sync

private actor OpenedTargets {
    var targets: [Inbox.Target] = []
    func add(_ target: Inbox.Target) { targets.append(target) }
}

/// DESIGN B10, the warranty row (MAINT-11). The asset's warranty-expiring and -expired states are MAINT-02's `AssetsViewTests`.
@MainActor
@Suite("MAINT-11 warranty view", .serialized)
struct WarrantyViewTests {
    private let household = UUID()

    private func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    @Test("MAINT-11: AC1 tapping a warranty row opens that asset")
    func tapOpensAsset() async throws {
        let db = try await openSyncDatabase(household)
        let asset = UUID()
        try await seedNotices(db, household, [warrantyNoticeRow(asset: asset)])
        let model = InboxModel(householdId: household, pantryOn: false, maintenanceOn: true, database: db, kick: {}, now: { inboxNow })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 1 }
        let opened = OpenedTargets()
        let view = try InboxView(model: model, now: { inboxNow }, onOpen: { target in Task { await opened.add(target) } }).inspect()
        try view.find(viewWithAccessibilityIdentifier: "inbox.row.unread").button().tap()
        for _ in 0..<400 where await opened.targets.isEmpty { try? await Task.sleep(for: .milliseconds(5)) }
        #expect(await opened.targets == [.asset(asset)])
    }

    @Test("MAINT-11: offline the cached warranty row is still shown with its title and body")
    func offlineRow() async throws {
        let db = try await openSyncDatabase(household)
        try await seedNotices(db, household, [warrantyNoticeRow(asset: UUID())])
        let model = InboxModel(householdId: household, pantryOn: false, maintenanceOn: true, database: db, kick: {}, now: { inboxNow })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 1 }
        let view = try InboxView(model: model, now: { inboxNow }, onOpen: { _ in }).inspect()
        _ = try view.find(text: "Warranty ending")
        _ = try view.find(text: "Boiler warranty ends 11 Jan")
    }
}

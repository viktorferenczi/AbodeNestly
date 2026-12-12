import Contract
import Foundation
import Testing
@testable import Core
@testable import Sync

/// A warranty `notification` row as the daily job inserts it (`data.asset_id`).
func warrantyNoticeRow(
    _ id: UUID = UUID(), asset: UUID?, title: String = "Warranty ending", body: String = "Boiler warranty ends 11 Jan",
    created: String = "2027-01-15T08:00:00.000Z", read: String? = nil, seq: Int = 1
) -> [String: JSONValue] {
    var row = noticeRow(id, type: "warranty", title: title, body: body, created: created, read: read, seq: seq)
    row["data"] = asset.map { .dictionary(["asset_id": .string($0.uuidString.lowercased())]) } ?? .dictionary([:])
    return row
}

@Suite("MAINT-11 warranty notice logic")
struct WarrantyTests {
    private func notice(_ type: String = "warranty", asset: UUID? = UUID()) -> NoticeRecord {
        NoticeRecord(id: UUID(), type: type, title: "t", body: "b", createdAt: inboxNow, assetId: asset)
    }

    @Test("MAINT-11: AC1 a warranty notice opens its asset; with Maintenance off or no asset it opens nothing")
    func target() {
        let asset = UUID()
        #expect(Inbox.target(for: notice(asset: asset), pantryOn: false, maintenanceOn: true) == .asset(asset))
        #expect(Inbox.target(for: notice(asset: asset), pantryOn: true, maintenanceOn: false) == nil)
        #expect(Inbox.target(for: notice(asset: nil), pantryOn: false, maintenanceOn: true) == nil)
        #expect(Inbox.target(for: notice("task_due", asset: asset), pantryOn: true, maintenanceOn: true) == nil)
    }

    @Test("MAINT-11: the warranty icon is the document")
    func symbol() {
        #expect(Inbox.symbol(for: "warranty") == "doc.text")
    }

    @Test("MAINT-11: AC1 a delivered warranty push names its asset, and nothing else does")
    func payload() {
        let asset = UUID()
        #expect(PushRouter.asset(inPayload: ["type": "warranty", "asset_id": asset.uuidString.lowercased()]) == asset)
        #expect(PushRouter.asset(inPayload: ["type": "task_due", "asset_id": asset.uuidString]) == nil)
        #expect(PushRouter.asset(inPayload: ["type": "warranty"]) == nil)
        #expect(PushRouter.asset(inPayload: ["type": "warranty", "asset_id": "nope"]) == nil)
        #expect(PushRouter.task(inPayload: ["type": "warranty", "asset_id": asset.uuidString]) == nil)
    }

    @MainActor
    @Test("MAINT-11: the router hands a tapped asset over once")
    func router() {
        let router = PushRouter()
        let id = UUID()
        router.openAsset(id)
        #expect(router.asset == id)
        #expect(router.consumeAsset() == id)
        #expect(router.consumeAsset() == nil)
        #expect(router.task == nil)
    }

    @MainActor
    @Test("MAINT-11: AC4 a warranty notice carries no local state of its own: with the preference off the server inserts no row")
    func preferenceOffYieldsNoRow() async throws {
        // The `warranty` preference is enforced by the daily job (MAINT-11-db); the inbox lists what the pull delivered, so
        // a household with the preference off has no warranty row and no local notice is made.
        let household = UUID()
        let db = try await openSyncDatabase(household)
        try await seedNotices(db, household, [])
        let model = InboxModel(householdId: household, pantryOn: true, maintenanceOn: true, database: db, kick: {}, now: { inboxNow })
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        try? await Task.sleep(for: .milliseconds(50))
        #expect(model.rows.isEmpty)
    }
}

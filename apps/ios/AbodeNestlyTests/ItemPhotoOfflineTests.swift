import Contract
import Foundation
import Testing
import os
@testable import Core
@testable import Pantry
@testable import Sync

/// Like the other offline suites' stubs, with its own handler so the suites can run side by side.
final class ItemPhotoStubProtocol: SyncStubProtocol, @unchecked Sendable {
    static let own = OSAllocatedUnfairLock<Handler?>(initialState: nil)
    override class var store: OSAllocatedUnfairLock<Handler?> { own }
}

/// TESTING §6, the same steps as web's `PANT-10-photo.offline.spec.ts`: the item is created while the network throws, the photo
/// is picked and queued without an error and without a sign call; then the network returns, `kick()` pushes the item, the
/// model sees the item's outbox rows go (`observeEntitySync`) and the photo uploads by itself.
@MainActor
@Suite("PANT-10 offline", .serialized)
struct ItemPhotoOfflineTests {
    @Test("PANT-10: AC3 a photo picked offline for a not-yet-synced item uploads after the network is back and the item is pushed")
    func offlineThenOnline() async throws {
        ItemPhotoStubProtocol.own.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
        let service = makeSyncHttpService(stub: ItemPhotoStubProtocol.self)
        let household = UUID()
        let root = switcherTempRoot()
        let db = HouseholdDatabase(rootURL: root)
        try await db.open(householdId: household)
        try await seedDefaultLocations(db, household)
        let engine = LiveSyncEngine(transport: service, database: db, isOnline: { true })
        let settings = PantrySettingsModel(householdId: household, database: db, kick: { await engine.kick() })
        let items = PantryItemsModel(householdId: household, database: db, locations: settings, kick: { await engine.kick() })
        let followers = [Task { await settings.start() }, Task { await items.start() }]
        defer { followers.forEach { $0.cancel() } }
        for _ in 0..<2000 where !(settings.loaded && items.isReady) { try await Task.sleep(for: .milliseconds(5)) }

        #expect(await items.create(itemFields("Milk", location: settings.rows.first?.id)))
        for _ in 0..<2000 where items.stored.count != 1 { try await Task.sleep(for: .milliseconds(5)) }
        let itemId = try #require(items.stored.first?.id)
        for _ in 0..<400 where await engine.currentPhase != .offline { try await Task.sleep(for: .milliseconds(5)) }
        #expect(try await db.outboxForTesting().isEmpty == false)

        let api = FakeApiService()
        let auth = FakeAuthService()
        auth.setAttachmentURL(URL(string: "https://signed.test/photo.jpg"))
        api.setSignResult(.success(SignedUpload(attachmentId: UUID(), uploadURL: URL(string: "https://upload.test/o")!, storagePath: "h/pantry_item/e/a.jpg")))
        let picker = AttachmentPicker(
            householdId: household, entity: .pantryItem, entityId: itemId, userId: UUID(), photoOnly: true,
            database: db, api: api, auth: auth, isOnline: { true }
        )
        let watcher = Task { await picker.observeEntitySync() }
        defer { watcher.cancel() }

        // The device thinks it is online, but the item is still in the sync outbox: the pick is queued, never signed.
        await picker.pick(data: jpeg, filename: "milk.jpg", mime: "image/jpeg")
        #expect(picker.state == .queued && picker.queued.count == 1)
        #expect(api.calls.isEmpty)

        // The network returns: the push carries the item, its outbox rows go, and the queued photo uploads.
        ItemPhotoStubProtocol.own.withLock {
            $0 = { request in
                if request.httpMethod == "POST" {
                    let ids = ((try? JSONDecoder().decode(SyncPushBody.self, from: bodyData(of: request)))?.mutations.map(\.id)) ?? []
                    return (200, try JSONEncoder().encode(SyncPushResult(applied: ids)))
                }
                return (200, Data(#"{"cursor":1,"has_more":false,"changes":{}}"#.utf8))
            }
        }
        await engine.kick()
        for _ in 0..<2000 where picker.state != .idle { try await Task.sleep(for: .milliseconds(5)) }
        #expect(try await db.outboxForTesting().isEmpty)
        #expect(picker.state == .idle)
        #expect(api.calls.count == 2)
        #expect(try await db.pendingAttachmentUploads(householdId: household).isEmpty)
        #expect(try await db.attachments(householdId: household, entity: "pantry_item", entityId: itemId).count == 1)
    }
}

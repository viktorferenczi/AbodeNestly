import Contract
import Foundation
import Testing
@testable import Core
@testable import Sync

/// TESTING §6, the same steps as web's `PANT-10-photo.offline.spec.ts`: the item exists only on this device, the photo is
/// picked offline and queued without an error, the network returns, the item is pushed, and then the photo uploads.
@MainActor
@Suite("PANT-10 offline", .serialized)
struct ItemPhotoOfflineTests {
    @Test("PANT-10: AC3 a photo picked offline for a not-yet-synced item uploads only after the network is back and the item is pushed")
    func offlineThenOnline() async throws {
        let h = try await AttachmentHarness(online: false)
        let box = h.online
        let model = AttachmentPicker(
            householdId: h.householdId, entity: .pantryItem, entityId: h.entityId, userId: h.user, photoOnly: true,
            database: h.database, api: h.api, auth: h.auth, isOnline: { box.value }
        )
        try await h.database.enqueueForTesting(table: "pantry_item", rowId: h.entityId)

        await model.pick(data: jpeg, filename: "milk.jpg", mime: "image/jpeg")
        #expect(model.state == .queued)
        #expect(model.queued.count == 1)
        #expect(h.api.calls.isEmpty)
        #expect(try await h.pendingCount() == 1)

        // Network back, item not pushed yet: still queued, still no sign, no error.
        box.value = true
        await model.drain()
        #expect(model.state == .queued && h.api.calls.isEmpty)

        // The item is pushed: the photo goes out and the queue empties.
        try await h.database.removeOutboxForTesting()
        h.api.setSignResult(.success(SignedUpload(attachmentId: UUID(), uploadURL: URL(string: "https://upload.test/o")!, storagePath: "h/pantry_item/e/a.jpg")))
        await model.drain()
        #expect(model.state == .idle)
        #expect(try await h.pendingCount() == 0)
        #expect(try await h.stored().count == 1)
    }
}

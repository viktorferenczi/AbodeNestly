import Contract
import Foundation
import Testing
@testable import Core
@testable import Sync

/// PANT-10: the CORE-11 control as the pantry item sheet hosts it (photo only, removable, behind an unsynced item).
@MainActor
private struct PhotoHarness {
    let base: AttachmentHarness
    let model: AttachmentPicker

    init(online: Bool = true) async throws {
        base = try await AttachmentHarness(online: online)
        let box = base.online
        model = AttachmentPicker(
            householdId: base.householdId, entity: .pantryItem, entityId: base.entityId, userId: base.user, photoOnly: true,
            database: base.database, api: base.api, auth: base.auth, isOnline: { box.value }
        )
    }

    func signs(_ id: UUID = UUID()) {
        base.api.setSignResult(.success(SignedUpload(attachmentId: id, uploadURL: URL(string: "https://upload.test/o")!, storagePath: "h/pantry_item/e/\(id.uuidString.lowercased()).jpg")))
    }
}

@MainActor
@Suite("PANT-10 item photo")
struct ItemPhotoTests {
    @Test("PANT-10: AC3 offline the pick for a pantry item is queued and sign is never called")
    func offlineQueues() async throws {
        let h = try await PhotoHarness(online: false)
        await h.model.pick(data: jpeg, filename: "milk.jpg", mime: "image/jpeg")
        #expect(h.model.state == .queued)
        #expect(h.base.api.calls.isEmpty)
        #expect(try await h.base.pendingCount() == 1)
    }

    @Test("PANT-10: AC1 an online pick signs for this pantry item and records the photo")
    func onlineUploads() async throws {
        let h = try await PhotoHarness()
        let id = UUID()
        h.signs(id)
        await h.model.pick(data: jpeg, filename: "milk.jpg", mime: "image/jpeg")
        #expect(h.model.state == .idle)
        guard case .signAttachment(_, let entity, let entityId, _, _, _)? = h.base.api.calls.first else {
            Issue.record("sign was not called")
            return
        }
        #expect(entity == "pantry_item" && entityId == h.base.entityId)
        #expect(try await h.base.stored().map(\.id) == [id])
    }

    @Test("PANT-10: a photo-only control refuses a PDF with the photo message and calls nothing")
    func photoOnlyRefusesPDF() async throws {
        let h = try await PhotoHarness()
        await h.model.pick(data: Data([0x25, 0x50, 0x44, 0x46]), filename: "warranty.pdf", mime: "application/pdf")
        #expect(h.model.state == .error("Choose a photo up to 25 MB."))
        #expect(h.base.api.calls.isEmpty)
        #expect(!h.model.canRetry)
    }

    @Test("PANT-10: a pick for an item still in the sync outbox is queued, not signed, and uploads once the item is pushed")
    func queuedBehindUnsyncedItem() async throws {
        let h = try await PhotoHarness()
        try await h.base.database.enqueueForTesting(table: "pantry_item", rowId: h.base.entityId)
        await h.model.pick(data: jpeg, filename: "milk.jpg", mime: "image/jpeg")
        #expect(h.model.state == .queued)
        #expect(h.base.api.calls.isEmpty)

        // Online again but the item is still waiting: the drain leaves the pick alone, with no error.
        await h.model.drain()
        #expect(h.model.state == .queued)
        #expect(h.base.api.calls.isEmpty)

        // The sync run pushed the item: the outbox is empty and the queued photo goes out.
        try await h.base.database.removeOutboxForTesting()
        h.signs()
        await h.model.drain()
        #expect(h.model.state == .idle)
        #expect(h.base.api.calls.count == 2)
        #expect(try await h.base.pendingCount() == 0)
        #expect(try await h.base.stored().count == 1)
    }

    @Test("PANT-10: AC4 Remove asks first; Keep changes nothing; Remove soft-deletes on the server, then locally")
    func removeFlow() async throws {
        let h = try await PhotoHarness()
        let id = UUID()
        h.signs(id)
        await h.model.pick(data: jpeg, filename: "milk.jpg", mime: "image/jpeg")
        h.model.askRemove(id)
        #expect(h.model.confirmingRemoval == id)
        h.model.keepPhoto()
        #expect(h.model.confirmingRemoval == nil && h.model.attachments.count == 1)
        #expect(!h.base.auth.calls.contains(.deleteAttachment(id: id)))

        h.model.askRemove(id)
        await h.model.remove(id)
        #expect(h.base.auth.calls.contains(.deleteAttachment(id: id)))
        #expect(h.model.attachments.isEmpty && h.model.confirmingRemoval == nil && !h.model.removeFailed)
        #expect(try await h.base.stored().isEmpty)
    }

    @Test("PANT-10: a failed remove keeps the photo and the confirm, and Remove tries again")
    func removeFailureKeeps() async throws {
        let h = try await PhotoHarness()
        let id = UUID()
        h.signs(id)
        await h.model.pick(data: jpeg, filename: "milk.jpg", mime: "image/jpeg")
        h.base.auth.setDeleteAttachmentResult(.failure(.unknown))
        h.model.askRemove(id)
        await h.model.remove(id)
        #expect(h.model.removeFailed && h.model.confirmingRemoval == id && h.model.attachments.count == 1)
        #expect(try await h.base.stored().count == 1)

        h.base.auth.setDeleteAttachmentResult(.success(()))
        await h.model.remove(id)
        #expect(!h.model.removeFailed && h.model.attachments.isEmpty)
    }
}

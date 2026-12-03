import Contract
import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Core
@testable import Pantry
@testable import Sync

private let today = "2027-01-15"

@MainActor
private func sheet(item: PantryItemRow?, photo: ((PantryItemRow) -> AnyView)?) -> PantryItemSheet {
    PantryItemSheet(
        item: item, locations: [LocationRow(id: UUID(), name: "Fridge", kind: .fridge)], defaultLocationId: nil, today: today,
        photo: photo, onSave: { _ in true }, onClose: {}
    )
}

@MainActor
private func stub(_ item: PantryItemRow) -> AnyView { AnyView(Text("photo area").accessibilityIdentifier("photo.stub")) }

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

@MainActor
@Suite("PANT-10 item photo view", .serialized)
struct ItemPhotoViewTests {
    @Test("PANT-10: edit hosts the photo control, new shows the hint and no control")
    func editAndNew() throws {
        let milk = PantryItemRow(id: UUID(), name: "Milk", addedAt: today)
        let edit = try sheet(item: milk, photo: stub(_:)).inspect()
        #expect(has(edit, "photo.stub") && !has(edit, "photo.hint"))

        let new = try sheet(item: nil, photo: stub(_:)).inspect()
        #expect(try new.find(viewWithAccessibilityIdentifier: "photo.hint").text().string() == "Save the item to add a photo")
        #expect(!has(new, "photo.stub"))
    }

    @Test("PANT-10: without a photo host the sheet has no photo area")
    func noHost() throws {
        let milk = PantryItemRow(id: UUID(), name: "Milk", addedAt: today)
        #expect(!has(try sheet(item: milk, photo: nil).inspect(), "photo.stub"))
        #expect(!has(try sheet(item: nil, photo: nil).inspect(), "photo.hint"))
    }

    @Test("PANT-10: the photo control has Add photo, no Add PDF, and a Remove photo with a confirm")
    func controlWithRemove() async throws {
        let h = try await AttachmentHarness()
        let photoModel = AttachmentPicker(
            householdId: h.householdId, entity: .pantryItem, entityId: h.entityId, userId: h.user, photoOnly: true,
            database: h.database, api: h.api, auth: h.auth, isOnline: { true }
        )
        let id = UUID()
        h.api.setSignResult(.success(SignedUpload(attachmentId: id, uploadURL: URL(string: "https://upload.test/o")!, storagePath: "h/pantry_item/e/a.jpg")))
        await photoModel.pick(data: jpeg, filename: "milk.jpg", mime: "image/jpeg")

        var view = try AttachmentPickerView(model: photoModel, removable: true).inspect()
        _ = try view.find(viewWithAccessibilityIdentifier: "attachments.photo")
        #expect((try? view.find(viewWithAccessibilityIdentifier: "attachments.pdf")) == nil)
        try view.find(viewWithAccessibilityIdentifier: "attachments.remove").button().tap()

        view = try AttachmentPickerView(model: photoModel, removable: true).inspect()
        #expect(try view.find(text: "Remove this photo?").string() == "Remove this photo?")
        try view.find(viewWithAccessibilityIdentifier: "attachments.keep").button().tap()
        #expect(photoModel.confirmingRemoval == nil && photoModel.attachments.count == 1)

        photoModel.askRemove(id)
        view = try AttachmentPickerView(model: photoModel, removable: true).inspect()
        try view.find(viewWithAccessibilityIdentifier: "attachments.removeConfirm").button().tap()
        for _ in 0..<500 where !photoModel.attachments.isEmpty { try await Task.sleep(for: .milliseconds(5)) }
        #expect(photoModel.attachments.isEmpty)
        view = try AttachmentPickerView(model: photoModel, removable: true).inspect()
        #expect((try? view.find(viewWithAccessibilityIdentifier: "attachments.item")) == nil)
    }

    @Test("PANT-10: offline Remove photo is disabled and says to connect")
    func offlineRemove() async throws {
        let h = try await AttachmentHarness()
        h.api.setSignResult(.success(SignedUpload(attachmentId: UUID(), uploadURL: URL(string: "https://upload.test/o")!, storagePath: "h/pantry_item/e/a.jpg")))
        await h.model.pick(data: jpeg, filename: "milk.jpg", mime: "image/jpeg")
        let view = try AttachmentPickerView(model: h.model, removable: true, isOnline: false).inspect()
        #expect(try view.find(viewWithAccessibilityIdentifier: "attachments.remove").button().isDisabled())
        #expect(try view.find(viewWithAccessibilityIdentifier: "attachments.removeOffline").text().string() == "Connect to remove this photo")
    }

    @Test("PANT-10: a failed remove shows its error once, and with two photos the offline note shows once")
    func removeErrorAndSingleNote() async throws {
        let h = try await AttachmentHarness()
        var ids: [UUID] = []
        for _ in 0..<2 {
            let id = UUID()
            ids.append(id)
            h.api.setSignResult(.success(SignedUpload(attachmentId: id, uploadURL: URL(string: "https://upload.test/o")!, storagePath: "h/pantry_item/e/\(id.uuidString.lowercased()).jpg")))
            await h.model.pick(data: jpeg, filename: "milk.jpg", mime: "image/jpeg")
        }
        #expect(h.model.attachments.count == 2)
        let offline = try AttachmentPickerView(model: h.model, removable: true, isOnline: false).inspect()
        #expect(offline.findAll(ViewType.Text.self).filter { (try? $0.string()) == "Connect to remove this photo" }.count == 1)

        h.auth.setDeleteAttachmentResult(.failure(.unknown))
        h.model.askRemove(ids[0])
        await h.model.remove(ids[0])
        let failed = try AttachmentPickerView(model: h.model, removable: true).inspect()
        #expect(try failed.find(viewWithAccessibilityIdentifier: "attachments.removeError").text().string() == "Could not remove the photo.")
        #expect(h.model.attachments.count == 2)
    }
}

import Contract
import PhotosUI
import SwiftUI
import UI
import UniformTypeIdentifiers

/// The shared attachment control (CORE-11) that pantry item, log entry and asset screens host. `enabled` is the
/// entity's module flag: off renders nothing (SPEC §9 X7).
public struct AttachmentPickerView: View {
    let model: AttachmentPicker
    let enabled: Bool
    /// PANT-10: each stored photo gets "Remove photo" with an inline confirm. Needs the network, so it is off offline.
    let removable: Bool
    let isOnline: Bool
    @State private var photoItem: PhotosPickerItem?
    @State private var choosingPDF = false

    public init(model: AttachmentPicker, enabled: Bool = true, removable: Bool = false, isOnline: Bool = true) {
        self.model = model
        self.enabled = enabled
        self.removable = removable
        self.isOnline = isOnline
    }

    public var body: some View {
        if enabled {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    PhotosPicker(selection: $photoItem, matching: .images) {
                        Label("Add photo", systemImage: "photo")
                            .frame(minHeight: Tokens.minTouchTarget)
                    }
                    .buttonStyle(.borderless)
                    .accessibilityIdentifier("attachments.photo")
                    if !model.photoOnly {
                        Button {
                            choosingPDF = true
                        } label: {
                            Label("Add PDF", systemImage: "doc")
                                .frame(minHeight: Tokens.minTouchTarget)
                        }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("attachments.pdf")
                    }
                }
                .disabled(model.state == .uploading)
                status
                list
            }
            .task { await model.start() }
            .task { await model.observe() }
            .task { await model.observeEntitySync() }
            // The network came back while the sheet stayed open: upload what was queued meanwhile.
            .onChange(of: isOnline) { _, online in
                if online { Task { await model.drain() } }
            }
            .onChange(of: photoItem) { _, item in
                guard let item else { return }
                Task {
                    await pickPhoto(item)
                    photoItem = nil
                }
            }
            .fileImporter(isPresented: $choosingPDF, allowedContentTypes: [.pdf]) { result in
                guard case .success(let url) = result else { return }
                Task { await pickPDF(url) }
            }
        }
    }

    @ViewBuilder
    private var status: some View {
        switch model.state {
        case .idle:
            Color.clear.frame(height: 0).accessibilityIdentifier("attachments.idle")
        case .uploading:
            Text("Uploading…").font(.footnote).foregroundStyle(Tokens.text2)
                .accessibilityIdentifier("attachments.uploading")
        case .queued:
            Text("Will upload when you're online").font(.footnote).foregroundStyle(Tokens.text2)
                .accessibilityIdentifier("attachments.queued")
        case .error(let message):
            HStack {
                Text(message).font(.footnote).foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("attachments.error")
                if model.canRetry {
                    Button("Retry") { Task { await model.retry() } }
                        .buttonStyle(.borderless)
                        .frame(minHeight: Tokens.minTouchTarget)
                        .accessibilityIdentifier("attachments.retry")
                }
            }
        }
    }

    private var list: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(model.attachments) { attachment in
                VStack(alignment: .leading, spacing: 8) {
                    row(for: attachment)
                    if removable { removal(of: attachment) }
                }
                .accessibilityIdentifier("attachments.item")
            }
            if removable && !isOnline && !model.attachments.isEmpty {
                Text(Self.offlineNote).font(.footnote).foregroundStyle(Tokens.text2)
                    .accessibilityIdentifier("attachments.removeOffline")
            }
            if model.removeFailed {
                Text(AttachmentPicker.removeFailedMessage).font(.footnote).foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("attachments.removeError")
            }
            ForEach(model.queued) { upload in
                Text(upload.filename).font(.body)
                    .accessibilityIdentifier("attachments.queuedItem")
            }
        }
    }

    @ViewBuilder
    private func removal(of attachment: Attachment) -> some View {
        if model.confirmingRemoval == attachment.id {
            HStack(spacing: 12) {
                Text("Remove this photo?")
                Button("Remove") { Task { await model.remove(attachment.id) } }
                    .disabled(model.removing || !isOnline)
                    .buttonStyle(.borderless)
                    .frame(minHeight: Tokens.minTouchTarget)
                    .accessibilityHint(isOnline ? "" : Self.offlineNote)
                    .accessibilityIdentifier("attachments.removeConfirm")
                Button("Keep") { model.keepPhoto() }
                    .disabled(model.removing)
                    .buttonStyle(.borderless)
                    .frame(minHeight: Tokens.minTouchTarget)
                    .accessibilityIdentifier("attachments.keep")
            }
        } else {
            Button("Remove photo") { model.askRemove(attachment.id) }
                .disabled(!isOnline)
                .buttonStyle(.borderless)
                .frame(minHeight: Tokens.minTouchTarget)
                .accessibilityHint(isOnline ? "" : Self.offlineNote)
                .accessibilityIdentifier("attachments.remove")
        }
    }

    static let offlineNote = "Connect to remove this photo"

    @ViewBuilder
    private func row(for attachment: Attachment) -> some View {
        if attachment.mime.hasPrefix("image/") {
            if let url = model.thumbnails[attachment.id] {
                AsyncImage(url: url) { phase in
                    if let image = phase.image {
                        image.resizable().scaledToFill()
                    } else {
                        Tokens.surface2
                    }
                }
                .frame(width: 96, height: 96)
                .clipShape(RoundedRectangle(cornerRadius: Tokens.cardRadius))
                .accessibilityLabel(name(of: attachment))
            } else {
                Tokens.surface2
                    .frame(width: 96, height: 96)
                    .clipShape(RoundedRectangle(cornerRadius: Tokens.cardRadius))
                    .accessibilityLabel(name(of: attachment))
            }
        } else {
            Text(name(of: attachment))
                .font(.body)
        }
    }

    private func name(of attachment: Attachment) -> String {
        attachment.storagePath.split(separator: "/").last.map(String.init) ?? "Photo"
    }

    private func pickPhoto(_ item: PhotosPickerItem) async {
        let data = try? await item.loadTransferable(type: Data.self)
        let type = item.supportedContentTypes.first { $0.conforms(to: .image) }
        await model.pickPhoto(data: data, mime: type?.preferredMIMEType, fileExtension: type?.preferredFilenameExtension)
    }

    private func pickPDF(_ url: URL) async {
        // The importer hands over a security-scoped URL.
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        await model.pickPDF(at: url)
    }
}

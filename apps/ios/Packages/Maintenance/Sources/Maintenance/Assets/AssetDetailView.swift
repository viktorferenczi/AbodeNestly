import SwiftUI
import Sync
import UI

/// DESIGN E9: the asset's fields, its warranty badge, its files (the CORE-11 control the app passes in as `files`, since
/// a module does not link Core) and the tasks for it, with Edit opening E11. QR label and cost totals are MAINT-14 and
/// MAINT-10. Fully offline; a new file waits in the attachment queue until online.
public struct AssetDetailView: View {
    @Bindable private var model: AssetsModel
    private let assetId: UUID
    private let isOnline: Bool
    private let files: (AssetRow) -> AnyView
    @State private var editing = false

    public init(model: AssetsModel, assetId: UUID, isOnline: Bool, files: @escaping (AssetRow) -> AnyView) {
        self.model = model
        self.assetId = assetId
        self.isOnline = isOnline
        self.files = files
    }

    public var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if let row = model.asset(assetId) {
                content(row)
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle(model.asset(assetId)?.name ?? "Asset")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if model.asset(assetId) != nil {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Edit") { editing = true }.accessibilityIdentifier("asset.detail.edit")
                }
            }
        }
        .sheet(isPresented: $editing) {
            if let row = model.asset(assetId) {
                NavigationStack {
                    AssetFormView(draft: AssetFormView.Draft(form: AssetForm(row)), houses: model.houses) { form in
                        let saved = await model.save(id: row.id, form: form)
                        if saved { editing = false }
                        return saved
                    }
                    .navigationTitle("Edit asset")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Cancel") { editing = false }.accessibilityIdentifier("asset.sheet.cancel")
                        }
                    }
                }
            }
        }
        .accessibilityIdentifier("asset.detail")
    }

    private func content(_ row: AssetRow) -> some View {
        let warranty = model.warranty(row)
        return List {
            Section {
                field("Kind", row.kind)
                field("Brand", row.brand)
                field("Model", row.model)
                field("Serial", row.serial, id: "serial")
                field("Room", row.room)
            }
            Section {
                field("Purchased", row.purchaseDate.flatMap(Assets.day).map { Assets.display(day: $0) })
                field("Price", row.purchasePrice.map { $0.formatted(.currency(code: model.currency)) })
                if let caption = warranty.caption {
                    Text(caption)
                        .foregroundStyle(WarrantyColor.of(warranty))
                        .accessibilityIdentifier(WarrantyColor.identifier(warranty))
                }
            }
            if let notes = row.notes, !notes.isEmpty {
                Section("Notes") { Text(notes).accessibilityIdentifier("asset.detail.notes") }
            }
            Section("Files") { files(row) }
            Section("Tasks") {
                // MAINT-03 and MAINT-04 add the tasks of this asset; until one exists the state is `no-tasks`.
                Text("No tasks for this asset yet")
                    .foregroundStyle(Tokens.text2)
                    .accessibilityIdentifier("asset.detail.noTasks")
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
    }

    /// A label and its value; nothing when the value is not set. The serial can be selected and copied.
    @ViewBuilder
    private func field(_ label: String, _ value: String?, id: String? = nil) -> some View {
        if let value, !value.isEmpty {
            HStack {
                Text(label).foregroundStyle(Tokens.text2)
                Spacer()
                Text(value)
                    .foregroundStyle(Tokens.text)
                    .textSelection(.enabled)
                    .multilineTextAlignment(.trailing)
                    .accessibilityIdentifier("asset.detail.\(id ?? label.lowercased())")
            }
        }
    }
}

import SwiftUI
import Sync
import UI

/// DESIGN E12. With no house the form is shown empty; once there is one the houses are listed (a tap edits one in a
/// sheet) and "+" opens an empty sheet. Fully offline: it only reads and writes the local database.
public struct HouseView: View {
    @Bindable private var model: HouseModel
    private let isOnline: Bool
    /// `nil` when closed; `.new` or an existing house when the sheet is open.
    @State private var sheet: Sheet?

    enum Sheet: Identifiable {
        case new
        case edit(HouseRow)

        var id: String {
            switch self {
            case .new: "new"
            case .edit(let row): row.id.uuidString
            }
        }
    }

    public init(model: HouseModel, isOnline: Bool) {
        self.model = model
        self.isOnline = isOnline
    }

    public var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if model.loaded {
                if model.houses.isEmpty {
                    HouseFormView { form in await model.save(id: nil, form: form) }
                        .accessibilityIdentifier("house.first")
                } else {
                    populated
                }
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("House")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if !model.houses.isEmpty {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { sheet = .new } label: { Image(systemName: "plus") }
                        .accessibilityLabel("New house")
                        .accessibilityIdentifier("house.new")
                }
            }
        }
        .sheet(item: $sheet) { sheet in
            NavigationStack {
                HouseFormView(draft: HouseFormView.Draft(form: form(for: sheet))) { form in
                    let saved = await model.save(id: id(for: sheet), form: form)
                    if saved { self.sheet = nil }
                    return saved
                }
                .navigationTitle(id(for: sheet) == nil ? "New house" : "Edit house")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { self.sheet = nil }.accessibilityIdentifier("house.sheet.cancel")
                    }
                }
            }
        }
        .task { await model.start() }
        .accessibilityIdentifier("house.screen")
    }

    private func form(for sheet: Sheet) -> HouseForm {
        if case .edit(let row) = sheet { HouseForm(row) } else { HouseForm() }
    }

    private func id(for sheet: Sheet) -> UUID? {
        if case .edit(let row) = sheet { row.id } else { nil }
    }

    private var populated: some View {
        List {
            ForEach(model.houses) { row in
                VStack(alignment: .leading, spacing: 2) {
                    Text(row.name).foregroundStyle(Tokens.text)
                    if let detail = Self.detail(row) {
                        Text(detail)
                            .font(.footnote)
                            .foregroundStyle(Tokens.text2)
                            .accessibilityIdentifier("house.row.detail")
                    }
                }
                .frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget, alignment: .leading)
                .contentShape(Rectangle())
                .onTapGesture { sheet = .edit(row) }
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isButton)
                .accessibilityIdentifier("house.row")
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
    }

    /// "1 Main St · built 1987"; nothing when neither is set.
    static func detail(_ row: HouseRow) -> String? {
        let parts = [row.address, row.buildYear.map { "built \($0)" }].compactMap { $0 }.filter { !$0.isEmpty }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}

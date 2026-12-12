import SwiftUI
import Sync
import UI

/// DESIGN E13: the contractors with their trade, a phone that dials and an email that opens the mail composer; "+" adds
/// one and a tap on the name edits it. `open` hands a `tel:` or `mailto:` URL to the system. Fully offline: it only reads
/// and writes the local database.
public struct ContractorsView: View {
    @Bindable private var model: ContractorsModel
    private let isOnline: Bool
    private let open: (URL) -> Void
    /// `nil` when closed; `.new` or an existing contractor when the sheet is open.
    @State private var sheet: Sheet?

    enum Sheet: Identifiable {
        case new
        case edit(ContractorRow)

        var id: String {
            switch self {
            case .new: "new"
            case .edit(let row): row.id.uuidString
            }
        }
    }

    public init(model: ContractorsModel, isOnline: Bool, open: @escaping (URL) -> Void) {
        self.model = model
        self.isOnline = isOnline
        self.open = open
    }

    public var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if model.loaded {
                if model.contractors.isEmpty { emptyState } else { list }
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("Contractors")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { sheet = .new } label: { Image(systemName: "plus") }
                    .accessibilityLabel("New contractor")
                    .accessibilityIdentifier("contractors.new")
            }
        }
        .sheet(item: $sheet) { sheet in
            NavigationStack {
                ContractorFormView(draft: ContractorFormView.Draft(form: form(for: sheet))) { form in
                    let saved = await model.save(id: id(for: sheet), form: form)
                    if saved { self.sheet = nil }
                    return saved
                }
                .navigationTitle(id(for: sheet) == nil ? "New contractor" : "Edit contractor")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { self.sheet = nil }.accessibilityIdentifier("contractor.sheet.cancel")
                    }
                }
            }
        }
        .task { await model.start() }
        .accessibilityIdentifier("contractors.screen")
    }

    private func form(for sheet: Sheet) -> ContractorForm {
        if case .edit(let row) = sheet { ContractorForm(row) } else { ContractorForm() }
    }

    private func id(for sheet: Sheet) -> UUID? {
        if case .edit(let row) = sheet { row.id } else { nil }
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Text("No contractors yet")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("Keep the plumber's and the electrician's numbers where the whole household can find them.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
            Button("Add your first contractor") { sheet = .new }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("contractors.first")
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("contractors.empty")
    }

    private var list: some View {
        List {
            ForEach(model.contractors) { row in
                VStack(alignment: .leading, spacing: 4) {
                    Button { sheet = .edit(row) } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(row.name).foregroundStyle(Tokens.text)
                            if let trade = Contractors.subtitle(row) {
                                Text(trade).font(.footnote).foregroundStyle(Tokens.text2)
                                    .accessibilityIdentifier("contractors.row.trade")
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("contractors.row.name")
                    if let phone = row.phone, let url = Contractors.dialURL(phone) {
                        Button { open(url) } label: { Label(phone, systemImage: "phone") }
                            .buttonStyle(.borderless)
                            .frame(minHeight: Tokens.minTouchTarget, alignment: .leading)
                            .accessibilityIdentifier("contractors.row.phone")
                    }
                    if let email = row.email, let url = Contractors.mailURL(email) {
                        Button { open(url) } label: { Label(email, systemImage: "envelope") }
                            .buttonStyle(.borderless)
                            .frame(minHeight: Tokens.minTouchTarget, alignment: .leading)
                            .accessibilityIdentifier("contractors.row.email")
                    }
                    if let notes = row.notes, !notes.isEmpty {
                        Text(notes).font(.footnote).foregroundStyle(Tokens.text2)
                            .accessibilityIdentifier("contractors.row.notes")
                    }
                }
                .frame(minHeight: Tokens.minTouchTarget, alignment: .leading)
                .accessibilityIdentifier("contractors.row")
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .accessibilityIdentifier("contractors.list")
    }
}

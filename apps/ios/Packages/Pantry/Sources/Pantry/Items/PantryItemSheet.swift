import Observation
import SwiftUI
import Sync
import UI

/// DESIGN D2, PANT-02 part: name, unit, location, added, expiry and note, with Delete on an existing item. Quantity is
/// read-only text until PANT-03's stepper: there is no raw quantity field, and `quantity` is never written. States:
/// `new`, `edit` and `expired` (an "Expired" line at the top when the expiry is before today). `item` is the row as it was
/// when the sheet opened, so a pull cannot change the diff the save writes. `onSave` returns whether it was stored; the
/// sheet stays open with a message when it was not. Web twin: `web/src/pantry/PantryItemSheet.tsx`.
struct PantryItemSheet: View {
    /// The fields and the save state live in an object so a component test can fill them in (a `@State` outside a
    /// hosted view is a constant).
    @Observable
    @MainActor
    final class Draft {
        var name: String
        var unit: String
        var locationId: UUID?
        var added: Date
        var hasExpiry: Bool
        var expires: Date
        var note: String
        var busy = false
        var failed = false
        /// "Enter a name" waits until something was typed or Return was pressed.
        var dirty: Bool

        init(item: PantryItemRow?, defaultLocationId: UUID?, today: String, places: [LocationRow]) {
            let start = PantryItems.date(today) ?? Date()
            name = item?.name ?? ""
            unit = item?.unit ?? ""
            // A place that was deleted elsewhere is not offered, so the item reads "No location".
            let wanted = item == nil ? defaultLocationId : item?.locationId
            locationId = places.contains { $0.id == wanted } ? wanted : nil
            added = item.flatMap { PantryItems.date($0.addedAt) } ?? start
            hasExpiry = item?.expiresAt != nil
            expires = item?.expiresAt.flatMap { PantryItems.date($0) } ?? start
            note = item?.note ?? ""
            dirty = !(item?.name ?? "").isEmpty
        }

        /// What gets stored: trimmed, blanks as `nil`. A location that is no longer offered reads "No location".
        func fields(offering places: [LocationRow]) -> PantryItemFields {
            func trimmed(_ text: String) -> String? {
                let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
                return value.isEmpty ? nil : value
            }
            let place = places.contains { $0.id == locationId } ? locationId : nil
            return PantryItemFields(
                name: name.trimmingCharacters(in: .whitespacesAndNewlines), unit: trimmed(unit), locationId: place,
                addedAt: PantryItems.iso(added), expiresAt: hasExpiry ? PantryItems.iso(expires) : nil, note: trimmed(note)
            )
        }
    }

    let item: PantryItemRow?
    let locations: [LocationRow]
    let today: String
    let onSave: (PantryItemFields) async -> Bool
    let onDelete: (() -> Void)?
    let onClose: () -> Void
    /// `@State` so what is being typed survives the parent re-rendering.
    @State private var draft: Draft

    init(
        item: PantryItemRow?, locations: [LocationRow], defaultLocationId: UUID?, today: String, draft: Draft? = nil,
        onSave: @escaping (PantryItemFields) async -> Bool, onDelete: (() -> Void)? = nil, onClose: @escaping () -> Void
    ) {
        let places = Locations.sorted(locations)
        self.item = item
        self.locations = places
        self.today = today
        _draft = State(initialValue: draft ?? Draft(item: item, defaultLocationId: defaultLocationId, today: today, places: places))
        self.onSave = onSave
        self.onDelete = onDelete
        self.onClose = onClose
    }

    private var problem: ItemProblem? { PantryItems.validate(name: draft.name) }

    private var expired: Bool {
        draft.hasExpiry && PantryItems.expiryState(PantryItems.iso(draft.expires), today: today) == .expired
    }

    var body: some View {
        @Bindable var draft = draft
        NavigationStack {
            Form {
                if expired {
                    Text("Expired")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Tokens.danger)
                        .accessibilityIdentifier("itemsheet.expired")
                }
                Section {
                    TextField("Name", text: $draft.name)
                        .onSubmit { submit() }
                        .onChange(of: draft.name) { _, _ in draft.dirty = true }
                        .accessibilityIdentifier("itemsheet.name")
                    if problem != nil && draft.dirty {
                        Text(ItemProblem.empty.message)
                            .foregroundStyle(Tokens.danger)
                            .accessibilityIdentifier("itemsheet.problem")
                    }
                    HStack {
                        Text("Quantity")
                        Spacer()
                        Text(PantryItems.quantityLabel(item?.quantity ?? 1, unit: draft.unit.trimmingCharacters(in: .whitespacesAndNewlines)))
                            .foregroundStyle(Tokens.text2)
                            .accessibilityIdentifier("itemsheet.quantity")
                    }
                    .accessibilityElement(children: .combine)
                    TextField("Unit", text: $draft.unit)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .accessibilityIdentifier("itemsheet.unit")
                    Picker("Location", selection: $draft.locationId) {
                        ForEach(locations) { place in Text(place.name).tag(UUID?.some(place.id)) }
                        Text("No location").tag(UUID?.none)
                    }
                    .accessibilityIdentifier("itemsheet.location")
                }
                Section {
                    DatePicker("Added", selection: $draft.added, displayedComponents: .date)
                        .accessibilityIdentifier("itemsheet.added")
                    Toggle("Expires", isOn: $draft.hasExpiry)
                        .accessibilityIdentifier("itemsheet.hasExpiry")
                    if draft.hasExpiry {
                        DatePicker("Expiry date", selection: $draft.expires, displayedComponents: .date)
                            .accessibilityIdentifier("itemsheet.expires")
                    }
                    TextField("Note", text: $draft.note, axis: .vertical)
                        .lineLimit(1...4)
                        .accessibilityIdentifier("itemsheet.note")
                }
                if draft.failed {
                    Text("Could not save the item. Try again.")
                        .foregroundStyle(Tokens.danger)
                        .accessibilityIdentifier("itemsheet.error")
                }
                if item != nil, let onDelete {
                    Section {
                        Button("Delete", role: .destructive, action: onDelete)
                            .accessibilityIdentifier("itemsheet.delete")
                    }
                }
            }
            .navigationTitle(item == nil ? "New item" : "Edit item")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", action: onClose).accessibilityIdentifier("itemsheet.cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { submit() }
                        .disabled(problem != nil || draft.busy)
                        .accessibilityIdentifier("itemsheet.save")
                }
            }
        }
        .presentationDetents([.large])
    }

    /// Return and Save: a blank name shows its message instead of saving.
    private func submit() {
        if problem != nil { draft.dirty = true }
        guard problem == nil, !draft.busy else { return }
        draft.busy = true
        draft.failed = false
        let fields = draft.fields(offering: locations)
        Task {
            let saved = await onSave(fields)
            draft.busy = false
            draft.failed = !saved
        }
    }
}

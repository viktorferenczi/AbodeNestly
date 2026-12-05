import Observation
import SwiftUI
import Sync
import UI

/// DESIGN D2, PANT-02, PANT-04 and PANT-08 parts: name, unit, location, category, added, expiry with Suggest, note, the
/// low-stock threshold and the auto-add switch, with Delete on an existing item. Quantity is read-only text until PANT-03's stepper: there is no raw
/// quantity field, and `quantity` is never written. States: `new`, `edit`, `low` (a banner at the top, judged on the
/// stored row, not on what is being typed) and `expired` (an "Expired" line when the expiry is before today). The switch
/// renders only when `shoppingOn`; hidden, the stored `auto_add` is left alone. `item` is the row as it was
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
        /// A category deleted elsewhere stays chosen, marked "(deleted)", so an edit never silently clears it.
        var categoryId: UUID?
        var added: Date
        var hasExpiry: Bool
        var expires: Date
        var note: String
        /// The threshold stepper's text; empty means no threshold (never auto-add).
        var lowThreshold: String
        var autoAdd: Bool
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
            categoryId = item?.categoryId
            added = item.flatMap { PantryItems.date($0.addedAt) } ?? start
            hasExpiry = item?.expiresAt != nil
            expires = item?.expiresAt.flatMap { PantryItems.date($0) } ?? start
            note = item?.note ?? ""
            lowThreshold = QuantityText.text(item?.lowThreshold)
            autoAdd = item?.autoAdd ?? true
            dirty = !(item?.name ?? "").isEmpty
        }

        /// The threshold text cannot be saved: it is not a number from 0.
        var thresholdProblem: ThresholdProblem? { PantryItems.validate(threshold: lowThreshold) }

        /// What gets stored: trimmed, blanks as `nil`. A location that is no longer offered reads "No location".
        func fields(offering places: [LocationRow]) -> PantryItemFields {
            func trimmed(_ text: String) -> String? {
                let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
                return value.isEmpty ? nil : value
            }
            let place = places.contains { $0.id == locationId } ? locationId : nil
            // An unparseable threshold never reaches here (Save is off); it reads as none.
            var threshold: Double?
            if case .valid(let value) = PantryItems.parseThreshold(lowThreshold) { threshold = value }
            return PantryItemFields(
                name: name.trimmingCharacters(in: .whitespacesAndNewlines), unit: trimmed(unit), locationId: place,
                addedAt: PantryItems.iso(added), expiresAt: hasExpiry ? PantryItems.iso(expires) : nil, note: trimmed(note),
                lowThreshold: threshold, autoAdd: autoAdd,
                categoryId: categoryId
            )
        }
    }

    let item: PantryItemRow?
    /// The number format of the converted figures; tests pin it.
    let locale: Locale
    let locations: [LocationRow]
    /// Every stored category, deleted ones included (an item may still name one); the picker offers the live ones.
    let categories: [CategoryRow]
    /// PANT-13: a matching conversion shows the quantity in the other unit beside the stored one.
    let conversions: [UnitConversionRow]
    let today: String
    /// The shopping module is on: the auto-add switch shows (DESIGN D2).
    let shoppingOn: Bool
    /// The item's usage history (PANT-07); the section shows only for an existing item that has one.
    let history: PantryHistoryModel?
    /// PANT-10: builds the CORE-11 photo control for an existing item. The app supplies it (this module does not link
    /// `Core`); `nil` hides the photo area. A new item shows "Save the item to add a photo", because the server can only
    /// sign an upload for an item that exists.
    let photo: ((PantryItemRow) -> AnyView)?
    let onSave: (PantryItemFields) async -> Bool
    let onDelete: (() -> Void)?
    let onClose: () -> Void
    /// `@State` so what is being typed survives the parent re-rendering.
    @State private var draft: Draft

    init(
        item: PantryItemRow?, locations: [LocationRow], categories: [CategoryRow] = [], conversions: [UnitConversionRow] = [], locale: Locale = .current, defaultLocationId: UUID?, today: String,
        shoppingOn: Bool = false,
        draft: Draft? = nil, history: PantryHistoryModel? = nil, photo: ((PantryItemRow) -> AnyView)? = nil,
        onSave: @escaping (PantryItemFields) async -> Bool, onDelete: (() -> Void)? = nil, onClose: @escaping () -> Void
    ) {
        let places = Locations.sorted(locations)
        self.item = item
        self.locations = places
        self.categories = categories
        self.conversions = conversions
        self.locale = locale
        self.today = today
        self.shoppingOn = shoppingOn
        _draft = State(initialValue: draft ?? Draft(item: item, defaultLocationId: defaultLocationId, today: today, places: places))
        self.history = history
        self.photo = photo
        self.onSave = onSave
        self.onDelete = onDelete
        self.onClose = onClose
    }

    /// The quantity in the household's other units, judged on the unit as typed.
    private var convertedFigures: [ConvertedFigure] {
        Units.convertedFigures(
            quantity: item?.quantity ?? 1, unit: draft.unit.trimmingCharacters(in: .whitespacesAndNewlines), rows: conversions
        )
    }

    private var problem: ItemProblem? { PantryItems.validate(name: draft.name) }

    /// Low is judged on the row as the sheet opened, not on the unsaved form.
    private var lowBanner: String? { item.flatMap { PantryItems.lowBanner($0, shoppingOn: shoppingOn) } }

    /// What Suggest adds to Added: the chosen category's shelf life, `nil` when there is none to use.
    private var shelfDays: Int? { Categories.shelfDays(of: draft.categoryId, in: categories) }

    private var suggestHint: String { Categories.suggestHint(of: draft.categoryId, in: categories) }

    private var noThreshold: Bool { draft.lowThreshold.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    private var expired: Bool {
        draft.hasExpiry && PantryItems.expiryState(PantryItems.iso(draft.expires), today: today) == .expired
    }

    var body: some View {
        @Bindable var draft = draft
        NavigationStack {
            Form {
                if let lowBanner {
                    Text(lowBanner)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Tokens.warn)
                        .accessibilityIdentifier("itemsheet.low")
                }
                if expired {
                    Text("Expired")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Tokens.danger)
                        .accessibilityIdentifier("itemsheet.expired")
                }
                if let photo {
                    Section {
                        if let item {
                            photo(item)
                        } else {
                            Text("Save the item to add a photo")
                                .foregroundStyle(Tokens.text2)
                                .accessibilityIdentifier("photo.hint")
                        }
                    } header: {
                        Text("Photo")
                    }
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
                    ForEach(convertedFigures, id: \.unit) { figure in
                        HStack {
                            Spacer()
                            Text(Units.figureLabel(figure, locale: locale))
                                .foregroundStyle(Tokens.text2)
                                .accessibilityIdentifier("itemsheet.converted")
                        }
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
                    Picker("Category", selection: $draft.categoryId) {
                        Text("No category").tag(UUID?.none)
                        ForEach(Categories.rows(categories)) { category in Text(category.name).tag(UUID?.some(category.id)) }
                        if let chosen = draft.categoryId, Categories.isOrphan(chosen, in: categories) {
                            Text(Categories.orphanLabel(chosen, in: categories)).tag(UUID?.some(chosen))
                        }
                    }
                    .accessibilityIdentifier("itemsheet.category")
                }
                Section {
                    DatePicker("Added", selection: $draft.added, displayedComponents: .date)
                        .accessibilityIdentifier("itemsheet.added")
                    Toggle("Expires", isOn: $draft.hasExpiry)
                        .accessibilityIdentifier("itemsheet.hasExpiry")
                    HStack {
                        Text(suggestHint)
                            .font(.footnote)
                            .foregroundStyle(Tokens.text2)
                            .accessibilityHidden(true)
                            .accessibilityIdentifier("itemsheet.suggestHint")
                        Spacer()
                        Button("Suggest") { suggestExpiry() }
                            .buttonStyle(.borderless)
                            .frame(minWidth: Tokens.minTouchTarget, minHeight: Tokens.minTouchTarget)
                            .disabled(shelfDays == nil)
                            .accessibilityHint(suggestHint)
                            .accessibilityIdentifier("itemsheet.suggest")
                    }
                    if draft.hasExpiry {
                        DatePicker("Expiry date", selection: $draft.expires, displayedComponents: .date)
                            .accessibilityIdentifier("itemsheet.expires")
                    }
                    TextField("Note", text: $draft.note, axis: .vertical)
                        .lineLimit(1...4)
                        .accessibilityIdentifier("itemsheet.note")
                }
                Section {
                    QuantityStepper(text: $draft.lowThreshold, label: "Low stock threshold", allowZero: true)
                    if let thresholdProblem = draft.thresholdProblem {
                        Text(thresholdProblem.message)
                            .font(.footnote)
                            .foregroundStyle(Tokens.danger)
                            .accessibilityIdentifier("itemsheet.thresholdProblem")
                    } else {
                        Text("Leave empty to never add it automatically")
                            .font(.footnote)
                            .foregroundStyle(Tokens.text2)
                            .accessibilityIdentifier("itemsheet.thresholdHint")
                    }
                    if shoppingOn {
                        // Enabled with no threshold: the caption says why it does nothing yet, and rides on the switch
                        // as its hint so VoiceOver announces it there.
                        Toggle("Add to shopping list automatically", isOn: $draft.autoAdd)
                            .accessibilityHint(noThreshold ? "Set a threshold to use this" : "")
                            .accessibilityIdentifier("itemsheet.autoAdd")
                        if noThreshold {
                            Text("Set a threshold to use this")
                                .font(.footnote)
                                .foregroundStyle(Tokens.text2)
                                .accessibilityHidden(true)
                                .accessibilityIdentifier("itemsheet.autoAddHint")
                        }
                    }
                } header: {
                    Text("Low stock")
                }
                if draft.failed {
                    Text("Could not save the item. Try again.")
                        .foregroundStyle(Tokens.danger)
                        .accessibilityIdentifier("itemsheet.error")
                }
                if item != nil, let history, history.loaded {
                    historySection(history)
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
            .task { if item != nil { await history?.start() } }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", action: onClose).accessibilityIdentifier("itemsheet.cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { submit() }
                        .disabled(problem != nil || draft.thresholdProblem != nil || draft.busy)
                        .accessibilityIdentifier("itemsheet.save")
                }
            }
        }
        .presentationDetents([.large])
    }

    /// DESIGN D2 History: newest first, 20 at a time. Read from the local database, so it works offline.
    @ViewBuilder
    private func historySection(_ history: PantryHistoryModel) -> some View {
        Section {
            if history.rows.isEmpty {
                Text("No history yet")
                    .foregroundStyle(Tokens.text2)
                    .accessibilityIdentifier("history.empty")
            } else {
                ForEach(history.shown) { row in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            HStack(spacing: 6) {
                                Text(history.delta(row)).fontWeight(.bold).accessibilityIdentifier("history.delta")
                                Text(PantryItems.reasonWord(row.reason)).accessibilityIdentifier("history.reason")
                            }
                            Text(history.when(row))
                                .font(.footnote)
                                .foregroundStyle(Tokens.text2)
                                .accessibilityIdentifier("history.when")
                            if row.pending {
                                Text("Waiting to sync")
                                    .font(.footnote)
                                    .foregroundStyle(Tokens.text2)
                                    .accessibilityIdentifier("history.pending")
                            }
                        }
                        Spacer()
                        Text(row.who)
                            .foregroundStyle(Tokens.text2)
                            .accessibilityIdentifier("history.who")
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(history.summary(row))
                    .accessibilityIdentifier("history.row")
                }
                if history.hasOlder {
                    Button("Show older") { history.showOlder() }
                        .accessibilityIdentifier("history.older")
                }
            }
        } header: {
            Text("History")
        }
    }

    /// Expires becomes Added plus the category's shelf days, in calendar days, and the switch turns on. Nothing changes
    /// without a shelf life (the button is off then).
    private func suggestExpiry() {
        guard let next = Categories.suggestExpiry(added: PantryItems.iso(draft.added), shelfDays: shelfDays),
            let date = PantryItems.date(next)
        else { return }
        draft.hasExpiry = true
        draft.expires = date
    }

    /// Return and Save: a blank name shows its message instead of saving.
    private func submit() {
        if problem != nil { draft.dirty = true }
        guard problem == nil, draft.thresholdProblem == nil, !draft.busy else { return }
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

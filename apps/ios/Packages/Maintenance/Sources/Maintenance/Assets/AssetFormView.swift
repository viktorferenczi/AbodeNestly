import Foundation
import Observation
import SwiftUI
import Sync
import UI

/// The E11 fields. `onSave` returns whether the asset was stored; the form stays with a message when it was not.
/// An empty name is not nagged about until something was typed; Save stays off while a problem remains.
public struct AssetFormView: View {
    /// The fields and the save state live in an object so a component test can fill them in (a `@State` outside a
    /// hosted view is a constant).
    @Observable
    @MainActor
    public final class Draft {
        public var form: AssetForm
        public var busy = false
        public var failed = false

        public init(form: AssetForm = AssetForm()) { self.form = form }
    }

    private let houses: [HouseRow]
    private let onSave: (AssetForm) async -> Bool
    @State private var draft: Draft

    public init(draft: Draft = Draft(), houses: [HouseRow] = [], onSave: @escaping (AssetForm) async -> Bool) {
        _draft = State(initialValue: draft)
        self.houses = houses
        self.onSave = onSave
    }

    private var problems: [AssetProblem] { Assets.problems(draft.form) }

    private var shownProblems: [AssetProblem] {
        problems.filter { $0 != .emptyName || !draft.form.name.isEmpty }
    }

    public var body: some View {
        @Bindable var draft = draft
        Form {
            Section {
                TextField("Name", text: $draft.form.name).accessibilityIdentifier("asset.form.name")
                TextField("Kind (boiler, roof, appliance…)", text: $draft.form.kind).accessibilityIdentifier("asset.form.kind")
                TextField("Brand", text: $draft.form.brand).accessibilityIdentifier("asset.form.brand")
                TextField("Model", text: $draft.form.model).accessibilityIdentifier("asset.form.model")
                TextField("Serial", text: $draft.form.serial)
                    .textInputAutocapitalization(.characters)
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("asset.form.serial")
                TextField("Room", text: $draft.form.room).accessibilityIdentifier("asset.form.room")
                if !houses.isEmpty {
                    Picker("House", selection: $draft.form.houseId) {
                        Text("None").tag(UUID?.none)
                        ForEach(houses) { house in Text(house.name).tag(Optional(house.id)) }
                    }
                    .accessibilityIdentifier("asset.form.house")
                }
            }
            Section {
                OptionalDayField(title: "Purchase date", day: $draft.form.purchaseDate, id: "asset.form.purchase")
                TextField("Price", text: $draft.form.price)
                    .keyboardType(.decimalPad)
                    .accessibilityIdentifier("asset.form.price")
                OptionalDayField(title: "Warranty until", day: $draft.form.warrantyUntil, id: "asset.form.warranty")
            }
            Section {
                TextField("Notes", text: $draft.form.notes, axis: .vertical)
                    .lineLimit(3...6)
                    .accessibilityIdentifier("asset.form.notes")
            }
            ForEach(shownProblems, id: \.message) { problem in
                Text(problem.message)
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("asset.form.problem")
            }
            if draft.failed {
                Text("Could not save the asset. Try again.")
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("asset.form.error")
            }
            Section {
                Button("Save") {
                    guard problems.isEmpty, !draft.busy else { return }
                    draft.busy = true
                    draft.failed = false
                    Task {
                        let saved = await onSave(draft.form)
                        draft.busy = false
                        draft.failed = !saved
                    }
                }
                .disabled(!problems.isEmpty || draft.busy)
                .frame(minHeight: Tokens.minTouchTarget)
                .accessibilityIdentifier("asset.form.save")
            }
        }
        .scrollContentBackground(.hidden)
    }
}

/// A date that may be unset: a switch, then a date picker. The day is a whole UTC day, so the picker runs in UTC and
/// the stored text never shifts with the device's zone.
struct OptionalDayField: View {
    let title: String
    @Binding var day: Date?
    let id: String

    private static var utc: TimeZone { TimeZone(identifier: "UTC") ?? .gmt }

    var body: some View {
        Toggle(title, isOn: Binding(
            get: { day != nil },
            set: { day = $0 ? (day ?? Assets.localToday()) : nil }
        ))
        .accessibilityIdentifier("\(id).toggle")
        if let value = day {
            DatePicker(
                title, selection: Binding(get: { value }, set: { day = $0 }), displayedComponents: .date
            )
            .environment(\.timeZone, Self.utc)
            .accessibilityIdentifier("\(id).picker")
        }
    }
}

import Contract
import Foundation
import Sync
import UI

/// Why an item cannot be saved.
public enum ItemProblem: Equatable, Sendable {
    case empty

    public var message: String {
        switch self {
        case .empty: "Enter a name"
        }
    }
}

/// Why the low-stock threshold cannot be saved (PANT-04). A blank field is fine: it means no threshold.
public enum ThresholdProblem: Equatable, Sendable {
    case notANumber

    public var message: String {
        switch self {
        case .notANumber: "Enter a number, or leave it empty"
        }
    }
}

/// How close an item's expiry is (DESIGN D1): `soon` is today up to 7 days ahead, `expired` is before today.
public enum ExpiryState: Equatable, Sendable {
    case soon, expired
}

/// One heading of D1 with its rows. `id` is `nil` for the trailing "No location" group.
public struct ItemGroup: Equatable {
    public var id: UUID?
    public var name: String
    public var items: [PantryItemRow]

    public init(id: UUID?, name: String, items: [PantryItemRow]) {
        self.id = id
        self.name = name
        self.items = items
    }

    /// A stable list identity, since the "No location" group has no UUID.
    public var key: String { id?.uuidString ?? "none" }
}

/// One heading of D3 (PANT-05).
public struct EatSoonGroup: Equatable, Identifiable {
    public enum Key: String, Equatable, Sendable { case today, tomorrow, week }

    public var key: Key
    public var title: String
    public var items: [PantryItemRow]

    public init(key: Key, title: String, items: [PantryItemRow]) {
        self.key = key
        self.title = title
        self.items = items
    }

    public var id: String { key.rawValue }
}

extension PantryItemRow: LocationScoped {}

/// DESIGN D1 and D2 logic, kept apart from the views so it is table-testable. Web twin: `web/src/pantry/Items.ts`.
public enum PantryItems {
    /// DESIGN D1: warn at 7 days or fewer.
    public static let soonDays = 7
    /// DESIGN A6: how long a delete can be undone.
    public static let undoWindow: Duration = .seconds(5)

    /// A day with no time or zone: the Gregorian calendar read as UTC, so a stored `YYYY-MM-DD` never shifts.
    private static let utc: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0) ?? .gmt
        return calendar
    }()

    /// The local calendar date as `YYYY-MM-DD`.
    public static func todayISO(now: Date = Date(), calendar: Calendar = .current) -> String {
        iso(now, calendar: calendar)
    }

    /// `YYYY-MM-DD` for the day `date` falls on in `calendar` (what a `DatePicker` shows).
    public static func iso(_ date: Date, calendar: Calendar = .current) -> String {
        let parts = gregorian(like: calendar).dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 1970, parts.month ?? 1, parts.day ?? 1)
    }

    /// Midnight of `iso` in `calendar`, so a `DatePicker` in that calendar shows the same day; `nil` when not a date.
    public static func date(_ iso: String, calendar: Calendar = .current) -> Date? {
        guard let parts = parse(iso) else { return nil }
        return gregorian(like: calendar).date(from: DateComponents(year: parts.year, month: parts.month, day: parts.day))
    }

    /// The Gregorian calendar in `calendar`'s zone: the local day boundary, but ISO strings never carry another era's year.
    private static func gregorian(like calendar: Calendar) -> Calendar {
        var gregorian = Calendar(identifier: .gregorian)
        gregorian.timeZone = calendar.timeZone
        return gregorian
    }

    private static func parse(_ iso: String) -> (year: Int, month: Int, day: Int)? {
        let pieces = iso.split(separator: "-", omittingEmptySubsequences: false)
        guard pieces.count == 3, let year = Int(pieces[0]), let month = Int(pieces[1]), let day = Int(pieces[2]),
            (1...12).contains(month), (1...31).contains(day)
        else { return nil }
        return (year, month, day)
    }

    private static func dayNumber(_ iso: String) -> Int? {
        guard let parts = parse(iso),
            let date = utc.date(from: DateComponents(year: parts.year, month: parts.month, day: parts.day))
        else { return nil }
        return Int((date.timeIntervalSince1970 / 86_400).rounded(.down))
    }

    /// `soon`: today up to 7 days ahead; `expired`: before today; `nil` with no date.
    public static func expiryState(_ expiresAt: String?, today: String) -> ExpiryState? {
        guard let expiresAt, let day = dayNumber(expiresAt), let now = dayNumber(today) else { return nil }
        let days = day - now
        if days < 0 { return .expired }
        return days <= soonDays ? .soon : nil
    }

    /// DESIGN D3: items expiring on or before today + 7 days, grouped Today (including already expired), Tomorrow and
    /// This week (today + 2 to today + 7), each sorted by expiry and then by name ignoring case. Items with no expiry (or
    /// an unreadable one) are never listed and empty groups are left out. The rows are already live: the local read skips
    /// soft-deleted ones. Web twin: `eatSoonGroups` in `web/src/pantry/EatSoon.ts`.
    public static func eatSoonGroups(_ items: [PantryItemRow], today: String) -> [EatSoonGroup] {
        guard let now = dayNumber(today) else { return [] }
        var dated: [(item: PantryItemRow, days: Int)] = []
        for item in items {
            guard let expiresAt = item.expiresAt, let day = dayNumber(expiresAt) else { continue }
            dated.append((item, day - now))
        }
        dated.sort { a, b in
            if a.days != b.days { return a.days < b.days }
            switch a.item.name.localizedCaseInsensitiveCompare(b.item.name) {
            case .orderedAscending: return true
            case .orderedDescending: return false
            case .orderedSame: return a.item.id.uuidString < b.item.id.uuidString
            }
        }
        func rows(_ range: ClosedRange<Int>) -> [PantryItemRow] { dated.filter { range.contains($0.days) }.map(\.item) }
        let groups = [
            EatSoonGroup(key: .today, title: "Today", items: rows(Int.min...0)),
            EatSoonGroup(key: .tomorrow, title: "Tomorrow", items: rows(1...1)),
            EatSoonGroup(key: .week, title: "This week", items: rows(2...soonDays)),
        ]
        return groups.filter { !$0.items.isEmpty }
    }

    /// "Expires 3 Dec", "Expires 3 Dec · soon" or "Expired 1 Dec"; `nil` with no date. A date-only value is read as UTC
    /// so no zone shifts the day. Say it in words, as colour alone is not enough (DESIGN Part G).
    public static func expiryCaption(_ expiresAt: String?, today: String, locale: Locale = .current) -> String? {
        guard let expiresAt, let parts = parse(expiresAt),
            let date = utc.date(from: DateComponents(year: parts.year, month: parts.month, day: parts.day))
        else { return nil }
        let style = Date.FormatStyle(locale: locale, calendar: utc, timeZone: utc.timeZone).day().month(.abbreviated)
        let day = date.formatted(style)
        switch expiryState(expiresAt, today: today) {
        case .expired?: return "Expired \(day)"
        case .soon?: return "Expires \(day) · soon"
        case nil: return "Expires \(day)"
        }
    }

    /// "2 kg", "1". Read-only on D2 until the stepper (PANT-03).
    public static func quantityLabel(_ quantity: Double, unit: String?) -> String {
        let number = quantity.formatted(.number.precision(.fractionLength(0...3)))
        guard let unit, !unit.isEmpty else { return number }
        return "\(number) \(unit)"
    }

    /// Live items by location in the D1 order, each group sorted by name. `selected` nil is All (a heading per group,
    /// empty groups left out); otherwise just that place. Items with no live location land in a trailing "No location"
    /// group, under All only.
    public static func rows(items: [PantryItemRow], locations: [LocationRow], selected: UUID?) -> [ItemGroup] {
        let places = Locations.sorted(locations)
        let known = Set(places.map(\.id))
        let live = Locations.itemsIn(items, locationId: selected)
        func byName(_ a: PantryItemRow, _ b: PantryItemRow) -> Bool {
            switch a.name.localizedCaseInsensitiveCompare(b.name) {
            case .orderedAscending: return true
            case .orderedDescending: return false
            case .orderedSame: return a.id.uuidString < b.id.uuidString
            }
        }
        var groups = places
            .filter { selected == nil || $0.id == selected }
            .map { place in ItemGroup(id: place.id, name: place.name, items: live.filter { $0.locationId == place.id }.sorted(by: byName)) }
        if selected == nil {
            let orphans = live.filter { item in
                guard let place = item.locationId else { return true }
                return !known.contains(place)
            }.sorted(by: byName)
            groups.append(ItemGroup(id: nil, name: "No location", items: orphans))
            return groups.filter { !$0.items.isEmpty }
        }
        return groups
    }

    public static func validate(name: String) -> ItemProblem? {
        name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? .empty : nil
    }

    /// The threshold field's text: blank is no threshold (`.valid(nil)`, never auto-add); otherwise a number from 0 with
    /// at most 3 decimals, a comma accepted. 0 is real ("low when out"). Web twin: `parseThreshold`.
    public static func parseThreshold(_ text: String) -> QuantityText.Parse {
        QuantityText.parse(text, allowZero: true)
    }

    /// `nil` when the field can be saved.
    public static func validate(threshold text: String) -> ThresholdProblem? {
        parseThreshold(text) == .invalid ? .notANumber : nil
    }

    /// DESIGN D2 `low`: the stored quantity is at or under the threshold. No threshold is never low.
    public static func isLow(_ item: PantryItemRow) -> Bool {
        guard let threshold = item.lowThreshold else { return false }
        return item.quantity <= threshold
    }

    /// The D2 `low` banner, judged on the stored row: it names the list only when shopping is on and the item's `auto_add`
    /// is on, so it never claims a list line that cannot exist. `nil` when the item is not low.
    public static func lowBanner(_ item: PantryItemRow, shoppingOn: Bool) -> String? {
        guard isLow(item) else { return nil }
        return shoppingOn && item.autoAdd ? "Below threshold — on the Groceries list" : "Below threshold"
    }

    /// DESIGN D1 search (PANT-06): items whose name contains the trimmed query, ignoring case and accents. An empty query
    /// keeps everything. Web twin: `filterItems` in `web/src/pantry/PantryFilter.ts`.
    public static func filter(_ items: [PantryItemRow], query: String) -> [PantryItemRow] {
        let needle = fold(query.trimmingCharacters(in: .whitespacesAndNewlines))
        guard !needle.isEmpty else { return items }
        return items.filter { fold($0.name).contains(needle) }
    }

    private static func fold(_ text: String) -> String {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: .current)
    }

    /// `No items match "milk"` for D1's `filtered-empty` when a search is active.
    public static func noMatchTitle(query: String) -> String { "No items match \"\(query)\"" }

    /// "Nothing in Fridge yet" for D1's `filtered-empty`.
    public static func filteredEmptyTitle(place: String?) -> String { "Nothing in \(place ?? "this place") yet" }

    /// The columns of `before` that `fields` changes, ready for a patch: only these are written and queued, so an
    /// untouched column is never overwritten (empty when nothing changed). Names are the server's.
    public static func changes(from before: PantryItemRow, to fields: PantryItemFields) -> [String: JSONValue] {
        func text(_ value: String?) -> JSONValue { value.map { JSONValue.string($0) } ?? .null }
        var changed: [String: JSONValue] = [:]
        if fields.name != before.name { changed["name"] = .string(fields.name) }
        if fields.unit != before.unit { changed["unit"] = text(fields.unit) }
        if fields.locationId != before.locationId { changed["location_id"] = text(fields.locationId?.uuidString.lowercased()) }
        if fields.categoryId != before.categoryId { changed["category_id"] = text(fields.categoryId?.uuidString.lowercased()) }
        if fields.addedAt != before.addedAt { changed["added_at"] = .string(fields.addedAt) }
        if fields.expiresAt != before.expiresAt { changed["expires_at"] = text(fields.expiresAt) }
        if fields.note != before.note { changed["note"] = text(fields.note) }
        if fields.lowThreshold != before.lowThreshold {
            changed["low_threshold"] = fields.lowThreshold.map { JSONValue.double($0) } ?? .null
        }
        if fields.autoAdd != before.autoAdd { changed["auto_add"] = .bool(fields.autoAdd) }
        return changed
    }
}

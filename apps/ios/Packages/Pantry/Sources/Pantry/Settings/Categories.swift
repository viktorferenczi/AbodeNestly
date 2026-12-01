import Foundation
import Sync

/// Why a category name cannot be saved.
public enum CategoryNameProblem: Equatable, Sendable {
    case empty
    case duplicate(String)

    public var message: String {
        switch self {
        case .empty: "Enter a name"
        case .duplicate(let name): "You already have a category called \(name)"
        }
    }
}

/// What the shelf-life field holds: nothing, whole days, or text that is neither.
public enum ShelfDaysParse: Equatable, Sendable {
    case none
    case days(Int)
    case invalid
}

/// DESIGN D4 and D2 category logic, kept apart from the views so it is table-testable. Web twin: `web/src/pantry/Categories.ts`.
public enum Categories {
    /// The ten names `create_household` seeds (PANT-08-db).
    private static let defaultNames: Set<String> = [
        "Dairy", "Meat", "Fish", "Fruit & veg", "Bakery", "Frozen", "Dry goods", "Tins & jars", "Drinks", "Other",
    ]

    public static let minShelfDays = 1
    public static let maxShelfDays = 3650

    public static let shelfProblem = "Enter whole days from 1 to 3650, or leave it empty"
    public static let defaultsCaption = "Add a category like Leftovers, with how long it usually keeps."

    /// A day with no time or zone: the Gregorian calendar read as UTC, so DST never shifts the result.
    private static let utc: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0) ?? .gmt
        return calendar
    }()

    /// "7 days", "1 day", or "No shelf life" when there is none.
    public static func shelfLabel(_ days: Int?) -> String {
        guard let days else { return "No shelf life" }
        return "\(days) \(days == 1 ? "day" : "days")"
    }

    /// Live categories by name, ignoring case; the id breaks ties so the order never flickers.
    public static func rows(_ categories: [CategoryRow]) -> [CategoryRow] {
        categories.filter { !$0.isDeleted }.sorted {
            switch $0.name.localizedCaseInsensitiveCompare($1.name) {
            case .orderedAscending: return true
            case .orderedDescending: return false
            case .orderedSame: return $0.id.uuidString < $1.id.uuidString
            }
        }
    }

    /// DESIGN D4 `defaults-only`: exactly the ten seeded names and nothing else, so the screen hints at adding one.
    public static func isDefaultsOnly(_ categories: [CategoryRow]) -> Bool {
        let live = categories.filter { !$0.isDeleted }
        return live.count == defaultNames.count && Set(live.map(\.name)) == defaultNames
    }

    /// Trimmed and compared ignoring case, against live categories only. `exceptId` is the category being edited, so
    /// keeping its own name is not a duplicate.
    public static func validate(name: String, existing categories: [CategoryRow], exceptId: UUID? = nil) -> CategoryNameProblem? {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .empty }
        let twin = categories.first {
            !$0.isDeleted && $0.id != exceptId
                && $0.name.trimmingCharacters(in: .whitespacesAndNewlines).caseInsensitiveCompare(trimmed) == .orderedSame
        }
        return twin == nil ? nil : .duplicate(trimmed)
    }

    /// Empty is "no shelf life"; otherwise whole days from 1 to 3650.
    public static func parseShelfDays(_ text: String) -> ShelfDaysParse {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return .none }
        guard trimmed.allSatisfy({ $0.isASCII && $0.isWholeNumber }), let days = Int(trimmed) else { return .invalid }
        return (minShelfDays...maxShelfDays).contains(days) ? .days(days) : .invalid
    }

    /// The added date (`YYYY-MM-DD`) plus `shelfDays` calendar days; no shelf life, or a bad date, means no suggestion.
    public static func suggestExpiry(added: String, shelfDays: Int?) -> String? {
        guard let shelfDays else { return nil }
        let pieces = added.split(separator: "-", omittingEmptySubsequences: false)
        guard pieces.count == 3, let year = Int(pieces[0]), let month = Int(pieces[1]), let day = Int(pieces[2]),
            let start = utc.date(from: DateComponents(year: year, month: month, day: day))
        else { return nil }
        // `date(from:)` rolls 31 February over to March; a real date reads back unchanged.
        let back = utc.dateComponents([.year, .month, .day], from: start)
        guard back.year == year, back.month == month, back.day == day,
            let end = utc.date(byAdding: .day, value: shelfDays, to: start)
        else { return nil }
        let parts = utc.dateComponents([.year, .month, .day], from: end)
        return String(format: "%04d-%02d-%02d", parts.year ?? 1970, parts.month ?? 1, parts.day ?? 1)
    }

    // MARK: D2's picker and Suggest

    /// A chosen category that is no longer live (deleted elsewhere, or not known locally): D2 keeps it selectable so an
    /// edit never silently clears it.
    public static func isOrphan(_ id: UUID?, in categories: [CategoryRow]) -> Bool {
        guard let id else { return false }
        return !categories.contains { $0.id == id && !$0.isDeleted }
    }

    /// "<name> (deleted)", or "(deleted)" when the category is not known locally.
    public static func orphanLabel(_ id: UUID, in categories: [CategoryRow]) -> String {
        categories.first { $0.id == id }.map { "\($0.name) (deleted)" } ?? "(deleted)"
    }

    /// The shelf life Suggest uses: the chosen category's, known locally even when it was deleted; none otherwise.
    public static func shelfDays(of id: UUID?, in categories: [CategoryRow]) -> Int? {
        guard let id else { return nil }
        return categories.first { $0.id == id }?.defaultShelfDays
    }

    /// The hint under Expires, also the accessibility hint of Suggest.
    public static func suggestHint(of id: UUID?, in categories: [CategoryRow]) -> String {
        if let days = shelfDays(of: id, in: categories) {
            return "Sets Expires \(days) \(days == 1 ? "day" : "days") after Added"
        }
        if isOrphan(id, in: categories) { return "This category was deleted" }
        if id == nil { return "Pick a category first" }
        return "This category has no shelf life"
    }
}

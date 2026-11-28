import Foundation
import Sync

/// Why a location name cannot be saved.
public enum LocationNameProblem: Equatable, Sendable {
    case empty
    case duplicate(String)

    public var message: String {
        switch self {
        case .empty: "Enter a name"
        case .duplicate(let name): "You already have a location called \(name)"
        }
    }
}

/// What PANT-02 will pass in to count and filter items by place.
public protocol LocationScoped {
    var locationId: UUID? { get }
}

/// DESIGN D1 and D4 logic, kept apart from the views so it is table-testable. Web twin: `web/src/pantry/Locations.ts`.
public enum Locations {
    /// The kinds CORE-02-db seeds; `other` is only ever a person's own place.
    private static let seeded: Set<LocationKind> = [.fridge, .freezer, .pantry]

    public static func label(_ kind: LocationKind) -> String {
        switch kind {
        case .fridge: "Fridge"
        case .freezer: "Freezer"
        case .pantry: "Pantry"
        case .other: "Other"
        }
    }

    public static func symbol(_ kind: LocationKind) -> String {
        switch kind {
        case .fridge: "refrigerator"
        case .freezer: "snowflake"
        case .pantry: "cabinet"
        case .other: "shippingbox"
        }
    }

    /// Defaults first in kind order (fridge, freezer, pantry), then the rest by name ignoring case; the id breaks
    /// ties so the order never flickers.
    public static func sorted(_ rows: [LocationRow]) -> [LocationRow] {
        let order = LocationKind.allCases
        return rows.sorted {
            let a = order.firstIndex(of: $0.kind) ?? order.count, b = order.firstIndex(of: $1.kind) ?? order.count
            if a != b { return a < b }
            switch $0.name.localizedCaseInsensitiveCompare($1.name) {
            case .orderedAscending: return true
            case .orderedDescending: return false
            case .orderedSame: return $0.id.uuidString < $1.id.uuidString
            }
        }
    }

    /// DESIGN D4 `defaults-only`: nothing but the seeded places, so the screen hints at adding one.
    public static func isDefaultsOnly(_ rows: [LocationRow]) -> Bool {
        rows.count <= seeded.count && rows.allSatisfy { seeded.contains($0.kind) }
    }

    /// True when the row's name already says its kind ("Fridge" on a fridge), so the icon's label would be read twice.
    public static func kindIsRedundant(_ row: LocationRow) -> Bool {
        row.name.trimmingCharacters(in: .whitespacesAndNewlines).caseInsensitiveCompare(label(row.kind)) == .orderedSame
    }

    /// "3 items"; nothing when the place is empty.
    public static func itemsLabel(_ count: Int) -> String? {
        count <= 0 ? nil : "\(count) \(count == 1 ? "item" : "items")"
    }

    /// Trimmed and compared ignoring case, against live locations only (`rows` holds live rows). `exceptId` is the
    /// location being renamed, so keeping its own name is not a duplicate.
    public static func validate(name: String, existing rows: [LocationRow], exceptId: UUID? = nil) -> LocationNameProblem? {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .empty }
        let twin = rows.first {
            $0.id != exceptId
                && $0.name.trimmingCharacters(in: .whitespacesAndNewlines).caseInsensitiveCompare(trimmed) == .orderedSame
        }
        return twin.map { .duplicate($0.name) }
    }

    /// D1's segmented control: `nil` is "All". PANT-02 renders the result.
    public static func itemsIn<T: LocationScoped>(_ items: [T], locationId: UUID?) -> [T] {
        guard let locationId else { return items }
        return items.filter { $0.locationId == locationId }
    }

    /// A stored selection that no longer names a live location falls back to All (`nil`).
    public static func selection(_ stored: String, in rows: [LocationRow]) -> UUID? {
        guard let id = UUID(uuidString: stored), rows.contains(where: { $0.id == id }) else { return nil }
        return id
    }
}

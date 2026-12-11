import Contract
import Foundation
import Sync

/// What the house form holds, as typed.
public struct HouseForm: Equatable, Sendable {
    public var name = ""
    public var address = ""
    public var buildYear = ""
    public var notes = ""

    public init(name: String = "", address: String = "", buildYear: String = "", notes: String = "") {
        self.name = name
        self.address = address
        self.buildYear = buildYear
        self.notes = notes
    }

    public init(_ row: HouseRow) {
        self.init(name: row.name, address: row.address ?? "", buildYear: row.buildYear.map(String.init) ?? "", notes: row.notes ?? "")
    }
}

/// Why a house cannot be saved.
public enum HouseProblem: Equatable, Sendable {
    case emptyName
    case badYear

    public var message: String {
        switch self {
        case .emptyName: "Give the house a name"
        case .badYear: "Use a four-digit year"
        }
    }
}

/// DESIGN E12 logic, kept apart from the views so it is table-testable. Web twin: `web/src/maintenance/House.ts`.
public enum Houses {
    /// The name is required; a build year, when given, is four digits (1000 to 9999, as the database check).
    public static func problems(_ form: HouseForm) -> [HouseProblem] {
        var found: [HouseProblem] = []
        if form.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { found.append(.emptyName) }
        let year = form.buildYear.trimmingCharacters(in: .whitespacesAndNewlines)
        if !year.isEmpty, !(year.count == 4 && year.allSatisfy(\.isASCII) && (Int(year) ?? 0) >= 1000) { found.append(.badYear) }
        return found
    }

    private static func trimmedOrNull(_ text: String) -> JSONValue {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? .null : .string(trimmed)
    }

    /// The four editable columns, for a patch and for the new row.
    public static func fields(_ form: HouseForm) -> [String: JSONValue] {
        let year = form.buildYear.trimmingCharacters(in: .whitespacesAndNewlines)
        return [
            "name": .string(form.name.trimmingCharacters(in: .whitespacesAndNewlines)),
            "address": trimmedOrNull(form.address),
            "build_year": Int(year).map { .int($0) } ?? .null,
            "notes": trimmedOrNull(form.notes),
        ]
    }

    /// The `house` row for a new house; the server owns `updated_at` and `sync_seq`, so the local row carries
    /// placeholders until the next pull replaces it.
    public static func row(id: UUID, householdId: UUID, form: HouseForm, now: Date) -> [String: JSONValue] {
        let stamp = now.formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
        var row = fields(form)
        row["id"] = .string(id.uuidString.lowercased())
        row["household_id"] = .string(householdId.uuidString.lowercased())
        row["deleted_at"] = .null
        row["created_at"] = .string(stamp)
        row["updated_at"] = .string(stamp)
        row["sync_seq"] = .int(0)
        return row
    }
}

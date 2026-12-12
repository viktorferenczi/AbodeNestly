import Contract
import Foundation
import Sync

/// What the contractor form holds, as typed.
public struct ContractorForm: Equatable, Sendable {
    public var name = ""
    public var trade = ""
    public var phone = ""
    public var email = ""
    public var notes = ""

    public init(name: String = "", trade: String = "", phone: String = "", email: String = "", notes: String = "") {
        self.name = name
        self.trade = trade
        self.phone = phone
        self.email = email
        self.notes = notes
    }

    public init(_ row: ContractorRow) {
        self.init(name: row.name, trade: row.trade ?? "", phone: row.phone ?? "", email: row.email ?? "", notes: row.notes ?? "")
    }
}

/// Why a contractor cannot be saved.
public enum ContractorProblem: Equatable, Sendable {
    case emptyName
    case badEmail

    public var message: String {
        switch self {
        case .emptyName: "Give the contractor a name"
        case .badEmail: "Use an email like name@example.com"
        }
    }
}

/// DESIGN E13 logic, kept apart from the views so it is table-testable. Web twin: `web/src/maintenance/Contractors.ts`.
public enum Contractors {
    /// The name is required; an email, when given, has one "@" with text on both sides and no spaces.
    public static func problems(_ form: ContractorForm) -> [ContractorProblem] {
        var found: [ContractorProblem] = []
        if form.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { found.append(.emptyName) }
        let email = form.email.trimmingCharacters(in: .whitespacesAndNewlines)
        if !email.isEmpty, !isEmail(email) { found.append(.badEmail) }
        return found
    }

    static func isEmail(_ text: String) -> Bool {
        let parts = text.split(separator: "@", omittingEmptySubsequences: false)
        return parts.count == 2 && !parts[0].isEmpty && !parts[1].isEmpty && !text.contains(where: \.isWhitespace)
    }

    private static func trimmedOrNull(_ text: String) -> JSONValue {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? .null : .string(trimmed)
    }

    /// The five editable columns, for a patch and for the new row.
    public static func fields(_ form: ContractorForm) -> [String: JSONValue] {
        [
            "name": .string(form.name.trimmingCharacters(in: .whitespacesAndNewlines)),
            "trade": trimmedOrNull(form.trade), "phone": trimmedOrNull(form.phone), "email": trimmedOrNull(form.email),
            "notes": trimmedOrNull(form.notes),
        ]
    }

    /// The `contractor` row for a new contractor; the server owns `updated_at` and `sync_seq`, so the local row carries
    /// placeholders until the next pull replaces it.
    public static func row(id: UUID, householdId: UUID, form: ContractorForm, now: Date) -> [String: JSONValue] {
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

    /// `tel:+3612345678` for a phone as typed: digits, and a leading "+" kept; nil when there are no digits.
    public static func dialURL(_ phone: String?) -> URL? {
        guard let phone else { return nil }
        let trimmed = phone.trimmingCharacters(in: .whitespacesAndNewlines)
        let digits = trimmed.filter(\.isASCII).filter(\.isNumber)
        guard !digits.isEmpty else { return nil }
        return URL(string: "tel:" + (trimmed.hasPrefix("+") ? "+" : "") + digits)
    }

    /// `mailto:name@example.com`; nil when it is not an email.
    public static func mailURL(_ email: String?) -> URL? {
        guard let email else { return nil }
        let trimmed = email.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isEmail(trimmed) else { return nil }
        var parts = URLComponents()
        parts.scheme = "mailto"
        parts.path = trimmed
        return parts.url
    }

    /// "Plumber": the trade, nothing when it is not set.
    public static func subtitle(_ row: ContractorRow) -> String? {
        let trade = (row.trade ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return trade.isEmpty ? nil : trade
    }
}

import Contract
import Foundation
import Sync

/// What the asset form holds, as typed. Dates are whole UTC days (`purchase_date` and `warranty_until` are `date` columns).
public struct AssetForm: Equatable, Sendable {
    public var name = ""
    public var kind = ""
    public var brand = ""
    public var model = ""
    public var serial = ""
    public var room = ""
    public var purchaseDate: Date?
    public var price = ""
    public var warrantyUntil: Date?
    public var notes = ""
    /// The house the asset belongs to; nil for none (DESIGN E11).
    public var houseId: UUID?

    public init(
        name: String = "", kind: String = "", brand: String = "", model: String = "", serial: String = "", room: String = "",
        purchaseDate: Date? = nil, price: String = "", warrantyUntil: Date? = nil, notes: String = "",
        houseId: UUID? = nil
    ) {
        self.name = name
        self.kind = kind
        self.brand = brand
        self.model = model
        self.serial = serial
        self.room = room
        self.purchaseDate = purchaseDate
        self.price = price
        self.warrantyUntil = warrantyUntil
        self.notes = notes
        self.houseId = houseId
    }

    public init(_ row: AssetRow) {
        self.init(
            name: row.name, kind: row.kind ?? "", brand: row.brand ?? "", model: row.model ?? "", serial: row.serial ?? "",
            room: row.room ?? "", purchaseDate: row.purchaseDate.flatMap(Assets.day), price: row.purchasePrice.map(Assets.priceText) ?? "",
            warrantyUntil: row.warrantyUntil.flatMap(Assets.day), notes: row.notes ?? "", houseId: row.houseId
        )
    }
}

/// Why an asset cannot be saved.
public enum AssetProblem: Equatable, Sendable {
    case emptyName
    case badPrice

    public var message: String {
        switch self {
        case .emptyName: "Give the asset a name"
        case .badPrice: "Use a number for the price"
        }
    }
}

/// The warranty line of an asset (DESIGN E8, E9): `expiring` is within 30 days and uses the warn colour.
public enum WarrantyStatus: Equatable, Sendable {
    case none
    case active(String)
    case expiring(String)
    case expired(String)

    public var caption: String? {
        switch self {
        case .none: nil
        case .active(let text), .expiring(let text), .expired(let text): text
        }
    }
}

/// Assets under one room heading.
public struct AssetGroup: Equatable, Sendable, Identifiable {
    public var room: String
    public var rows: [AssetRow]
    public var id: String { room }
}

/// DESIGN E8, E9 and E11 logic, kept apart from the views so it is table-testable. Web twin: `web/src/maintenance/Assets.ts`.
public enum Assets {
    /// The heading for assets with no room; it sorts last.
    public static let noRoom = "No room"

    /// Warranty ends within this many days: the caption turns warn (MAINT-02 AC3).
    public static let warnDays = 30

    private static let posix = Locale(identifier: "en_US_POSIX")

    private static var utc: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
        return calendar
    }

    /// `2027-03-12` for a day, in UTC, so the stored text never shifts with the device's zone.
    public static func dayText(_ date: Date) -> String {
        let parts = utc.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04ld-%02ld-%02ld", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    /// Today's calendar day on the device, as the UTC midnight of that day, so a date toggled on defaults to the person's
    /// own date and not the UTC one near midnight.
    public static func localToday(now: Date = Date(), calendar: Calendar = .current) -> Date {
        let parts = calendar.dateComponents([.year, .month, .day], from: now)
        return DateComponents(calendar: utc, year: parts.year, month: parts.month, day: parts.day).date ?? now
    }

    /// The UTC midnight of a `YYYY-MM-DD` text, or nil for anything else.
    public static func day(_ text: String) -> Date? {
        let pieces = text.split(separator: "-", omittingEmptySubsequences: false)
        guard pieces.count == 3, pieces[0].count == 4, pieces[1].count == 2, pieces[2].count == 2,
              let year = Int(pieces[0]), let month = Int(pieces[1]), let day = Int(pieces[2]) else { return nil }
        let parts = DateComponents(calendar: utc, year: year, month: month, day: day)
        // A day that does not exist (2027-02-30) rolls over in `date(from:)`; reading it back catches that.
        guard let date = utc.date(from: parts) else { return nil }
        let back = utc.dateComponents([.year, .month, .day], from: date)
        guard back.year == year, back.month == month, back.day == day else { return nil }
        return date
    }

    /// A day for display: "Mar 12, 2027" (the device's locale in the app).
    public static func display(day: Date, locale: Locale = .current) -> String {
        day.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, locale: locale, calendar: utc, timeZone: utc.timeZone))
    }

    /// The canonical decimal text of a price: no grouping, "." as the mark.
    public static func priceText(_ value: Decimal) -> String {
        NSDecimalNumber(decimal: value).description(withLocale: posix)
    }

    /// A typed price; "," is accepted as the mark. Nil when it is not a number or is negative.
    public static func parsePrice(_ text: String) -> Decimal? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: ",", with: ".")
        guard let value = Decimal(string: trimmed, locale: posix), value >= 0 else { return nil }
        return value
    }

    /// The name is required and a price, when given, is a non-negative number.
    public static func problems(_ form: AssetForm) -> [AssetProblem] {
        var found: [AssetProblem] = []
        if form.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { found.append(.emptyName) }
        let price = form.price.trimmingCharacters(in: .whitespacesAndNewlines)
        if !price.isEmpty, parsePrice(price) == nil { found.append(.badPrice) }
        return found
    }

    private static func trimmedOrNull(_ text: String) -> JSONValue {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? .null : .string(trimmed)
    }

    /// The editable columns, for a patch and for the new row. The price goes over the wire as the shortest digits of its
    /// decimal text, so no binary rounding is added; the TEXT column stores that text.
    public static func fields(_ form: AssetForm) -> [String: JSONValue] {
        let price: JSONValue = parsePrice(form.price).map { .double(Double(priceText($0)) ?? 0) } ?? .null
        return [
            "name": .string(form.name.trimmingCharacters(in: .whitespacesAndNewlines)),
            "kind": trimmedOrNull(form.kind), "brand": trimmedOrNull(form.brand), "model": trimmedOrNull(form.model),
            "serial": trimmedOrNull(form.serial), "room": trimmedOrNull(form.room),
            "purchase_date": form.purchaseDate.map { .string(dayText($0)) } ?? .null,
            "purchase_price": price,
            "warranty_until": form.warrantyUntil.map { .string(dayText($0)) } ?? .null,
            "notes": trimmedOrNull(form.notes),
            "house_id": form.houseId.map { .string($0.uuidString.lowercased()) } ?? .null,
        ]
    }

    /// The `asset` row for a new asset; the server owns `updated_at`, `sync_seq` and `qr_code`, so the local row carries
    /// placeholders until the next pull replaces it.
    public static func row(id: UUID, householdId: UUID, form: AssetForm, now: Date) -> [String: JSONValue] {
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

    /// The warranty line for `until` as seen on `now`'s UTC day (MAINT-02 AC3). The text always says when it ends.
    public static func warranty(until: String?, now: Date, locale: Locale = .current) -> WarrantyStatus {
        guard let until, let end = day(until) else { return .none }
        let today = utc.startOfDay(for: now)
        let remaining = utc.dateComponents([.day], from: today, to: end).day ?? 0
        let when = display(day: end, locale: locale)
        if remaining < 0 { return .expired("Warranty ended \(when)") }
        if remaining <= warnDays { return .expiring("Warranty ends \(when)") }
        return .active("Warranty until \(when)")
    }

    /// Assets by room, rooms A to Z with the room-less ones last, each room's assets by name.
    public static func groups(_ rows: [AssetRow]) -> [AssetGroup] {
        func room(_ row: AssetRow) -> String {
            let trimmed = (row.room ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? noRoom : trimmed
        }
        var byRoom: [String: [AssetRow]] = [:]
        for row in rows { byRoom[room(row), default: []].append(row) }
        let rooms = byRoom.keys.sorted { a, b in
            if a == noRoom { return false }
            if b == noRoom { return true }
            return a.localizedCaseInsensitiveCompare(b) == .orderedAscending
        }
        return rooms.map { name in
            AssetGroup(room: name, rows: (byRoom[name] ?? []).sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending })
        }
    }

    /// "Boiler · Vaillant ecoTEC": the kind, then brand and model, whichever are set.
    public static func subtitle(_ row: AssetRow) -> String? {
        let make = [row.brand, row.model].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " ")
        let parts = [row.kind, make.isEmpty ? nil : make].compactMap { $0 }.filter { !$0.isEmpty }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    /// An SF Symbol for the kind, `shippingbox` when it is unknown.
    public static func icon(kind: String?) -> String {
        switch (kind ?? "").lowercased() {
        case "boiler", "heating": "flame"
        case "hvac", "ac", "air conditioner": "fanblades"
        case "roof": "house"
        case "appliance": "washer"
        default: "shippingbox"
        }
    }
}

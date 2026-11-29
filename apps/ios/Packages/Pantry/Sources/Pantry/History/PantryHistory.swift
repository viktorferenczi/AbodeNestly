import Foundation
import Observation
import Sync

/// One line of D2's History (PANT-07).
public struct HistoryRow: Sendable, Equatable, Identifiable {
    public var id: String
    public var date: Date
    public var delta: Double
    /// The movement reason as the server stores it: `added`, `used`, `restocked`, `discarded` or `adjusted`.
    public var reason: String
    /// "You", a member's name, or "Member" when the actor is unknown.
    public var who: String
    /// Queued here and not yet pulled back from the server.
    public var pending: Bool

    public init(id: String, date: Date, delta: Double, reason: String, who: String, pending: Bool) {
        self.id = id
        self.date = date
        self.delta = delta
        self.reason = reason
        self.who = who
        self.pending = pending
    }
}

/// Who is who in History: the signed-in member and the household's names, read from the members cache by the app (the
/// module cannot reach Core's cache, so the app target hands the names over).
public struct PantryPeople: Sendable, Equatable {
    public var meId: UUID?
    public var names: [UUID: String]

    public init(meId: UUID? = nil, names: [UUID: String] = [:]) {
        self.meId = meId
        self.names = names
    }
}

extension PantryItems {
    /// DESIGN D2 History: how many rows one page shows.
    public static let historyPage = 20

    /// "Added", "Used", "Restocked", "Discarded" or "Adjusted"; an unknown reason is shown capitalized.
    public static func reasonWord(_ reason: String) -> String {
        switch reason {
        case "added": "Added"
        case "used": "Used"
        case "restocked": "Restocked"
        case "discarded": "Discarded"
        case "adjusted": "Adjusted"
        default: reason.capitalized
        }
    }

    /// "+2 pcs", "−0.5 kg": a real minus sign, at most 3 decimals like the stepper. Web twin: `deltaLabel`.
    public static func deltaLabel(_ delta: Double, unit: String?, locale: Locale = .current) -> String {
        let magnitude = (abs(delta) * 1000).rounded() / 1000
        let number = magnitude.formatted(.number.precision(.fractionLength(0...3)).locale(locale))
        let sign = delta < 0 ? "−" : "+"
        let name = unit?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return name.isEmpty ? "\(sign)\(number)" : "\(sign)\(number) \(name)"
    }

    /// "29 Nov, 14:05" style date and time, in `locale` and `timeZone`.
    public static func historyWhen(_ date: Date, locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let style = Date.FormatStyle(locale: locale, calendar: calendar, timeZone: timeZone).day().month(.abbreviated).hour().minute()
        return date.formatted(style)
    }

    /// The item's usage history, newest first. A pulled movement replaces a queued change with the same id (the server keeps
    /// the mutation id as the movement id), so a change that just synced shows once. Ties on the date go to the higher
    /// `sync_seq` (queued rows count as newest), then to the higher id. Web twin: `historyRows` in `web/src/pantry/History.ts`.
    public static func historyRows(pulled: [PantryMovementRecord], queued: [QueuedDeltaRecord], people: PantryPeople = PantryPeople()) -> [HistoryRow] {
        var rows: [String: (row: HistoryRow, seq: Int)] = [:]
        for change in queued {
            rows[change.id] = (
                HistoryRow(id: change.id, date: change.date, delta: change.delta, reason: change.reason, who: "You", pending: true),
                Int.max
            )
        }
        for movement in pulled {
            let actor = movement.actorId.flatMap { UUID(uuidString: $0) }
            let who: String
            if let actor, actor == people.meId {
                who = "You"
            } else {
                who = actor.flatMap { people.names[$0] } ?? "Member"
            }
            rows[movement.id] = (
                HistoryRow(id: movement.id, date: movement.date, delta: movement.delta, reason: movement.reason, who: who, pending: false),
                movement.syncSeq
            )
        }
        return rows.values.sorted { a, b in
            if a.row.date != b.row.date { return a.row.date > b.row.date }
            if a.seq != b.seq { return a.seq > b.seq }
            return a.row.id > b.row.id
        }.map { $0.row }
    }
}

/// D2's History for one item: follows the local movements and queued deltas, so it reads offline and updates as a pull or a
/// tap lands. `pages` grows by `historyPage` with "Show older". Web twin: `ItemHistory.tsx`.
@Observable
@MainActor
public final class PantryHistoryModel {
    public private(set) var rows: [HistoryRow] = []
    /// `false` until the first read, so "No history yet" does not flash.
    public private(set) var loaded = false
    public private(set) var pages = 1

    public let itemId: UUID
    public let unit: String?
    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let people: PantryPeople
    @ObservationIgnored private let locale: Locale
    @ObservationIgnored private let timeZone: TimeZone

    public init(
        householdId: UUID, itemId: UUID, unit: String?, database: HouseholdDatabase, people: PantryPeople = PantryPeople(),
        locale: Locale = .current, timeZone: TimeZone = .current
    ) {
        self.householdId = householdId
        self.itemId = itemId
        self.unit = unit
        self.database = database
        self.people = people
        self.locale = locale
        self.timeZone = timeZone
    }

    /// The newest `pages` pages of rows.
    public var shown: [HistoryRow] { Array(rows.prefix(pages * PantryItems.historyPage)) }

    public var hasOlder: Bool { rows.count > shown.count }

    public func showOlder() { pages += 1 }

    public func when(_ row: HistoryRow) -> String { PantryItems.historyWhen(row.date, locale: locale, timeZone: timeZone) }

    public func delta(_ row: HistoryRow) -> String { PantryItems.deltaLabel(row.delta, unit: unit, locale: locale) }

    /// "Used, −1 pcs, You, 29 Nov, 14:05", with ", waiting to sync" for a queued row: the row read as one sentence.
    public func summary(_ row: HistoryRow) -> String {
        let parts = [PantryItems.reasonWord(row.reason), delta(row), row.who, when(row)] + (row.pending ? ["waiting to sync"] : [])
        return parts.joined(separator: ", ")
    }

    /// Follows the item's history until cancelled or the household's database closes.
    public func start() async {
        for await source in await database.observePantryHistory(householdId: householdId, itemId: itemId) {
            rows = PantryItems.historyRows(pulled: source.pulled, queued: source.queued, people: people)
            loaded = true
        }
        // A stream that ended at once (database not open): nothing to show.
        loaded = true
    }
}

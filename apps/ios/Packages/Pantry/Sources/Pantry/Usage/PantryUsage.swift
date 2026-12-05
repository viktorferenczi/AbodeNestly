import Foundation
import Observation
import Sync

/// One D5 row (PANT-11): the contract's `UsageStat` plus eight weekly bars, oldest first.
public struct PantryUsageRow: Sendable, Equatable, Identifiable {
    public var nameKey: String
    public var name: String
    public var unit: String?
    /// Used per week, at most 2 decimals.
    public var perWeek: Double
    /// The newest positive `added` or `restocked` movement.
    public var lastRestocked: Date?
    public var bars: [Double]

    public var id: String { nameKey }
}

public enum PantryUsageState: Sendable, Equatable {
    case insufficientData
    case populated
}

public struct PantryUsageResult: Sendable, Equatable {
    public var state: PantryUsageState
    public var rows: [PantryUsageRow]
}

extension PantryItems {
    public static let usageBarWeeks = 8
    /// Less movement history than this is not enough to call a rate (D5 `insufficient-data`).
    public static let usageMinHistoryDays = 14.0

    /// DESIGN D5, computed on the device. It mirrors `GET /pantry/usage` (`api/_lib/usage.ts`): consumption is `used` movements
    /// with a negative delta over the last 8 weeks, averaged over the item's own history but over at least one and at most
    /// those 8 weeks; items of the same name are one row; discards and adjustments are not use. Web twin: `usageModel` in
    /// `web/src/pantry/Usage.ts`.
    public static func usage(items: [PantryUsageItem], movements: [PantryUsageMovement], now: Date) -> PantryUsageResult {
        let day = 86_400.0
        let week = 7 * day
        let live = movements.filter { $0.date <= now }
        guard let earliest = live.map(\.date).min(), now.timeIntervalSince(earliest) / day >= usageMinHistoryDays else {
            return PantryUsageResult(state: .insufficientData, rows: [])
        }

        // Items of the same name (any unit) are one row, like the server's `name_key` grouping.
        var groups: [String: (name: String, unit: String?, ids: Set<UUID>)] = [:]
        for item in items {
            let key = NameKey.make(item.name)
            var group = groups[key] ?? (name: item.name, unit: item.unit, ids: [])
            // Like the server's `min(unit)`: a missing unit never hides a real one.
            if group.unit == nil, let unit = item.unit { group.unit = unit }
            group.ids.insert(item.id)
            groups[key] = group
        }
        if groups.isEmpty { return PantryUsageResult(state: .insufficientData, rows: []) }

        let windowStart = now.addingTimeInterval(-Double(usageBarWeeks) * week)
        var rows: [PantryUsageRow] = []
        for (key, group) in groups {
            var bars = [Double](repeating: 0, count: usageBarWeeks)
            var consumed = 0.0
            var first: Date?
            var restocked: Date?
            for move in live where group.ids.contains(move.itemId) {
                first = min(first ?? move.date, move.date)
                if move.delta > 0, move.reason == "added" || move.reason == "restocked" {
                    restocked = max(restocked ?? move.date, move.date)
                }
                if move.reason == "used", move.delta < 0, move.date >= windowStart {
                    consumed += -move.delta
                    let index = min(usageBarWeeks - 1, Int(move.date.timeIntervalSince(windowStart) / week))
                    bars[index] += -move.delta
                }
            }
            let weeks = first.map { min(Double(usageBarWeeks), max(1, now.timeIntervalSince($0) / week)) } ?? 1
            rows.append(PantryUsageRow(
                nameKey: key, name: group.name, unit: group.unit, perWeek: (consumed / weeks * 100).rounded() / 100,
                lastRestocked: restocked, bars: bars.map { ($0 * 1000).rounded() / 1000 }
            ))
        }
        rows.sort { $0.perWeek != $1.perWeek ? $0.perWeek > $1.perWeek : $0.nameKey < $1.nameKey }
        return PantryUsageResult(state: .populated, rows: rows)
    }

    /// Bar heights as a percentage of the row's busiest week, so a quiet item is not drawn flat next to a busy one.
    public static func usageBarHeights(_ bars: [Double]) -> [Int] {
        let top = bars.max() ?? 0
        return bars.map { top <= 0 ? 0 : Int(($0 / top * 100).rounded()) }
    }

    /// "2.5 kg / week", at most 2 decimals.
    public static func perWeekLabel(_ perWeek: Double, unit: String?, locale: Locale = .current) -> String {
        let number = perWeek.formatted(.number.precision(.fractionLength(0...2)).locale(locale))
        let name = unit?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return name.isEmpty ? "\(number) / week" : "\(number) \(name) / week"
    }

    /// "Last restocked 30 Nov", or "Never restocked". The date is a UTC calendar day, like the server's.
    public static func restockedLabel(_ date: Date?, locale: Locale = .current) -> String {
        guard let date else { return "Never restocked" }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let style = Date.FormatStyle(locale: locale, calendar: calendar, timeZone: calendar.timeZone).day().month(.abbreviated)
        return "Last restocked \(date.formatted(style))"
    }
}

/// D5's state: follows the household's items and pulled movements and recomputes on every change. Reads only the local
/// database, so it works offline. Web twin: `Usage.tsx`.
@Observable
@MainActor
public final class PantryUsageModel {
    public private(set) var result = PantryUsageResult(state: .insufficientData, rows: [])
    /// `false` until the first read, so the empty state does not flash.
    public private(set) var loaded = false

    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let now: @Sendable () -> Date

    public init(householdId: UUID, database: HouseholdDatabase, now: @escaping @Sendable () -> Date = { Date() }) {
        self.householdId = householdId
        self.database = database
        self.now = now
    }

    public func start() async {
        for await source in await database.observePantryUsage(householdId: householdId) {
            result = PantryItems.usage(items: source.items, movements: source.movements, now: now())
            loaded = true
        }
        loaded = true
    }
}

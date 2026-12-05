import Foundation
import GRDB

/// A `unit_conversion` row (PANT-13): "1 `fromUnit` = `factor` `toUnit`". The table has no `id`; the key is the pair.
public struct UnitConversionRow: Sendable, Equatable, Hashable {
    public var fromUnit: String
    public var toUnit: String
    public var factor: Double

    public init(fromUnit: String, toUnit: String, factor: Double) {
        self.fromUnit = fromUnit
        self.toUnit = toUnit
        self.factor = factor
    }
}

extension HouseholdDatabase {
    /// The household's conversions, re-emitted whenever they change. Finishes at once when the household is not open.
    public func observeUnitConversions(householdId: UUID) -> AsyncStream<[UnitConversionRow]> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> [UnitConversionRow] in
            try Row.fetchAll(
                db, sql: "SELECT from_unit, to_unit, factor FROM unit_conversion WHERE household_id = ?", arguments: [key]
            ).map { UnitConversionRow(fromUnit: $0["from_unit"], toUnit: $0["to_unit"], factor: $0["factor"]) }
        }
        return AsyncStream { continuation in
            let task = Task {
                do {
                    for try await value in observation.values(in: pool) { continuation.yield(value) }
                } catch {
                    // A closed pool ends the observation; the screen keeps its last value.
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    /// Stores a conversion the server has just accepted, so the screen updates at once. Nothing is queued: the table has
    /// no `id`, so `/sync` cannot carry it (SPEC §7) and the next pull brings the server's copy.
    public func putUnitConversion(householdId: UUID, _ row: UnitConversionRow) throws {
        let pool = try requirePool()
        guard handle?.householdId == householdId else { return }
        try pool.write { db in
            try db.execute(
                sql: "INSERT OR REPLACE INTO unit_conversion (household_id, from_unit, to_unit, factor) VALUES (?, ?, ?, ?)",
                arguments: [householdId.uuidString.lowercased(), row.fromUnit, row.toUnit, row.factor]
            )
        }
    }
}

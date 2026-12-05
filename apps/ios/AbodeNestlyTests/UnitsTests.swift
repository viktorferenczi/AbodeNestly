import Contract
import Foundation
import Testing
@testable import Pantry
@testable import Sync

private func conv(_ from: String, _ to: String, _ factor: Double) -> UnitConversionRow {
    UnitConversionRow(fromUnit: from, toUnit: to, factor: factor)
}

private actor Writes {
    var calls: [String] = []
    var accept = true
    func record(_ from: String, _ to: String, _ factor: Double) -> Bool {
        calls.append("\(from)|\(to)|\(factor)")
        return accept
    }
    func setAccept(_ value: Bool) { accept = value }
}

@Suite("PANT-13 unit logic")
struct UnitsLogicTests {
    @Test("PANT-13: a row reads '1 kg = 1000 g' with no thousands separator and at most six decimals")
    func label() {
        #expect(Units.label(conv("kg", "g", 1000)) == "1 kg = 1000 g")
        #expect(Units.label(conv("cup", "ml", 236.588)) == "1 cup = 236.588 ml")
        #expect(Units.formatFactor(0.1234567891) == "0.123457")
        #expect(Units.formatFactor(1_000_000) == "1000000")
    }

    @Test("PANT-13: rows sort by from-unit then to-unit, ignoring case")
    func sorting() {
        let sorted = Units.rows([conv("oz", "g", 28), conv("kg", "oz", 35), conv("KG", "g", 1000), conv("lb", "kg", 0.45)])
        #expect(sorted.map { "\($0.fromUnit)>\($0.toUnit)" } == ["KG>g", "kg>oz", "lb>kg", "oz>g"])
        #expect(Units.isDefaultsOnly([]))
        #expect(!Units.isDefaultsOnly([conv("kg", "g", 1000)]))
    }

    @Test("PANT-13: the factor accepts a comma and rejects zero, negatives, signs, exponents and text")
    func parse() {
        #expect(Units.parseFactor("1000") == .value(1000))
        #expect(Units.parseFactor(" 0,5 ") == .value(0.5))
        #expect(Units.parseFactor(".25") == .value(0.25))
        #expect(Units.parseFactor("") == .empty)
        #expect(Units.parseFactor("  ") == .empty)
        for bad in ["0", "0.0", "-1", "+1", "1e3", "abc", "1.2.3", ".", "1 000", "inf", "nan"] {
            #expect(Units.parseFactor(bad) == .invalid, "\(bad)")
        }
    }

    @Test("PANT-13: validation names the first problem; two units that differ only in case are the same unit")
    func validation() {
        #expect(Units.validate(from: "", to: "g", factor: .value(2)) == .from)
        #expect(Units.validate(from: "kg", to: " ", factor: .value(2)) == .to)
        #expect(Units.validate(from: "KG", to: "kg ", factor: .value(2)) == .same)
        #expect(Units.validate(from: "kg", to: "g", factor: .empty) == .factor)
        #expect(Units.validate(from: "kg", to: "g", factor: .invalid) == .factor)
        #expect(Units.validate(from: "kg", to: "g", factor: .value(1000)) == nil)
        #expect(ConversionProblem.same.message == "Choose two different units")
        #expect(ConversionProblem.factor.message == "Enter a number above 0")
    }

    @Test("PANT-13: AC3 a quantity converts forwards by the factor and backwards by its inverse, one figure per unit")
    func figures() {
        let rows = [conv("kg", "g", 1000), conv("kg", "lb", 2.2), conv("g", "oz", 0.0625)]
        #expect(Units.convertedFigures(quantity: 2, unit: "kg", rows: rows) == [
            ConvertedFigure(quantity: 2000, unit: "g"), ConvertedFigure(quantity: 4.4, unit: "lb"),
        ])
        #expect(Units.convertedFigures(quantity: 500, unit: "G", rows: rows) == [
            ConvertedFigure(quantity: 31.25, unit: "oz"), ConvertedFigure(quantity: 0.5, unit: "kg"),
        ])
        #expect(Units.convertedFigures(quantity: 1, unit: "bunch", rows: rows).isEmpty)
        #expect(Units.convertedFigures(quantity: 1, unit: nil, rows: rows).isEmpty)
        #expect(Units.convertedFigures(quantity: 1, unit: "  ", rows: rows).isEmpty)
        // Rows are read by from-unit, so "g > kg" comes before "kg > g" and wins when two rows reach the same unit.
        let twice = Units.convertedFigures(quantity: 1, unit: "kg", rows: [conv("kg", "g", 1000), conv("g", "kg", 0.5)])
        #expect(twice == [ConvertedFigure(quantity: 2, unit: "g")])
        #expect(Units.figureLabel(ConvertedFigure(quantity: 1.23456, unit: "kg"), locale: Locale(identifier: "en_US")) == "= 1.235 kg")
    }
}

@MainActor
@Suite("PANT-13 unit conversions", .serialized)
struct UnitsModelTests {
    @Test("PANT-13: a saved conversion goes to the writer, lands in the local table and is listed; nothing is queued")
    func save() async throws {
        let writes = Writes()
        let h = try await LocationsHarness(writeConversion: { await writes.record($0, $1, $2) })
        #expect(h.model.conversionsDefaultsOnly)
        #expect(await h.model.saveConversion(from: " kg ", to: "g", factor: 1000))
        #expect(await writes.calls == ["kg|g|1000.0"])
        await h.settle { h.model.conversionRows.count == 1 }
        #expect(h.model.conversionRows == [conv("kg", "g", 1000)])
        #expect(!h.model.conversionsDefaultsOnly)
        #expect(try await h.outbox("unit_conversion").isEmpty)
        #expect(await h.kickCount == 0)
    }

    @Test("PANT-13: saving a pair again changes its factor instead of adding a row")
    func replace() async throws {
        let h = try await LocationsHarness(writeConversion: { _, _, _ in true })
        #expect(await h.model.saveConversion(from: "kg", to: "g", factor: 1000))
        #expect(await h.model.saveConversion(from: "kg", to: "g", factor: 1001))
        await h.settle { h.model.conversionRows.first?.factor == 1001 }
        #expect(h.model.conversionRows == [conv("kg", "g", 1001)])
    }

    @Test("PANT-13: when the server does not accept it (offline) nothing is stored locally")
    func rejected() async throws {
        let writes = Writes()
        await writes.setAccept(false)
        let h = try await LocationsHarness(writeConversion: { await writes.record($0, $1, $2) })
        #expect(!(await h.model.saveConversion(from: "kg", to: "g", factor: 1000)))
        #expect(h.model.writeFailed)
        try await Task.sleep(for: .milliseconds(50))
        #expect(h.model.conversionRows.isEmpty)
    }

    @Test("PANT-13: an invalid pair never reaches the writer, and a model without one cannot save")
    func invalid() async throws {
        let writes = Writes()
        let h = try await LocationsHarness(writeConversion: { await writes.record($0, $1, $2) })
        #expect(!(await h.model.saveConversion(from: "kg", to: "KG", factor: 2)))
        #expect(!(await h.model.saveConversion(from: "kg", to: "g", factor: 0)))
        #expect(!(await h.model.saveConversion(from: "", to: "g", factor: 2)))
        #expect(await writes.calls.isEmpty)
        let bare = try await LocationsHarness()
        #expect(!(await bare.model.saveConversion(from: "kg", to: "g", factor: 1000)))
    }

    @Test("PANT-13: a pull fills the table (the server sends numeric as text) and the list follows it")
    func pulled() async throws {
        let h = try await LocationsHarness()
        let page = SyncPullPage(cursor: 4, hasMore: false, changes: ["unit_conversion": [
            ["household_id": .string(h.household.uuidString.lowercased()), "from_unit": .string("kg"), "to_unit": .string("g"),
             "factor": .string("1000"), "updated_at": .string("2026-12-05T10:00:00+00:00"), "sync_seq": .int(4)],
            ["household_id": .string(h.household.uuidString.lowercased()), "from_unit": .string("lb"), "to_unit": .string("kg"),
             "factor": .double(0.45), "sync_seq": .int(5)],
        ]])
        #expect(try await h.db.applyPull(householdId: h.household, page: page))
        await h.settle { h.model.conversionRows.count == 2 }
        #expect(h.model.conversionRows == [conv("kg", "g", 1000), conv("lb", "kg", 0.45)])
        // The same pair again replaces it.
        let again = SyncPullPage(cursor: 6, hasMore: false, changes: ["unit_conversion": [
            ["household_id": .string(h.household.uuidString.lowercased()), "from_unit": .string("kg"), "to_unit": .string("g"),
             "factor": .double(999), "sync_seq": .int(6)],
        ]])
        #expect(try await h.db.applyPull(householdId: h.household, page: again))
        await h.settle { h.model.conversionRows.first?.factor == 999 }
        #expect(h.model.conversionRows.first == conv("kg", "g", 999))
    }

    @Test("PANT-13: the table is not pushable, so the sync loop never sends it")
    func notPushable() {
        #expect(!SyncTables.pushable.contains("unit_conversion"))
    }
}

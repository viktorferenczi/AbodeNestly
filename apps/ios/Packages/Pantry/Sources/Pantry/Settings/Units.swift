import Foundation
import Sync

/// Why a conversion cannot be saved.
public enum ConversionProblem: Equatable, Sendable {
    case from
    case to
    case same
    case factor

    public var message: String {
        switch self {
        case .from: "Enter a unit"
        case .to: "Enter a unit to convert to"
        case .same: "Choose two different units"
        case .factor: "Enter a number above 0"
        }
    }
}

/// What the factor field holds: a usable number, nothing, or text that is not one.
public enum FactorParse: Equatable, Sendable {
    case value(Double)
    case empty
    case invalid
}

/// One amount in another unit: "= 1 kg".
public struct ConvertedFigure: Equatable, Sendable {
    public var quantity: Double
    public var unit: String
}

/// DESIGN D4 unit conversions (PANT-13) and D2's converted figure, kept apart from the views so they are table-testable.
/// Web twin: `web/src/pantry/Units.ts`.
public enum Units {
    public static let defaultsCaption = "Add a conversion like 1 kg = 1000 g to see amounts in another unit."
    public static let offlineNote = "Needs a connection to add a conversion"

    /// Units match ignoring case and surrounding space, so "KG" and "kg " are one unit.
    public static func key(_ unit: String) -> String {
        unit.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    /// "1000", "0.5": up to six decimals, no thousands separator, a point as the decimal mark whatever the locale.
    public static func formatFactor(_ factor: Double) -> String {
        factor.formatted(.number.locale(Locale(identifier: "en_US")).grouping(.never).precision(.fractionLength(0...6)))
    }

    /// "1 kg = 1000 g"
    public static func label(_ row: UnitConversionRow) -> String {
        "1 \(row.fromUnit) = \(formatFactor(row.factor)) \(row.toUnit)"
    }

    /// Conversions by from-unit then to-unit, ignoring case.
    public static func rows(_ rows: [UnitConversionRow]) -> [UnitConversionRow] {
        rows.sorted {
            let from = $0.fromUnit.localizedCaseInsensitiveCompare($1.fromUnit)
            if from != .orderedSame { return from == .orderedAscending }
            let to = $0.toUnit.localizedCaseInsensitiveCompare($1.toUnit)
            if to != .orderedSame { return to == .orderedAscending }
            return false
        }
    }

    /// DESIGN D4 `defaults-only`: no conversion has been added, so the screen hints at adding one.
    public static func isDefaultsOnly(_ rows: [UnitConversionRow]) -> Bool { rows.isEmpty }

    /// A positive, finite number; a comma is accepted as the decimal mark.
    public static func parseFactor(_ text: String) -> FactorParse {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: ",", with: ".")
        if trimmed.isEmpty { return .empty }
        // Digits with at most one point: no sign, exponent or second separator.
        var points = 0
        var digits = 0
        for character in trimmed {
            if character == "." { points += 1 } else if character.isASCII, character.isNumber { digits += 1 } else { return .invalid }
        }
        guard points <= 1, digits > 0, let value = Double(trimmed), value.isFinite, value > 0 else { return .invalid }
        return .value(value)
    }

    public static func validate(from: String, to: String, factor: FactorParse) -> ConversionProblem? {
        if key(from).isEmpty { return .from }
        if key(to).isEmpty { return .to }
        if key(from) == key(to) { return .same }
        if case .value = factor { return nil }
        return .factor
    }

    /// The same amount in the other units the household knows (PANT-13 AC3). A row "1 kg = 1000 g" turns kg into g by its
    /// factor and g into kg by its inverse. One figure per unit, the first row wins; the item's own unit is never repeated.
    public static func convertedFigures(quantity: Double, unit: String?, rows conversions: [UnitConversionRow]) -> [ConvertedFigure] {
        guard let unit, !key(unit).isEmpty else { return [] }
        let own = key(unit)
        var seen: Set<String> = [own]
        var figures: [ConvertedFigure] = []
        for row in rows(conversions) {
            let direct = key(row.fromUnit) == own
            let reverse = key(row.toUnit) == own
            guard direct || reverse else { continue }
            let other = direct ? row.toUnit : row.fromUnit
            guard seen.insert(key(other)).inserted else { continue }
            figures.append(ConvertedFigure(quantity: direct ? quantity * row.factor : quantity / row.factor, unit: other))
        }
        return figures
    }

    /// "= 1.5 kg"
    public static func figureLabel(_ figure: ConvertedFigure, locale: Locale = .current) -> String {
        "= \(figure.quantity.formatted(.number.locale(locale).precision(.fractionLength(0...3)))) \(figure.unit)"
    }
}

package com.abodenestly.pantry

import com.abodenestly.sync.UnitConversionRecord
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale

/** Why a conversion cannot be saved. */
enum class ConversionProblem(val message: String) {
    From("Enter a unit"),
    To("Enter a unit to convert to"),
    Same("Choose two different units"),
    Factor("Enter a number above 0"),
}

/** What the factor field holds: a usable number, nothing, or text that is not one. */
sealed interface FactorParse {
    data class Value(val factor: Double) : FactorParse

    data object Empty : FactorParse

    data object Invalid : FactorParse
}

/** One amount in another unit: "= 1 kg". */
data class ConvertedFigure(val quantity: Double, val unit: String)

/** DESIGN D4 unit conversions (PANT-13) and D2's converted figure, kept apart from the screens so they are table-testable. Twins: web `Units.ts`, iOS `Units`. */
object Units {
    const val DEFAULTS_CAPTION = "Add a conversion like 1 kg = 1000 g to see amounts in another unit."
    const val OFFLINE_NOTE = "Needs a connection to add a conversion"

    /** Units match ignoring case and surrounding space, so "KG" and "kg " are one unit. */
    fun key(unit: String): String = unit.trim().lowercase(Locale.ROOT)

    /** "1000", "0.5": up to six decimals, no thousands separator, a point as the decimal mark whatever the locale. */
    fun formatFactor(factor: Double): String = DecimalFormat("0.######", DecimalFormatSymbols(Locale.US)).format(factor)

    /** "1 kg = 1000 g" */
    fun label(row: UnitConversionRecord): String = "1 ${row.fromUnit} = ${formatFactor(row.factor)} ${row.toUnit}"

    /** Conversions by from-unit then to-unit, ignoring case. */
    fun rows(rows: List<UnitConversionRecord>): List<UnitConversionRecord> =
        rows.sortedWith(
            compareBy<UnitConversionRecord, String>(String.CASE_INSENSITIVE_ORDER) { it.fromUnit }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.toUnit },
        )

    /** DESIGN D4 `defaults-only`: no conversion has been added, so the screen hints at adding one. */
    fun isDefaultsOnly(rows: List<UnitConversionRecord>): Boolean = rows.isEmpty()

    /** A positive, finite number; a comma is accepted as the decimal mark. Digits with at most one point: no sign, exponent or second separator. */
    fun parseFactor(text: String): FactorParse {
        val trimmed = text.trim().replace(',', '.')
        if (trimmed.isEmpty()) return FactorParse.Empty
        if (!trimmed.all { it in '0'..'9' || it == '.' } || trimmed.count { it == '.' } > 1 || trimmed.none { it in '0'..'9' }) return FactorParse.Invalid
        val value = trimmed.toDoubleOrNull() ?: return FactorParse.Invalid
        return if (value.isFinite() && value > 0) FactorParse.Value(value) else FactorParse.Invalid
    }

    fun validate(from: String, to: String, factor: FactorParse): ConversionProblem? = when {
        key(from).isEmpty() -> ConversionProblem.From
        key(to).isEmpty() -> ConversionProblem.To
        key(from) == key(to) -> ConversionProblem.Same
        factor is FactorParse.Value -> null
        else -> ConversionProblem.Factor
    }

    /**
     * The same amount in the other units the household knows (PANT-13 AC3). A row "1 kg = 1000 g" turns kg into g by its factor and g
     * into kg by its inverse. One figure per unit, the first row wins; the item's own unit is never repeated.
     */
    fun convertedFigures(quantity: Double, unit: String?, conversions: List<UnitConversionRecord>): List<ConvertedFigure> {
        if (unit == null || key(unit).isEmpty()) return emptyList()
        val own = key(unit)
        val seen = hashSetOf(own)
        val figures = ArrayList<ConvertedFigure>()
        for (row in rows(conversions)) {
            val direct = key(row.fromUnit) == own
            val reverse = key(row.toUnit) == own
            if (!direct && !reverse) continue
            val other = if (direct) row.toUnit else row.fromUnit
            if (!seen.add(key(other))) continue
            figures += ConvertedFigure(if (direct) quantity * row.factor else quantity / row.factor, other)
        }
        return figures
    }

    /** "= 1.5 kg" */
    fun figureLabel(figure: ConvertedFigure, locale: Locale = Locale.getDefault()): String =
        "= ${NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 3 }.format(figure.quantity)} ${figure.unit}"
}

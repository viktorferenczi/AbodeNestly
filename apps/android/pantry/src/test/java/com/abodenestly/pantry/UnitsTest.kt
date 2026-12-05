package com.abodenestly.pantry

import com.abodenestly.sync.UnitConversionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** PANT-13 logic: the pure rules, with the same tables as web `Units.test.ts` and iOS `UnitsLogicTests`. */
class UnitsTest {
    private fun conv(from: String, to: String, factor: Double) = UnitConversionRecord(from, to, factor)

    @Test
    fun `PANT-13 a row reads 1 kg = 1000 g with no thousands separator and at most six decimals`() {
        assertEquals("1 kg = 1000 g", Units.label(conv("kg", "g", 1000.0)))
        assertEquals("1 cup = 236.588 ml", Units.label(conv("cup", "ml", 236.588)))
        assertEquals("0.123457", Units.formatFactor(0.1234567891))
        assertEquals("1000000", Units.formatFactor(1_000_000.0))
        // A comma-decimal locale never changes the stored text.
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("1000.5", Units.formatFactor(1000.5))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `PANT-13 rows sort by from-unit then to-unit ignoring case`() {
        val sorted = Units.rows(listOf(conv("oz", "g", 28.0), conv("kg", "oz", 35.0), conv("KG", "g", 1000.0), conv("lb", "kg", 0.45)))
        assertEquals(listOf("KG>g", "kg>oz", "lb>kg", "oz>g"), sorted.map { "${it.fromUnit}>${it.toUnit}" })
        assertTrue(Units.isDefaultsOnly(emptyList()))
        assertEquals(false, Units.isDefaultsOnly(listOf(conv("kg", "g", 1000.0))))
    }

    @Test
    fun `PANT-13 the factor accepts a comma and refuses zero, negatives, signs, exponents and text`() {
        assertEquals(FactorParse.Value(1000.0), Units.parseFactor("1000"))
        assertEquals(FactorParse.Value(0.5), Units.parseFactor(" 0,5 "))
        assertEquals(FactorParse.Value(0.25), Units.parseFactor(".25"))
        assertEquals(FactorParse.Empty, Units.parseFactor(""))
        assertEquals(FactorParse.Empty, Units.parseFactor("  "))
        for (bad in listOf("0", "0.0", "-1", "+1", "1e3", "abc", "1.2.3", ".", "1 000", "inf", "nan", "٣")) {
            assertEquals(bad, FactorParse.Invalid, Units.parseFactor(bad))
        }
    }

    @Test
    fun `PANT-13 validation names the first problem and treats units that differ only in case as the same`() {
        val ok = FactorParse.Value(2.0)
        assertEquals(ConversionProblem.From, Units.validate("", "g", ok))
        assertEquals(ConversionProblem.To, Units.validate("kg", " ", ok))
        assertEquals(ConversionProblem.Same, Units.validate("KG", "kg ", ok))
        assertEquals(ConversionProblem.Factor, Units.validate("kg", "g", FactorParse.Empty))
        assertEquals(ConversionProblem.Factor, Units.validate("kg", "g", FactorParse.Invalid))
        assertNull(Units.validate("kg", "g", FactorParse.Value(1000.0)))
        assertEquals("Choose two different units", ConversionProblem.Same.message)
        assertEquals("Enter a number above 0", ConversionProblem.Factor.message)
    }

    @Test
    fun `PANT-13 AC3 a quantity converts forwards by the factor and backwards by its inverse, one figure per unit`() {
        val rows = listOf(conv("kg", "g", 1000.0), conv("kg", "lb", 2.2), conv("g", "oz", 0.0625))
        assertEquals(listOf(ConvertedFigure(2000.0, "g"), ConvertedFigure(4.4, "lb")), Units.convertedFigures(2.0, "kg", rows))
        assertEquals(listOf(ConvertedFigure(31.25, "oz"), ConvertedFigure(0.5, "kg")), Units.convertedFigures(500.0, "G", rows))
        assertTrue(Units.convertedFigures(1.0, "bunch", rows).isEmpty())
        assertTrue(Units.convertedFigures(1.0, null, rows).isEmpty())
        assertTrue(Units.convertedFigures(1.0, "  ", rows).isEmpty())
        // Rows are read by from-unit, so "g > kg" comes before "kg > g" and wins when two rows reach the same unit.
        assertEquals(
            listOf(ConvertedFigure(2.0, "g")),
            Units.convertedFigures(1.0, "kg", listOf(conv("kg", "g", 1000.0), conv("g", "kg", 0.5))),
        )
        assertEquals("= 1.235 kg", Units.figureLabel(ConvertedFigure(1.23456, "kg"), Locale.US))
    }
}

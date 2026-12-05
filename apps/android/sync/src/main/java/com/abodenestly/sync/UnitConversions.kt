package com.abodenestly.sync

/**
 * A `unit_conversion` row (PANT-13): "1 [fromUnit] = [factor] [toUnit]". The table has no `id`; the key is the pair. Local projection,
 * not a contract entity (same as [CategoryRecord]). Twin: iOS `UnitConversionRow`.
 */
data class UnitConversionRecord(val fromUnit: String, val toUnit: String, val factor: Double)

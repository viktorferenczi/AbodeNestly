package com.abodenestly.pantry

import com.abodenestly.sync.LocationRecord

/**
 * What kind of place a `location` row is. The server seeds `fridge`, `freezer` and `pantry`; `other` is a person's own
 * place (SPEC §4 PANT-01). The declaration order is the order D1 and D4 show them in.
 */
enum class LocationKind(val wire: String, val label: String) {
    FRIDGE("fridge", "Fridge"),
    FREEZER("freezer", "Freezer"),
    PANTRY("pantry", "Pantry"),
    OTHER("other", "Other");

    companion object {
        /** A null or unknown wire value (a row written before the column existed) reads as [OTHER]. */
        fun fromWire(value: String?): LocationKind = entries.firstOrNull { it.wire == value } ?: OTHER
    }
}

/** A live location with how many live items are kept in it. */
data class LocationRow(val id: String, val name: String, val kind: LocationKind, val items: Int = 0)

/** Why a location name cannot be saved. */
sealed interface LocationNameProblem {
    val message: String

    data object Empty : LocationNameProblem {
        override val message: String get() = "Enter a name"
    }

    /** [name] is the existing place as it is stored, not as it was typed. */
    data class Duplicate(val name: String) : LocationNameProblem {
        override val message: String get() = "You already have a location called $name"
    }
}

/** DESIGN D1 and D4 logic, kept apart from the screens so it is table-testable. Twins: web `Locations.ts`, iOS `Locations`. */
object Locations {
    /** The kinds CORE-02-db seeds; `other` is only ever a person's own place. */
    private val seeded = setOf(LocationKind.FRIDGE, LocationKind.FREEZER, LocationKind.PANTRY)

    /** The D4 caption while nothing but the seeded places exists. */
    const val DEFAULTS_CAPTION = "Add a place like the garage shelf or the wine fridge."

    fun rows(records: List<LocationRecord>): List<LocationRow> =
        sorted(records.map { LocationRow(it.id, it.name, LocationKind.fromWire(it.kind)) })

    /** Defaults first in kind order (fridge, freezer, pantry), then the rest by name ignoring case; the id breaks ties so the order never flickers. */
    fun sorted(rows: List<LocationRow>): List<LocationRow> =
        rows.sortedWith(compareBy<LocationRow>({ it.kind.ordinal }, { it.name.lowercase() }, { it.id }))

    /** DESIGN D4 `defaults-only`: nothing but the seeded places, so the screen hints at adding one. */
    fun isDefaultsOnly(rows: List<LocationRow>): Boolean = rows.size <= seeded.size && rows.all { it.kind in seeded }

    /** True when the row's name already says its kind ("Fridge" on a fridge), so the icon's label would be read twice. */
    fun kindIsRedundant(row: LocationRow): Boolean = row.name.trim().equals(row.kind.label, ignoreCase = true)

    /** What TalkBack says for the kind icon: nothing when the name already says it ([kindIsRedundant]), so there is no "Fridge, Fridge". */
    fun kindDescription(row: LocationRow): String? = if (kindIsRedundant(row)) null else row.kind.label

    /** "3 items"; nothing when the place is empty. */
    fun itemsLabel(count: Int): String? = if (count <= 0) null else "$count ${if (count == 1) "item" else "items"}"

    /**
     * Trimmed and compared ignoring case, against the live locations [rows]. [exceptId] is the location being renamed,
     * so keeping its own name is not a duplicate.
     */
    fun validate(name: String, rows: List<LocationRow>, exceptId: String? = null): LocationNameProblem? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return LocationNameProblem.Empty
        val twin = rows.firstOrNull { it.id != exceptId && it.name.trim().equals(trimmed, ignoreCase = true) }
        return twin?.let { LocationNameProblem.Duplicate(it.name.trim()) }
    }

    /** D1's segment: `null` is "All". PANT-02 renders the result. */
    fun <T> itemsIn(items: List<T>, locationId: String?, locationOf: (T) -> String?): List<T> =
        if (locationId == null) items else items.filter { locationOf(it) == locationId }

    /** A stored selection that no longer names a live location falls back to All (`null`). */
    fun selection(stored: String, rows: List<LocationRow>): String? = stored.takeIf { id -> id.isNotEmpty() && rows.any { it.id == id } }
}

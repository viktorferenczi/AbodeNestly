package com.abodenestly.pantry

import com.abodenestly.sync.CategoryRecord
import java.time.LocalDate

/** Why a category name cannot be saved. */
sealed interface CategoryNameProblem {
    val message: String

    data object Empty : CategoryNameProblem {
        override val message: String get() = "Enter a name"
    }

    /** [name] is the name as it was typed, trimmed. */
    data class Duplicate(val name: String) : CategoryNameProblem {
        override val message: String get() = "You already have a category called $name"
    }
}

/** What the shelf-life field holds: nothing, whole days, or text that is neither. */
sealed interface ShelfDaysParse {
    data object None : ShelfDaysParse

    data class Days(val days: Int) : ShelfDaysParse

    data object Invalid : ShelfDaysParse
}

/** DESIGN D4 and D2 category logic, kept apart from the screens so it is table-testable. Twins: web `Categories.ts`, iOS `Categories`. */
object Categories {
    /** The ten names `create_household` seeds (PANT-08-db). */
    private val defaultNames = setOf("Dairy", "Meat", "Fish", "Fruit & veg", "Bakery", "Frozen", "Dry goods", "Tins & jars", "Drinks", "Other")

    const val MIN_SHELF_DAYS = 1
    const val MAX_SHELF_DAYS = 3650

    const val SHELF_PROBLEM = "Enter whole days from 1 to 3650, or leave it empty"
    const val DEFAULTS_CAPTION = "Add a category like Leftovers, with how long it usually keeps."

    /** "7 days", "1 day", or "No shelf life" when there is none. */
    fun shelfLabel(days: Int?): String = if (days == null) "No shelf life" else "$days ${if (days == 1) "day" else "days"}"

    /** Live categories by name, ignoring case; the id breaks ties so the order never flickers. */
    fun rows(categories: List<CategoryRecord>): List<CategoryRecord> =
        categories.filter { !it.isDeleted }.sortedWith(compareBy<CategoryRecord>({ it.name.lowercase() }, { it.id }))

    /** DESIGN D4 `defaults-only`: exactly the ten seeded names and nothing else, so the screen hints at adding one. */
    fun isDefaultsOnly(categories: List<CategoryRecord>): Boolean {
        val live = categories.filter { !it.isDeleted }
        return live.size == defaultNames.size && live.map { it.name }.toSet() == defaultNames
    }

    /**
     * Trimmed and compared ignoring case, against live categories only. [exceptId] is the category being edited, so keeping
     * its own name is not a duplicate.
     */
    fun validate(name: String, categories: List<CategoryRecord>, exceptId: String? = null): CategoryNameProblem? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return CategoryNameProblem.Empty
        val twin = categories.firstOrNull { !it.isDeleted && it.id != exceptId && it.name.trim().equals(trimmed, ignoreCase = true) }
        return if (twin == null) null else CategoryNameProblem.Duplicate(trimmed)
    }

    /** True for no shelf life (null) or whole days from [MIN_SHELF_DAYS] to [MAX_SHELF_DAYS]; twin of iOS `PantrySettingsModel.valid(shelfDays:)`. */
    fun validShelfDays(days: Int?): Boolean = days == null || days in MIN_SHELF_DAYS..MAX_SHELF_DAYS

    /** Empty is "no shelf life"; otherwise whole ASCII digits from 1 to 3650. */
    fun parseShelfDays(text: String): ShelfDaysParse {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ShelfDaysParse.None
        if (!trimmed.all { it in '0'..'9' }) return ShelfDaysParse.Invalid
        val days = trimmed.toIntOrNull() ?: return ShelfDaysParse.Invalid
        return if (days in MIN_SHELF_DAYS..MAX_SHELF_DAYS) ShelfDaysParse.Days(days) else ShelfDaysParse.Invalid
    }

    /** The added date plus [days] calendar days; no shelf life, or no date, means no suggestion. [LocalDate.plusDays] has no zone, so DST never shifts the day. */
    fun suggestExpiry(added: LocalDate?, days: Int?): LocalDate? = if (added == null || days == null) null else added.plusDays(days.toLong())

    // D2's picker and Suggest

    /** A chosen category that is no longer live (deleted elsewhere, or not known locally): D2 keeps it selectable so an edit never silently clears it. */
    fun isOrphan(id: String?, categories: List<CategoryRecord>): Boolean =
        id != null && categories.none { it.id == id && !it.isDeleted }

    /** "<name> (deleted)", or "(deleted)" when the category is not known locally. */
    fun orphanLabel(id: String, categories: List<CategoryRecord>): String =
        categories.firstOrNull { it.id == id }?.let { "${it.name} (deleted)" } ?: "(deleted)"

    /** The shelf life Suggest uses: the chosen category's, known locally even when it was deleted; none otherwise. */
    fun shelfDays(id: String?, categories: List<CategoryRecord>): Int? =
        if (id == null) null else categories.firstOrNull { it.id == id }?.defaultShelfDays

    /** The hint under Expires, also read by TalkBack as part of Suggest. */
    fun suggestHint(id: String?, categories: List<CategoryRecord>): String {
        val days = shelfDays(id, categories)
        return when {
            days != null -> "Sets Expires $days ${if (days == 1) "day" else "days"} after Added"
            isOrphan(id, categories) -> "This category was deleted"
            id == null -> "Pick a category first"
            else -> "This category has no shelf life"
        }
    }
}

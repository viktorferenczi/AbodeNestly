package com.abodenestly.pantry

import com.abodenestly.sync.PantryItemFields
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.ui.QuantityText
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.Normalizer
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Why an item cannot be saved. */
enum class ItemProblem(val message: String) {
    Empty("Enter a name"),
}

/** Why the low-stock threshold cannot be saved (PANT-04). A blank field is fine: it means no threshold. */
enum class ThresholdProblem(val message: String) {
    NotANumber("Enter a number, or leave it empty"),
}

/** How close an item's expiry is (DESIGN D1): [Soon] is today up to 7 days ahead, [Expired] is before today. */
enum class ExpiryState { Soon, Expired }

/** D3's three headings, in the order they show. */
enum class EatSoonKey(val title: String) { Today("Today"), Tomorrow("Tomorrow"), Week("This week") }

/** One heading of D3 with its rows. */
data class EatSoonGroup(val key: EatSoonKey, val items: List<PantryItemRecord>) {
    val title: String get() = key.title
}

/** One heading of D1 with its rows. [id] is null for the trailing "No location" group. */
data class ItemGroup(val id: String?, val name: String, val items: List<PantryItemRecord>) {
    /** A stable list identity, since the "No location" group has no id. */
    val key: String get() = id ?: "none"
}

/**
 * What the D2 sheet edits, as typed. Dates are `YYYY-MM-DD`; [expiresAt] is null for no expiry. Quantity is not here:
 * only movements change it (SPEC §5).
 */
data class ItemDraft(
    val name: String = "",
    val unit: String = "",
    val locationId: String? = null,
    val addedAt: String = "",
    val expiresAt: String? = null,
    val note: String = "",
    /** The threshold field as typed: blank is no threshold, a comma works as the decimal mark. */
    val lowThreshold: String = "",
    val autoAdd: Boolean = true,
    /** The chosen category (PANT-08), null for none. One deleted elsewhere stays chosen, so an edit never silently clears it. */
    val categoryId: String? = null,
)

/** DESIGN D1 and D2 logic, kept apart from the screens so it is table-testable. Twins: web `Items.ts`, iOS `PantryItems`. */
object PantryItems {
    /** DESIGN D1: warn at 7 days or fewer. */
    const val SOON_DAYS = 7L

    /**
     * DESIGN A6: how long a delete can be undone. Same value as `UNDO_MILLIS` in `:shopping`, which a module cannot
     * import (SPEC §2 principle 2).
     */
    const val UNDO_MILLIS = 5_000L

    /** DESIGN D1 search: how long the typed text rests before it filters. Same value as web and iOS, and `DEBOUNCE_MS` in `:core`'s search. */
    const val SEARCH_DEBOUNCE_MS = 150L

    /** A stored `YYYY-MM-DD`, or null when the text is not a date. */
    fun parse(iso: String?): LocalDate? = iso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    /** `soon`: today up to 7 days ahead; `expired`: before today; null with no date. */
    fun expiryState(expiresAt: String?, today: LocalDate): ExpiryState? {
        val day = parse(expiresAt) ?: return null
        val days = ChronoUnit.DAYS.between(today, day)
        return when {
            days < 0 -> ExpiryState.Expired
            days <= SOON_DAYS -> ExpiryState.Soon
            else -> null
        }
    }

    /**
     * DESIGN D3: items expiring on or before today + 7 days, grouped Today (including already expired), Tomorrow and This
     * week (today + 2 to today + 7), each sorted by expiry and then by name ignoring case. An item with no expiry, or an
     * unreadable one, is never listed and empty groups are left out. The rows are already live. Twins: web `eatSoonGroups`,
     * iOS `PantryItems.eatSoonGroups`.
     */
    fun eatSoonGroups(items: List<PantryItemRecord>, today: LocalDate): List<EatSoonGroup> {
        val dated = items.mapNotNull { item -> parse(item.expiresAt)?.let { day -> item to ChronoUnit.DAYS.between(today, day) } }
            .sortedWith(compareBy<Pair<PantryItemRecord, Long>>({ it.second }, { it.first.name.lowercase() }, { it.first.id }))
        fun rows(range: LongRange) = dated.filter { it.second in range }.map { it.first }
        return listOf(
            EatSoonGroup(EatSoonKey.Today, rows(Long.MIN_VALUE..0L)),
            EatSoonGroup(EatSoonKey.Tomorrow, rows(1L..1L)),
            EatSoonGroup(EatSoonKey.Week, rows(2L..SOON_DAYS)),
        ).filter { it.items.isNotEmpty() }
    }

    /**
     * "Expires 3 Dec", "Expires 3 Dec · soon" or "Expired 1 Dec"; null with no date. Said in words, as colour alone is not
     * enough (DESIGN Part G). [locale] is a parameter so a test is not at the mercy of the machine's.
     */
    fun expiryCaption(expiresAt: String?, today: LocalDate, locale: Locale = Locale.getDefault()): String? {
        val day = parse(expiresAt) ?: return null
        val text = DateTimeFormatter.ofPattern("d MMM", locale).format(day)
        return when (expiryState(expiresAt, today)) {
            ExpiryState.Expired -> "Expired $text"
            ExpiryState.Soon -> "Expires $text · soon"
            null -> "Expires $text"
        }
    }

    /** A stored date as the sheet shows it ("3 Dec 2026"); the text itself when it is not a date. */
    fun dateLabel(iso: String, locale: Locale = Locale.getDefault()): String =
        parse(iso)?.let { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(it) } ?: iso

    /** "2 kg", "1". Read-only on D2 until the stepper (PANT-03). */
    fun quantityLabel(quantity: Double, unit: String?, locale: Locale = Locale.getDefault()): String {
        val number = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 3 }.format(quantity)
        val trimmed = unit?.trim().orEmpty()
        return if (trimmed.isEmpty()) number else "$number $trimmed"
    }

    /**
     * Live items by location in the D1 order, each group sorted by name ignoring case. [selected] null is All (a heading
     * per group, empty groups left out); otherwise just that place, which may be empty. Items whose location is unset or
     * gone land in a trailing "No location" group, under All only. [locations] are the live places in D1 order.
     */
    fun rows(items: List<PantryItemRecord>, locations: List<LocationRow>, selected: String?): List<ItemGroup> {
        val places = Locations.sorted(locations)
        val known = places.mapTo(HashSet()) { it.id }
        val byName = compareBy<PantryItemRecord>({ it.name.lowercase() }, { it.id })
        val live = Locations.itemsIn(items, selected) { it.locationId }
        val groups = places
            .filter { selected == null || it.id == selected }
            .map { place -> ItemGroup(place.id, place.name, live.filter { it.locationId == place.id }.sortedWith(byName)) }
        if (selected != null) return groups
        val orphans = live.filter { it.locationId == null || it.locationId !in known }.sortedWith(byName)
        return (groups + ItemGroup(null, "No location", orphans)).filter { it.items.isNotEmpty() }
    }

    fun validate(name: String): ItemProblem? = if (name.isBlank()) ItemProblem.Empty else null

    /**
     * The threshold field's text: blank is no threshold (`Blank`, which never auto-adds); otherwise a number from 0 with at
     * most 3 decimals, a comma accepted. 0 is real ("low when out"). Twins: web `parseThreshold`, iOS `parseThreshold`.
     */
    fun parseThreshold(text: String): QuantityText.Parse = QuantityText.parse(text, allowZero = true)

    /** Null when the field can be saved. */
    fun validateThreshold(text: String): ThresholdProblem? =
        if (parseThreshold(text) == QuantityText.Parse.Invalid) ThresholdProblem.NotANumber else null

    /** DESIGN D2 `low`: the stored quantity is at or under the threshold. No threshold is never low. */
    fun isLow(item: PantryItemRecord): Boolean = item.lowThreshold?.let { item.quantity <= it } ?: false

    /**
     * The D2 `low` banner, judged on the stored row: it names the list only when shopping is on and the item's `auto_add`
     * is on, so it never claims a list line that cannot exist. Null when the item is not low.
     */
    fun lowBanner(item: PantryItemRecord, shoppingOn: Boolean): String? {
        if (!isLow(item)) return null
        return if (shoppingOn && item.autoAdd) "Below threshold — on the Groceries list" else "Below threshold"
    }

    /** Case- and accent-insensitive form of a search text or an item name. Twins: web `foldText`, iOS `fold`. */
    fun fold(text: String): String =
        MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase(Locale.ROOT)

    private val MARKS = Regex("\\p{M}")

    /** DESIGN D1 search (PANT-06): items whose name contains the trimmed [query]. An empty query keeps everything. Twins: web `filterItems`, iOS `PantryItems.filter`. */
    fun filter(items: List<PantryItemRecord>, query: String): List<PantryItemRecord> {
        val needle = fold(query.trim())
        if (needle.isEmpty()) return items
        return items.filter { fold(it.name).contains(needle) }
    }

    /** `No items match "milk"` for D1's `filtered-empty` while a search is active. */
    fun noMatchTitle(query: String): String = "No items match \"$query\""

    /** The line under [noMatchTitle]. */
    const val NO_MATCH_HINT = "Try another name or place."

    /** "Nothing in Fridge yet" for D1's `filtered-empty`. */
    fun filteredEmptyTitle(place: String?): String = "Nothing in ${place ?: "this place"} yet"

    /** The draft the sheet starts from: the item as it is, or a new one in [defaultLocationId] added [today]. */
    fun draftFor(item: PantryItemRecord?, defaultLocationId: String?, today: LocalDate): ItemDraft =
        if (item == null) {
            ItemDraft(locationId = defaultLocationId, addedAt = today.toString())
        } else {
            ItemDraft(
                name = item.name, unit = item.unit.orEmpty(), locationId = item.locationId,
                addedAt = item.addedAt.ifEmpty { today.toString() }, expiresAt = item.expiresAt, note = item.note.orEmpty(),
                lowThreshold = QuantityText.format(item.lowThreshold), autoAdd = item.autoAdd, categoryId = item.categoryId,
            )
        }

    /**
     * What gets stored: trimmed, blank text as null. A location that is no longer offered ([places]) reads "No location";
     * a blank added date means [today].
     */
    fun fields(draft: ItemDraft, places: List<LocationRow>, today: LocalDate): PantryItemFields = PantryItemFields(
        name = draft.name.trim(),
        unit = draft.unit.trim().ifEmpty { null },
        locationId = draft.locationId?.takeIf { id -> places.any { it.id == id } },
        addedAt = draft.addedAt.ifEmpty { today.toString() },
        expiresAt = draft.expiresAt?.ifEmpty { null },
        note = draft.note.trim().ifEmpty { null },
        lowThreshold = (parseThreshold(draft.lowThreshold) as? QuantityText.Parse.Valid)?.value,
        autoAdd = draft.autoAdd,
        categoryId = draft.categoryId,
    )

    /**
     * The columns of [before] that [to] changes, ready for a patch: only these are written and queued, so an untouched
     * column is never overwritten (empty when nothing changed). Names are the server's.
     */
    fun changes(before: PantryItemRecord, to: PantryItemFields): JsonObject {
        val changed = LinkedHashMap<String, JsonElement>()
        fun text(value: String?) = if (value == null) JsonNull else JsonPrimitive(value)
        if (to.name != before.name) changed["name"] = JsonPrimitive(to.name)
        if (to.unit != before.unit) changed["unit"] = text(to.unit)
        if (to.locationId != before.locationId) changed["location_id"] = text(to.locationId)
        if (to.addedAt != before.addedAt) changed["added_at"] = JsonPrimitive(to.addedAt)
        if (to.expiresAt != before.expiresAt) changed["expires_at"] = text(to.expiresAt)
        if (to.note != before.note) changed["note"] = text(to.note)
        if (to.lowThreshold != before.lowThreshold) changed["low_threshold"] = to.lowThreshold?.let { JsonPrimitive(it) } ?: JsonNull
        if (to.categoryId != before.categoryId) changed["category_id"] = text(to.categoryId)
        if (to.autoAdd != before.autoAdd) changed["auto_add"] = JsonPrimitive(to.autoAdd)
        return JsonObject(changed)
    }
}

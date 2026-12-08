package com.abodenestly.pantry

import com.abodenestly.sync.NameKey
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.sync.RecipeIngredientInput
import com.abodenestly.sync.RecipeIngredientRecord
import com.abodenestly.sync.RecipeRecord
import com.abodenestly.sync.UnitConversionRecord
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToLong

/** One ingredient of a recipe with its stock status. */
data class RecipeLine(
    val ingredient: RecipeIngredientRecord,
    val inStock: Boolean,
    /** What is still needed in the ingredient's own unit, or null when it has no amount. */
    val shortfall: Double?,
    /** A second line of the same ingredient and unit: its amount is already part of the first line's shortfall. */
    val isRepeat: Boolean,
) {
    val id: String get() = ingredient.id
}

/** One D6 row: the recipe, its live ingredients and how many of them are in stock. */
data class RecipeSummary(
    val recipe: RecipeRecord,
    val lines: List<RecipeLine>,
    val have: Int,
    val total: Int,
    /** All ingredients in stock. A recipe with no ingredients is never makeable. */
    val canMake: Boolean,
) {
    val id: String get() = recipe.id
}

enum class RecipeFilter { All, CanMake }

/** A quantity field: empty is no amount, otherwise a number above 0. */
sealed interface RecipeQuantity {
    data object None : RecipeQuantity

    data class Value(val value: Double) : RecipeQuantity

    data object Invalid : RecipeQuantity
}

/** An ingredient row of the edit form, as text. [existingId] is set when the row is a saved ingredient. [key] identifies the row in the form. */
data class RecipeIngredientDraft(
    val key: String = UUID.randomUUID().toString(),
    val existingId: String? = null,
    val name: String = "",
    val quantity: String = "",
    val unit: String = "",
)

data class RecipeIngredientIssue(val nameEmpty: Boolean = false, val quantityInvalid: Boolean = false) {
    val isClean: Boolean get() = !nameEmpty && !quantityInvalid
}

/** What a draft is worth: its problems, and the ingredients to save when there are none. */
data class RecipeDraftCheck(
    val nameEmpty: Boolean,
    /** One entry per draft row, in order; a row left entirely blank is clean and ignored. */
    val issues: List<RecipeIngredientIssue>,
    val ingredients: List<RecipeIngredientInput>,
) {
    val isValid: Boolean get() = !nameEmpty && issues.all { it.isClean }
}

/**
 * DESIGN D6 and D7 (PANT-12), computed on the device from the local pantry; never `GET /pantry/can-make`, so it works offline.
 * The same in-stock rule as the route (`api/_lib/canMake.ts`), web (`web/src/pantry/Recipes.ts`) and iOS (`PantryRecipes`): an
 * ingredient matches live pantry items by name key, counting other units through the household's conversions. Without a quantity
 * it needs any stock above 0. With one, the stock in the same unit (ignoring case and spaces; no unit is a unit of its own) must
 * cover it, adding up the recipe's repeated lines of that name and unit; if nothing is held in that unit the amounts cannot be
 * compared, so any positive stock of the name counts.
 */
object PantryRecipes {
    private fun unitKey(unit: String?): String = (unit ?: "").trim().lowercase(Locale.ROOT)

    /** Three decimals, like the quantities the server stores, so `0.7 + 0.1` still covers `0.8`. */
    internal fun round3(value: Double): Double = (value * 1000).roundToLong() / 1000.0

    private class Stock(val total: Double, val comparable: Boolean, val any: Boolean)

    /**
     * How much of [unit] the live items named [key] hold, counting other units through the conversions. `comparable` is false
     * when none of them could be compared; `any` is whether any of that name holds something.
     */
    private fun stockOf(stock: List<PantryItemRecord>, key: String, unit: String?, conversions: List<UnitConversionRecord>): Stock {
        var total = 0.0
        var comparable = false
        var any = false
        for (item in stock) {
            if (NameKey.make(item.name) != key) continue
            if (item.quantity > 0) any = true
            if (unit == null || item.unit == null || unitKey(item.unit) == unitKey(unit)) {
                total += item.quantity
                comparable = true
                continue
            }
            val figure = Units.convertedFigures(item.quantity, item.unit, conversions).firstOrNull { Units.key(it.unit) == unitKey(unit) }
            if (figure != null) {
                total += figure.quantity
                comparable = true
            }
        }
        return Stock(round3(total), comparable, any)
    }

    /** The ingredients in the order written, each marked in stock or not. Same rule as the web `matchRecipe`. */
    fun lines(ingredients: List<RecipeIngredientRecord>, stock: List<PantryItemRecord>, conversions: List<UnitConversionRecord> = emptyList()): List<RecipeLine> {
        // Repeated lines (sugar for the dough and for the glaze) need their amounts added up.
        fun group(i: RecipeIngredientRecord) = "${NameKey.make(i.name)}\u0000${unitKey(i.unit)}"
        val needed = HashMap<String, Double>()
        val first = HashMap<String, String>()
        for (i in ingredients) {
            val key = group(i)
            if (key !in first) first[key] = i.id
            i.quantity?.let { needed[key] = (needed[key] ?: 0.0) + it }
        }
        return ingredients.map { i ->
            val key = group(i)
            val isRepeat = first[key] != i.id
            val have = stockOf(stock, NameKey.make(i.name), i.unit, conversions)
            val amount = needed[key]
                ?: return@map RecipeLine(i, have.any, null, isRepeat)
            if (!have.comparable) {
                val shortfall = if (have.any || isRepeat) 0.0 else amount
                return@map RecipeLine(i, have.any, shortfall, isRepeat)
            }
            val missing = round3(amount - have.total)
            RecipeLine(i, missing <= 0, if (missing > 0) (if (isRepeat) 0.0 else missing) else 0.0, isRepeat)
        }
    }

    /** One summary per recipe, by name. */
    fun summaries(
        recipes: List<RecipeRecord>,
        ingredients: List<RecipeIngredientRecord>,
        stock: List<PantryItemRecord>,
        conversions: List<UnitConversionRecord> = emptyList(),
    ): List<RecipeSummary> {
        val byRecipe = ingredients.groupBy { it.recipeId }
        return recipes
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            .map { recipe ->
                val lines = lines(byRecipe[recipe.id].orEmpty(), stock, conversions)
                val have = lines.count { it.inStock }
                RecipeSummary(recipe, lines, have, lines.size, lines.isNotEmpty() && have == lines.size)
            }
    }

    fun filter(rows: List<RecipeSummary>, filter: RecipeFilter): List<RecipeSummary> =
        if (filter == RecipeFilter.CanMake) rows.filter { it.canMake } else rows

    /** "7 of 9 in stock". */
    fun stockLabel(have: Int, total: Int): String = "$have of $total in stock"

    /** "2 kg flour", "3 eggs", or just "salt" when no amount is given. */
    fun ingredientLabel(ingredient: RecipeIngredientRecord, locale: Locale = Locale.getDefault()): String {
        val quantity = ingredient.quantity ?: return ingredient.name
        val amount = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 3 }.format(quantity)
        val unit = ingredient.unit?.trim().orEmpty()
        return if (unit.isEmpty()) "$amount ${ingredient.name}" else "$amount $unit ${ingredient.name}"
    }

    /**
     * The lines "Add missing to list" writes: every missing ingredient once (a repeated line is part of the first), with the
     * shortfall as the amount, or the written amount when there is no shortfall to name.
     */
    fun missingToAdd(lines: List<RecipeLine>): List<RecipeIngredientInput> =
        lines.filter { !it.inStock && !it.isRepeat }.map { line ->
            val amount = if ((line.shortfall ?: 0.0) > 0) line.shortfall else line.ingredient.quantity
            RecipeIngredientInput(name = line.ingredient.name, quantity = amount, unit = line.ingredient.unit)
        }

    /** "Added 2 items to Groceries". */
    fun addedMessage(count: Int, listName: String): String = "Added $count ${if (count == 1) "item" else "items"} to $listName"

    // The edit form

    fun parseQuantity(text: String): RecipeQuantity {
        val trimmed = text.trim().replace(',', '.')
        if (trimmed.isEmpty()) return RecipeQuantity.None
        if (!QUANTITY.matches(trimmed)) return RecipeQuantity.Invalid
        val value = trimmed.toDoubleOrNull() ?: return RecipeQuantity.Invalid
        // 0.0004 rounds to 0, which is no amount at all.
        val rounded = round3(value)
        return if (value > 0 && rounded > 0) RecipeQuantity.Value(rounded) else RecipeQuantity.Invalid
    }

    private val QUANTITY = Regex("""^\d*\.?\d+$""")

    /** A blank new row is ignored; a row with an amount or unit needs a name; an amount must be above 0 or empty. */
    fun validate(name: String, rows: List<RecipeIngredientDraft>): RecipeDraftCheck {
        val issues = ArrayList<RecipeIngredientIssue>()
        val parsed = ArrayList<RecipeIngredientInput>()
        for (row in rows) {
            val rowName = row.name.trim()
            val blank = rowName.isEmpty() && row.quantity.isBlank() && row.unit.isBlank()
            if (blank && row.existingId == null) {
                issues += RecipeIngredientIssue()
                continue
            }
            val quantity = parseQuantity(row.quantity)
            val issue = RecipeIngredientIssue(nameEmpty = rowName.isEmpty(), quantityInvalid = quantity == RecipeQuantity.Invalid)
            issues += issue
            if (!issue.isClean) continue
            val amount = (quantity as? RecipeQuantity.Value)?.value
            val unit = row.unit.trim()
            parsed += RecipeIngredientInput(id = row.existingId, name = rowName, quantity = amount, unit = unit.ifEmpty { null })
        }
        return RecipeDraftCheck(name.isBlank(), issues, parsed)
    }

    /** The form rows of a saved recipe. */
    fun drafts(ingredients: List<RecipeIngredientRecord>): List<RecipeIngredientDraft> = ingredients.map { i ->
        RecipeIngredientDraft(
            existingId = i.id, name = i.name,
            quantity = i.quantity?.let { DecimalFormat("0.###", DecimalFormatSymbols(Locale.US)).format(it) }.orEmpty(),
            unit = i.unit.orEmpty(),
        )
    }
}

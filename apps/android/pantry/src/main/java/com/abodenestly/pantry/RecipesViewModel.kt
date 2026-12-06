package com.abodenestly.pantry

import androidx.lifecycle.ViewModel
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.sync.RecipeIngredientInput
import com.abodenestly.sync.RecipeIngredientRecord
import com.abodenestly.sync.RecipeRecord
import com.abodenestly.sync.RecipeTargetList
import com.abodenestly.sync.UnitConversionRecord
import com.abodenestly.sync.addRecipeItems
import com.abodenestly.sync.deleteRecipe
import com.abodenestly.sync.saveRecipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.time.Instant
import java.util.UUID

/**
 * What D6 and D7 show. [loaded] is false until the recipes, their ingredients, the pantry and the target list were all read, so
 * the empty state does not flash. [summaries] are every recipe by name; D6 filters them with [PantryRecipes.filter]. [target] is the list
 * Add missing writes to, or null when the household has none. [notice] is the line set after Add missing; [writeFailed] when a write
 * could not be stored locally.
 */
data class RecipesUiState(
    val loaded: Boolean = false,
    val online: Boolean = true,
    val summaries: List<RecipeSummary> = emptyList(),
    val target: RecipeTargetList? = null,
    val notice: String? = null,
    /** Counts every notice set, so a repeat of the same text is a new event for TalkBack. */
    val noticeCount: Int = 0,
    val writeFailed: Boolean = false,
) {
    fun summary(id: String): RecipeSummary? = summaries.firstOrNull { it.id == id }
}

private class Source(
    val recipes: List<RecipeRecord>?,
    val ingredients: List<RecipeIngredientRecord>?,
    val items: List<PantryItemRecord>?,
    val conversions: List<UnitConversionRecord>,
    val targetRead: Boolean,
    val target: RecipeTargetList?,
)

/**
 * DESIGN D6 (Recipes) and D7 (a recipe), PANT-12. Follows the household's recipes, ingredients, pantry stock, unit conversions and
 * target list in the local database and recomputes the in-stock match on every change, so it works offline. Every write goes through
 * the outbox in one local transaction and then [kick]s sync. Twins: iOS `RecipesModel`, web `useRecipeData`.
 */
class RecipesViewModel(
    private val householdId: UUID,
    private val database: DatabaseRegistry,
    private val kick: suspend () -> Unit,
    isOnline: StateFlow<Boolean>,
    private val userId: String? = null,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {
    private val noticeFlow = MutableStateFlow<String?>(null)
    private val noticeCountFlow = MutableStateFlow(0)
    private val failedFlow = MutableStateFlow(false)
    private val filterFlow = MutableStateFlow(RecipeFilter.All)

    /** D6's segment. */
    val filter: StateFlow<RecipeFilter> = filterFlow

    fun setFilter(value: RecipeFilter) {
        filterFlow.value = value
    }

    private val recipes: Flow<List<RecipeRecord>?> = flow {
        emit(null)
        emitAll(database.recipeRows(householdId))
    }
    private val ingredients: Flow<List<RecipeIngredientRecord>?> = flow {
        emit(null)
        emitAll(database.recipeIngredientRows(householdId))
    }
    private val items: Flow<List<PantryItemRecord>?> = flow {
        emit(null)
        emitAll(database.pantryItemRows(householdId))
    }
    private val conversions: Flow<List<UnitConversionRecord>> = flow {
        emit(emptyList())
        emitAll(database.unitConversionRows(householdId))
    }
    private val target: Flow<Pair<Boolean, RecipeTargetList?>> = flow {
        emit(false to null)
        emitAll(database.recipeTargetList(householdId).map { true to it })
    }

    private val source: Flow<Source> = combine(recipes, ingredients, items, conversions, target) { r, i, s, c, t ->
        Source(r, i, s, c, t.first, t.second)
    }

    val state: StateFlow<RecipesUiState> = combine(source, isOnline, noticeFlow, noticeCountFlow, failedFlow) { read, online, notice, count, failed ->
        val loaded = read.recipes != null && read.ingredients != null && read.items != null && read.targetRead
        RecipesUiState(
            loaded = loaded,
            online = online,
            summaries = if (loaded) PantryRecipes.summaries(read.recipes.orEmpty(), read.ingredients.orEmpty(), read.items.orEmpty(), read.conversions) else emptyList(),
            target = read.target,
            notice = notice,
            noticeCount = count,
            writeFailed = failed,
        )
    }.stateIn(scope, SharingStarted.Eagerly, RecipesUiState(online = isOnline.value))

    /** D7 clears the line when it opens, so an old "Added 2 items" does not greet the next recipe. */
    fun clearNotice() {
        noticeFlow.value = null
    }

    /** What Add missing to list would write now. */
    fun toAdd(summary: RecipeSummary): List<RecipeIngredientInput> = PantryRecipes.missingToAdd(summary.lines)

    /** Saves the form (creates when [editing] is null) and returns the recipe's id, or null when it was invalid or could not be stored. */
    suspend fun save(editing: RecipeSummary?, name: String, instructions: String, rows: List<RecipeIngredientDraft>): String? {
        val check = PantryRecipes.validate(name, rows)
        if (!check.isValid) return null
        failedFlow.value = false
        return try {
            val id = editing?.id ?: newId()
            val ingredientIds = check.ingredients.map { newId() }
            val saved = database.saveRecipe(
                householdId, id, editing?.recipe, editing?.lines?.map { it.ingredient }.orEmpty(), name, instructions, check.ingredients, ingredientIds, now(),
            )
            kick()
            saved
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failedFlow.value = true
            null
        }
    }

    suspend fun delete(id: String): Boolean = try {
        database.deleteRecipe(householdId, id, now())
        kick()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        failedFlow.update { true }
        false
    }

    /** DESIGN D7 "Add missing to list". Returns how many items were added (0 when there was no list or nothing was left to add). */
    suspend fun addMissing(summary: RecipeSummary): Int {
        val list = state.value.target ?: return 0
        val lines = toAdd(summary)
        if (lines.isEmpty()) return 0
        return try {
            val count = database.addRecipeItems(householdId, list.id, lines, userId, lines.map { newId() }, now())
            noticeCountFlow.update { it + 1 }
            noticeFlow.value = PantryRecipes.addedMessage(count, list.name)
            kick()
            count
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failedFlow.value = true
            0
        }
    }
}

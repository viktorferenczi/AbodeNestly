package com.abodenestly.pantry

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.sync.RecipeIngredientRecord
import com.abodenestly.sync.RecipeRecord
import com.abodenestly.sync.RecipeTargetList
import com.abodenestly.ui.AbodeTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * DESIGN D6 (`empty`, `populated`, `can-make-empty`) and D7 (`all-in-stock`, `missing-some`, `edit`) for PANT-12 (TESTING §7). The screens
 * take plain state, so no database is needed; the sheet's body is mounted inline, so Robolectric never drives the popup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class RecipesComposeTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var savedLocale: Locale

    @Before
    fun pinLocale() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.UK)
    }

    @After
    fun restoreLocale() = Locale.setDefault(savedLocale)

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun item(name: String, quantity: Double, unit: String? = null) = PantryItemRecord("p-$name", name, null, quantity, unit, "2026-12-01", null, null)

    private fun ing(id: String, recipe: String, name: String, quantity: Double? = null, unit: String? = null) = RecipeIngredientRecord(id, recipe, name, quantity, unit)

    private val recipes = listOf(RecipeRecord("r1", "Pancakes", "Mix and fry."), RecipeRecord("r2", "Brine"), RecipeRecord("r3", "Toast"))
    private val ingredients = listOf(
        ing("i1", "r1", "Flour", 500.0, "g"), ing("i2", "r1", "Eggs", 2.0), ing("i3", "r1", "Salt"),
        ing("i4", "r2", "Salt"), ing("i5", "r2", "Water"),
    )
    private val stock = listOf(item("Flour", 300.0, "g"), item("Eggs", 6.0), item("Salt", 1.0), item("Water", 1.0, "l"))

    private fun ui(summaries: List<RecipeSummary>, loaded: Boolean = true, online: Boolean = true) = RecipesUiState(loaded = loaded, online = online, summaries = summaries)

    private val mixed = PantryRecipes.summaries(recipes, ingredients, stock)

    private fun showList(
        state: RecipesUiState,
        filter: RecipeFilter = RecipeFilter.All,
        onFilter: (RecipeFilter) -> Unit = {},
        onBack: () -> Unit = {},
        onAdd: () -> Unit = {},
        onOpen: (String) -> Unit = {},
    ) {
        rule.setContent { AbodeTheme { RecipesListContent(state, filter, onFilter, onBack, onAdd, onOpen) } }
        rule.waitForIdle()
    }

    // D6

    @Test
    fun `PANT-12 AC5 no recipes shows the empty state, and its action opens the new recipe form`() {
        var added = 0
        showList(ui(emptyList()), onAdd = { added++ })
        assertTrue(exists("recipes.empty"))
        assertFalse(exists("recipes.filter"))
        assertFalse(exists("recipes.list"))
        rule.onNodeWithTag("recipes.first").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("recipes.first").performClick()
        assertEquals(1, added)
    }

    @Test
    fun `PANT-12 while the reads are pending nothing is shown`() {
        showList(ui(emptyList(), loaded = false))
        assertFalse(exists("recipes.empty"))
        assertFalse(exists("recipes.list"))
        assertFalse(exists("recipes.canMakeEmpty"))
        assertTrue(exists("recipes.title"))
    }

    @Test
    fun `PANT-12 populated lists the recipes by name with how many ingredients are in stock, and a tap opens one`() {
        val opened = mutableListOf<String>()
        showList(ui(mixed), onOpen = { opened += it })
        assertTrue(exists("recipes.filter"))
        rule.onNodeWithTag("recipes.row.r1.name", useUnmergedTree = true).assertTextEquals("Pancakes")
        rule.onNodeWithTag("recipes.row.r1.stock", useUnmergedTree = true).assertTextEquals("2 of 3 in stock")
        rule.onNodeWithTag("recipes.row.r2.stock", useUnmergedTree = true).assertTextEquals("2 of 2 in stock")
        rule.onNodeWithTag("recipes.row.r3.stock", useUnmergedTree = true).assertTextEquals("0 of 0 in stock")
        rule.onNodeWithTag("recipes.row.r1").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("recipes.row.r2").performClick()
        assertEquals(listOf("r2"), opened)
    }

    @Test
    fun `PANT-12 AC1 Can make lists only the recipes with everything in stock`() {
        var filter by mutableStateOf(RecipeFilter.All)
        rule.setContent { AbodeTheme { RecipesListContent(ui(mixed), filter, { filter = it }, {}, {}, {}) } }
        rule.waitForIdle()
        assertTrue(exists("recipes.row.r1") && exists("recipes.row.r2") && exists("recipes.row.r3"))
        rule.onNodeWithTag("recipes.filter.canmake").performClick()
        rule.waitForIdle()
        assertTrue(exists("recipes.row.r2"))
        assertFalse(exists("recipes.row.r1"))
        assertFalse(exists("recipes.row.r3"))
        rule.onNodeWithTag("recipes.filter.all").performClick()
        rule.waitForIdle()
        assertTrue(exists("recipes.row.r1"))
    }

    @Test
    fun `PANT-12 can-make-empty explains that something is missing for every recipe, and All shows them`() {
        val none = PantryRecipes.summaries(recipes.take(1), ingredients, stock)
        var filter by mutableStateOf(RecipeFilter.CanMake)
        rule.setContent { AbodeTheme { RecipesListContent(ui(none), filter, { filter = it }, {}, {}, {}) } }
        rule.waitForIdle()
        assertTrue(exists("recipes.canMakeEmpty"))
        assertFalse(exists("recipes.list"))
        assertTrue(exists("recipes.filter"))
        rule.onNodeWithTag("recipes.filter.all").performClick()
        rule.waitForIdle()
        assertFalse(exists("recipes.canMakeEmpty"))
        assertTrue(exists("recipes.row.r1"))
    }

    @Test
    fun `PANT-12 AC6 the offline note shows, and the list still renders`() {
        showList(ui(mixed, online = false))
        assertTrue(exists("recipes.list"))
        assertTrue(exists("recipes.row.r1"))
        assertTrue(exists("offline-banner"))
    }

    @Test
    fun `PANT-12 the way back and the add button call out`() {
        var back = 0
        var added = 0
        showList(ui(mixed), onBack = { back++ }, onAdd = { added++ })
        rule.onNodeWithTag("recipes.back").performClick()
        rule.onNodeWithTag("recipes.add").performClick()
        assertEquals(1, back)
        assertEquals(1, added)
        rule.onNodeWithTag("recipes.title").assertTextEquals("Recipes")
    }

    // D7

    private fun showDetail(
        summary: RecipeSummary?,
        shoppingOn: Boolean = true,
        target: RecipeTargetList? = RecipeTargetList("l1", "Groceries"),
        notice: String? = null,
        loaded: Boolean = true,
        onBack: () -> Unit = {},
        onEdit: () -> Unit = {},
        onAddMissing: () -> Unit = {},
    ) {
        rule.setContent {
            AbodeTheme { RecipeDetailContent(summary, loaded, shoppingOn, target, notice, true, onBack, onEdit, onAddMissing, locale = Locale.UK) }
        }
        rule.waitForIdle()
    }

    @Test
    fun `PANT-12 AC2 missing-some highlights what is missing and checks the rest`() {
        showDetail(mixed.first { it.id == "r1" })
        rule.onNodeWithTag("recipe.title").assertTextEquals("Pancakes")
        rule.onNodeWithTag("recipe.caption").assertTextEquals("2 of 3 in stock")
        rule.onNodeWithTag("recipe.ingredient.i1.label", useUnmergedTree = true).assertTextEquals("500 g Flour")
        rule.onNodeWithTag("recipe.ingredient.i1.status", useUnmergedTree = true).assertTextEquals("Missing")
        rule.onNodeWithTag("recipe.ingredient.i2.label", useUnmergedTree = true).assertTextEquals("2 Eggs")
        rule.onNodeWithTag("recipe.ingredient.i2.status", useUnmergedTree = true).assertTextEquals("In stock")
        rule.onNodeWithTag("recipe.ingredient.i3.status", useUnmergedTree = true).assertTextEquals("In stock")
        rule.onNodeWithTag("recipe.instructions").assertTextEquals("Mix and fry.")
        rule.onNodeWithTag("recipe.ingredient.i1").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `PANT-12 AC3 Add missing to list shows with shopping on and calls out, with its notice`() {
        var added = 0
        showDetail(mixed.first { it.id == "r1" }, notice = "Added 1 item to Groceries", onAddMissing = { added++ })
        rule.onNodeWithTag("recipe.addMissing").performScrollTo()
        rule.onNodeWithTag("recipe.addMissing").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("recipe.addMissing").performClick()
        assertEquals(1, added)
        rule.onNodeWithTag("recipe.notice").assertTextEquals("Added 1 item to Groceries")
    }

    @Test
    fun `PANT-12 AC4 with shopping off Add missing is hidden`() {
        showDetail(mixed.first { it.id == "r1" }, shoppingOn = false, notice = "Added 1 item to Groceries")
        assertFalse(exists("recipe.addMissing"))
        assertFalse(exists("recipe.noList"))
        assertFalse(exists("recipe.notice"))
        assertTrue(exists("recipe.ingredient.i1"))
    }

    @Test
    fun `PANT-12 with shopping on but no list the screen says to create one`() {
        showDetail(mixed.first { it.id == "r1" }, target = null)
        assertFalse(exists("recipe.addMissing"))
        assertTrue(exists("recipe.noList"))
    }

    @Test
    fun `PANT-12 all-in-stock says so and offers nothing to add`() {
        showDetail(mixed.first { it.id == "r2" })
        rule.onNodeWithTag("recipe.caption").assertTextEquals("You have everything")
        rule.onNodeWithTag("recipe.ingredient.i4.status", useUnmergedTree = true).assertTextEquals("In stock")
        assertFalse(exists("recipe.addMissing"))
        assertFalse(exists("recipe.noList"))
    }

    @Test
    fun `PANT-12 a recipe without ingredients says so`() {
        showDetail(mixed.first { it.id == "r3" })
        rule.onNodeWithTag("recipe.caption").assertTextEquals("No ingredients yet")
        assertFalse(exists("recipe.instructions"))
    }

    @Test
    fun `PANT-12 a recipe that is gone says so once loaded, and shows nothing before`() {
        showDetail(null, loaded = false)
        assertFalse(exists("recipe.notFound"))
        assertFalse(exists("recipe.edit"))
    }

    @Test
    fun `PANT-12 a deleted recipe reads as not found`() {
        showDetail(null)
        assertTrue(exists("recipe.notFound"))
        assertFalse(exists("recipe.edit"))
    }

    @Test
    fun `PANT-12 Edit and the way back call out`() {
        var back = 0
        var edit = 0
        showDetail(mixed.first { it.id == "r1" }, onBack = { back++ }, onEdit = { edit++ })
        rule.onNodeWithTag("recipe.edit").performClick()
        rule.onNodeWithTag("recipe.back").performClick()
        assertEquals(1, edit)
        assertEquals(1, back)
    }

    // The edit state (D7 edit, D6 "+")

    private class Calls {
        val saved = mutableListOf<Triple<String, String, List<RecipeIngredientDraft>>>()
        var deleted = 0
        var closed = 0
        var saveResult = true
        var deleteResult = true
    }

    private fun showSheet(editing: RecipeSummary?, calls: Calls, withDelete: Boolean = true) {
        rule.setContent {
            AbodeTheme {
                RecipeSheetContent(
                    editing,
                    onSave = { name, instructions, rows ->
                        calls.saved += Triple(name, instructions, rows)
                        calls.saveResult
                    },
                    onDelete = if (withDelete) ({
                        calls.deleted++
                        calls.deleteResult
                    }) else null,
                    onClose = { calls.closed++ },
                )
            }
        }
        rule.waitForIdle()
    }

    private fun fieldText(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun type(tag: String, text: String) {
        rule.onNodeWithTag(tag).performScrollTo()
        rule.onNodeWithTag(tag).performTextInput(text)
    }

    @Test
    fun `PANT-12 edit shows the saved recipe and offers Delete`() {
        showSheet(mixed.first { it.id == "r1" }, Calls())
        assertEquals("Pancakes", fieldText("recipesheet.name"))
        assertTrue(exists("recipesheet.ingredient.2"))
        assertFalse(exists("recipesheet.ingredient.3"))
        assertTrue(exists("recipesheet.delete"))
    }

    @Test
    fun `PANT-12 a new recipe starts with one blank ingredient row and no Delete`() {
        showSheet(null, Calls())
        assertTrue(exists("recipesheet.ingredient.0"))
        assertFalse(exists("recipesheet.ingredient.1"))
        assertFalse(exists("recipesheet.delete"))
    }

    @Test
    fun `PANT-12 Save with no name shows the problem and does not save`() {
        val calls = Calls()
        showSheet(null, calls)
        rule.onNodeWithTag("recipesheet.save").performScrollTo()
        rule.onNodeWithTag("recipesheet.save").performClick()
        rule.waitForIdle()
        assertTrue(exists("recipesheet.nameProblem"))
        assertEquals(0, calls.saved.size)
        rule.onNodeWithTag("recipesheet.save").assertIsNotEnabled()
        // Typing a name clears it.
        type("recipesheet.name", "Soup")
        rule.waitForIdle()
        assertFalse(exists("recipesheet.nameProblem"))
        rule.onNodeWithTag("recipesheet.save").assertIsEnabled()
    }

    @Test
    fun `PANT-12 an ingredient amount must be above 0 or empty, and a row with an amount needs a name`() {
        val calls = Calls()
        showSheet(null, calls)
        type("recipesheet.name", "Soup")
        type("recipesheet.ingredient.0.quantity", "0")
        rule.waitForIdle()
        assertTrue(exists("recipesheet.ingredient.0.quantityProblem"))
        assertTrue(exists("recipesheet.ingredient.0.nameProblem"))
        rule.onNodeWithTag("recipesheet.save").assertIsNotEnabled()
        type("recipesheet.ingredient.0.name", "Leek")
        rule.onNodeWithTag("recipesheet.ingredient.0.quantity").performScrollTo()
        rule.waitForIdle()
        assertFalse(exists("recipesheet.ingredient.0.nameProblem"))
        assertTrue(exists("recipesheet.ingredient.0.quantityProblem"))
    }

    @Test
    fun `PANT-12 Add ingredient and remove change the rows, and Save hands the text to the model`() {
        val calls = Calls()
        showSheet(null, calls)
        type("recipesheet.name", "Soup")
        type("recipesheet.instructions", "Simmer.")
        type("recipesheet.ingredient.0.name", "Leek")
        type("recipesheet.ingredient.0.quantity", "2")
        rule.onNodeWithTag("recipesheet.addIngredient").performScrollTo()
        rule.onNodeWithTag("recipesheet.addIngredient").performClick()
        rule.waitForIdle()
        assertTrue(exists("recipesheet.ingredient.1"))
        type("recipesheet.ingredient.1.name", "Stock")
        type("recipesheet.ingredient.1.unit", "l")
        rule.onNodeWithTag("recipesheet.addIngredient").performClick()
        rule.waitForIdle()
        assertTrue(exists("recipesheet.ingredient.2"))
        rule.onNodeWithTag("recipesheet.ingredient.2.remove").performScrollTo()
        rule.onNodeWithTag("recipesheet.ingredient.2.remove").performClick()
        rule.waitForIdle()
        assertFalse(exists("recipesheet.ingredient.2"))
        rule.onNodeWithTag("recipesheet.save").performScrollTo()
        rule.onNodeWithTag("recipesheet.save").performClick()
        rule.waitForIdle()
        val (name, instructions, rows) = calls.saved.single()
        assertEquals("Soup", name)
        assertEquals("Simmer.", instructions)
        assertEquals(listOf("Leek" to "2", "Stock" to ""), rows.map { it.name to it.quantity })
        assertEquals(listOf("", "l"), rows.map { it.unit })
        assertFalse(exists("recipesheet.error"))
    }

    @Test
    fun `PANT-12 a save that is not stored keeps the sheet open with a message`() {
        val calls = Calls().apply { saveResult = false }
        showSheet(mixed.first { it.id == "r2" }, calls)
        rule.onNodeWithTag("recipesheet.save").performScrollTo()
        rule.onNodeWithTag("recipesheet.save").performClick()
        rule.waitForIdle()
        assertEquals(1, calls.saved.size)
        assertTrue(exists("recipesheet.error"))
        assertEquals(0, calls.closed)
    }

    @Test
    fun `PANT-12 Delete recipe calls out, a failure shows the message, and Cancel closes`() {
        val calls = Calls().apply { deleteResult = false }
        showSheet(mixed.first { it.id == "r1" }, calls)
        rule.onNodeWithTag("recipesheet.delete").performScrollTo()
        rule.onNodeWithTag("recipesheet.delete").performClick()
        rule.waitForIdle()
        assertEquals(1, calls.deleted)
        assertTrue(exists("recipesheet.error"))
        rule.onNodeWithTag("recipesheet.cancel").performScrollTo()
        rule.onNodeWithTag("recipesheet.cancel").performClick()
        assertEquals(1, calls.closed)
    }

    @Test
    fun `PANT-12 the sheet keeps what was typed when the screen is recreated`() {
        val calls = Calls()
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restoration.setContent { AbodeTheme { RecipeSheetContent(null, { _, _, _ -> true }, null, { calls.closed++ }) } }
        type("recipesheet.name", "Soup")
        type("recipesheet.ingredient.0.name", "Leek")
        restoration.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        assertEquals("Soup", fieldText("recipesheet.name"))
        assertEquals("Leek", fieldText("recipesheet.ingredient.0.name"))
    }
}

package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.sync.RecipeIngredientInput
import com.abodenestly.sync.RecipeIngredientRecord
import com.abodenestly.sync.RecipeRecord
import com.abodenestly.sync.ShoppingList
import com.abodenestly.sync.UnitConversionRecord
import com.abodenestly.sync.upsert
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.Locale

/** The in-stock rule, the form and the writes of D6 and D7 (PANT-12). The pure half needs no database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecipesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun stock(name: String, quantity: Double, unit: String? = null) = PantryItemRecord("p-$name-${unit.orEmpty()}", name, null, quantity, unit, "2026-12-01", null, null)

    private fun ing(n: Int, name: String, quantity: Double? = null, unit: String? = null) = RecipeIngredientRecord("i$n", "r1", name, quantity, unit)

    private fun lines(ingredients: List<RecipeIngredientRecord>, stock: List<PantryItemRecord>, conversions: List<UnitConversionRecord> = emptyList()) =
        PantryRecipes.lines(ingredients, stock, conversions)

    // The in-stock rule

    @Test
    fun `an ingredient without an amount needs any stock above 0`() {
        val result = lines(listOf(ing(1, "Salt"), ing(2, "Pepper")), listOf(stock("salt", 0.5), stock("Pepper", 0.0)))
        assertEquals(listOf(true, false), result.map { it.inStock })
        assertEquals(listOf<Double?>(null, null), result.map { it.shortfall })
    }

    @Test
    fun `an amount must be covered by the stock in the same unit, ignoring case and spaces`() {
        val result = lines(listOf(ing(1, "Flour", 500.0, "g"), ing(2, "Milk", 1.0, "L")), listOf(stock("Flour", 300.0, "G "), stock("milk", 2.0, "l")))
        assertEquals(listOf(false, true), result.map { it.inStock })
        assertEquals(listOf<Double?>(200.0, 0.0), result.map { it.shortfall })
    }

    @Test
    fun `an item or an ingredient without a unit is compared with any unit`() {
        val result = lines(listOf(ing(1, "Eggs", 4.0), ing(2, "Rice", 100.0, "g")), listOf(stock("Eggs", 6.0), stock("Rice", 1.0)))
        assertEquals(listOf(true, false), result.map { it.inStock })
        assertEquals(99.0, result[1].shortfall!!, 0.0)
    }

    @Test
    fun `other units count through the household's conversions`() {
        val conversions = listOf(UnitConversionRecord("kg", "g", 1000.0))
        val short = lines(listOf(ing(1, "Flour", 500.0, "g")), listOf(stock("Flour", 0.3, "kg")), conversions).single()
        assertFalse(short.inStock)
        assertEquals(200.0, short.shortfall!!, 0.0)
        val enough = lines(listOf(ing(1, "Flour", 500.0, "g")), listOf(stock("Flour", 0.6, "kg")), conversions).single()
        assertTrue(enough.inStock)
        // The conversion also works the other way, and adds to what is held in the unit itself.
        val reverse = lines(listOf(ing(1, "Flour", 1.0, "kg")), listOf(stock("Flour", 400.0, "g"), stock("Flour", 0.5, "kg")), conversions).single()
        assertFalse(reverse.inStock)
        assertEquals(0.1, reverse.shortfall!!, 0.0)
    }

    @Test
    fun `when nothing is held in a comparable unit any positive stock of the name counts`() {
        val held = lines(listOf(ing(1, "Milk", 1.0, "cup")), listOf(stock("Milk", 2.0, "l"))).single()
        assertTrue(held.inStock)
        assertEquals(0.0, held.shortfall!!, 0.0)
        val none = lines(listOf(ing(1, "Milk", 1.0, "cup")), emptyList()).single()
        assertFalse(none.inStock)
        assertEquals(1.0, none.shortfall!!, 0.0)
    }

    @Test
    fun `repeated lines of a name and unit add up, and only the first carries the shortfall`() {
        val result = lines(listOf(ing(1, "Sugar", 100.0, "g"), ing(2, "sugar", 50.0, "G")), listOf(stock("Sugar", 120.0, "g")))
        assertEquals(listOf(false, false), result.map { it.inStock })
        assertEquals(listOf<Double?>(30.0, 0.0), result.map { it.shortfall })
        assertEquals(listOf(false, true), result.map { it.isRepeat })
    }

    @Test
    fun `amounts are compared at three decimals, so float noise does not make a recipe short`() {
        val result = lines(listOf(ing(1, "Flour", 0.7, "kg"), ing(2, "Flour", 0.1, "kg")), listOf(stock("Flour", 0.8, "kg")))
        assertEquals(listOf(true, true), result.map { it.inStock })
    }

    @Test
    fun `a name matches by its key, ignoring case and spacing`() {
        val result = lines(listOf(ing(1, "  Fresh   MILK ")), listOf(stock("fresh milk", 1.0)))
        assertTrue(result.single().inStock)
    }

    @Test
    fun `summaries are sorted by name, and a recipe with no ingredients is never makeable`() {
        val recipes = listOf(RecipeRecord("r2", "waffles"), RecipeRecord("r1", "Pancakes"), RecipeRecord("r3", "Empty"))
        val ingredients = listOf(ing(1, "Flour", 1.0), RecipeIngredientRecord("i2", "r2", "Flour", 1.0), RecipeIngredientRecord("i3", "r2", "Egg", 1.0))
        val rows = PantryRecipes.summaries(recipes, ingredients, listOf(stock("Flour", 1.0)))
        assertEquals(listOf("Empty", "Pancakes", "waffles"), rows.map { it.recipe.name })
        assertEquals(listOf(0 to 0, 1 to 1, 1 to 2), rows.map { it.have to it.total })
        assertEquals(listOf(false, true, false), rows.map { it.canMake })
        assertEquals(listOf("Pancakes"), PantryRecipes.filter(rows, RecipeFilter.CanMake).map { it.recipe.name })
        assertEquals(3, PantryRecipes.filter(rows, RecipeFilter.All).size)
    }

    // Labels and what Add missing writes

    @Test
    fun `labels`() {
        assertEquals("7 of 9 in stock", PantryRecipes.stockLabel(7, 9))
        assertEquals("0.5 kg Flour", PantryRecipes.ingredientLabel(ing(1, "Flour", 0.5, "kg"), Locale.UK))
        assertEquals("3 Eggs", PantryRecipes.ingredientLabel(ing(1, "Eggs", 3.0, " "), Locale.UK))
        assertEquals("Salt", PantryRecipes.ingredientLabel(ing(1, "Salt", null, "g"), Locale.UK))
        assertEquals("Added 1 item to Groceries", PantryRecipes.addedMessage(1, "Groceries"))
        assertEquals("Added 2 items to Groceries", PantryRecipes.addedMessage(2, "Groceries"))
    }

    @Test
    fun `missing to add names every missing ingredient once, with its shortfall`() {
        val result = lines(
            listOf(ing(1, "Flour", 500.0, "g"), ing(2, "Sugar", 100.0, "g"), ing(3, "Sugar", 50.0, "g"), ing(4, "Salt"), ing(5, "Milk", 1.0, "cup"), ing(6, "Eggs", 2.0)),
            listOf(stock("Flour", 300.0, "g"), stock("Sugar", 120.0, "g"), stock("Eggs", 6.0)),
        )
        assertEquals(
            listOf(
                RecipeIngredientInput(name = "Flour", quantity = 200.0, unit = "g"),
                RecipeIngredientInput(name = "Sugar", quantity = 30.0, unit = "g"),
                RecipeIngredientInput(name = "Salt", quantity = null, unit = null),
                RecipeIngredientInput(name = "Milk", quantity = 1.0, unit = "cup"),
            ),
            PantryRecipes.missingToAdd(result),
        )
    }

    // The form

    @Test
    fun `quantity text`() {
        assertEquals(RecipeQuantity.None, PantryRecipes.parseQuantity(""))
        assertEquals(RecipeQuantity.None, PantryRecipes.parseQuantity("  "))
        assertEquals(RecipeQuantity.Value(2.0), PantryRecipes.parseQuantity("2"))
        assertEquals(RecipeQuantity.Value(1.5), PantryRecipes.parseQuantity(" 1,5 "))
        assertEquals(RecipeQuantity.Value(0.5), PantryRecipes.parseQuantity(".5"))
        assertEquals(RecipeQuantity.Value(1.235), PantryRecipes.parseQuantity("1.23456"))
        for (bad in listOf("0", "-1", "abc", "1.2.3", "5.", "0.0004", "1e3")) assertEquals(bad, RecipeQuantity.Invalid, PantryRecipes.parseQuantity(bad))
    }

    @Test
    fun `validation ignores blank new rows and flags the others`() {
        val rows = listOf(
            RecipeIngredientDraft(name = "Flour", quantity = "500", unit = " g "),
            RecipeIngredientDraft(),
            RecipeIngredientDraft(quantity = "2"),
            RecipeIngredientDraft(name = "Eggs", quantity = "x"),
            RecipeIngredientDraft(existingId = "i9"),
            RecipeIngredientDraft(existingId = "i8", name = " Salt "),
        )
        val check = PantryRecipes.validate("  ", rows)
        assertTrue(check.nameEmpty)
        assertFalse(check.isValid)
        assertEquals(
            listOf(
                RecipeIngredientIssue(), RecipeIngredientIssue(), RecipeIngredientIssue(nameEmpty = true), RecipeIngredientIssue(quantityInvalid = true),
                RecipeIngredientIssue(nameEmpty = true), RecipeIngredientIssue(),
            ),
            check.issues,
        )
        assertEquals(
            listOf(RecipeIngredientInput(null, "Flour", 500.0, "g"), RecipeIngredientInput("i8", "Salt", null, null)),
            check.ingredients,
        )
        assertTrue(PantryRecipes.validate("Soup", listOf(RecipeIngredientDraft(), RecipeIngredientDraft(name = "Leek"))).isValid)
        assertTrue(PantryRecipes.validate("Soup", emptyList()).isValid)
    }

    @Test
    fun `a saved recipe's rows come back as text`() {
        val drafts = PantryRecipes.drafts(listOf(ing(1, "Flour", 1500.0, "kg"), ing(2, "Salt"), ing(3, "Oil", 0.25, "l")))
        assertEquals(listOf("1500", "", "0.25"), drafts.map { it.quantity })
        assertEquals(listOf("kg", "", "l"), drafts.map { it.unit })
        assertEquals(listOf<String?>("i1", "i2", "i3"), drafts.map { it.existingId })
    }

    // The writes and the live state

    private val now = Instant.parse("2026-12-05T08:00:00Z")

    /** What the view model reads as now; a test moves it to write at a later time. */
    private var current = now

    private fun viewModel(kicks: MutableList<Unit> = mutableListOf(), userId: String? = "u1"): RecipesViewModel {
        var n = 0
        return RecipesViewModel(household, registry, kick = { kicks += Unit }, isOnline = MutableStateFlow(true), userId = userId, now = { current }, newId = { "n${++n}" }, scope = scope)
    }

    private fun queued() = runBlocking { registry.outboxForTesting() }.map { Triple(it.tableName, it.op, Json.parseToJsonElement(it.data).jsonObject) }

    private suspend fun seedList(id: java.util.UUID, name: String, createdAt: String, template: Boolean = false, archivedAt: String? = null) =
        registry.upsert(
            household, "shopping_list",
            buildJsonObject {
                put("id", JsonPrimitive(id.toString()))
                put("household_id", JsonPrimitive(household.toString()))
                put("name", JsonPrimitive(name))
                put("is_template", JsonPrimitive(template))
                put("archived_at", archivedAt?.let { JsonPrimitive(it) } ?: JsonNull)
                put("created_at", JsonPrimitive(createdAt))
            },
        )

    private val form = listOf(
        RecipeIngredientDraft(name = "Flour", quantity = "500", unit = "g"),
        RecipeIngredientDraft(name = "Eggs", quantity = "2"),
        RecipeIngredientDraft(),
        RecipeIngredientDraft(name = "Salt"),
    )

    @Test
    fun `a new recipe queues the recipe first and its ingredients in order, then kicks`() = runBlocking<Unit> {
        registry.open(household)
        val kicks = mutableListOf<Unit>()
        val vm = viewModel(kicks)
        scope.launch { vm.state.collect { } }
        val id = vm.save(null, " Pancakes ", " Mix and fry. ", form)
        assertEquals("n1", id)
        assertEquals(1, kicks.size)
        val rows = queued()
        assertEquals(listOf("recipe", "recipe_ingredient", "recipe_ingredient", "recipe_ingredient"), rows.map { it.first })
        assertEquals(listOf("upsert", "upsert", "upsert", "upsert"), rows.map { it.second })
        val recipe = rows[0].third
        assertEquals("Pancakes", recipe["name"]!!.jsonPrimitive.content)
        assertEquals("Mix and fry.", recipe["instructions"]!!.jsonPrimitive.content)
        // The server-owned columns never go out, and the ingredient names its recipe.
        assertFalse(recipe.containsKey("created_at"))
        assertFalse(recipe.containsKey("sync_seq"))
        assertEquals(listOf("Flour", "Eggs", "Salt"), rows.drop(1).map { it.third["name"]!!.jsonPrimitive.content })
        assertEquals(listOf("n1", "n1", "n1"), rows.drop(1).map { it.third["recipe_id"]!!.jsonPrimitive.content })
        assertEquals(500.0, rows[1].third["quantity"]!!.jsonPrimitive.content.toDouble(), 0.0)
        val unit = rows[2].third["unit"]
        assertTrue(unit == null || unit is JsonNull)
        // The local rows read back in the order written.
        awaitUntil { vm.state.value.summaries.singleOrNull()?.total == 3 }
        val summary = vm.state.value.summaries.single()
        assertEquals(listOf("Flour", "Eggs", "Salt"), summary.lines.map { it.ingredient.name })
        assertEquals("Mix and fry.", summary.recipe.instructions)
        assertEquals(0, summary.have)
    }

    @Test
    fun `an invalid form writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        val vm = viewModel()
        assertNull(vm.save(null, " ", "", form))
        assertNull(vm.save(null, "Soup", "", listOf(RecipeIngredientDraft(name = "Leek", quantity = "0"))))
        assertEquals(0, registry.outboxForTesting().size)
    }

    @Test
    fun `an edit queues only the changed columns, new rows, and the deletes of dropped ingredients`() = runBlocking<Unit> {
        registry.open(household)
        val vm = viewModel()
        scope.launch { vm.state.collect { } }
        vm.save(null, "Pancakes", "Mix.", form)
        awaitUntil { vm.state.value.summaries.singleOrNull()?.total == 3 }
        val before = vm.state.value.summaries.single()
        current = now.plusSeconds(60)
        val lines = before.lines.map { it.ingredient }
        val draft = PantryRecipes.drafts(lines).toMutableList()
        draft[0] = draft[0].copy(quantity = "600") // Flour changed
        draft.removeAt(1) // Eggs dropped
        draft += RecipeIngredientDraft(name = "Milk", quantity = "1", unit = "l") // Milk new
        val outboxBefore = registry.outboxForTesting().size
        assertEquals("n1", vm.save(before, "Pancakes", "Mix and fry.", draft))
        val written = queued().drop(outboxBefore)
        assertEquals(
            listOf("recipe" to "upsert", "recipe_ingredient" to "upsert", "recipe_ingredient" to "upsert", "recipe_ingredient" to "delete"),
            written.map { it.first to it.second },
        )
        // Only the changed columns, plus the id the server needs to find the row.
        assertEquals(setOf("instructions"), written[0].third.keys - setOf("id"))
        assertEquals(setOf("quantity"), written[1].third.keys - setOf("id"))
        assertEquals("Milk", written[2].third["name"]!!.jsonPrimitive.content)
        awaitUntil { vm.state.value.summaries.single().lines.map { it.ingredient.name } == listOf("Flour", "Salt", "Milk") }
    }

    @Test
    fun `delete is a soft delete that hides the recipe`() = runBlocking<Unit> {
        registry.open(household)
        val vm = viewModel()
        scope.launch { vm.state.collect { } }
        val id = vm.save(null, "Soup", "", listOf(RecipeIngredientDraft(name = "Leek")))!!
        awaitUntil { vm.state.value.summaries.size == 1 }
        assertTrue(vm.delete(id))
        awaitUntil { vm.state.value.summaries.isEmpty() }
        assertTrue(queued().any { it.first == "recipe" && it.second == "delete" })
        assertTrue(vm.state.value.loaded)
    }

    @Test
    fun `add missing writes manual list items for the shortfall to the oldest live list`() = runBlocking<Unit> {
        registry.open(household)
        val list = ShoppingList(uuid(7), household, "Groceries")
        registry.insertList(list)
        seedItem(registry, household.toString(), "p1", "Flour", unit = "g", quantity = 300.0)
        val vm = viewModel()
        scope.launch { vm.state.collect { } }
        vm.save(null, "Pancakes", "", listOf(RecipeIngredientDraft(name = "Flour", quantity = "500", unit = "g"), RecipeIngredientDraft(name = "Salt")))
        awaitUntil { vm.state.value.summaries.singleOrNull()?.total == 2 && vm.state.value.target != null }
        assertEquals("Groceries", vm.state.value.target!!.name)
        val summary = vm.state.value.summaries.single()
        assertEquals(0, summary.have)
        val before = registry.outboxForTesting().size

        assertEquals(2, vm.addMissing(summary))
        assertEquals("Added 2 items to Groceries", vm.state.value.notice)
        val written = queued().drop(before)
        assertEquals(listOf("list_item", "list_item"), written.map { it.first })
        assertEquals(listOf("Flour", "Salt"), written.map { it.third["name"]!!.jsonPrimitive.content })
        assertEquals(200.0, written[0].third["quantity"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals("g", written[0].third["unit"]!!.jsonPrimitive.content)
        assertEquals(setOf("manual"), written.map { it.third["source"]!!.jsonPrimitive.content }.toSet())
        assertEquals(setOf(list.id.toString()), written.map { it.third["list_id"]!!.jsonPrimitive.content }.toSet())
        assertEquals(setOf("u1"), written.map { it.third["created_by"]!!.jsonPrimitive.content }.toSet())

        // A repeat adds the lines again (no dedupe, like web), and the notice clears with the next screen.
        assertEquals(2, vm.addMissing(summary))
        // The same text again is a new event, so TalkBack announces it again.
        assertEquals(2, vm.state.value.noticeCount)
        vm.clearNotice()
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `add missing without a list or with everything in stock writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        seedItem(registry, household.toString(), "p1", "Salt", quantity = 1.0)
        val vm = viewModel()
        scope.launch { vm.state.collect { } }
        vm.save(null, "Brine", "", listOf(RecipeIngredientDraft(name = "Salt"), RecipeIngredientDraft(name = "Water")))
        awaitUntil { vm.state.value.summaries.singleOrNull()?.total == 2 }
        val summary = vm.state.value.summaries.single()
        val before = registry.outboxForTesting().size
        assertNull(vm.state.value.target)
        assertEquals(0, vm.addMissing(summary))
        registry.insertList(ShoppingList(uuid(7), household, "Groceries"))
        awaitUntil { vm.state.value.target != null }
        val done = summary.copy(lines = summary.lines.map { it.copy(inStock = true) })
        assertEquals(0, vm.addMissing(done))
        assertEquals(before, registry.outboxForTesting().size)
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `the target list skips archived lists and templates`() = runBlocking<Unit> {
        registry.open(household)
        // Oldest first by created_at; the template and the archived list are older than the one that counts.
        seedList(uuid(5), "Template", "2026-01-01", template = true)
        seedList(uuid(6), "Old", "2026-01-02", archivedAt = "2026-02-01")
        seedList(uuid(8), "Weekly", "2026-03-01")
        seedList(uuid(9), "Later", "2026-04-01")
        val vm = viewModel()
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.target != null }
        assertEquals("Weekly", vm.state.value.target!!.name)
        assertFalse(vm.state.value.summaries.isNotEmpty())
    }
}

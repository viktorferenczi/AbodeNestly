package com.abodenestly.pantry

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.SyncPullPage
import com.abodenestly.sync.applyPull
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

/**
 * DESIGN D4 (Categories: `defaults-only`, `custom`, the sheet) and D2 (the Category picker and Suggest) for PANT-08 (TESTING §7),
 * on a real Room file. Both screens are mounted as the Pantry tab mounts them, except the two sheets, whose bodies are mounted
 * inline: Robolectric never drives the popup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class CategoriesComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-28T08:00:00Z")
    private val today = LocalDate.of(2026, 11, 28)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ids = AtomicInteger()

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun outbox(table: String) = runBlocking { registry.outboxForTesting().filter { it.tableName == table } }

    private fun sent(table: String): JsonObject = Json.parseToJsonElement(outbox(table).last().data).jsonObject

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    // Generous: the first read, a write and the Room invalidation all cross threads on a slow CI machine.
    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun awaitGone(tag: String) = rule.waitUntil(15_000) { !exists(tag) }

    private fun awaitText(tag: String, text: String, unmerged: Boolean = false) =
        rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag(tag).and(hasText(text)), useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty() }

    private fun top(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y

    /** The Settings list is a LazyColumn: bring an item into the viewport by its key before reading its size or position. */
    private fun scrollListToKey(key: String) {
        rule.onNodeWithTag("pantrysettings.list").performScrollToKey(key)
        rule.waitForIdle()
    }

    private fun scrollListToTop() {
        rule.onNodeWithTag("pantrysettings.list").performScrollToIndex(0)
        rule.waitForIdle()
    }

    private fun tap(tag: String) {
        // The list fills from Room on another thread: a row that is not there yet is waited for, not a failed lookup.
        await(tag)
        rule.onNodeWithTag(tag).performScrollTo()
        rule.onNodeWithTag(tag).performClick()
    }

    /** The tab's two screens with its navigation, but with both sheets' bodies inline. */
    private fun show(seed: () -> Unit = { seedDefaults(registry, hid); seedCategories(registry, hid) }, isOnline: Boolean = true) {
        runBlocking { registry.open(household) }
        seed()
        val vm = PantryViewModel(
            household, registry, kick = { }, isOnline = MutableStateFlow(isOnline),
            now = { now }, newId = { "n${ids.incrementAndGet()}" }, delayer = { CompletableDeferred<Unit>().await() }, today = { today }, scope = scope,
        )
        rule.setContent {
            AbodeTheme {
                var settings by remember { mutableStateOf(false) }
                if (settings) {
                    PantrySettingsHost(
                        vm, onBack = { settings = false },
                        categorySheet = { categories, editing, onSave, onDelete, onClose ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { CategorySheetContent(categories, editing, onSave, onDelete, onClose) }
                        },
                    ) { rows, editing, onSave, onClose ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { LocationSheetContent(rows, editing, onSave, onClose) }
                    }
                } else {
                    PantryOverviewHost(vm, stored = "", onSelect = { }, onOpenSettings = { settings = true }) { sheet, places, day, onSave, onDelete, onClose, shopping, categories ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                            PantryItemSheetContent(sheet, places, day, onSave, onDelete, onClose, shopping, categories = categories)
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun openSettings() {
        await("pantry.settings")
        rule.onNodeWithTag("pantry.settings").performClick()
        await("pantrysettings.screen")
    }

    private fun backToOverview() {
        rule.onNodeWithTag("pantrysettings.back").performClick()
        await("pantry.screen")
    }

    private fun openNewItem() {
        await("pantry.add")
        rule.onNodeWithTag("pantry.add").performClick()
        await("itemsheet")
    }

    private fun openItem(id: String) {
        await("pantry.item.$id")
        rule.onNodeWithTag("pantry.item.$id").performClick()
        await("itemsheet")
    }

    private fun expiresDescription(iso: String?) = "Expires, " + (iso?.let { PantryItems.dateLabel(it) } ?: "No expiry")

    // --- D4 ---

    @Test
    fun `PANT-08 AC1 settings with only the ten defaults lists them by name with their shelf life and the caption`() {
        show()
        openSettings()
        await("pantrysettings.category.Dairy")
        rule.onNodeWithTag("pantrysettings.categories").assertTextEquals("Categories")
        // The heading is a lazy item below the Locations rows: scroll it into view so its size is not read clipped.
        scrollListToKey("categories.heading")
        rule.onNodeWithTag("pantrysettings.newCategory").assertContentDescriptionEquals("Add category")
        rule.onNodeWithTag("pantrysettings.newCategory").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("pantrysettings.newCategory").assertWidthIsAtLeast(48.dp)
        val names = listOf("Bakery", "Dairy", "Drinks", "Dry goods", "Fish", "Frozen", "Fruit & veg", "Meat", "Other", "Tins & jars")
        // Read every top from one scroll position (the viewport is tall enough to hold them all) so the tops are comparable.
        scrollListToTop()
        names.forEach { await("pantrysettings.category.$it") }
        val tops = names.map { top("pantrysettings.category.$it") }
        assertEquals(tops.sorted(), tops)
        // Locations come first, then the Categories heading.
        assertTrue(top("pantrysettings.row.Pantry") < top("pantrysettings.categories"))
        assertTrue(top("pantrysettings.categories") < top("pantrysettings.category.Bakery"))
        rule.onNodeWithTag("pantrysettings.category.Dairy.shelf", useUnmergedTree = true).assertTextEquals("7 days")
        rule.onNodeWithTag("pantrysettings.category.Other.shelf", useUnmergedTree = true).assertTextEquals("No shelf life")
        await("pantrysettings.categoriesCaption")
        rule.onNodeWithTag("pantrysettings.categoriesCaption").assertTextEquals("Add a category like Leftovers, with how long it usually keeps.")
    }

    @Test
    fun `PANT-08 custom settings shows an added category with one day and no caption`() {
        show(seed = { seedDefaults(registry, hid); seedCategories(registry, hid); seedCategory(registry, hid, "c11", "Leftovers", 1) })
        openSettings()
        await("pantrysettings.category.Leftovers")
        rule.onNodeWithTag("pantrysettings.category.Leftovers.shelf", useUnmergedTree = true).assertTextEquals("1 day")
        assertFalse(exists("pantrysettings.categoriesCaption"))
        // The Locations caption is its own state and is still there.
        assertTrue(exists("pantrysettings.caption"))
    }

    @Test
    fun `PANT-08 a deleted category is not listed in settings`() {
        show(seed = { seedDefaults(registry, hid); seedCategory(registry, hid, "c1", "Dairy", 7); seedCategory(registry, hid, "c2", "Gone", 2, deletedAt = "2026-11-01T00:00:00.000Z") })
        openSettings()
        await("pantrysettings.category.Dairy")
        assertFalse(exists("pantrysettings.category.Gone"))
    }

    @Test
    fun `PANT-08 AC2 adding Leftovers with 3 days shows the row, drops the caption, queues one upsert and the sheet closes`() {
        show()
        openSettings()
        await("pantrysettings.categoriesCaption")
        tap("pantrysettings.newCategory")
        await("categorysheet")
        rule.onNodeWithTag("categorysheet.save").assertIsNotEnabled()
        rule.onNodeWithTag("categorysheet.name").performTextInput("  Leftovers ")
        rule.onNodeWithTag("categorysheet.shelf").performTextInput("3")
        rule.onNodeWithTag("categorysheet.save").assertIsEnabled()
        rule.onNodeWithTag("categorysheet.save").performScrollTo().performClick()

        await("pantrysettings.category.Leftovers")
        awaitGone("categorysheet")
        awaitGone("pantrysettings.categoriesCaption")
        rule.onNodeWithTag("pantrysettings.category.Leftovers.shelf", useUnmergedTree = true).assertTextEquals("3 days")
        assertEquals(1, outbox("category").size)
        val data = sent("category")
        assertEquals("Leftovers", data["name"]!!.jsonPrimitive.content)
        assertEquals("3", data["default_shelf_days"]!!.jsonPrimitive.content)
        // Alphabetical among the others: Fruit & veg, Leftovers, Meat.
        scrollListToTop()
        listOf("Fruit & veg", "Leftovers", "Meat").forEach { await("pantrysettings.category.$it") }
        assertTrue(top("pantrysettings.category.Fruit & veg") < top("pantrysettings.category.Leftovers"))
        assertTrue(top("pantrysettings.category.Leftovers") < top("pantrysettings.category.Meat"))
    }

    @Test
    fun `PANT-08 a category with an empty shelf life is stored as no shelf life`() {
        show()
        openSettings()
        tap("pantrysettings.newCategory")
        await("categorysheet")
        rule.onNodeWithTag("categorysheet.name").performTextInput("Odds")
        rule.onNodeWithTag("categorysheet.save").performScrollTo().performClick()

        await("pantrysettings.category.Odds")
        rule.onNodeWithTag("pantrysettings.category.Odds.shelf", useUnmergedTree = true).assertTextEquals("No shelf life")
        assertEquals(JsonNull, sent("category")["default_shelf_days"])
    }

    @Test
    fun `PANT-08 an empty name says Enter a name only after typing or the keyboard action, and a duplicate names the typed text`() {
        show()
        openSettings()
        tap("pantrysettings.newCategory")
        await("categorysheet")
        assertFalse(exists("categorysheet.problem"))
        rule.onNodeWithTag("categorysheet.save").assertIsNotEnabled()

        rule.onNodeWithTag("categorysheet.name").performTextInput("   ")
        await("categorysheet.problem")
        rule.onNodeWithTag("categorysheet.problem").assertTextEquals("Enter a name")
        rule.onNodeWithTag("categorysheet.save").assertIsNotEnabled()

        rule.onNodeWithTag("categorysheet.name").performTextReplacement("dairy")
        awaitText("categorysheet.problem", "You already have a category called dairy")
        rule.onNodeWithTag("categorysheet.save").assertIsNotEnabled()
        assertEquals(0, outbox("category").size)

        rule.onNodeWithTag("categorysheet.name").performTextReplacement("Dairy free")
        awaitGone("categorysheet.problem")
        rule.onNodeWithTag("categorysheet.save").assertIsEnabled()
    }

    @Test
    fun `PANT-08 a shelf life that is not whole days from 1 to 3650 shows the problem and turns Save off`() {
        show()
        openSettings()
        tap("pantrysettings.newCategory")
        await("categorysheet")
        rule.onNodeWithTag("categorysheet.name").performTextInput("Leftovers")
        rule.onNodeWithTag("categorysheet.save").assertIsEnabled()
        assertFalse(exists("categorysheet.shelfProblem"))

        for (bad in listOf("0", "3651", "1.5", "abc")) {
            rule.onNodeWithTag("categorysheet.shelf").performTextReplacement(bad)
            await("categorysheet.shelfProblem")
            rule.onNodeWithTag("categorysheet.shelfProblem").assertTextEquals("Enter whole days from 1 to 3650, or leave it empty")
            rule.onNodeWithTag("categorysheet.save").assertIsNotEnabled()
        }
        rule.onNodeWithTag("categorysheet.shelf").performTextReplacement("3650")
        awaitGone("categorysheet.shelfProblem")
        rule.onNodeWithTag("categorysheet.save").assertIsEnabled()
        rule.onNodeWithTag("categorysheet.shelf").performTextReplacement("")
        rule.onNodeWithTag("categorysheet.save").assertIsEnabled()
        assertEquals(0, outbox("category").size)
    }

    @Test
    fun `PANT-08 editing Dairy fills the sheet, shows Delete category and queues only the changed shelf life`() {
        show()
        openSettings()
        tap("pantrysettings.category.Dairy")
        await("categorysheet")
        rule.onNodeWithTag("categorysheet.name").assertTextContains("Dairy")
        rule.onNodeWithTag("categorysheet.shelf").assertTextContains("7")
        assertTrue(exists("categorysheet.delete"))
        rule.onNodeWithTag("categorysheet.shelf").performTextReplacement("10")
        rule.onNodeWithTag("categorysheet.save").performScrollTo().performClick()

        awaitGone("categorysheet")
        awaitText("pantrysettings.category.Dairy.shelf", "10 days", unmerged = true)
        assertEquals(setOf("default_shelf_days"), sent("category").keys)
        assertEquals("10", sent("category")["default_shelf_days"]!!.jsonPrimitive.content)
    }

    @Test
    fun `PANT-08 renaming a category queues only the name, and Save on an unchanged one writes nothing`() {
        show()
        openSettings()
        tap("pantrysettings.category.Meat")
        await("categorysheet")
        rule.onNodeWithTag("categorysheet.save").assertIsEnabled()
        rule.onNodeWithTag("categorysheet.save").performScrollTo().performClick()
        awaitGone("categorysheet")
        assertEquals(0, outbox("category").size)

        tap("pantrysettings.category.Meat")
        await("categorysheet")
        rule.onNodeWithTag("categorysheet.name").performTextReplacement("Meat and poultry")
        rule.onNodeWithTag("categorysheet.save").performScrollTo().performClick()
        await("pantrysettings.category.Meat and poultry")
        assertEquals(setOf("name"), sent("category").keys)
    }

    @Test
    fun `PANT-08 Delete category soft-deletes it, closes the sheet and drops the row`() {
        show()
        openSettings()
        tap("pantrysettings.category.Fish")
        await("categorysheet")
        rule.onNodeWithTag("categorysheet.delete").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("categorysheet.delete").performScrollTo().performClick()

        awaitGone("categorysheet")
        awaitGone("pantrysettings.category.Fish")
        assertEquals(listOf("delete"), outbox("category").map { it.op })
        assertEquals("c3", outbox("category").single().rowId)
        // A new category is added with no Delete.
        tap("pantrysettings.newCategory")
        await("categorysheet")
        assertFalse(exists("categorysheet.delete"))
    }

    @Test
    fun `PANT-08 the sheet closes when a pull deletes the category being edited`() {
        show()
        openSettings()
        tap("pantrysettings.category.Dairy")
        await("categorysheet")

        val tombstone = buildJsonObject {
            put("id", JsonPrimitive("c1"))
            put("household_id", JsonPrimitive(hid))
            put("name", JsonPrimitive("Dairy"))
            put("deleted_at", JsonPrimitive("2026-11-28T09:00:00.000000+00:00"))
        }
        runBlocking { registry.applyPull(household, SyncPullPage(cursor = 5, changes = mapOf("category" to listOf(tombstone)))) }

        awaitGone("categorysheet")
        awaitGone("pantrysettings.category.Dairy")
        assertEquals(0, outbox("category").size)
    }

    @Test
    fun `PANT-08 settings shows the offline note and still adds a category`() {
        show(isOnline = false)
        openSettings()
        await("offline-banner")
        tap("pantrysettings.newCategory")
        await("categorysheet")
        rule.onNodeWithTag("categorysheet.name").performTextInput("Leftovers")
        rule.onNodeWithTag("categorysheet.save").performScrollTo().performClick()
        await("pantrysettings.category.Leftovers")
        assertEquals(1, outbox("category").size)
    }

    // --- D2 ---

    @Test
    fun `PANT-08 AC3 a category added in settings is in the item sheet picker, after No category`() {
        show()
        openSettings()
        tap("pantrysettings.newCategory")
        await("categorysheet")
        rule.onNodeWithTag("categorysheet.name").performTextInput("Leftovers")
        rule.onNodeWithTag("categorysheet.shelf").performTextInput("3")
        rule.onNodeWithTag("categorysheet.save").performScrollTo().performClick()
        await("pantrysettings.category.Leftovers")
        backToOverview()

        openNewItem()
        // The new category took the id "n1".
        await("itemsheet.category.n1")
        rule.onNode(hasTestTag("itemsheet.category.n1").and(hasText("Leftovers"))).assertExists()
        rule.onNodeWithTag("itemsheet.category.none").assertIsSelected()
        assertTrue(top("itemsheet.category.none") < top("itemsheet.category.c5"))
        // By name: Bakery, Dairy, then Leftovers before Meat.
        assertTrue(top("itemsheet.category.n1") < top("itemsheet.category.c2"))
        assertTrue(top("itemsheet.category.c1") < top("itemsheet.category.n1"))
        // The picker comes after Location and before Added.
        assertTrue(top("itemsheet.location.none") < top("itemsheet.category.none"))
        assertTrue(top("itemsheet.category.n1") < top("itemsheet.added"))
    }

    @Test
    fun `PANT-08 AC1 Suggest sets Expires to Added plus the shelf days, and Save queues category_id and expires_at`() {
        show()
        openNewItem()
        rule.onNodeWithTag("itemsheet.name").performTextInput("Yoghurt")
        rule.onNodeWithTag("itemsheet.suggest").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("itemsheet.suggestHint").assertTextEquals("Pick a category first")

        tap("itemsheet.category.c1")
        rule.onNodeWithTag("itemsheet.category.c1").assertIsSelected()
        rule.onNodeWithTag("itemsheet.category.none").assertIsNotSelected()
        rule.onNodeWithTag("itemsheet.suggestHint").assertTextEquals("Sets Expires 7 days after Added")
        rule.onNodeWithTag("itemsheet.suggest").assertIsEnabled()
        rule.onNodeWithTag("itemsheet.suggest").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("itemsheet.suggest").assertWidthIsAtLeast(48.dp)
        rule.onNodeWithTag("itemsheet.suggest").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Sets Expires 7 days after Added"))
        rule.onNodeWithTag("itemsheet.expires").assertContentDescriptionEquals(expiresDescription(null))

        tap("itemsheet.suggest")
        rule.onNodeWithTag("itemsheet.expires").assertContentDescriptionEquals(expiresDescription("2026-12-05"))
        rule.onNodeWithTag("itemsheet.save").performScrollTo().performClick()

        awaitGone("itemsheet")
        val data = sent("pantry_item")
        assertEquals("c1", data["category_id"]!!.jsonPrimitive.content)
        assertEquals("2026-12-05", data["expires_at"]!!.jsonPrimitive.content)
        assertFalse(data.containsKey("quantity"))
    }

    @Test
    fun `PANT-08 Suggest counts from the Added date the sheet shows, not from today`() {
        show(seed = {
            seedDefaults(registry, hid)
            seedCategories(registry, hid)
            seedItem(registry, hid, "p1", "Milk", locationId = "l1", addedAt = "2026-01-31", categoryId = "c1")
        })
        openItem("p1")
        rule.onNodeWithTag("itemsheet.category.c1").assertIsSelected()
        tap("itemsheet.suggest")
        rule.onNodeWithTag("itemsheet.expires").assertContentDescriptionEquals(expiresDescription("2026-02-07"))
    }

    @Test
    fun `PANT-08 AC2 Suggest is off without a category and with one that has no shelf life, and Expires stays as it was`() {
        show()
        openNewItem()
        rule.onNodeWithTag("itemsheet.suggest").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("itemsheet.suggestHint").assertTextEquals("Pick a category first")

        tap("itemsheet.category.c10")
        rule.onNodeWithTag("itemsheet.suggest").assertIsNotEnabled()
        rule.onNodeWithTag("itemsheet.suggestHint").assertTextEquals("This category has no shelf life")
        rule.onNodeWithTag("itemsheet.suggest").performClick()
        rule.onNodeWithTag("itemsheet.expires").assertContentDescriptionEquals(expiresDescription(null))
        assertEquals(0, outbox("pantry_item").size)

        tap("itemsheet.category.none")
        rule.onNodeWithTag("itemsheet.suggestHint").assertTextEquals("Pick a category first")
    }

    @Test
    fun `PANT-08 Suggest replaces an expiry the person set, and the hint says one day for a one day category`() {
        show(seed = {
            seedDefaults(registry, hid)
            seedCategory(registry, hid, "c11", "Leftovers", 1)
            seedItem(registry, hid, "p1", "Soup", locationId = "l1", addedAt = "2026-11-20", expiresAt = "2027-01-01", categoryId = "c11")
        })
        openItem("p1")
        rule.onNodeWithTag("itemsheet.expires").assertContentDescriptionEquals(expiresDescription("2027-01-01"))
        rule.onNodeWithTag("itemsheet.suggestHint").performScrollTo().assertTextEquals("Sets Expires 1 day after Added")
        tap("itemsheet.suggest")
        rule.onNodeWithTag("itemsheet.expires").assertContentDescriptionEquals(expiresDescription("2026-11-21"))
        rule.onNodeWithTag("itemsheet.save").performScrollTo().performClick()
        awaitGone("itemsheet")
        assertEquals(setOf("expires_at"), sent("pantry_item").keys)
    }

    @Test
    fun `PANT-08 an item whose category was deleted elsewhere keeps it chosen as deleted, and Suggest still works with its shelf days`() {
        show(seed = {
            seedDefaults(registry, hid)
            seedCategory(registry, hid, "c1", "Dairy", 7)
            seedCategory(registry, hid, "c12", "Takeaway", 2, deletedAt = "2026-11-01T00:00:00.000Z")
            seedItem(registry, hid, "p1", "Curry", locationId = "l1", addedAt = "2026-11-20", categoryId = "c12")
        })
        openItem("p1")
        rule.onNodeWithTag("itemsheet.category.deleted").assertIsSelected()
        rule.onNode(hasTestTag("itemsheet.category.deleted").and(hasText("Takeaway (deleted)"))).assertExists()
        // Only the live category and No category are offered besides it.
        assertFalse(exists("itemsheet.category.c12"))
        assertTrue(exists("itemsheet.category.c1"))
        rule.onNodeWithTag("itemsheet.suggestHint").performScrollTo().assertTextEquals("Sets Expires 2 days after Added")
        // An edit that leaves the category alone does not write it.
        rule.onNodeWithTag("itemsheet.note").performTextInput("hot")
        rule.onNodeWithTag("itemsheet.save").performScrollTo().performClick()
        awaitGone("itemsheet")
        assertEquals(setOf("note"), sent("pantry_item").keys)
    }

    @Test
    fun `PANT-08 an item whose category is unknown locally reads as deleted with Suggest off, and choosing another drops the extra row`() {
        show(seed = {
            seedDefaults(registry, hid)
            seedCategory(registry, hid, "c1", "Dairy", 7)
            seedItem(registry, hid, "p1", "Curry", locationId = "l1", categoryId = "missing")
        })
        openItem("p1")
        rule.onNode(hasTestTag("itemsheet.category.deleted").and(hasText("(deleted)"))).assertExists()
        rule.onNodeWithTag("itemsheet.category.deleted").assertIsSelected()
        rule.onNodeWithTag("itemsheet.suggest").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("itemsheet.suggestHint").assertTextEquals("This category was deleted")

        tap("itemsheet.category.c1")
        awaitGone("itemsheet.category.deleted")
        rule.onNodeWithTag("itemsheet.suggest").assertIsEnabled()
        rule.onNodeWithTag("itemsheet.save").performScrollTo().performClick()
        awaitGone("itemsheet")
        assertEquals("c1", sent("pantry_item")["category_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `PANT-08 choosing No category on an item that had one queues category_id as null`() {
        show(seed = {
            seedDefaults(registry, hid)
            seedCategories(registry, hid)
            seedItem(registry, hid, "p1", "Milk", locationId = "l1", categoryId = "c1")
        })
        openItem("p1")
        rule.onNodeWithTag("itemsheet.category.c1").assertIsSelected()
        tap("itemsheet.category.none")
        rule.onNodeWithTag("itemsheet.save").performScrollTo().performClick()

        awaitGone("itemsheet")
        assertEquals(setOf("category_id"), sent("pantry_item").keys)
        assertEquals(JsonNull, sent("pantry_item")["category_id"])
    }
}

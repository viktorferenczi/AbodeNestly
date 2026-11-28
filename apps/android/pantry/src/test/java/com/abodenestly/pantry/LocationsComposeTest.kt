package com.abodenestly.pantry

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LocationEntity
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * DESIGN D1 (the location segment, `empty`, `offline`) and D4 (`defaults-only`, `custom`, the sheet) for PANT-01
 * (TESTING §7), on a real Room file. The screens are mounted as the Pantry tab mounts them, except the sheet, whose body
 * is mounted inline: Robolectric never drives the popup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class LocationsComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-28T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val online = MutableStateFlow(true)
    private val ids = AtomicInteger()

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun locationOutbox() = runBlocking { registry.outboxForTesting().filter { it.tableName == "location" } }

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    // Generous: the first read, a write and the Room invalidation all cross threads on a slow CI machine.
    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun awaitGone(tag: String) = rule.waitUntil(15_000) { !exists(tag) }

    private fun awaitText(tag: String, text: String) =
        rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag(tag).and(hasText(text))).fetchSemanticsNodes().isNotEmpty() }

    /** The tab's two screens with its navigation, but with the sheet's body inline. [stored] is the saved selection. */
    private fun show(isOnline: Boolean = true, stored: String = "", seed: () -> Unit = { seedDefaults(registry, hid) }) {
        runBlocking { registry.open(household) }
        seed()
        online.value = isOnline
        val vm = PantryViewModel(
            household, registry, kick = { }, isOnline = online,
            now = { now }, newId = { "n${ids.incrementAndGet()}" }, scope = scope,
        )
        rule.setContent {
            AbodeTheme {
                var selection by rememberSaveable { mutableStateOf(stored) }
                var settings by remember { mutableStateOf(false) }
                if (settings) {
                    PantrySettingsHost(vm, onBack = { settings = false }) { rows, editing, onSave, onClose ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { LocationSheetContent(rows, editing, onSave, onClose) }
                    }
                } else {
                    PantryOverviewScreen(vm, stored = selection, onSelect = { selection = it }, onOpenSettings = { settings = true })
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

    private fun top(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y

    // --- D1 ---

    @Test
    fun `PANT-01 AC1 the overview shows the Pantry heading, All and the three seeded places, and the empty state`() {
        show()
        await("pantry.chip.loc.l3")
        rule.onNodeWithTag("pantry.title").assertTextEquals("Pantry")
        rule.onNodeWithTag("pantry.settings").assertContentDescriptionEquals("Pantry settings")
        val order = listOf("pantry.chip.all", "pantry.chip.loc.l1", "pantry.chip.loc.l2", "pantry.chip.loc.l3")
        val lefts = order.map { rule.onNodeWithTag(it).fetchSemanticsNode().positionInRoot.x }
        assertEquals(lefts.sorted(), lefts)
        rule.onNodeWithText("Add what's in your fridge").assertIsDisplayed()
        assertTrue(exists("pantry.empty"))
        assertFalse(exists("offline-banner"))
    }

    @Test
    fun `PANT-01 the segment starts on All, a tap selects a place, and every chip is at least 48 dp`() {
        show()
        await("pantry.chip.loc.l1")
        rule.onNodeWithTag("pantry.chip.all").assertIsSelected()
        rule.onNodeWithTag("pantry.chip.loc.l1").assertIsNotSelected()

        rule.onNodeWithTag("pantry.chip.loc.l1").performClick()

        rule.onNodeWithTag("pantry.chip.loc.l1").assertIsSelected()
        rule.onNodeWithTag("pantry.chip.all").assertIsNotSelected()
        for (tag in listOf("pantry.chip.all", "pantry.chip.loc.l1", "pantry.chip.loc.l2", "pantry.chip.loc.l3")) {
            rule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
            rule.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp)
        }
    }

    @Test
    fun `PANT-01 a saved selection that names no live location falls back to All`() {
        show(stored = "gone")
        await("pantry.chip.loc.l1")
        rule.onNodeWithTag("pantry.chip.all").assertIsSelected()
    }

    @Test
    fun `PANT-01 a saved selection that names a live location is selected on open`() {
        show(stored = "l2")
        await("pantry.chip.loc.l2")
        rule.onNodeWithTag("pantry.chip.loc.l2").assertIsSelected()
        rule.onNodeWithTag("pantry.chip.all").assertIsNotSelected()
    }

    // --- D4 ---

    @Test
    fun `PANT-01 AC1 settings with only the defaults lists Fridge, Freezer and Pantry in that order with the caption and no item counts`() {
        show()
        openSettings()
        await("pantrysettings.row.Pantry")
        rule.onNodeWithTag("pantrysettings.title").assertTextEquals("Pantry settings")
        rule.onNodeWithTag("pantrysettings.new").assertContentDescriptionEquals("Add location")
        assertTrue(top("pantrysettings.row.Fridge") < top("pantrysettings.row.Freezer"))
        assertTrue(top("pantrysettings.row.Freezer") < top("pantrysettings.row.Pantry"))
        await("pantrysettings.caption")
        rule.onNodeWithTag("pantrysettings.caption").assertTextEquals("Add a place like the garage shelf or the wine fridge.")
        // No item has a location until PANT-02-android, so no row says "0 items".
        for (name in listOf("Fridge", "Freezer", "Pantry")) assertFalse(exists("pantrysettings.row.$name.items", unmerged = true))
    }

    @Test
    fun `PANT-01 AC2 adding Garage shelf as Other shows the row, drops the caption and adds the chip on the overview`() {
        show()
        openSettings()
        await("pantrysettings.caption")
        rule.onNodeWithTag("pantrysettings.new").performClick()
        await("locationsheet")
        rule.onNodeWithTag("locationsheet.kind.Other").assertIsSelected()
        rule.onNodeWithTag("locationsheet.name").performTextInput("  Garage shelf ")
        rule.onNodeWithTag("locationsheet.save").performClick()

        await("pantrysettings.row.Garage shelf")
        awaitGone("locationsheet")
        awaitGone("pantrysettings.caption")
        assertEquals(1, locationOutbox().size)
        val data = Json.parseToJsonElement(locationOutbox().single().data).jsonObject
        assertEquals("Garage shelf", data["name"]!!.jsonPrimitive.content)
        assertEquals("other", data["kind"]!!.jsonPrimitive.content)
        // Custom places come after the defaults.
        assertTrue(top("pantrysettings.row.Pantry") < top("pantrysettings.row.Garage shelf"))

        backToOverview()
        val garageChip = "pantry.chip.loc.${locationOutbox().single().rowId}"
        await(garageChip)
        rule.onNodeWithTag(garageChip).performClick()
        rule.onNodeWithTag(garageChip).assertIsSelected()
    }

    @Test
    fun `PANT-01 the new place's kind is the one picked in the sheet`() {
        show()
        openSettings()
        rule.onNodeWithTag("pantrysettings.new").performClick()
        await("locationsheet")
        rule.onNodeWithTag("locationsheet.kind.Freezer").performClick()
        rule.onNodeWithTag("locationsheet.kind.Freezer").assertIsSelected()
        rule.onNodeWithTag("locationsheet.kind.Other").assertIsNotSelected()
        rule.onNodeWithTag("locationsheet.name").performTextInput("Chest")
        rule.onNodeWithTag("locationsheet.save").performClick()

        await("pantrysettings.row.Chest")
        assertEquals("freezer", Json.parseToJsonElement(locationOutbox().single().data).jsonObject["kind"]!!.jsonPrimitive.content)
    }

    @Test
    fun `PANT-01 AC3 renaming Fridge to Big fridge shows on the settings row and on the overview chip, queuing only the name`() {
        show()
        openSettings()
        await("pantrysettings.row.Fridge")
        rule.onNodeWithTag("pantrysettings.row.Fridge").performClick()
        await("locationsheet")
        // A rename changes the name only: no Kind choice.
        assertFalse(exists("locationsheet.kind"))
        rule.onNodeWithTag("locationsheet.name").assertTextContains("Fridge")
        rule.onNodeWithTag("locationsheet.name").performTextReplacement("Big fridge")
        rule.onNodeWithTag("locationsheet.save").performClick()

        await("pantrysettings.row.Big fridge")
        awaitGone("locationsheet")
        awaitGone("pantrysettings.row.Fridge")
        val queued = locationOutbox().single()
        assertEquals("l1", queued.rowId)
        assertEquals(JsonObject(mapOf("name" to JsonPrimitive("Big fridge"))), Json.parseToJsonElement(queued.data).jsonObject)

        backToOverview()
        await("pantry.chip.loc.l1")
        rule.onNode(hasTestTag("pantry.chip.loc.l1").and(hasText("Big fridge"))).assertExists()
        assertFalse(rule.onAllNodes(hasTestTag("pantry.chip.loc.l1").and(hasText("Fridge"))).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `PANT-01 Save on an unchanged name closes the sheet and writes nothing`() {
        show()
        openSettings()
        await("pantrysettings.row.Fridge")
        rule.onNodeWithTag("pantrysettings.row.Fridge").performClick()
        await("locationsheet")
        rule.onNodeWithTag("locationsheet.save").assertIsEnabled()
        rule.onNodeWithTag("locationsheet.save").performClick()

        awaitGone("locationsheet")
        assertEquals(0, locationOutbox().size)
    }

    @Test
    fun `PANT-01 an empty name says Enter a name only after typing or the keyboard action, and Save stays off`() {
        show()
        openSettings()
        rule.onNodeWithTag("pantrysettings.new").performClick()
        await("locationsheet")
        // Nothing typed yet: no nagging, but nothing to save either.
        assertFalse(exists("locationsheet.problem"))
        rule.onNodeWithTag("locationsheet.save").assertIsNotEnabled()

        // The keyboard's action on an empty field is an attempt to save, so it says why it cannot.
        rule.onNodeWithTag("locationsheet.name").performClick()
        rule.onNodeWithTag("locationsheet.name").performImeAction()
        await("locationsheet.problem")
        rule.onNodeWithTag("locationsheet.problem").assertTextEquals("Enter a name")
        rule.onNodeWithTag("locationsheet.save").assertIsNotEnabled()

        rule.onNodeWithTag("locationsheet.name").performTextInput("x")
        awaitGone("locationsheet.problem")
        rule.onNodeWithTag("locationsheet.save").assertIsEnabled()
        assertEquals(0, locationOutbox().size)
    }

    @Test
    fun `PANT-01 typing blanks shows Enter a name and a duplicate names the stored place`() {
        show()
        openSettings()
        rule.onNodeWithTag("pantrysettings.new").performClick()
        await("locationsheet")
        rule.onNodeWithTag("locationsheet.name").performTextInput("   ")
        await("locationsheet.problem")
        rule.onNodeWithTag("locationsheet.problem").assertTextEquals("Enter a name")
        rule.onNodeWithTag("locationsheet.save").assertIsNotEnabled()

        rule.onNodeWithTag("locationsheet.name").performTextReplacement("fridge")
        awaitText("locationsheet.problem", "You already have a location called Fridge")
        rule.onNodeWithTag("locationsheet.save").assertIsNotEnabled()
        assertEquals(0, locationOutbox().size)
    }

    @Test
    fun `PANT-01 renaming to another place's name is blocked inline, keeping its own name is not`() {
        show()
        openSettings()
        await("pantrysettings.row.Freezer")
        rule.onNodeWithTag("pantrysettings.row.Freezer").performClick()
        await("locationsheet")
        rule.onNodeWithTag("locationsheet.name").performTextReplacement("PANTRY")
        awaitText("locationsheet.problem", "You already have a location called Pantry")
        rule.onNodeWithTag("locationsheet.save").assertIsNotEnabled()
        rule.onNodeWithTag("locationsheet.name").performTextReplacement("freezer")
        awaitGone("locationsheet.problem")
        rule.onNodeWithTag("locationsheet.save").assertIsEnabled()
    }

    @Test
    fun `PANT-01 Cancel closes the sheet and writes nothing`() {
        show()
        openSettings()
        rule.onNodeWithTag("pantrysettings.new").performClick()
        await("locationsheet")
        rule.onNodeWithTag("locationsheet.name").performTextInput("Attic")
        rule.onNodeWithTag("locationsheet.cancel").performClick()
        awaitGone("locationsheet")
        assertEquals(0, locationOutbox().size)
        assertFalse(exists("pantrysettings.row.Attic"))
    }

    @Test
    fun `PANT-01 the kind icon is hidden from TalkBack when the name says the kind, and says it otherwise`() {
        show(seed = {
            seedDefaults(registry, hid)
            runBlocking { registry.withSearchDao { it.upsertLocation(LocationEntity("l4", hid, "Garage shelf", null, "other")) } }
        })
        openSettings()
        await("pantrysettings.row.Garage shelf")
        fun description(name: String) = rule.onNodeWithTag("pantrysettings.row.$name.kind", useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
        assertNull(description("Fridge"))
        assertNull(description("Pantry"))
        assertEquals(listOf("Other"), description("Garage shelf"))
    }

    @Test
    fun `PANT-01 a failed write shows inside the sheet only, and Save can be tried again`() {
        var tries = 0
        rule.setContent {
            AbodeTheme {
                LocationSheetContent(emptyList(), null, onSave = { _, _ -> tries++; false }, onClose = { })
            }
        }
        rule.onNodeWithTag("locationsheet.name").performTextInput("Attic")
        rule.onNodeWithTag("locationsheet.save").performClick()

        await("locationsheet.error")
        rule.onNodeWithTag("locationsheet.error").assertTextEquals("Could not save the location. Try again.")
        rule.onNodeWithTag("locationsheet.save").assertIsEnabled()
        assertEquals(1, tries)
        val message = "Could not save the location. Try again."
        rule.onAllNodesWithText(message).assertCountEquals(1)

        rule.onNodeWithTag("locationsheet.save").performClick()
        rule.waitUntil(15_000) { tries == 2 }
        await("locationsheet.error")
        rule.onNodeWithTag("locationsheet.error").assertTextEquals(message)
        rule.onNodeWithTag("locationsheet.save").assertIsEnabled()
        rule.onAllNodesWithText(message).assertCountEquals(1)
        assertEquals(2, tries)
    }

    // --- offline (D1 and D4) ---

    @Test
    fun `PANT-01 offline shows the note on the overview and on settings, and the places still list and add`() {
        show(isOnline = false)
        await("pantry.chip.loc.l1")
        rule.onNodeWithText("You're offline. Changes will sync when you reconnect.").assertIsDisplayed()

        openSettings()
        await("pantrysettings.row.Fridge")
        rule.onNodeWithText("You're offline. Changes will sync when you reconnect.").assertIsDisplayed()
        rule.onNodeWithTag("pantrysettings.new").performClick()
        await("locationsheet")
        rule.onNodeWithTag("locationsheet.name").performTextInput("Garage shelf")
        rule.onNodeWithTag("locationsheet.save").performClick()

        await("pantrysettings.row.Garage shelf")
        assertEquals(1, locationOutbox().size)
        backToOverview()
        await("pantry.chip.loc.${locationOutbox().single().rowId}")
        rule.onNodeWithText("You're offline. Changes will sync when you reconnect.").assertIsDisplayed()
    }
}

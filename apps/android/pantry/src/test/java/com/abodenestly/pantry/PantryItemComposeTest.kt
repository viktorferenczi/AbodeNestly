package com.abodenestly.pantry

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.DatabaseRegistry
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * DESIGN D1 (items, `empty`, `filtered-empty`, `populated`) and D2 (`new`, `edit`, `expired`, delete with undo) for
 * PANT-02 (TESTING §7), on a real Room file. The overview is mounted as the Pantry tab mounts it, except the sheet, whose
 * body is mounted inline: Robolectric never drives the popup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class PantryItemComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-28T08:00:00Z")
    private val today = LocalDate.of(2026, 11, 28)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ids = AtomicInteger()

    /** The undo window: stays open until a test completes it, so no test waits in real time. */
    private val window = CompletableDeferred<Unit>()
    private lateinit var vm: PantryViewModel

    private lateinit var savedLocale: Locale

    // The screen formats captions and quantities with Locale.getDefault(); the assertions are English with dot decimals.
    @Before
    fun pinLocale() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.UK)
    }

    @After
    fun tearDown() = runBlocking {
        Locale.setDefault(savedLocale)
        scope.cancel()
        registry.close()
    }

    private fun itemOutbox() = runBlocking { registry.outboxForTesting().filter { it.tableName == "pantry_item" } }

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    // Generous: the first read, a write and the Room invalidation all cross threads on a slow CI machine.
    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun awaitGone(tag: String) = rule.waitUntil(15_000) { !exists(tag) }

    private fun top(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y

    private fun show(seed: () -> Unit = {}, stored: String = "") {
        runBlocking { registry.open(household) }
        seedDefaults(registry, hid)
        seed()
        vm = PantryViewModel(
            household, registry, kick = { }, isOnline = MutableStateFlow(true),
            now = { now }, newId = { "n${ids.incrementAndGet()}" }, delayer = { window.await() }, today = { today }, scope = scope,
        )
        rule.setContent {
            AbodeTheme {
                var selection by rememberSaveable { mutableStateOf(stored) }
                PantryOverviewHost(vm, stored = selection, onSelect = { selection = it }, onOpenSettings = { }) { sheet, places, day, onSave, onDelete, onClose, shopping, _ ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { PantryItemSheetContent(sheet, places, day, onSave, onDelete, onClose, shopping) }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun openNewSheet() {
        await("pantry.add")
        rule.onNodeWithTag("pantry.add").performClick()
        await("itemsheet")
        // The places arrive from Room on another thread, after the sheet is up: the first one is what a new item starts in.
        await("itemsheet.location.l1")
    }

    // --- D1 ---

    @Test
    fun `PANT-02 empty offers Add item, and the plus button says Add item and is at least 48 dp`() {
        show()
        await("pantry.empty")
        assertTrue(exists("pantry.empty.add"))
        assertFalse(exists("pantry.list"))
        rule.onNodeWithTag("pantry.add").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("pantry.add").assertWidthIsAtLeast(48.dp)
        assertTrue(rule.onAllNodes(hasContentDescription("Add item")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `PANT-02 AC1 adding Peas to the Freezer shows the row under the Freezer heading, and under the Freezer chip`() {
        show()
        openNewSheet()
        // Under All a new item starts in the first place in D1 order.
        rule.onNodeWithTag("itemsheet.location.l1").assertIsSelected()
        rule.onNodeWithTag("itemsheet.save").assertIsNotEnabled()
        rule.onNodeWithTag("itemsheet.name").performTextInput("Peas")
        rule.onNodeWithTag("itemsheet.location.l2").performClick()
        rule.onNodeWithTag("itemsheet.location.l2").assertIsSelected()
        rule.onNodeWithTag("itemsheet.location.l1").assertIsNotSelected()
        rule.onNodeWithTag("itemsheet.save").assertIsEnabled()
        rule.onNodeWithTag("itemsheet.save").performClick()

        await("pantry.item.n1")
        awaitGone("itemsheet")
        assertTrue(exists("pantry.group.l2"))
        assertFalse(exists("pantry.group.l1"))
        assertTrue(top("pantry.group.l2") < top("pantry.item.n1"))
        val sent = Json.parseToJsonElement(itemOutbox().single().data).jsonObject
        assertEquals("l2", sent["location_id"]!!.jsonPrimitive.content)
        assertFalse(sent.containsKey("quantity"))

        rule.onNodeWithTag("pantry.chip.loc.l2").performClick()
        await("pantry.item.n1")
        // With one place chosen the chip already says where the rows are.
        assertFalse(exists("pantry.group.l2"))
        rule.onNodeWithTag("pantry.chip.loc.l1").performClick()
        await("pantry.filtered-empty")
        rule.onNodeWithTag("pantry.filtered-empty").assertTextEquals("Nothing in Fridge yet")
        assertFalse(exists("pantry.empty"))
    }

    @Test
    fun `PANT-02 a new item starts in the selected place`() {
        show(stored = "l3")
        await("pantry.chip.loc.l3")
        openNewSheet()
        rule.onNodeWithTag("itemsheet.location.l3").assertIsSelected()
    }

    @Test
    fun `PANT-02 the Location choices are in D1 order, then No location`() {
        show()
        openNewSheet()
        val tops = listOf("l1", "l2", "l3", "none").map { top("itemsheet.location.$it") }
        assertEquals(tops.sorted(), tops)
    }

    @Test
    fun `PANT-02 rows group by place in segment order, sort by name, and the leftovers trail under No location`() {
        show(seed = {
            seedItem(registry, hid, "p1", "rice", locationId = "l3")
            seedItem(registry, hid, "p2", "Beans", locationId = "l3")
            seedItem(registry, hid, "p3", "Milk", locationId = "l1")
            seedItem(registry, hid, "p4", "Loose", locationId = null)
        })
        await("pantry.item.p4")
        val order = listOf("pantry.group.l1", "pantry.item.p3", "pantry.group.l3", "pantry.item.p2", "pantry.item.p1", "pantry.group.none", "pantry.item.p4")
        val tops = order.map { top(it) }
        assertEquals(tops.sorted(), tops)
        assertFalse(exists("pantry.group.l2"))
    }

    @Test
    fun `PANT-02 AC2 the caption says the expiry in words, and the quantity reads qty and unit`() {
        show(seed = {
            seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l", quantity = 2.0, expiresAt = "2026-12-03")
            seedItem(registry, hid, "p2", "Cream", locationId = "l1", expiresAt = "2026-11-20")
            seedItem(registry, hid, "p3", "Rice", locationId = "l1", expiresAt = "2027-02-01")
            seedItem(registry, hid, "p4", "Salt", locationId = "l1")
        })
        await("pantry.item.p4")
        fun caption(id: String) = rule.onNodeWithTag("pantry.item.$id.expiry", useUnmergedTree = true)
        caption("p1").assertTextEquals("Expires 3 Dec · soon")
        caption("p2").assertTextEquals("Expired 20 Nov")
        caption("p3").assertTextEquals("Expires 1 Feb")
        assertFalse(exists("pantry.item.p4.expiry", unmerged = true))
        rule.onNodeWithTag("pantry.item.p1.quantity", useUnmergedTree = true).assertTextEquals("2 l")
        rule.onNodeWithTag("pantry.item.p4.quantity", useUnmergedTree = true).assertTextEquals("1")
    }

    @Test
    fun `PANT-02 the location count on settings follows the items`() {
        show(seed = {
            seedItem(registry, hid, "p1", "Milk", locationId = "l1")
            seedItem(registry, hid, "p2", "Cream", locationId = "l1")
        })
        await("pantry.item.p2")
        rule.waitUntil(15_000) { vm.state.value.rows.first().items == 2 }
        assertEquals(listOf(2, 0, 0), vm.state.value.rows.map { it.items })
    }

    // --- D2 ---

    @Test
    fun `PANT-02 AC5 the sheet has no quantity field, only the read-only text`() {
        show(seed = { seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l", quantity = 2.0) })
        await("pantry.item.p1")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")

        rule.onAllNodes(hasSetTextAction().and(hasText("Quantity"))).assertCountEquals(0)
        rule.onNodeWithTag("itemsheet.quantity", useUnmergedTree = true).assertTextEquals("2 l")
        rule.onNodeWithTag("itemsheet.quantity", useUnmergedTree = true).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.SetText))
        // The editable fields are exactly Name, Unit, Note and (PANT-04) the low stock threshold, and (PANT-06) D1's search field under the sheet.
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(5)
    }

    @Test
    fun `PANT-02 expired shows the Expired line on the sheet, and a later expiry does not`() {
        show(seed = {
            seedItem(registry, hid, "p1", "Cream", locationId = "l1", expiresAt = "2026-11-20")
            seedItem(registry, hid, "p2", "Rice", locationId = "l1", expiresAt = "2027-02-01")
        })
        await("pantry.item.p2")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet.expired")
        rule.onNodeWithTag("itemsheet.expired").assertTextEquals("Expired")
        rule.onNodeWithTag("itemsheet.cancel").performClick()
        awaitGone("itemsheet")

        rule.onNodeWithTag("pantry.item.p2").performClick()
        await("itemsheet")
        assertFalse(exists("itemsheet.expired"))
        // An existing expiry can be cleared.
        assertTrue(exists("itemsheet.expires.clear"))
        rule.onNodeWithTag("itemsheet.expires.clear").assert(hasContentDescription("Clear Expires"))
    }

    @Test
    fun `PANT-02 clearing the expiry of an expired item drops the Expired line, and the save queues only expires_at as null`() {
        show(seed = { seedItem(registry, hid, "p1", "Cream", locationId = "l1", expiresAt = "2026-11-20") })
        await("pantry.item.p1")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet.expired")

        rule.onNodeWithTag("itemsheet.expires.clear").performClick()
        awaitGone("itemsheet.expired")
        assertFalse(exists("itemsheet.expires.clear"))
        rule.onNodeWithTag("itemsheet.save").performClick()
        awaitGone("itemsheet")

        val sent = Json.parseToJsonElement(itemOutbox().single().data).jsonObject
        assertEquals(setOf("expires_at"), sent.keys)
        assertEquals(JsonNull, sent["expires_at"])
    }

    @Test
    fun `PANT-02 the sheet opens an edit with the item's fields, and a new one without a Delete`() {
        show(seed = { seedItem(registry, hid, "p1", "Milk", locationId = "l2", unit = "l", note = "Semi") })
        await("pantry.item.p1")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")
        rule.onNodeWithTag("itemsheet.name").assertTextContains("Milk")
        rule.onNodeWithTag("itemsheet.unit").assertTextContains("l")
        rule.onNodeWithTag("itemsheet.note").assertTextContains("Semi")
        rule.onNodeWithTag("itemsheet.location.l2").assertIsSelected()
        assertTrue(exists("itemsheet.delete"))
        rule.onNodeWithTag("itemsheet.cancel").performClick()
        awaitGone("itemsheet")

        rule.onNodeWithTag("pantry.add").performClick()
        await("itemsheet")
        assertFalse(exists("itemsheet.delete"))
    }

    @Test
    fun `PANT-02 AC4 saving an edit queues only the changed columns, and an unchanged save writes nothing`() {
        show(seed = { seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l") })
        await("pantry.item.p1")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")
        rule.onNodeWithTag("itemsheet.save").performClick()
        awaitGone("itemsheet")
        assertEquals(0, itemOutbox().size)

        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")
        rule.onNodeWithTag("itemsheet.note").performTextInput("Semi")
        rule.onNodeWithTag("itemsheet.save").performClick()
        awaitGone("itemsheet")

        val sent = Json.parseToJsonElement(itemOutbox().single().data).jsonObject
        assertEquals(setOf("note"), sent.keys)
    }

    @Test
    fun `PANT-02 the sheet works on the row it opened with, so a pull cannot make the save revert another column`() {
        show(seed = { seedItem(registry, hid, "p1", "Milk", locationId = "l1") })
        await("pantry.item.p1")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")

        // A pull sets a unit while the sheet is open.
        seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "g")
        rule.waitUntil(15_000) { vm.state.value.items.single().unit == "g" }
        rule.onNodeWithTag("itemsheet.note").performTextInput("x")
        rule.onNodeWithTag("itemsheet.save").performClick()
        awaitGone("itemsheet")

        assertEquals(setOf("note"), Json.parseToJsonElement(itemOutbox().single().data).jsonObject.keys)
    }

    @Test
    fun `PANT-02 the sheet closes when a pull soft-deletes its item`() {
        show(seed = { seedItem(registry, hid, "p1", "Milk", locationId = "l1") })
        await("pantry.item.p1")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")

        seedItem(registry, hid, "p1", "Milk", locationId = "l1", deletedAt = "2026-11-28T09:00:00.000Z")

        awaitGone("itemsheet")
        awaitGone("pantry.item.p1")
    }

    @Test
    fun `PANT-02 the keyboard Done saves, and on an empty name it says Enter a name instead`() {
        show()
        openNewSheet()
        rule.onNodeWithTag("itemsheet.name").performClick()
        rule.onNodeWithTag("itemsheet.name").performImeAction()
        await("itemsheet.problem")
        rule.onNodeWithTag("itemsheet.problem").assertTextEquals("Enter a name")
        rule.onNodeWithTag("itemsheet.save").assertIsNotEnabled()
        assertEquals(0, itemOutbox().size)

        rule.onNodeWithTag("itemsheet.name").performTextInput("Peas")
        rule.onNodeWithTag("itemsheet.name").performImeAction()

        await("pantry.item.n1")
        awaitGone("itemsheet")
        assertEquals(1, itemOutbox().size)
    }

    @Test
    fun `PANT-02 Cancel, Save and Delete are at least 48 dp`() {
        show(seed = { seedItem(registry, hid, "p1", "Milk", locationId = "l1") })
        await("pantry.item.p1")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")
        for (tag in listOf("itemsheet.cancel", "itemsheet.save", "itemsheet.delete", "itemsheet.added", "itemsheet.expires")) {
            rule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
            rule.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp)
        }
    }

    @Test
    fun `PANT-02 AC3 Delete closes the sheet and shows the undo toast, Undo brings the item back and writes nothing`() {
        show(seed = { seedItem(registry, hid, "p1", "Milk", locationId = "l1") })
        await("pantry.item.p1")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")
        rule.onNodeWithTag("itemsheet.delete").performClick()

        awaitGone("itemsheet")
        await("undo-toast")
        awaitGone("pantry.item.p1")
        rule.onNodeWithText("Deleted Milk").assertExists()

        rule.onNodeWithTag("undo-toast.undo").performClick()

        await("pantry.item.p1")
        awaitGone("undo-toast")
        window.complete(Unit)
        Thread.sleep(200)
        assertEquals(0, itemOutbox().size)
    }

    @Test
    fun `PANT-02 AC3 when the window ends the item is soft-deleted with the discarded movement and one delete in the outbox`() {
        show(seed = { seedItem(registry, hid, "p1", "Milk", locationId = "l1") })
        await("pantry.item.p1")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")
        rule.onNodeWithTag("itemsheet.delete").performClick()
        await("undo-toast")

        window.complete(Unit)

        awaitGone("undo-toast")
        rule.waitUntil(15_000) { itemOutbox().size == 2 }
        assertEquals(listOf("delta", "delete"), itemOutbox().map { it.op })
        assertEquals(listOf("p1", "p1"), itemOutbox().map { it.rowId })
        assertFalse(exists("pantry.item.p1"))
        await("pantry.empty")
    }

    @Test
    fun `PANT-02 a failed write shows inside the sheet only, and Save can be tried again`() {
        var tries = 0
        rule.setContent {
            AbodeTheme {
                PantryItemSheetContent(ItemSheetState.New(null), emptyList(), today, onSave = { tries++; false }, onDelete = null, onClose = { })
            }
        }
        rule.onNodeWithTag("itemsheet.name").performTextInput("Peas")
        rule.onNodeWithTag("itemsheet.save").performClick()

        await("itemsheet.error")
        rule.onNodeWithTag("itemsheet.error").assertTextEquals("Could not save the item. Try again.")
        rule.onNodeWithTag("itemsheet.save").assertIsEnabled()
        assertEquals(1, tries)
    }
}

package com.abodenestly.pantry

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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

/**
 * DESIGN D1 row stepper (PANT-03, TESTING §7) on a real Room file. Swiping is the platform's, so the stepper is opened
 * through the TalkBack action "Adjust quantity", which the swipe also calls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class PantryStepperComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-29T08:00:00Z")
    private val today = LocalDate.of(2026, 11, 29)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var vm: PantryViewModel
    private lateinit var savedLocale: Locale

    // The screen formats quantities with Locale.getDefault(); the assertions are English with dot decimals.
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

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun awaitGone(tag: String) = rule.waitUntil(15_000) { !exists(tag) }

    /** Waits for the quantity text of [id] (the stepper's, so the row must be open) to read [text]. */
    private fun awaitQuantity(id: String, text: String) = rule.waitUntil(15_000) {
        runCatching { rule.onNodeWithTag("pantry.item.$id.quantity").assertTextEquals(text) }.isSuccess
    }

    /** The row's closed quantity sits inside the merged row, so it is read from the unmerged tree. */
    private fun closedQuantity(id: String): String =
        rule.onNodeWithTag("pantry.item.$id.quantity", useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString("") { it.text }

    private fun show(seed: () -> Unit) {
        runBlocking { registry.open(household) }
        seedDefaults(registry, hid)
        seed()
        vm = PantryViewModel(
            household, registry, kick = { }, isOnline = MutableStateFlow(true),
            now = { now }, newId = { "n1" }, delayer = { CompletableDeferred<Unit>().await() }, today = { today }, scope = scope,
        )
        rule.setContent {
            AbodeTheme {
                PantryOverviewHost(vm, stored = "", onSelect = { }, onOpenSettings = { }) { sheet, places, day, onSave, onDelete, onClose, shopping, _ ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { PantryItemSheetContent(sheet, places, day, onSave, onDelete, onClose, shopping) }
                }
            }
        }
        rule.waitForIdle()
    }

    /** The TalkBack action of the same name; the swipe calls the same toggle. */
    private fun adjust(id: String) {
        val action = rule.onNodeWithTag("pantry.item.$id").fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Adjust quantity" }
        rule.runOnUiThread { action.action() }
        rule.waitForIdle()
    }

    private fun milk(quantity: Double = 2.0) = show { seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l", quantity = quantity) }

    @Test
    fun `PANT-03 AC1 adjusting opens the stepper with Use one Milk, the quantity and Add one Milk`() {
        milk()
        await("pantry.item.p1")
        assertFalse(exists("pantry.item.p1.minus"))
        assertEquals("2 l", closedQuantity("p1"))

        adjust("p1")

        await("pantry.item.p1.minus")
        rule.onNodeWithContentDescription("Use one Milk").assertIsEnabled()
        rule.onNodeWithContentDescription("Add one Milk").assertIsEnabled()
        rule.onNodeWithTag("pantry.item.p1.quantity").assertTextEquals("2 l")
    }

    @Test
    fun `PANT-03 the stepper buttons are at least 48 dp and the quantity is a polite live region`() {
        milk()
        await("pantry.item.p1")
        adjust("p1")
        await("pantry.item.p1.plus")

        for (tag in listOf("pantry.item.p1.minus", "pantry.item.p1.plus")) {
            rule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
            rule.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp)
        }
        rule.onNodeWithTag("pantry.item.p1.quantity").assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun `PANT-03 AC2 minus queues one used delta and the quantity drops`() {
        milk()
        await("pantry.item.p1")
        adjust("p1")
        await("pantry.item.p1.minus")

        rule.onNodeWithTag("pantry.item.p1.minus").performClick()

        awaitQuantity("p1", "1 l")
        val sent = itemOutbox().single { it.op == "delta" }
        val data = Json.parseToJsonElement(sent.data).jsonObject
        assertEquals("p1", sent.rowId)
        assertEquals("used", data.getValue("reason").jsonPrimitive.content)
        assertEquals(-1.0, data.getValue("delta").jsonPrimitive.content.toDouble(), 0.0)
        // A tap on the stepper does not open D2.
        assertFalse(exists("itemsheet"))
    }

    @Test
    fun `PANT-03 AC3 plus queues one added delta and the quantity rises`() {
        milk()
        await("pantry.item.p1")
        adjust("p1")
        await("pantry.item.p1.plus")

        rule.onNodeWithTag("pantry.item.p1.plus").performClick()

        awaitQuantity("p1", "3 l")
        val data = Json.parseToJsonElement(itemOutbox().single { it.op == "delta" }.data).jsonObject
        assertEquals("added", data.getValue("reason").jsonPrimitive.content)
        assertEquals(1.0, data.getValue("delta").jsonPrimitive.content.toDouble(), 0.0)
        assertFalse(exists("itemsheet"))
    }

    @Test
    fun `PANT-03 minus is disabled at 0 and a negative quantity shows 0`() {
        show {
            seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l", quantity = 0.0)
            seedItem(registry, hid, "p2", "Eggs", locationId = "l1", quantity = -3.0)
        }
        await("pantry.item.p1")
        assertEquals("0 l", closedQuantity("p1"))
        assertEquals("0", closedQuantity("p2"))

        adjust("p1")
        await("pantry.item.p1.minus")
        rule.onNodeWithTag("pantry.item.p1.minus").assertIsNotEnabled()
        rule.onNodeWithTag("pantry.item.p1.plus").assertIsEnabled()
        rule.onNodeWithTag("pantry.item.p1.quantity").assertTextEquals("0 l")

        adjust("p2")
        await("pantry.item.p2.minus")
        rule.onNodeWithTag("pantry.item.p2.minus").assertIsNotEnabled()
        rule.onNodeWithTag("pantry.item.p2.quantity").assertTextEquals("0")
        assertTrue(itemOutbox().none { it.op == "delta" })
    }

    @Test
    fun `PANT-03 only one row is open at a time and adjusting the open row again closes it`() {
        show {
            seedItem(registry, hid, "p1", "Milk", locationId = "l1")
            seedItem(registry, hid, "p2", "Eggs", locationId = "l1")
        }
        await("pantry.item.p2")

        adjust("p1")
        await("pantry.item.p1.minus")
        adjust("p2")
        await("pantry.item.p2.minus")
        awaitGone("pantry.item.p1.minus")

        assertTrue(exists("pantry.item.p2.plus"))
        assertFalse(exists("pantry.item.p1.plus"))

        adjust("p2")
        awaitGone("pantry.item.p2.minus")
    }

    @Test
    fun `PANT-03 every row has the Adjust quantity action and tapping the title still opens the sheet`() {
        milk()
        await("pantry.item.p1")

        val labels = rule.onNodeWithTag("pantry.item.p1").fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertEquals(listOf("Adjust quantity"), labels)

        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")
    }
}

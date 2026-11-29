package com.abodenestly.pantry

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.PantryItemRecord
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
import java.time.LocalDate
import java.util.Locale

/**
 * DESIGN D2 `edit` and `low` for PANT-04 (TESTING §7): the threshold stepper, the auto-add switch and the banner, on the
 * sheet's body mounted inline (Robolectric never drives the popup). Pinned to [Locale.UK] like the PANT-02 tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class LowStockComposeTest {
    @get:Rule val rule = createComposeRule()

    private val today = LocalDate.of(2026, 11, 28)
    private val saved = mutableListOf<ItemDraft>()
    private lateinit var savedLocale: Locale

    @Before
    fun pinLocale() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.UK)
    }

    @After
    fun restoreLocale() = Locale.setDefault(savedLocale)

    private fun row(quantity: Double = 3.0, threshold: Double? = null, autoAdd: Boolean = true) =
        PantryItemRecord("p1", "Milk", null, quantity, "l", "2026-11-20", null, null, threshold, autoAdd)

    private fun show(item: PantryItemRecord?, shoppingOn: Boolean) {
        val state = if (item == null) ItemSheetState.New(null) else ItemSheetState.Edit(item)
        rule.setContent {
            AbodeTheme {
                PantryItemSheetContent(
                    state, emptyList(), today, onSave = { draft -> saved += draft; true }, onDelete = null, onClose = { },
                    shoppingOn = shoppingOn,
                )
            }
        }
        rule.waitForIdle()
    }

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun save() {
        rule.onNodeWithTag("itemsheet.save").performClick()
        rule.waitForIdle()
    }

    @Test
    fun `PANT-04 AC3 with shopping off the switch and its caption are hidden, and the stored threshold and auto-add stay`() {
        show(row(threshold = 2.0, autoAdd = false), shoppingOn = false)

        assertFalse(exists("itemsheet.autoAdd"))
        assertFalse(exists("itemsheet.autoAddHint", unmerged = true))
        assertFalse(rule.onAllNodes(hasText("Add to shopping list automatically")).fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithTag("stepper.field").assertExists()
        rule.onNodeWithTag("stepper.field").assert(hasText("2", substring = true))
        save()
        // The stored auto_add is carried through unchanged, so the diff leaves it out.
        assertEquals(1, saved.size)
        assertEquals("2", saved.single().lowThreshold)
        assertFalse(saved.single().autoAdd)
        assertTrue(PantryItems.changes(row(threshold = 2.0, autoAdd = false), PantryItems.fields(saved.single(), emptyList(), today)).isEmpty())
    }

    @Test
    fun `PANT-04 with shopping on an empty threshold shows the caption on the switch itself, which stays enabled`() {
        show(row(), shoppingOn = true)

        rule.onNodeWithTag("itemsheet.autoAdd").assertIsEnabled()
        // One merged node: TalkBack reads the label and the caption together on the switch.
        rule.onNodeWithTag("itemsheet.autoAdd").assert(hasText("Add to shopping list automatically"))
        rule.onNodeWithTag("itemsheet.autoAdd").assert(hasText("Set a threshold to use this"))
        rule.onNodeWithTag("itemsheet.autoAdd").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState))
        rule.onNodeWithTag("itemsheet.autoAdd").assert(SemanticsMatcher("is a switch") { it.config.getOrNull(SemanticsProperties.Role) == Role.Switch })

        rule.onNodeWithTag("stepper.plus").performClick()
        assertFalse(exists("itemsheet.autoAddHint", unmerged = true))
        rule.onNodeWithTag("itemsheet.autoAdd").assert(hasText("Add to shopping list automatically"))
    }

    @Test
    fun `PANT-04 AC2 turning the switch off saves auto-add false`() {
        show(row(threshold = 1.0), shoppingOn = true)

        rule.onNodeWithTag("itemsheet.autoAdd").performClick()
        save()

        assertFalse(saved.single().autoAdd)
        assertEquals("1", saved.single().lowThreshold)
    }

    @Test
    fun `PANT-04 AC1 the stepper plus from an empty field gives a threshold of 1`() {
        show(row(), shoppingOn = true)

        rule.onNodeWithTag("stepper.plus").performClick()
        save()

        assertEquals("1", saved.single().lowThreshold)
    }

    @Test
    fun `PANT-04 the stepper goes 0 to 1 with plus, 1 to 0 and then clears with minus, and takes a decimal comma`() {
        show(row(), shoppingOn = true)

        rule.onNodeWithTag("stepper.field").performTextInput("0")
        rule.onNodeWithTag("stepper.plus").performClick()
        save()
        assertEquals("1", saved.last().lowThreshold)

        rule.onNodeWithTag("stepper.minus").performClick()
        save()
        assertEquals("0", saved.last().lowThreshold)

        rule.onNodeWithTag("stepper.minus").performClick()
        save()
        assertEquals("", saved.last().lowThreshold)

        rule.onNodeWithTag("stepper.field").performTextInput("0,5")
        save()
        assertEquals("0,5", saved.last().lowThreshold)
        assertEquals(0.5, PantryItems.fields(saved.last(), emptyList(), today).lowThreshold!!, 0.0)
    }

    @Test
    fun `PANT-04 text that is not a number shows the inline problem and turns Save off, and clearing it brings Save back`() {
        show(row(), shoppingOn = true)
        rule.onNodeWithTag("itemsheet.name").performTextInput("Milk")
        rule.onNodeWithTag("itemsheet.save").assertIsEnabled()
        assertTrue(exists("itemsheet.thresholdHint"))

        rule.onNodeWithTag("stepper.field").performTextInput("abc")

        rule.onNodeWithTag("itemsheet.thresholdProblem").assert(hasText("Enter a number, or leave it empty"))
        assertFalse(exists("itemsheet.thresholdHint"))
        rule.onNodeWithTag("itemsheet.save").assertIsNotEnabled()
        rule.onNodeWithTag("stepper.field").performTextClearance()
        rule.onNodeWithTag("itemsheet.save").assertIsEnabled()
        rule.onNodeWithTag("itemsheet.thresholdHint").assert(hasText("Leave empty to never add it automatically"))
    }

    @Test
    fun `PANT-04 the stepper buttons and field name the low stock threshold, not the quantity`() {
        show(row(), shoppingOn = true)

        assertTrue(rule.onAllNodes(hasContentDescription("Decrease low stock threshold")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodes(hasContentDescription("Increase low stock threshold")).fetchSemanticsNodes().isNotEmpty())
        assertFalse(rule.onAllNodes(hasContentDescription("Increase quantity")).fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithTag("stepper.field").assert(hasText("Low stock threshold", substring = true))
    }

    @Test
    fun `PANT-04 the new controls are at least 48 dp`() {
        show(row(), shoppingOn = true)

        listOf("stepper.minus", "stepper.plus", "stepper.field", "itemsheet.autoAdd").forEach { tag ->
            rule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
            rule.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp)
        }
    }

    @Test
    fun `PANT-04 low says Below threshold on the Groceries list when shopping and auto-add are on`() {
        show(row(quantity = 1.0, threshold = 1.0), shoppingOn = true)

        rule.onNodeWithTag("itemsheet.low").assert(hasText("Below threshold — on the Groceries list"))
    }

    @Test
    fun `PANT-04 low says plain Below threshold with auto-add off, or with shopping off`() {
        show(row(quantity = 0.0, threshold = 1.0, autoAdd = false), shoppingOn = true)
        rule.onNodeWithTag("itemsheet.low").assert(hasText("Below threshold"))
        assertFalse(rule.onAllNodes(hasText("Below threshold — on the Groceries list")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `PANT-04 low with shopping off never names the list`() {
        show(row(quantity = 1.0, threshold = 2.0, autoAdd = true), shoppingOn = false)

        rule.onNodeWithTag("itemsheet.low").assert(hasText("Below threshold"))
        assertFalse(rule.onAllNodes(hasText("Below threshold — on the Groceries list")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `PANT-04 low is judged on the stored row, so typing a threshold above the quantity adds no banner`() {
        show(row(quantity = 3.0, threshold = 1.0), shoppingOn = true)
        assertFalse(exists("itemsheet.low"))

        rule.onNodeWithTag("stepper.field").performTextClearance()
        rule.onNodeWithTag("stepper.field").performTextInput("9")

        assertFalse(exists("itemsheet.low"))
    }

    @Test
    fun `PANT-04 a new item has no banner, and saves with its threshold and the switch from the form`() {
        show(null, shoppingOn = true)
        assertFalse(exists("itemsheet.low"))

        rule.onNodeWithTag("itemsheet.name").performTextInput("Peas")
        rule.onNodeWithTag("stepper.plus").performClick()
        rule.onNodeWithTag("itemsheet.autoAdd").performClick()
        save()

        assertEquals("1", saved.single().lowThreshold)
        assertFalse(saved.single().autoAdd)
    }
}

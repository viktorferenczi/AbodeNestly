package com.abodenestly.pantry

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.ui.AbodeTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

/**
 * DESIGN D2 History (PANT-07, TESTING §7): the section of the edit sheet, mounted inline like the other sheet tests (Robolectric
 * never drives the popup). Plain state in, so no database is needed; the locale is Locale.UK and the zone is UTC.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class HistoryComposeTest {
    @get:Rule val rule = createComposeRule()

    private val today = LocalDate.of(2026, 11, 29)
    private val item = PantryItemRecord("p1", "Milk", null, 3.0, "pcs", "2026-11-20", null, null)
    private lateinit var savedLocale: Locale

    @Before
    fun pinLocale() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.UK)
    }

    @After
    fun restoreLocale() = Locale.setDefault(savedLocale)

    private fun at(text: String) = Instant.parse(text)

    private fun state(rows: List<HistoryRow>) = HistoryState(rows, "pcs", Locale.UK, ZoneOffset.UTC)

    private fun show(sheet: ItemSheetState, history: HistoryState?) {
        rule.setContent {
            AbodeTheme { PantryItemSheetContent(sheet, emptyList(), today, onSave = { true }, onDelete = { }, onClose = { }, history = history) }
        }
        rule.waitForIdle()
    }

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private val used = HistoryRow("r1", at("2026-11-29T14:05:00Z"), -1.0, "used", "You", pending = false)
    private val added = HistoryRow("r2", at("2026-11-28T09:30:00Z"), 2.0, "added", "Anna", pending = false)

    @Test
    fun `PANT-07 AC1 each row shows the date, the delta, the reason and who`() {
        show(ItemSheetState.Edit(item), state(listOf(used, added)))

        rule.onNodeWithTag("itemsheet.history.row.r1.date", useUnmergedTree = true).assertTextEquals("29 Nov, 14:05")
        rule.onNodeWithTag("itemsheet.history.row.r1.delta", useUnmergedTree = true).assertTextEquals("−1 pcs")
        rule.onNodeWithTag("itemsheet.history.row.r1.reason", useUnmergedTree = true).assertTextEquals("Used")
        rule.onNodeWithTag("itemsheet.history.row.r1.who", useUnmergedTree = true).assertTextEquals("You")
        rule.onNodeWithTag("itemsheet.history.row.r2.date", useUnmergedTree = true).assertTextEquals("28 Nov, 09:30")
        rule.onNodeWithTag("itemsheet.history.row.r2.delta", useUnmergedTree = true).assertTextEquals("+2 pcs")
        rule.onNodeWithTag("itemsheet.history.row.r2.reason", useUnmergedTree = true).assertTextEquals("Added")
        rule.onNodeWithTag("itemsheet.history.row.r2.who", useUnmergedTree = true).assertTextEquals("Anna")
        assertFalse(exists("itemsheet.history.empty"))
        assertFalse(exists("itemsheet.history.row.r1.pending", unmerged = true))
    }

    @Test
    fun `PANT-07 the heading is a heading and each row is one element read as a sentence`() {
        show(ItemSheetState.Edit(item), state(listOf(used, added.copy(reason = "restocked"))))

        assertTrue(rule.onAllNodes(SemanticsMatcher("History heading") {
            it.config.getOrNull(SemanticsProperties.Heading) != null && it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "History" } == true
        }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithTag("itemsheet.history.row.r1").assert(hasContentDescription("Used, −1 pcs, You, 29 Nov, 14:05"))
        rule.onNodeWithTag("itemsheet.history.row.r2").assert(hasContentDescription("Restocked, +2 pcs, Anna, 28 Nov, 09:30"))
    }

    @Test
    fun `PANT-07 AC3 a queued change reads Waiting to sync`() {
        show(ItemSheetState.Edit(item), state(listOf(used.copy(pending = true))))

        rule.onNodeWithTag("itemsheet.history.row.r1.pending", useUnmergedTree = true).assertTextEquals("Waiting to sync")
        rule.onNodeWithTag("itemsheet.history.row.r1").assert(hasContentDescription("Used, −1 pcs, You, 29 Nov, 14:05, waiting to sync"))
    }

    @Test
    fun `PANT-07 AC2 with no movements it reads No history yet`() {
        show(ItemSheetState.Edit(item), state(emptyList()))

        rule.onNodeWithTag("itemsheet.history.empty").assertTextEquals("No history yet")
        assertFalse(exists("itemsheet.history.older"))
    }

    @Test
    fun `PANT-07 before the first read nothing is claimed`() {
        show(ItemSheetState.Edit(item), null)
        assertFalse(exists("itemsheet.history"))
        assertFalse(exists("itemsheet.history.empty"))
    }

    @Test
    fun `PANT-07 a new item never shows History`() {
        show(ItemSheetState.New(null), state(listOf(used)))
        assertFalse(exists("itemsheet.history"))
        assertFalse(exists("itemsheet.history.row.r1"))
    }

    @Test
    fun `PANT-07 the newest 20 show and Show older adds 20 more`() {
        val rows = (0 until 45).map { n -> HistoryRow("r%02d".format(n), at("2026-11-29T14:00:00Z").minusSeconds(60L * n), -1.0, "used", "You", pending = false) }
        show(ItemSheetState.Edit(item), state(rows))

        assertTrue(exists("itemsheet.history.row.r00"))
        assertTrue(exists("itemsheet.history.row.r19"))
        assertFalse(exists("itemsheet.history.row.r20"))
        rule.onNodeWithTag("itemsheet.history.older").assertTextEquals("Show older")
        rule.onNodeWithTag("itemsheet.history.older").assertHeightIsAtLeast(48.dp)

        rule.onNodeWithTag("itemsheet.history.older").performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(exists("itemsheet.history.row.r39"))
        assertFalse(exists("itemsheet.history.row.r40"))
        assertTrue(exists("itemsheet.history.older"))

        rule.onNodeWithTag("itemsheet.history.older").performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(exists("itemsheet.history.row.r44"))
        assertFalse(exists("itemsheet.history.older"))
    }
}

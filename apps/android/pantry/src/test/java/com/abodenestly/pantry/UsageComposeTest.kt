package com.abodenestly.pantry

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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

/** DESIGN D5 (`insufficient-data`, `populated`, the offline note, the way back) for PANT-11 (TESTING §7). Plain state in, so no database is needed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class UsageComposeTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var savedLocale: Locale

    @Before
    fun pinLocale() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.UK)
    }

    @After
    fun restoreLocale() = Locale.setDefault(savedLocale)

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun show(model: UsageModel?, online: Boolean = true, onBack: () -> Unit = {}) {
        rule.setContent { AbodeTheme { UsageContent(model, online, onBack, locale = Locale.UK) } }
        rule.waitForIdle()
    }

    private val milk = UsageRow("milk", "Milk", "l", 2.5, LocalDate.of(2026, 11, 30), listOf(1.0, 0.0, 2.0, 3.0, 0.0, 1.0, 4.0, 2.0))
    private val salt = UsageRow("salt", "Salt", null, 0.0, null, List(8) { 0.0 })

    @Test
    fun `PANT-11 AC1 fewer than two weeks shows the insufficient-data state`() {
        show(UsageModel(false))
        assertTrue(exists("usage.insufficient"))
        assertFalse(exists("usage.list"))
        rule.onNodeWithTag("usage.title").assertTextEquals("Usage")
    }

    @Test
    fun `PANT-11 while the reads are pending nothing is shown`() {
        show(null)
        assertFalse(exists("usage.insufficient"))
        assertFalse(exists("usage.list"))
    }

    @Test
    fun `PANT-11 AC2 each row shows the name, the per-week figure and the last restocked date`() {
        show(UsageModel(true, listOf(milk, salt)))
        rule.onNodeWithTag("usage.row.milk.name", useUnmergedTree = true).assertTextEquals("Milk")
        rule.onNodeWithTag("usage.row.milk.figure", useUnmergedTree = true).assertTextEquals("2.5 l / week")
        rule.onNodeWithTag("usage.row.milk.restocked", useUnmergedTree = true).assertTextEquals("Last restocked 30 Nov")
        rule.onNodeWithTag("usage.row.salt.figure", useUnmergedTree = true).assertTextEquals("0 / week")
        rule.onNodeWithTag("usage.row.salt.restocked", useUnmergedTree = true).assertTextEquals("Never restocked")
        assertFalse(exists("usage.insufficient"))
    }

    @Test
    fun `PANT-11 AC3 a row draws eight bars and reads as one sentence for TalkBack`() {
        show(UsageModel(true, listOf(milk)))
        assertEquals(8, (0 until 8).count { exists("usage.row.milk.bar.$it", unmerged = true) })
        assertFalse(exists("usage.row.milk.bar.8", unmerged = true))
        rule.onNodeWithTag("usage.row.milk").assert(hasContentDescription("Milk, 2.5 l / week, Last restocked 30 Nov. Used per week over the last 8 weeks, oldest first: 1, 0, 2, 3, 0, 1, 4, 2"))
    }

    @Test
    fun `PANT-11 AC4 offline shows the banner and the rows still render`() {
        show(UsageModel(true, listOf(milk)), online = false)
        assertTrue(exists("offline-banner"))
        assertTrue(exists("usage.row.milk"))
    }

    @Test
    fun `PANT-11 Back calls onBack`() {
        var back = 0
        show(UsageModel(false), onBack = { back++ })
        rule.onNodeWithTag("usage.back").performClick()
        assertEquals(1, back)
    }
}

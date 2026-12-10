package com.abodenestly.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.abodenestly.core.auth.AppTab
import com.abodenestly.core.auth.LandingHousehold
import com.abodenestly.core.auth.TabBar
import com.abodenestly.ui.AbodeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** X7 (DESIGN A6): one case per state of the tab bar and the flag flip. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h1200dp")
class TabsComposeTest {
    @get:Rule
    val rule = createComposeRule()

    private val id = UUID.randomUUID()
    private fun household(shopping: Boolean, pantry: Boolean, maintenance: Boolean) =
        LandingHousehold(id, shopping, pantry, maintenance)

    private fun shown() = AppTab.entries.filter { rule.onAllNodesWithTag("tab.${it.key}").fetchSemanticsNodes().isNotEmpty() }

    private fun show(household: LandingHousehold?, onSelect: (AppTab) -> Unit = {}) {
        rule.setContent { AbodeTheme { TabBar(household, AppTab.Home, onSelect) } }
    }

    @Test
    fun `X7 several modules on shows their tabs in design order`() {
        show(household(shopping = true, pantry = false, maintenance = true))
        assertEquals(listOf(AppTab.Shopping, AppTab.Maintenance, AppTab.Home), shown())
        rule.onAllNodesWithTag("tab.pantry").assertCountEquals(0)
    }

    @Test
    fun `X7 one module on shows it and Home`() {
        show(household(shopping = false, pantry = true, maintenance = false))
        assertEquals(listOf(AppTab.Pantry, AppTab.Home), shown())
    }

    @Test
    fun `X7 AC3 all three modules off shows only Home`() {
        show(household(shopping = false, pantry = false, maintenance = false))
        assertEquals(listOf(AppTab.Home), shown())
    }

    @Test
    fun `X7 AC4 a tab returns when the flag flips on, with no restart`() {
        var current by mutableStateOf(household(shopping = true, pantry = false, maintenance = false))
        rule.setContent { AbodeTheme { TabBar(current, AppTab.Home, onSelect = {}) } }
        assertEquals(listOf(AppTab.Shopping, AppTab.Home), shown())
        current = current.copy(modulePantry = true)
        rule.waitForIdle()
        assertEquals(listOf(AppTab.Shopping, AppTab.Pantry, AppTab.Home), shown())
    }

    @Test
    fun `X7 tapping a tab selects it`() {
        var picked: AppTab? = null
        show(household(shopping = true, pantry = true, maintenance = true)) { picked = it }
        rule.onNodeWithTag("tab.pantry").performClick()
        assertEquals(AppTab.Pantry, picked)
    }
}

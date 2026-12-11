package com.abodenestly.core

import com.abodenestly.core.auth.AppTab
import com.abodenestly.core.auth.Landing
import com.abodenestly.core.auth.LandingHousehold
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

/** X7: the tab shell follows the household's module flags (DESIGN A6). */
class TabsTest {
    private fun household(shopping: Boolean = true, pantry: Boolean = true, maintenance: Boolean = true) =
        LandingHousehold(UUID.randomUUID(), shopping, pantry, maintenance)

    @Test
    fun `X7 AC1 a module that is off has no tab and a request for it lands on Home`() {
        val home = household(pantry = false)
        assertEquals(listOf(AppTab.Shopping, AppTab.Maintenance, AppTab.Home), Landing.visibleTabs(home))
        assertEquals(AppTab.Home, Landing.resolve(AppTab.Pantry, home))
        assertEquals(AppTab.Shopping, Landing.resolve(AppTab.Shopping, home))
    }

    @Test
    fun `X7 AC2 the single enabled module is the start tab`() {
        val home = household(pantry = false, maintenance = false)
        assertEquals(listOf(AppTab.Shopping, AppTab.Home), Landing.visibleTabs(home))
        assertEquals(AppTab.Shopping, Landing.startTab(home))
    }

    @Test
    fun `X7 AC3 with all three modules off the only tab is Home`() {
        val home = household(shopping = false, pantry = false, maintenance = false)
        assertEquals(listOf(AppTab.Home), Landing.visibleTabs(home))
        assertEquals(AppTab.Home, Landing.startTab(home))
        AppTab.entries.forEach { assertEquals(AppTab.Home, Landing.resolve(it, home)) }
    }

    @Test
    fun `X7 AC4 the tab returns as soon as the flag is on again`() {
        val id = UUID.randomUUID()
        val off = LandingHousehold(id, moduleShopping = true, modulePantry = false, moduleMaintenance = false)
        val on = off.copy(modulePantry = true)
        assertEquals(listOf(AppTab.Shopping, AppTab.Home), Landing.visibleTabs(off))
        assertEquals(listOf(AppTab.Shopping, AppTab.Pantry, AppTab.Home), Landing.visibleTabs(on))
        assertEquals(AppTab.Pantry, Landing.resolve(AppTab.Pantry, on))
    }

    @Test
    fun `X7 every module on shows all four tabs in design order and no household shows Home alone`() {
        assertEquals(listOf(AppTab.Shopping, AppTab.Pantry, AppTab.Maintenance, AppTab.Home), Landing.visibleTabs(household()))
        assertEquals(listOf(AppTab.Home), Landing.visibleTabs(null))
        assertEquals(AppTab.Home, Landing.resolve(AppTab.Shopping, null))
    }
}

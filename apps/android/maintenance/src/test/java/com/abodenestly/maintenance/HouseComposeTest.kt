package com.abodenestly.maintenance

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.HouseEntity
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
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

/** MAINT-01: the E12 screen on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class HouseComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var nextId = 0
    private lateinit var vm: HouseViewModel

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun show(online: Boolean = true, seed: suspend (DatabaseRegistry) -> Unit = {}) {
        runBlocking {
            registry.open(household)
            seed(registry)
        }
        vm = HouseViewModel(household, registry, kick = { }, isOnline = MutableStateFlow(online), now = { now }, newId = { "n${nextId++}" }, scope = scope)
        rule.setContent { AbodeTheme { HouseScreen(vm, onBack = {}) } }
        rule.waitForIdle()
    }

    private fun seedHouse(id: String, name: String, created: String, address: String? = null, year: Int? = null): suspend (DatabaseRegistry) -> Unit = { r ->
        r.withSearchDao { it.upsertHouse(HouseEntity(id, hid, name, address, year, createdAt = created)) }
    }

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String, unmerged: Boolean = false) = rule.waitUntil(15_000) { exists(tag, unmerged) }

    private fun saveEnabled() = runCatching { rule.onNodeWithTag("house.form.save").assertIsEnabled() }.isSuccess

    private fun type(tag: String, text: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).performTextInput(text)

    @Test
    fun `MAINT-01 AC1 no house yet shows an empty form and Save stays off until there is a name`() {
        show()
        await("house.first")
        rule.onNodeWithTag("house.form.save").assertIsNotEnabled()
        assertFalse(exists("house.row.Home"))
        type("house.form.name", "Home")
        rule.waitUntil(15_000) { saveEnabled() }
    }

    @Test
    fun `MAINT-01 AC2 the fields are saved on the house`() {
        show()
        await("house.first")
        type("house.form.name", "Home")
        type("house.form.address", "1 Main St")
        type("house.form.year", "1987")
        type("house.form.notes", "Roof 2015")
        rule.waitUntil(15_000) { saveEnabled() }
        rule.onNodeWithTag("house.form.save").performClick()
        await("house.row.Home")
        rule.waitUntil(15_000) { vm.state.value.houses.size == 1 }
        val house = vm.state.value.houses.single()
        assertEquals(listOf("Home", "1 Main St", 1987, "Roof 2015"), listOf(house.name, house.address, house.buildYear, house.notes))
        assertEquals(1, runBlocking { registry.outboxForTesting().count { it.tableName == "house" } })
    }

    @Test
    fun `MAINT-01 a bad build year shows an inline message and keeps Save off`() {
        show()
        await("house.first")
        type("house.form.name", "Home")
        type("house.form.year", "87")
        await("house.form.problem", unmerged = true)
        rule.onNodeWithTag("house.form.problem", useUnmergedTree = true).assertTextEquals("Use a four-digit year")
        rule.onNodeWithTag("house.form.save").assertIsNotEnabled()
    }

    @Test
    fun `MAINT-01 AC3 two houses are listed and another can be added`() {
        show(seed = { r ->
            seedHouse("h1", "Main house", "2026-01-01T00:00:00.000Z")(r)
            seedHouse("h2", "Cabin", "2026-02-01T00:00:00.000Z", "2 Lake Rd", 1975)(r)
        })
        await("house.row.Main house")
        await("house.row.Cabin")
        await("house.row.detail", unmerged = true)
        assertFalse(exists("house.first"))
        rule.onNodeWithTag("house.new").performClick()
        await("house.form")
        type("house.form.name", "Flat")
        rule.waitUntil(15_000) { saveEnabled() }
        rule.onNodeWithTag("house.form.save").performClick()
        await("house.row.Flat")
        assertTrue(vm.state.value.houses.map { it.name }.containsAll(listOf("Main house", "Cabin", "Flat")))
    }

    @Test
    fun `MAINT-01 opening a house edits it in place`() {
        show(seed = seedHouse("h1", "Main house", "2026-01-01T00:00:00.000Z"))
        await("house.row.Main house")
        rule.onNodeWithTag("house.row.Main house").performClick()
        await("house.form")
        rule.onNodeWithTag("house.form.name", useUnmergedTree = true).performTextReplacement("Main house 2")
        rule.waitUntil(15_000) { saveEnabled() }
        rule.onNodeWithTag("house.form.save").performClick()
        await("house.row.Main house 2")
        assertEquals("h1", runBlocking { registry.outboxForTesting().single { it.tableName == "house" }.rowId })
    }

    @Test
    fun `MAINT-01 offline the screen still works and says changes will sync`() {
        show(online = false)
        await("house.first")
        assertFalse(vm.state.value.online)
        rule.onNodeWithText("You're offline. Changes will sync when you reconnect.").assertExists()
    }
}

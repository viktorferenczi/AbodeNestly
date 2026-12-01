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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * DESIGN D1 search (PANT-06): typing, the filtered-empty copy, Clear, the hidden field and the chips combined with the text
 * (TESTING §7). The overview is mounted as the Pantry tab mounts it, on a real Room file. The 150 ms wait is a gate the test
 * opens, so a row is never judged against a real clock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class PantryFilterComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-29T08:00:00Z")
    private val today = LocalDate.of(2026, 11, 29)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The search debounce: closed until a test opens it. */
    private val gate = CompletableDeferred<Unit>()

    /** What the tab would save for the next launch. */
    private val saved = CopyOnWriteArrayList<String>()
    private lateinit var vm: PantryViewModel
    private lateinit var savedLocale: Locale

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

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun awaitGone(tag: String) = rule.waitUntil(15_000) { !exists(tag) }

    /** What the field holds, read from its editable text. */
    private fun fieldText(): String =
        rule.onNodeWithTag("pantry.search").fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun show(stored: String = "", storedSearch: String = "", seed: () -> Unit = {}) {
        runBlocking { registry.open(household) }
        seedDefaults(registry, hid)
        seed()
        vm = PantryViewModel(
            household, registry, kick = { }, isOnline = MutableStateFlow(true),
            now = { now }, delayer = { CompletableDeferred<Unit>().await() }, today = { today }, searchDelayer = { gate.await() }, scope = scope,
        )
        rule.setContent {
            AbodeTheme {
                var selection by rememberSaveable { mutableStateOf(stored) }
                PantryOverviewHost(
                    vm, stored = selection, onSelect = { selection = it }, onOpenSettings = { },
                    storedSearch = storedSearch, onSearchChange = { saved += it },
                ) { sheet, places, day, onSave, onDelete, onClose, shopping, _ ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { PantryItemSheetContent(sheet, places, day, onSave, onDelete, onClose, shopping) }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun threeItems() {
        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        seedItem(registry, hid, "p2", "Oat milk", locationId = "l2")
        seedItem(registry, hid, "p3", "Rice", locationId = "l3")
    }

    private fun type(text: String) {
        await("pantry.search")
        rule.onNodeWithTag("pantry.search").performTextInput(text)
    }

    @Test
    fun `PANT-06 AC1 typing keeps every row until the debounce, then only the matching rows and their groups remain`() {
        show(seed = ::threeItems)
        await("pantry.item.p3")

        type("MILK")
        rule.waitForIdle()
        // The text is in the field, but the filter has not run.
        assertEquals("MILK", fieldText())
        assertTrue(exists("pantry.item.p3"))

        gate.complete(Unit)
        awaitGone("pantry.item.p3")
        assertTrue(exists("pantry.item.p1"))
        assertTrue(exists("pantry.item.p2"))
        // Under All a place with no match leaves out its heading.
        assertTrue(exists("pantry.group.l1"))
        assertTrue(exists("pantry.group.l2"))
        assertFalse(exists("pantry.group.l3"))
    }

    @Test
    fun `PANT-06 AC2 a place chip and the text combine, and All brings the matching rows from the other places back`() {
        show(stored = "l1", seed = ::threeItems)
        await("pantry.item.p1")
        assertFalse(exists("pantry.item.p2"))

        gate.complete(Unit)
        type("oat")
        // Oat milk matches the text but sits in the Freezer, so under the Fridge chip nothing is left.
        await("pantry.filtered-empty")
        rule.onNodeWithTag("pantry.filtered-empty").assertTextEquals("No items match \"oat\"")
        assertFalse(exists("pantry.item.p2"))

        rule.onNodeWithTag("pantry.chip.all").performClick()
        await("pantry.item.p2")
        // Milk is in the Fridge but does not match the text.
        assertFalse(exists("pantry.item.p1"))
        assertFalse(exists("pantry.item.p3"))
    }

    @Test
    fun `PANT-06 AC3 a search with no match says No items match the query and offers another name or place`() {
        show(seed = ::threeItems)
        gate.complete(Unit)
        type("  zzz ")

        await("pantry.filtered-empty")
        rule.onNodeWithTag("pantry.filtered-empty").assertTextEquals("No items match \"zzz\"")
        rule.onNodeWithTag("pantry.filtered-empty.hint").assertTextEquals("Try another name or place.")
        assertFalse(exists("pantry.list"))
        assertFalse(exists("pantry.empty"))
        // The field stays, so the text can be changed.
        assertTrue(exists("pantry.search"))
    }

    @Test
    fun `PANT-06 AC3 an empty place with no search keeps Nothing in the place yet, and a search there says no match`() {
        show(stored = "l3") {
            seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        }
        await("pantry.filtered-empty")
        rule.onNodeWithTag("pantry.filtered-empty").assertTextEquals("Nothing in Pantry yet")
        assertFalse(exists("pantry.filtered-empty.hint"))

        gate.complete(Unit)
        type("milk")
        rule.waitUntil(15_000) { vm.state.value.query == "milk" }
        // Milk is in the Fridge, so in the Pantry the search finds nothing, and says so.
        rule.waitUntil(15_000) { exists("pantry.filtered-empty.hint") }
        rule.onNodeWithTag("pantry.filtered-empty").assertTextEquals("No items match \"milk\"")
    }

    @Test
    fun `PANT-06 Clear empties the field and brings every row back at once`() {
        show(seed = ::threeItems)
        await("pantry.search")
        assertFalse(exists("pantry.search.clear"))

        gate.complete(Unit)
        type("milk")
        awaitGone("pantry.item.p3")
        await("pantry.search.clear")
        rule.onNodeWithTag("pantry.search.clear").assertHeightIsAtLeast(48.dp)

        rule.onNodeWithTag("pantry.search.clear").performClick()
        await("pantry.item.p3")
        assertEquals("", fieldText())
        awaitGone("pantry.search.clear")
        assertEquals("", saved.last())
    }

    @Test
    fun `PANT-06 the field is hidden with no items, and at least 48 dp tall when there are items`() {
        show()
        await("pantry.empty")
        assertFalse(exists("pantry.search"))

        seedItem(registry, hid, "p1", "Milk", locationId = "l1")
        await("pantry.search")
        rule.onNodeWithTag("pantry.search").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `PANT-06 the saved text comes back into the field and filters, and each edit is handed to be saved`() {
        gate.complete(Unit)
        show(storedSearch = "rice", seed = ::threeItems)
        await("pantry.search")
        rule.waitUntil(15_000) { fieldText() == "rice" }
        awaitGone("pantry.item.p1")
        assertTrue(exists("pantry.item.p3"))

        rule.onNodeWithTag("pantry.search").performTextInput("s")
        rule.waitUntil(15_000) { saved.isNotEmpty() }
        // The caret may sit at either end of the restored text; either way the edit is what gets saved.
        assertEquals(5, saved.last().length)
        assertTrue(saved.last().contains("rice"))
    }
}

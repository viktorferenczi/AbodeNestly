package com.abodenestly.pantry

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
 * DESIGN D3 (`empty`, `populated`, the Used and Discard actions, the way in from D1 and the way back) for PANT-05
 * (TESTING §7), on a real Room file. The two screens are mounted as the Pantry tab mounts them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class EatSoonComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-28T08:00:00Z")
    private val today = LocalDate.of(2026, 11, 28)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The undo window: stays open until a test completes it, so no test waits in real time. */
    private val window = CompletableDeferred<Unit>()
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

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    // Generous: the first read, a write and the Room invalidation all cross threads on a slow CI machine.
    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun awaitGone(tag: String) = rule.waitUntil(15_000) { !exists(tag) }

    private fun top(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y

    /** D1 and D3 with the tab's navigation: the Eat soon button opens D3 and its Back returns. */
    private fun show(isOnline: Boolean = true, startOpen: Boolean = true, seed: () -> Unit = {}) {
        runBlocking { registry.open(household) }
        seedDefaults(registry, hid)
        seed()
        val vm = PantryViewModel(
            household, registry, kick = { }, isOnline = MutableStateFlow(isOnline),
            now = { now }, delayer = { window.await() }, today = { today }, scope = scope,
        )
        rule.setContent {
            AbodeTheme {
                var open by remember { mutableStateOf(startOpen) }
                if (open) {
                    EatSoonScreen(vm, onBack = { open = false })
                } else {
                    PantryOverviewHost(vm, stored = "", onSelect = { }, onOpenSettings = { }, onOpenEatSoon = { open = true }) { _, _, _, _, _, _, _, _ -> }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun milkTomorrow() = seedItem(registry, hid, "p1", "Milk", locationId = "l1", unit = "l", quantity = 2.0, expiresAt = "2026-11-29")

    @Test
    fun `PANT-05 AC1 an item expiring tomorrow shows under the Tomorrow heading with its caption and quantity`() {
        show(seed = {
            milkTomorrow()
            seedItem(registry, hid, "p2", "Ham", locationId = "l1", expiresAt = "2026-11-20")
            seedItem(registry, hid, "p3", "Rice", locationId = "l1", expiresAt = "2026-12-03")
            seedItem(registry, hid, "p4", "Salt", locationId = "l1")
        })
        await("eatsoon.row.p1")
        assertTrue(exists("eatsoon.group.Tomorrow"))
        assertTrue(exists("eatsoon.group.Today"))
        assertTrue(exists("eatsoon.group.Week"))
        assertTrue(top("eatsoon.group.Today") < top("eatsoon.row.p2"))
        assertTrue(top("eatsoon.row.p2") < top("eatsoon.group.Tomorrow"))
        assertTrue(top("eatsoon.group.Tomorrow") < top("eatsoon.row.p1"))
        assertTrue(top("eatsoon.row.p1") < top("eatsoon.group.Week"))
        assertTrue(top("eatsoon.group.Week") < top("eatsoon.row.p3"))
        rule.onNodeWithTag("eatsoon.group.Tomorrow").assertTextEquals("Tomorrow")
        rule.onNodeWithTag("eatsoon.row.p1.expiry", useUnmergedTree = true).assertTextEquals("Expires 29 Nov · soon")
        rule.onNodeWithTag("eatsoon.row.p1.quantity", useUnmergedTree = true).assertTextEquals("2 l")
        rule.onNodeWithTag("eatsoon.row.p2.expiry", useUnmergedTree = true).assertTextEquals("Expired 20 Nov")
        // Not listed: no expiry. Rows are not tappable (D2 belongs to D1).
        assertFalse(exists("eatsoon.row.p4"))
        assertFalse(exists("eatsoon.empty"))
        rule.onNodeWithTag("eatsoon.title").assertTextEquals("Eat soon")
    }

    @Test
    fun `PANT-05 AC5 nothing expiring this week shows Nothing expiring this week`() {
        show(seed = { seedItem(registry, hid, "p1", "Rice", locationId = "l1", expiresAt = "2026-12-06") })
        await("eatsoon.empty")
        assertFalse(exists("eatsoon.row.p1"))
        assertFalse(exists("eatsoon.list"))
        assertTrue(rule.onAllNodes(hasText("Nothing expiring this week")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `PANT-05 AC3 tapping Used Milk hides the row and shows the Used Milk toast, and nothing is written yet`() {
        show(seed = { milkTomorrow() })
        await("eatsoon.row.p1")
        rule.onNodeWithTag("eatsoon.row.p1.used").assertHeightIsAtLeast(48.dp)
        assertTrue(rule.onAllNodes(hasContentDescription("Used Milk")).fetchSemanticsNodes().isNotEmpty())

        rule.onNodeWithTag("eatsoon.row.p1.used").performClick()

        awaitGone("eatsoon.row.p1")
        await("undo-toast")
        assertTrue(rule.onAllNodes(hasText("Used Milk")).fetchSemanticsNodes().isNotEmpty())
        assertEquals(0, itemOutbox().size)
        await("eatsoon.empty")
    }

    @Test
    fun `PANT-05 AC4 tapping Discard Milk hides the row and shows the Discarded Milk toast, and Undo brings it back`() {
        show(seed = { milkTomorrow() })
        await("eatsoon.row.p1")
        rule.onNodeWithTag("eatsoon.row.p1.discard").assertHeightIsAtLeast(48.dp)
        assertTrue(rule.onAllNodes(hasContentDescription("Discard Milk")).fetchSemanticsNodes().isNotEmpty())

        rule.onNodeWithTag("eatsoon.row.p1.discard").performClick()

        awaitGone("eatsoon.row.p1")
        await("undo-toast")
        assertTrue(rule.onAllNodes(hasText("Discarded Milk")).fetchSemanticsNodes().isNotEmpty())

        rule.onNodeWithTag("undo-toast.undo").performClick()
        await("eatsoon.row.p1")
        assertEquals(0, itemOutbox().size)
    }

    @Test
    fun `PANT-05 the row offers Used and Discard as TalkBack custom actions`() {
        show(seed = { milkTomorrow() })
        await("eatsoon.row.p1")
        val actions = rule.onNodeWithTag("eatsoon.row.p1").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Used", "Discard"), actions.map { it.label })
    }

    @Test
    fun `PANT-05 offline shows the banner and the groups still render`() {
        show(isOnline = false, seed = { milkTomorrow() })
        await("eatsoon.row.p1")
        assertTrue(exists("offline-banner"))
    }

    @Test
    fun `PANT-05 the Eat soon button on D1 opens D3 and Back returns to D1`() {
        show(startOpen = false, seed = { milkTomorrow() })
        await("pantry.eatsoon")
        rule.onNodeWithTag("pantry.eatsoon").assertHeightIsAtLeast(48.dp)

        rule.onNodeWithTag("pantry.eatsoon").performClick()
        await("eatsoon.screen")
        await("eatsoon.row.p1")
        assertFalse(exists("pantry.screen"))

        rule.onNodeWithTag("eatsoon.back").performClick()
        await("pantry.screen")
        assertFalse(exists("eatsoon.screen"))
    }
}

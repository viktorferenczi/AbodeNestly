package com.abodenestly.shopping

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ListItemEntity
import com.abodenestly.sync.ListItemRecord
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

/** SHOP-16: the "from pantry" badge and the "Restock pantry?" prompt, on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class PantryBadgeComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = CompletableDeferred<Unit>()
    private val restocked = mutableListOf<String>()
    private lateinit var vm: ListDetailViewModel

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun seedItem(id: String, name: String, source: String) = runBlocking {
        registry.withSearchDao {
            it.upsertListItem(
                ListItemEntity(id, hid, "l1", name, nameKey = name.lowercase(), checked = false, createdAt = "2026-11-01T00:00:00.00${id.last()}Z", source = source),
            )
        }
    }

    private fun show(pantryOn: Boolean = true, online: Boolean = true) {
        runBlocking {
            registry.open(household)
            createList(registry, household, "Groceries", null, now, "l1")
        }
        seedItem("i1", "Eggs", "pantry")
        seedItem("i2", "Bread", "manual")
        vm = ListDetailViewModel(
            household, "l1", uuid(7), registry, kick = { }, isOnline = MutableStateFlow(online),
            delayer = { gate.await() }, now = { now }, newId = { "n1" }, scope = scope, onRestock = { restocked += it.name },
        )
        vm.setPantryOn(pantryOn)
        rule.setContent { AbodeTheme { ListDetailScreenHost(vm, onBack = {}) { _, _, _, _, _, _, _ -> } } }
        rule.waitForIdle()
    }

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String, unmerged: Boolean = false) = rule.waitUntil(15_000) { exists(tag, unmerged) }

    private fun outbox() = runBlocking { registry.outboxForTesting() }

    @Test
    fun `AC1 only the pantry-sourced row has the badge`() {
        show()
        await("list.row.Eggs.pantry", unmerged = true)
        assertFalse(exists("list.row.Bread.pantry", unmerged = true))
    }

    @Test
    fun `AC5 the badge shows offline, from the local row`() {
        show(online = false)
        await("list.row.Eggs.pantry", unmerged = true)
    }

    @Test
    fun `AC2 checking off asks, Yes hands the item over once and the row is still ticked`() {
        show()
        await("list.row.Eggs.check")
        rule.onNodeWithTag("list.row.Eggs.check").performClick()
        await("restock.dialog")
        rule.onNodeWithTag("restock.yes").assertIsDisplayed()
        rule.onNodeWithTag("restock.no").assertIsDisplayed()
        rule.onNodeWithTag("restock.yes").performClick()
        rule.waitUntil(15_000) { !exists("restock.dialog") }
        assertEquals(listOf("Eggs"), restocked)
        assertTrue("Eggs" in vm.state.value.pendingCheckIds.mapNotNull { id -> vm.state.value.detail.items.firstOrNull { it.id == id }?.name })
    }

    @Test
    fun `AC3 No dismisses the prompt and writes no pantry movement`() {
        show()
        await("list.row.Eggs.check")
        rule.onNodeWithTag("list.row.Eggs.check").performClick()
        await("restock.dialog")
        rule.onNodeWithTag("restock.no").performClick()
        rule.waitUntil(15_000) { !exists("restock.dialog") }
        assertTrue(restocked.isEmpty())
        assertFalse(outbox().any { it.tableName == "pantry_movement" })
    }

    @Test
    fun `AC4 pantry off shows no badge and no prompt`() {
        show(pantryOn = false)
        await("list.row.Eggs.check")
        assertFalse(exists("list.row.Eggs.pantry", unmerged = true))
        rule.onNodeWithTag("list.row.Eggs.check").performClick()
        rule.waitForIdle()
        assertFalse(exists("restock.dialog"))
        assertNull(vm.state.value.restock)
    }

    @Test
    fun `the rules read the source of the row`() {
        fun row(source: String?) = ListItemRecord("i", "l", "Eggs", null, false, null, null, source = source)
        assertEquals("from pantry", PantryBadge.badge(row("pantry"), pantryOn = true))
        assertNull(PantryBadge.badge(row("pantry"), pantryOn = false))
        assertNull(PantryBadge.badge(row("manual"), pantryOn = true))
        assertNull(PantryBadge.badge(row(null), pantryOn = true))
    }
}

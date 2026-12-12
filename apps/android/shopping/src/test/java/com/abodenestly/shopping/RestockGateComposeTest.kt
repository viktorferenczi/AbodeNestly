package com.abodenestly.shopping

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ListItemEntity
import com.abodenestly.ui.AbodeTheme
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** X2 on the screen (DESIGN C2): the dialog follows a tap on the check box only for a pantry line while the pantry is on; populated and offline. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class RestockGateComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = CompletableDeferred<Unit>()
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

    private fun show(pantryOn: Boolean, online: Boolean = true) {
        runBlocking {
            registry.open(household)
            createList(registry, household, "Groceries", null, now, "l1")
        }
        seedItem("i1", "Eggs", "pantry")
        seedItem("i2", "Bread", "manual")
        vm = ListDetailViewModel(
            household, "l1", uuid(7), registry, kick = { }, isOnline = MutableStateFlow(online),
            delayer = { gate.await() }, now = { now }, newId = { "n1" }, scope = scope,
        )
        vm.setPantryOn(pantryOn)
        rule.setContent { AbodeTheme { ListDetailScreenHost(vm, onBack = {}) { _, _, _, _, _, _, _ -> } } }
        rule.waitForIdle()
    }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun tapCheck(name: String) {
        rule.waitUntil(15_000) { exists("list.row.$name.check") }
        rule.onNodeWithTag("list.row.$name.check").performClick()
        rule.waitForIdle()
    }

    @Test
    fun `X2 populated, AC1 both modules on, checking the pantry line asks`() {
        show(pantryOn = true)
        tapCheck("Eggs")
        rule.waitUntil(15_000) { exists("restock.dialog") }
        assertNotNull(vm.state.value.restock)
    }

    @Test
    fun `X2 AC2 pantry off, checking the pantry line shows no prompt`() {
        show(pantryOn = false)
        tapCheck("Eggs")
        assertFalse(exists("restock.dialog"))
        assertNull(vm.state.value.restock)
    }

    @Test
    fun `X2 AC4 a manual line with both modules on shows no prompt`() {
        show(pantryOn = true)
        tapCheck("Bread")
        assertFalse(exists("restock.dialog"))
        assertNull(vm.state.value.restock)
    }

    @Test
    fun `X2 offline state, the prompt is still asked from the local row`() {
        show(pantryOn = true, online = false)
        tapCheck("Eggs")
        rule.waitUntil(15_000) { exists("restock.dialog") }
    }
}

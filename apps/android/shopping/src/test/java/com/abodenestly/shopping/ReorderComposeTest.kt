package com.abodenestly.shopping

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.queuedOrders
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

/** SHOP-07 DESIGN C2 `reordering`: AC1 a long-press shows the handles; a Move button is a drop (AC2); AC4 offline keeps both writes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class ReorderComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val store = uuid(5).toString()
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun exists(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun awaitGone(tag: String) = rule.waitUntil(15_000) { !exists(tag) }

    private fun show(api: FakeApiService = FakeApiService(), online: Boolean = true) {
        runBlocking { seedReorder(registry, household, store, now = now) }
        val vm = ListDetailViewModel(household, "l1", uuid(7), registry, kick = { }, isOnline = MutableStateFlow(online), now = { now }, scope = scope, api = api)
        rule.setContent { AbodeTheme { ListDetailScreenHost(vm, onBack = {}) { _, _, _, _, _, _, _ -> } } }
        rule.waitForIdle()
        await("list.row.Milk")
    }

    private fun startReordering() {
        rule.onNodeWithTag("list.row.Milk").performTouchInput { longClick() }
        await("list.reorder.bar")
    }

    @Test
    fun `AC1 a long-press shows the drag handles and Done hides them`() {
        show()
        assertFalse(exists("list.row.Milk.handle"))
        startReordering()
        rule.onNodeWithTag("list.reorder.bar").assertIsDisplayed()
        listOf("Milk", "Eggs", "Bread").forEach { rule.onNodeWithTag("list.row.$it.handle").assertIsDisplayed() }
        // The ends cannot move off the list.
        rule.onNodeWithTag("list.row.Milk.up").assertIsNotEnabled()
        rule.onNodeWithTag("list.row.Bread.down").assertIsNotEnabled()
        rule.onNodeWithTag("list.reorder.done").performClick()
        awaitGone("list.reorder.bar")
        assertFalse(exists("list.row.Milk.handle"))
        await("list.row.Milk.check")
    }

    @Test
    fun `AC2 Move up drops the row one place higher and stores manual_position`() {
        show()
        startReordering()
        rule.onNodeWithTag("list.row.Bread.up").performClick()
        // Bread is now second: Milk, Bread, Eggs (no row had a position yet, so all three are written).
        rule.waitUntil(15_000) { runBlocking { registry.outboxForTesting().count { it.tableName == "list_item" } } == 3 }
        rule.waitUntil(15_000) { exists("list.row.Eggs.down") && runBlocking { registry.queuedOrders(household).size } == 1 }
        assertEquals("bread", runBlocking { registry.queuedOrders(household).single().nameKey })
        assertEquals(1.0, runBlocking { registry.queuedOrders(household).single().meanPosition }, 0.0)
        rule.onNodeWithTag("list.row.Eggs.down").assertIsNotEnabled()
    }

    @Test
    fun `AC4 offline a drop still stores both writes and the screen says nothing is wrong`() {
        val api = FakeApiService().apply { storeItemOrderResult = ApiResult.Failure(ApiFailure.Network) }
        show(api, online = false)
        startReordering()
        rule.onNodeWithTag("list.row.Milk.down").performClick()
        rule.waitUntil(15_000) { runBlocking { registry.queuedOrders(household).size } == 1 }
        assertEquals(3, runBlocking { registry.outboxForTesting().count { it.tableName == "list_item" } })
        assertFalse(exists("list.error"))
        rule.onNodeWithText("Done").assertIsDisplayed()
    }
}

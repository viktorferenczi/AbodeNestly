package com.abodenestly.shopping

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.StoreEntity
import com.abodenestly.sync.StoreItemOrderEntity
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
import java.util.concurrent.atomic.AtomicInteger

/** SHOP-06 C5 component tests: states, Move up and down, and Reset learning with its confirmation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AisleOrderComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val store = uuid(5).toString()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val backs = AtomicInteger()

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun exists(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun awaitGone(tag: String) = rule.waitUntil(15_000) { !exists(tag) }

    private fun show(api: FakeApiService = FakeApiService(), online: Boolean = true, positions: List<Pair<String, Double>> = emptyList()) {
        runBlocking {
            registry.open(household)
            registry.withSearchDao { dao ->
                dao.upsertStore(StoreEntity(store, hid, "Test Market"))
                positions.forEach { (key, p) -> dao.upsertStoreItemOrder(StoreItemOrderEntity(store, key, hid, p, 2)) }
            }
        }
        val vm = StoreDetailViewModel(household, store, registry, api, MutableStateFlow(online), scope = scope)
        rule.setContent { AbodeTheme { StoreDetailScreen(vm, "Test Market", onBack = { backs.incrementAndGet() }) } }
        rule.waitForIdle()
    }

    @Test
    fun `SHOP-06 nothing learned shows the empty state without a usable reset`() {
        show()
        await("storeDetail.empty")
        rule.onNodeWithText("Nothing learned yet").assertIsDisplayed()
        rule.onNodeWithTag("storeDetail.title").assertIsDisplayed()
        rule.onNodeWithTag("storeDetail.reset").assertIsNotEnabled()
        assertFalse(exists("storeDetail.list"))
    }

    @Test
    fun `SHOP-06 AC4 learned stops show first stop first and the end rows cannot move off the list`() {
        show(positions = listOf("milk" to 5.0, "eggs" to 1.0))
        await("storeDetail.row.eggs")
        rule.onNodeWithTag("storeDetail.row.eggs.up").assertIsNotEnabled()
        rule.onNodeWithTag("storeDetail.row.milk.down").assertIsNotEnabled()
        rule.onNodeWithTag("storeDetail.row.eggs.down").performClick()
        rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag("storeDetail.row.eggs.up").and(androidx.compose.ui.test.isEnabled())).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `SHOP-06 Move down writes to the server and the row moves`() {
        val api = FakeApiService()
        show(api, positions = listOf("eggs" to 0.0, "milk" to 1.0, "bread" to 2.0))
        await("storeDetail.row.eggs")
        rule.onNodeWithTag("storeDetail.row.eggs.down").performClick()
        rule.waitUntil(15_000) { api.calls.filterIsInstance<FakeApiService.Call.UpsertStoreItemOrder>().size == 1 }
        val call = api.calls.filterIsInstance<FakeApiService.Call.UpsertStoreItemOrder>().single()
        assertEquals("eggs", call.nameKey)
        assertEquals(1.5, call.meanPosition, 0.0)
        // Eggs is now second: Milk, which was second, can no longer move up.
        rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag("storeDetail.row.milk.up").and(androidx.compose.ui.test.isNotEnabled())).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `SHOP-06 offline the screen says so and a refused move shows the offline message`() {
        val api = FakeApiService().apply { storeItemOrderResult = ApiResult.Failure(ApiFailure.Network) }
        show(api, online = false, positions = listOf("eggs" to 0.0, "milk" to 1.0))
        await("storeDetail.offline")
        rule.onNodeWithTag("storeDetail.row.eggs.down").performClick()
        await("storeDetail.error")
        rule.onNodeWithTag("storeDetail.error").assertIsDisplayed()
        rule.onNodeWithText(ORDER_OFFLINE).assertIsDisplayed()
    }

    @Test
    fun `SHOP-06 AC5 Reset learning asks first, Cancel deletes nothing, Reset deletes and shows no-data`() {
        val api = FakeApiService()
        show(api, positions = listOf("eggs" to 0.0, "milk" to 1.0))
        await("storeDetail.row.eggs")
        rule.onNodeWithTag("storeDetail.reset").performClick()
        await("storeDetail.reset.dialog")
        rule.onNodeWithText("Forget the learned order of Test Market?").assertIsDisplayed()
        rule.onNodeWithTag("storeDetail.reset.cancel").performClick()
        awaitGone("storeDetail.reset.dialog")
        assertEquals(0, api.calls.filterIsInstance<FakeApiService.Call.DeleteStoreItemOrders>().size)

        rule.onNodeWithTag("storeDetail.reset").performClick()
        await("storeDetail.reset.confirm")
        rule.onNodeWithTag("storeDetail.reset.confirm").performClick()
        await("storeDetail.empty")
        assertEquals(1, api.calls.filterIsInstance<FakeApiService.Call.DeleteStoreItemOrders>().size)
    }

    @Test
    fun `SHOP-06 Back goes back`() {
        show()
        await("storeDetail.back")
        rule.onNodeWithTag("storeDetail.back").performClick()
        assertEquals(1, backs.get())
    }
}

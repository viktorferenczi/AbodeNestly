package com.abodenestly.maintenance

import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.abodenestly.sync.AssetEntity
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate

/** MAINT-02: the E8 and E11 screens on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class AssetsComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var nextId = 0
    private lateinit var vm: AssetsViewModel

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
        vm = AssetsViewModel(household, registry, kick = { }, isOnline = MutableStateFlow(online), now = { now }, newId = { "n${nextId++}" }, scope = scope)
        rule.setContent { AbodeTheme { AssetsScreen(vm, onBack = {}, today = { LocalDate.parse("2026-12-01") }) } }
        rule.waitForIdle()
    }

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String, unmerged: Boolean = false) = rule.waitUntil(15_000) { exists(tag, unmerged) }

    private fun saveEnabled() = runCatching { rule.onNodeWithTag("assets.form.save").assertIsEnabled() }.isSuccess

    private fun type(tag: String, text: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).performTextInput(text)

    @Test
    fun `MAINT-02 AC1 no asset yet shows the empty prompt and a form with Save off until there is a name`() {
        show()
        await("assets.first")
        await("assets.empty")
        rule.onNodeWithTag("assets.form.save").assertIsNotEnabled()
        type("assets.form.name", "Boiler")
        rule.waitUntil(15_000) { saveEnabled() }
    }

    @Test
    fun `MAINT-02 AC2 the saved fields are shown in the list under their room`() {
        show()
        await("assets.first")
        type("assets.form.name", "Boiler")
        type("assets.form.kind", "boiler")
        type("assets.form.brand", "Vaillant")
        type("assets.form.room", "Utility")
        type("assets.form.price", "1200.50")
        rule.waitUntil(15_000) { saveEnabled() }
        rule.onNodeWithTag("assets.form.save").performClick()
        await("assets.row.Boiler")
        rule.waitUntil(15_000) { vm.state.value.assets.size == 1 }
        val asset = vm.state.value.assets.single()
        assertEquals(listOf("Boiler", "boiler", "Vaillant", "Utility", "1200.5"), listOf(asset.name, asset.kind, asset.brand, asset.room, asset.purchasePrice))
        assertEquals(1, runBlocking { registry.outboxForTesting().count { it.tableName == "asset" } })
    }

    @Test
    fun `MAINT-02 AC3 a warranty ending within 30 days is flagged expiring`() {
        show(seed = { r ->
            r.withSearchDao {
                it.upsertAsset(AssetEntity("a1", hid, "Boiler", room = "Utility", warrantyUntil = "2026-12-20"))
                it.upsertAsset(AssetEntity("a2", hid, "Fridge", room = "Kitchen", warrantyUntil = "2028-01-01"))
            }
        })
        await("assets.list")
        await("assets.row.warranty.Expiring", unmerged = true)
        await("assets.row.warranty.Active", unmerged = true)
        rule.onNodeWithTag("assets.row.warranty.Expiring", useUnmergedTree = true).assertTextEquals("Warranty ends 2026-12-20")
    }

    @Test
    fun `MAINT-02 a bad price shows an inline message and keeps Save off`() {
        show()
        await("assets.first")
        type("assets.form.name", "Boiler")
        type("assets.form.price", "12x")
        await("assets.form.problem", unmerged = true)
        rule.onNodeWithTag("assets.form.save").assertIsNotEnabled()
    }

    @Test
    fun `MAINT-02 offline the screen still works and says changes will sync`() {
        show(online = false)
        await("assets.first")
        rule.onNodeWithText("You're offline. Changes will sync when you reconnect.").assertExists()
    }
}

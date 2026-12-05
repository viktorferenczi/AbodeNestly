package com.abodenestly.pantry

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.UnitConversionEntity
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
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
 * DESIGN D4 (Unit conversions: `defaults-only`, `custom`, the sheet) and D2 (the converted figure) for PANT-13 (TESTING §7), on a real
 * Room file. The screens are mounted as the Pantry tab mounts them, except the sheets, whose bodies are mounted inline: Robolectric
 * never drives the popup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class UnitsComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val api = FakeApiService()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val locale = Locale.getDefault()

    @Before
    fun pinLocale() = Locale.setDefault(Locale.US)

    @After
    fun tearDown() = runBlocking {
        Locale.setDefault(locale)
        scope.cancel()
        registry.close()
    }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    // Generous: the first read, a write and the Room invalidation all cross threads on a slow CI machine.
    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun awaitGone(tag: String) = rule.waitUntil(15_000) { !exists(tag) }

    private fun tap(tag: String) {
        await(tag)
        rule.onNodeWithTag(tag).performScrollTo()
        rule.onNodeWithTag(tag).performClick()
    }

    private fun seedUnit(from: String, to: String, factor: Double) = runBlocking {
        registry.withSearchDao { it.upsertUnitConversion(UnitConversionEntity(hid, from, to, factor)) }
    }

    /** The tab's two screens with its navigation, but with the conversion sheet's and the item sheet's bodies inline. */
    private fun show(online: Boolean = true, seed: () -> Unit = {}) {
        runBlocking { registry.open(household) }
        seedDefaults(registry, hid)
        seed()
        val vm = PantryViewModel(
            household, registry, kick = { }, isOnline = MutableStateFlow(online),
            now = { Instant.parse("2026-12-05T08:00:00Z") }, newId = { "n1" }, delayer = { CompletableDeferred<Unit>().await() },
            today = { LocalDate.of(2026, 12, 5) }, scope = scope, api = api,
        )
        rule.setContent {
            AbodeTheme {
                var settings by remember { mutableStateOf(false) }
                if (settings) {
                    PantrySettingsHost(
                        vm, onBack = { settings = false },
                        unitSheet = { editing, isOnline, onSave, onClose ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { UnitSheetContent(editing, isOnline, onSave, onClose) }
                        },
                    ) { rows, editing, onSave, onClose ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { LocationSheetContent(rows, editing, onSave, onClose) }
                    }
                } else {
                    PantryOverviewHost(vm, stored = "", onSelect = { }, onOpenSettings = { settings = true }) { sheet, places, day, onSave, onDelete, onClose, shopping, categories ->
                        val pantry by vm.state.collectAsState()
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                            PantryItemSheetContent(sheet, places, day, onSave, onDelete, onClose, shopping, categories = categories, conversions = pantry.unitConversions)
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun openSettings() {
        await("pantry.settings")
        rule.onNodeWithTag("pantry.settings").performClick()
        await("pantrysettings.screen")
    }

    private fun scrollListToKey(key: String) {
        rule.onNodeWithTag("pantrysettings.list").performScrollToKey(key)
        rule.waitForIdle()
    }

    private fun type(tag: String, text: String) {
        await(tag)
        rule.onNodeWithTag(tag).performTextInput(text)
    }

    @Test
    fun `PANT-13 settings with no conversion shows the heading, the Add conversion button and the caption`() {
        show()
        openSettings()
        await("pantrysettings.list")
        scrollListToKey("units.heading")
        rule.onNodeWithTag("pantrysettings.units").assertTextEquals("Unit conversions")
        rule.onNodeWithTag("pantrysettings.newUnit").assertContentDescriptionEquals("Add conversion")
        rule.onNodeWithTag("pantrysettings.newUnit").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("pantrysettings.newUnit").assertWidthIsAtLeast(48.dp)
        scrollListToKey("units.caption")
        rule.onNodeWithTag("pantrysettings.unitsCaption").assertTextEquals("Add a conversion like 1 kg = 1000 g to see amounts in another unit.")
    }

    @Test
    fun `PANT-13 settings lists conversions by from-unit with no caption`() {
        show(seed = { seedUnit("oz", "g", 28.35); seedUnit("kg", "g", 1000.0) })
        openSettings()
        await("pantrysettings.unit.kg.g")
        scrollListToKey("unit.kg\u0000g")
        rule.onNodeWithTag("pantrysettings.unit.kg.g").assertTextEquals("1 kg = 1000 g")
        scrollListToKey("unit.oz\u0000g")
        rule.onNodeWithTag("pantrysettings.unit.oz.g").assertTextEquals("1 oz = 28.35 g")
        assertEquals(false, exists("pantrysettings.unitsCaption"))
    }

    @Test
    fun `PANT-13 the sheet saves a new conversion to the server and the list shows it`() {
        show()
        openSettings()
        tap("pantrysettings.newUnit")
        await("unitsheet")
        rule.onNodeWithTag("unitsheet.save").assertIsNotEnabled()
        type("unitsheet.from", "kg")
        type("unitsheet.factor", "1000")
        type("unitsheet.to", "g")
        rule.onNodeWithTag("unitsheet.save").assertIsEnabled()
        rule.onNodeWithTag("unitsheet.save").performClick()
        awaitGone("unitsheet")
        assertEquals(listOf<FakeApiService.Call>(FakeApiService.Call.UpsertUnitConversion(household, "kg", "g", 1000.0)), api.calls)
        await("pantrysettings.unit.kg.g")
    }

    @Test
    fun `PANT-13 the sheet refuses the same unit twice and a factor of zero`() {
        show()
        openSettings()
        tap("pantrysettings.newUnit")
        type("unitsheet.from", "kg")
        type("unitsheet.to", "KG")
        type("unitsheet.factor", "2")
        await("unitsheet.problem")
        rule.onNodeWithTag("unitsheet.problem").assertTextEquals("Choose two different units")
        rule.onNodeWithTag("unitsheet.save").assertIsNotEnabled()
        rule.onNodeWithTag("unitsheet.to").performTextInput("x")
        awaitGone("unitsheet.problem")
        rule.onNodeWithTag("unitsheet.factor").performTextReplacement("0")
        await("unitsheet.problem")
        rule.onNodeWithTag("unitsheet.problem").assertTextEquals("Enter a number above 0")
        rule.onNodeWithTag("unitsheet.save").assertIsNotEnabled()
    }

    @Test
    fun `PANT-13 offline the sheet says it needs a connection and Save stays off`() {
        show(online = false)
        openSettings()
        tap("pantrysettings.newUnit")
        await("unitsheet.offline")
        rule.onNodeWithTag("unitsheet.offline").assertTextEquals("Needs a connection to add a conversion")
        type("unitsheet.from", "kg")
        type("unitsheet.factor", "1000")
        type("unitsheet.to", "g")
        rule.onNodeWithTag("unitsheet.save").assertIsNotEnabled()
        assertEquals(emptyList<FakeApiService.Call>(), api.calls)
    }

    @Test
    fun `PANT-13 a rejected save keeps the sheet open with its message`() {
        api.upsertUnitConversionResult = ApiResult.Failure(ApiFailure.Network)
        show()
        openSettings()
        tap("pantrysettings.newUnit")
        type("unitsheet.from", "kg")
        type("unitsheet.factor", "1000")
        type("unitsheet.to", "g")
        rule.onNodeWithTag("unitsheet.save").performClick()
        await("unitsheet.error")
        rule.onNodeWithTag("unitsheet.error").assertTextEquals("Could not save the conversion. Try again.")
        assertEquals(true, exists("unitsheet"))
    }

    @Test
    fun `PANT-13 a row tap opens the sheet with the units fixed and only the factor to change`() {
        show(seed = { seedUnit("kg", "g", 1000.0) })
        openSettings()
        await("pantrysettings.unit.kg.g")
        scrollListToKey("unit.kg\u0000g")
        rule.onNodeWithTag("pantrysettings.unit.kg.g").performClick()
        await("unitsheet")
        rule.onNodeWithTag("unitsheet.save").assertIsEnabled()
        rule.onNodeWithTag("unitsheet.from").assertTextContains("kg")
        rule.onNodeWithTag("unitsheet.factor").assertTextContains("1000")
    }

    @Test
    fun `PANT-13 AC3 D2 shows the converted figure beside the quantity`() {
        show(seed = {
            seedItem(registry, hid, "p1", "Flour", locationId = "l3", unit = "g", quantity = 500.0)
            seedUnit("kg", "g", 1000.0)
        })
        await("pantry.item.p1")
        rule.onNodeWithTag("pantry.item.p1").performClick()
        await("itemsheet")
        await("itemsheet.converted.kg")
        rule.onNodeWithTag("itemsheet.quantity", useUnmergedTree = true).assertTextEquals("500 g")
        rule.onNodeWithTag("itemsheet.converted.kg").assertTextEquals("= 0.5 kg")
    }
}

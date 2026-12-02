package com.abodenestly.pantry

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.abodenestly.core.api.ProductLookupResult
import com.abodenestly.scanner.BarcodeStore
import com.abodenestly.scanner.ScannerSetup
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * DESIGN D1 "Scan barcode" and C7 for PANT-09 (TESTING §7): the overview mounted as the Pantry tab mounts it, with a scripted
 * camera and a scripted lookup. AC1 found, AC2 not found, AC3 offline, AC4 permission denied.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class PantryBarcodeComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-02T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val online = MutableStateFlow(true)
    private val ids = AtomicInteger()
    private val lookups = CopyOnWriteArrayList<String>()
    private val store = BarcodeStore.inMemory()
    private val images = FakeImages()
    private lateinit var vm: PantryViewModel
    private lateinit var device: FakeScannerDevice
    private var answer: suspend (String) -> ProductLookupResult = { ProductLookupResult.NotFound }

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun show(fake: FakeScannerDevice = FakeScannerDevice(), isOnline: Boolean = true, withScanner: Boolean = true, stored: String = "") {
        device = fake
        online.value = isOnline
        runBlocking {
            registry.open(household)
            seedDefaults(registry, hid)
        }
        vm = PantryViewModel(
            household, registry, kick = { }, isOnline = online,
            now = { now }, newId = { "n${ids.incrementAndGet()}" }, today = { LocalDate.of(2026, 12, 2) }, scope = scope,
        )
        val setup = ScannerSetup(lookup = { lookups += it; answer(it) }, store = store, images = images, device = { device })
        rule.setContent {
            AbodeTheme {
                var selection by rememberSaveable { mutableStateOf(stored) }
                PantryOverviewScreen(vm, stored = selection, onSelect = { selection = it }, onOpenSettings = { }, scanner = if (withScanner) setup else null)
            }
        }
        rule.waitForIdle()
    }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun awaitGone(tag: String) = rule.waitUntil(15_000) { !exists(tag) }

    private fun awaitCamera() = rule.waitUntil(15_000) { device.startCount > 0 }

    private fun items() = vm.state.value.items

    private fun openScanner() {
        await("pantry.scan")
        rule.onNodeWithTag("pantry.scan").performClick()
        await("barcode.screen")
    }

    @Test
    fun `PANT-09 without a scanner setup the overview has no scan button`() {
        show(withScanner = false)
        await("pantry.add")
        assertFalse(exists("pantry.scan"))
    }

    @Test
    fun `PANT-09 the scan button opens the scanner over the overview and the camera starts`() {
        show()
        await("pantry.scan")
        rule.onNodeWithTag("pantry.scan").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("pantry.scan").assertWidthIsAtLeast(48.dp)
        assertTrue(rule.onAllNodes(hasContentDescription("Scan barcode")).fetchSemanticsNodes().isNotEmpty())
        assertFalse(exists("barcode.screen"))
        rule.onNodeWithTag("pantry.scan").performClick()
        await("barcode.screen")
        awaitCamera()
        await("barcode.guide")
        rule.onNodeWithTag("barcode.guide").assertIsDisplayed()
        rule.onNodeWithTag("barcode.close").performClick()
        awaitGone("barcode.screen")
        assertEquals(emptyList<String>(), items().map { it.name })
    }

    @Test
    fun `PANT-09 AC1 found shows the product and Add creates the pantry item and closes the scanner`() {
        answer = { ProductLookupResult.Found(nutella()) }
        show()
        openScanner()
        awaitCamera()
        device.scan("3017620422003")
        await("barcode.found.name")
        rule.onNodeWithTag("barcode.found.name").assertTextEquals("Nutella")

        rule.onNodeWithTag("barcode.add").performClick()

        awaitGone("barcode.screen")
        rule.waitUntil(15_000) { items().map { it.name } == listOf("Nutella") }
        await("pantry.item.n1")
        assertEquals("l1", items().single().locationId)
    }

    @Test
    fun `PANT-09 AC1 with a place selected the item goes into that place`() {
        answer = { ProductLookupResult.Found(nutella()) }
        show(stored = "l2")
        openScanner()
        awaitCamera()
        device.scan("3017620422003")
        await("barcode.add")
        rule.onNodeWithTag("barcode.add").performClick()
        rule.waitUntil(15_000) { items().map { it.locationId } == listOf("l2") }
    }

    @Test
    fun `PANT-09 AC2 not found, a name can be typed and the pantry item is still added`() {
        show()
        openScanner()
        awaitCamera()
        device.scan("3017620422003")
        await("barcode.notfound.title")
        rule.onNodeWithTag("barcode.add").assertIsNotEnabled()

        rule.onNodeWithTag("barcode.name.field").performTextInput("Oat drink")
        rule.onNodeWithTag("barcode.add").assertIsEnabled()
        rule.onNodeWithTag("barcode.add").performClick()

        awaitGone("barcode.screen")
        rule.waitUntil(15_000) { items().map { it.name } == listOf("Oat drink") }
        assertEquals("Oat drink", store.cachedName("3017620422003"))
    }

    @Test
    fun `PANT-09 AC3 offline the item is added named after the code and the lookup is queued`() {
        show(isOnline = false)
        openScanner()
        awaitCamera()
        device.scan("3017620422003")
        await("barcode.queued")
        rule.onNodeWithTag("barcode.queued").assertTextContains("Added 3017620422003", substring = true)

        rule.waitUntil(15_000) { items().map { it.name } == listOf("3017620422003") }
        assertTrue(lookups.isEmpty())
        assertEquals(listOf("pantry_item"), store.pending().map { it.table })
    }

    @Test
    fun `PANT-09 AC4 permission denied, a code can still be entered and the lookup runs`() {
        answer = { ProductLookupResult.Found(nutella()) }
        show(FakeScannerDevice(granted = false, grantsOnRequest = false))
        openScanner()
        await("barcode.nocamera.title")
        rule.onNodeWithTag("barcode.nocamera.title").assertTextEquals("Camera access is off")
        assertFalse(exists("barcode.guide"))

        rule.onNodeWithTag("barcode.manual.field").performTextInput("3017620422003")
        rule.onNodeWithTag("barcode.manual.submit").performClick()

        await("barcode.found.name")
        rule.onNodeWithTag("barcode.found.name").assertTextEquals("Nutella")
        assertEquals(listOf("3017620422003"), lookups.toList())
    }
}

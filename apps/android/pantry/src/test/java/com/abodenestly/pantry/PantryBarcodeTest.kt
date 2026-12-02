package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.core.api.ProductLookupResult
import com.abodenestly.scanner.BarcodeLookupDrainer
import com.abodenestly.scanner.BarcodeScannerModel
import com.abodenestly.scanner.BarcodeStore
import com.abodenestly.scanner.DrainRequest
import com.abodenestly.scanner.PendingLookup
import com.abodenestly.scanner.ScannerPhase
import com.abodenestly.sync.DatabaseRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

/**
 * PANT-09: the C7 scanner adds a pantry item. The scanner logic is the shared one (`:scanner`); these tests drive it
 * through `PantryViewModel.makeScanner` on a real Room file, with a scripted camera.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryBarcodeTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-02T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val online = MutableStateFlow(true)
    private val ids = AtomicInteger()
    private val kicks = AtomicInteger()
    private val store = BarcodeStore.inMemory()
    private lateinit var vm: PantryViewModel

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun open(isOnline: Boolean = true) {
        online.value = isOnline
        runBlocking {
            registry.open(household)
            seedDefaults(registry, hid)
        }
        vm = PantryViewModel(
            household, registry, kick = { kicks.incrementAndGet() }, isOnline = online,
            now = { now }, newId = { "n${ids.incrementAndGet()}" }, today = { LocalDate.of(2026, 12, 2) }, scope = scope,
        )
        scope.launch { vm.state.collect { } }
        runBlocking { awaitUntil { vm.state.value.loaded && vm.state.value.rows.size == 3 } }
    }

    private fun scanner(selected: String? = null, lookup: suspend (String) -> ProductLookupResult = { ProductLookupResult.NotFound }): BarcodeScannerModel =
        vm.makeScanner({ selected }, FakeScannerDevice(), lookup, store, scope)

    private fun sentItems() = runBlocking {
        registry.outboxForTesting().filter { it.tableName == "pantry_item" }.map { Json.parseToJsonElement(it.data).jsonObject }
    }

    private fun names() = vm.state.value.items.map { it.name }

    @Test
    fun `PANT-09 AC1 a found product adds a pantry item with its name, its barcode, the first place and today`() = runBlocking<Unit> {
        open()
        val model = scanner(lookup = { ProductLookupResult.Found(nutella()) })

        model.handle("3017620422003")
        assertEquals(ScannerPhase.Found(nutella()), model.state.value.phase)
        assertTrue(model.addFound())

        awaitUntil { names() == listOf("Nutella") }
        val sent = sentItems().single()
        assertEquals("Nutella", sent["name"]!!.jsonPrimitive.content)
        assertEquals("3017620422003", sent["barcode"]!!.jsonPrimitive.content)
        assertEquals("l1", sent["location_id"]!!.jsonPrimitive.content)
        assertEquals("2026-12-02", sent["added_at"]!!.jsonPrimitive.content)
        assertEquals("true", sent["auto_add"]!!.jsonPrimitive.content)
        assertNull(sent["quantity"])
        assertEquals(1, kicks.get())
        assertEquals(0, store.pending().size)
    }

    @Test
    fun `PANT-09 the item goes into the place that is selected`() = runBlocking<Unit> {
        open()
        val model = scanner(selected = "l2", lookup = { ProductLookupResult.Found(nutella()) })

        model.handle("3017620422003")
        assertTrue(model.addFound())

        awaitUntil { vm.state.value.items.map { it.locationId } == listOf("l2") }
    }

    @Test
    fun `PANT-09 a selected place that no longer exists falls back to the first place, and the scanner reads the place when it adds`() = runBlocking<Unit> {
        open()
        var selected: String? = "gone"
        val model = vm.makeScanner({ selected }, FakeScannerDevice(), { ProductLookupResult.Found(nutella()) }, store, scope)

        model.handle("3017620422003")
        selected = "l3"
        assertTrue(model.addFound())
        awaitUntil { vm.state.value.items.map { it.locationId } == listOf("l3") }

        selected = "gone"
        model.scanAgain()
        model.handle("3017620422003")
        assertTrue(model.addFound())
        awaitUntil { vm.state.value.items.map { it.locationId }.sortedBy { it } == listOf("l1", "l3") }
    }

    @Test
    fun `PANT-09 AC2 not found adds the typed name with no barcode and remembers it for the code`() = runBlocking<Unit> {
        open()
        val model = scanner()

        model.handle("3017620422003")
        assertEquals(ScannerPhase.NotFound("3017620422003"), model.state.value.phase)
        model.setName("  Oat drink ")
        assertTrue(model.addNamed())

        awaitUntil { names() == listOf("Oat drink") }
        val sent = sentItems().single()
        assertEquals(JsonNull, sent["barcode"])
        assertEquals("Oat drink", store.cachedName("3017620422003"))
        assertEquals(0, store.pending().size)
    }

    @Test
    fun `PANT-09 AC3 offline the item is added with the code as its name and a pantry lookup is queued`() = runBlocking<Unit> {
        open(isOnline = false)
        val lookups = AtomicInteger()
        val model = scanner(lookup = { lookups.incrementAndGet(); ProductLookupResult.Found(nutella()) })

        model.setCode("3017620422003")
        model.submitCode()

        assertEquals(ScannerPhase.Queued("3017620422003"), model.state.value.phase)
        assertEquals(0, lookups.get())
        awaitUntil { names() == listOf("3017620422003") }
        assertEquals(JsonNull, sentItems().single()["barcode"])
        assertEquals(listOf(PendingLookup(hid, "n1", "3017620422003", "pantry_item")), store.pending())
    }

    @Test
    fun `PANT-09 a drain renames the pantry item and sets its barcode`() = runBlocking<Unit> {
        open(isOnline = false)
        val model = scanner()
        model.setCode("3017620422003")
        model.submitCode()
        awaitUntil { names() == listOf("3017620422003") }
        val renamed = AtomicInteger()

        BarcodeLookupDrainer().drain(DrainRequest(registry, household, { ProductLookupResult.Found(nutella()) }, { true }, store, onRenamed = { renamed.incrementAndGet() }))

        awaitUntil { names() == listOf("Nutella") }
        assertEquals(1, renamed.get())
        assertEquals(0, store.pending().size)
        val patch = sentItems().last()
        assertEquals("Nutella", patch["name"]!!.jsonPrimitive.content)
        assertEquals("3017620422003", patch["barcode"]!!.jsonPrimitive.content)
        assertNull(patch["name_key"])
    }

    @Test
    fun `PANT-09 a drain leaves a pantry item the person renamed in the meantime`() = runBlocking<Unit> {
        open(isOnline = false)
        val model = scanner()
        model.setCode("3017620422003")
        model.submitCode()
        awaitUntil { names() == listOf("3017620422003") }
        val before = vm.state.value.items.single()
        assertTrue(vm.saveItem(before, PantryItems.draftFor(before, null, LocalDate.of(2026, 12, 2)).copy(name = "Hazelnut spread")))
        awaitUntil { names() == listOf("Hazelnut spread") }

        BarcodeLookupDrainer().drain(DrainRequest(registry, household, { ProductLookupResult.Found(nutella()) }, { true }, store))

        assertEquals(listOf("Hazelnut spread"), names())
        assertEquals(0, store.pending().size)
    }

    @Test
    fun `PANT-09 a drain for the list tables only keeps the pantry entry queued`() = runBlocking<Unit> {
        open(isOnline = false)
        val model = scanner()
        model.setCode("3017620422003")
        model.submitCode()
        awaitUntil { names() == listOf("3017620422003") }

        BarcodeLookupDrainer().drain(DrainRequest(registry, household, { ProductLookupResult.Found(nutella()) }, { true }, store, tables = setOf("list_item")))

        assertEquals(listOf("3017620422003"), names())
        assertEquals(1, store.pending().size)
    }

    @Test
    fun `PANT-09 an entry queued before pantry scanning has no table and is read as a list item`() {
        val map = HashMap<String, String>()
        val old = BarcodeStore({ map[it] }, { k, v -> map[k] = v })
        map[BarcodeStore.LOOKUPS_KEY] = """[{"householdId":"h","itemId":"i","code":"3017620422003"}]"""

        val entry = old.pending().single()

        assertNull(entry.table)
        assertEquals("list_item", entry.tableOrDefault)
        // A list entry is written back as it was: no table key.
        old.appendPending(PendingLookup("h", "j", "3017620422004"))
        assertTrue(map[BarcodeStore.LOOKUPS_KEY]!!.let { !it.contains("table") })
    }
}

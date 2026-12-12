package com.abodenestly.maintenance

import android.content.Context
import com.abodenestly.sync.AssetEntity
import com.abodenestly.sync.AssetRecord
import com.abodenestly.sync.DatabaseRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** MAINT-02 rules and the view model on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssetsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val kicks = AtomicInteger()
    private val today = LocalDate.parse("2026-12-01")

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun model(online: Boolean = true, id: String = "a-new"): AssetsViewModel = runBlocking {
        registry.open(household)
        AssetsViewModel(household, registry, kick = { kicks.incrementAndGet() }, isOnline = MutableStateFlow(online), now = { now }, newId = { id }, scope = scope)
    }

    private fun seed(id: String, name: String, room: String? = null, price: String? = null) = runBlocking {
        registry.open(household)
        registry.withSearchDao { it.upsertAsset(AssetEntity(id, hid, name, room = room, purchasePrice = price)) }
    }

    @Test
    fun `MAINT-02 a name is required, a price is a non-negative decimal and dates are ISO`() {
        assertEquals(listOf(AssetProblem.EmptyName), Assets.problems(AssetForm()))
        assertTrue(Assets.problems(AssetForm(name = "Boiler", price = "1200,50", purchaseDate = "2024-05-01", warrantyUntil = "2027-05-01")).isEmpty())
        assertEquals(listOf(AssetProblem.BadPrice), Assets.problems(AssetForm(name = "Boiler", price = "-5")))
        assertEquals(listOf(AssetProblem.BadPrice), Assets.problems(AssetForm(name = "Boiler", price = "12x")))
        assertEquals(listOf(AssetProblem.BadDate), Assets.problems(AssetForm(name = "Boiler", warrantyUntil = "31/12/2026")))
    }

    @Test
    fun `MAINT-02 fields trim, null the empty ones and send the price as an exact number`() {
        val all = Assets.fields(AssetForm(" Boiler ", "boiler", "Vaillant", "ecoTEC", "SN1", "Utility", "2024-05-01", "1200,50", "2027-05-01", "Serviced"))
        assertEquals("Boiler", all["name"]!!.jsonPrimitive.content)
        assertEquals("1200.5", all["purchase_price"]!!.jsonPrimitive.content)
        assertEquals("2027-05-01", all["warranty_until"]!!.jsonPrimitive.content)
        val bare = Assets.fields(AssetForm(name = "Boiler"))
        listOf("kind", "brand", "model", "serial", "room", "purchase_date", "purchase_price", "warranty_until", "notes").forEach { assertTrue(it, bare[it] is JsonNull) }
    }

    @Test
    fun `MAINT-02 warranty status is none, active, expiring within 30 days, or expired`() {
        fun status(until: String?) = Assets.warranty(AssetRecord("a", "A", warrantyUntil = until), today)
        assertEquals(WarrantyStatus(WarrantyState.None, null), status(null))
        assertEquals(WarrantyStatus(WarrantyState.Active, "Warranty until 2027-01-01"), status("2027-01-01"))
        assertEquals(WarrantyStatus(WarrantyState.Expiring, "Warranty ends 2026-12-31"), status("2026-12-31"))
        assertEquals(WarrantyStatus(WarrantyState.Expiring, "Warranty ends 2026-12-01"), status("2026-12-01"))
        assertEquals(WarrantyStatus(WarrantyState.Expired, "Warranty ended 2026-11-30"), status("2026-11-30"))
    }

    @Test
    fun `MAINT-02 assets group by room A to Z with No room last and read kind brand model`() {
        val groups = Assets.grouped(
            listOf(AssetRecord("1", "Fridge", room = "Kitchen"), AssetRecord("2", "Boiler", room = "Utility"), AssetRecord("3", "Roof"), AssetRecord("4", "Oven", room = "Kitchen")),
        )
        assertEquals(listOf("Kitchen", "Utility", "No room"), groups.map { it.room })
        assertEquals(listOf("Fridge", "Oven"), groups.first().assets.map { it.name })
        assertEquals("boiler · Vaillant ecoTEC", Assets.subtitle(AssetRecord("a", "B", kind = "boiler", brand = "Vaillant", model = "ecoTEC")))
        assertNull(Assets.subtitle(AssetRecord("a", "B")))
    }

    @Test
    fun `MAINT-02 AC2 a new asset keeps every field and queues exactly one upsert`() = runBlocking<Unit> {
        val vm = model()
        assertTrue(vm.save(null, AssetForm("Boiler", "boiler", "Vaillant", "ecoTEC", "SN1", "Utility", "2024-05-01", "1200.50", "2027-05-01", "Serviced")))
        awaitUntil { vm.state.value.assets.size == 1 }
        assertEquals(
            AssetRecord("a-new", "Boiler", "boiler", "Vaillant", "ecoTEC", "SN1", "Utility", "2024-05-01", "1200.5", "2027-05-01", null, "Serviced"),
            vm.state.value.assets.single(),
        )
        val queued = registry.outboxForTesting().filter { it.tableName == "asset" }
        assertEquals(1, queued.size)
        assertEquals("upsert", queued.single().op)
        assertEquals(1, kicks.get())
    }

    @Test
    fun `MAINT-02 AC5 offline an edit is kept locally and queues one upsert of the editable fields`() = runBlocking<Unit> {
        seed("a1", "Old", room = "Utility")
        val vm = model(online = false)
        awaitUntil { vm.state.value.assets.size == 1 }
        assertFalse(vm.state.value.online)
        assertTrue(vm.save("a1", AssetForm(name = "New name", room = "Utility", price = "99")))
        awaitUntil { vm.state.value.assets.single().name == "New name" }
        assertEquals("99", vm.state.value.assets.single().purchasePrice)
        val queued = registry.outboxForTesting().filter { it.tableName == "asset" }
        assertEquals(1, queued.size)
        assertEquals("a1", queued.single().rowId)
        val data = Json.parseToJsonElement(queued.single().data).jsonObject
        assertEquals("New name", data["name"]!!.jsonPrimitive.content)
        assertEquals(setOf("name", "kind", "brand", "model", "serial", "room", "purchase_date", "purchase_price", "warranty_until", "notes"), data.keys)
    }

    @Test
    fun `MAINT-02 a form with a problem writes nothing`() = runBlocking<Unit> {
        val vm = model()
        assertFalse(vm.save(null, AssetForm(name = " ")))
        assertFalse(vm.save(null, AssetForm(name = "Boiler", price = "abc")))
        assertTrue(registry.outboxForTesting().isEmpty())
    }
}

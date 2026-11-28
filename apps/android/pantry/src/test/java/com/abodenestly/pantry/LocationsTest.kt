package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LocationEntity
import com.abodenestly.sync.LocationRecord
import com.abodenestly.sync.createLocation
import com.abodenestly.sync.renameLocation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import java.util.concurrent.atomic.AtomicInteger

/** PANT-01 logic: the pure rules (same tables as web and iOS), the location writes on a real Room file, and the view model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocationsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-11-28T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun row(id: String, name: String, kind: LocationKind, items: Int = 0) = LocationRow(id, name, kind, items)

    // --- pure logic ---

    @Test
    fun `PANT-01 sorted puts the defaults first in kind order, then custom places by name ignoring case, the id breaks ties`() {
        val rows = listOf(
            row("a", "Garage shelf", LocationKind.OTHER), row("b", "cellar", LocationKind.OTHER), row("c", "Pantry", LocationKind.PANTRY),
            row("d", "Fridge", LocationKind.FRIDGE), row("e", "Freezer", LocationKind.FREEZER), row("g", "Cellar", LocationKind.OTHER),
            row("f", "Wine fridge", LocationKind.FRIDGE),
        )
        // A second fridge sorts after the first by name; Cellar and cellar tie on the name, so the id decides.
        assertEquals(listOf("d", "f", "e", "c", "b", "g", "a"), Locations.sorted(rows.shuffled()).map { it.id })
    }

    @Test
    fun `PANT-01 rows maps the wire kind and reads a null or unknown kind as other`() {
        val rows = Locations.rows(
            listOf(LocationRecord("1", "Old", null), LocationRecord("2", "Odd", "attic"), LocationRecord("3", "Fridge", "fridge"), LocationRecord("4", "Freezer", "freezer"), LocationRecord("5", "Pantry", "pantry")),
        )
        assertEquals(listOf("3", "4", "5", "2", "1"), rows.map { it.id })
        assertEquals(LocationKind.OTHER, rows.first { it.id == "1" }.kind)
        assertEquals(LocationKind.OTHER, rows.first { it.id == "2" }.kind)
        for (kind in LocationKind.entries) assertEquals(kind, LocationKind.fromWire(kind.wire))
    }

    @Test
    fun `PANT-01 isDefaultsOnly is true for the three seeded places only`() {
        val fridge = row("1", "Fridge", LocationKind.FRIDGE)
        val freezer = row("2", "Freezer", LocationKind.FREEZER)
        val pantry = row("3", "Pantry", LocationKind.PANTRY)
        val table = listOf(
            emptyList<LocationRow>() to true,
            listOf(fridge, freezer, pantry) to true,
            listOf(fridge) to true,
            listOf(fridge, freezer, pantry, row("4", "Garage shelf", LocationKind.OTHER)) to false,
            listOf(fridge, freezer, row("4", "Garage shelf", LocationKind.OTHER)) to false,
            listOf(fridge, freezer, pantry, row("5", "Wine fridge", LocationKind.FRIDGE)) to false,
        )
        for ((rows, expected) in table) assertEquals("${rows.map { it.name }}", expected, Locations.isDefaultsOnly(rows))
        assertEquals("Add a place like the garage shelf or the wine fridge.", Locations.DEFAULTS_CAPTION)
    }

    @Test
    fun `PANT-01 kindIsRedundant and kindDescription hide the kind when the name already says it`() {
        val table = listOf(
            row("1", "Fridge", LocationKind.FRIDGE) to null,
            row("2", "  freezer ", LocationKind.FREEZER) to null,
            row("3", "PANTRY", LocationKind.PANTRY) to null,
            row("4", "Garage shelf", LocationKind.OTHER) to "Other",
            row("5", "Wine fridge", LocationKind.FRIDGE) to "Fridge",
            row("6", "Fridge", LocationKind.OTHER) to "Other",
            row("7", "Other", LocationKind.OTHER) to null,
        )
        for ((r, expected) in table) {
            assertEquals(r.name, expected, Locations.kindDescription(r))
            assertEquals(r.name, expected == null, Locations.kindIsRedundant(r))
        }
    }

    @Test
    fun `PANT-01 itemsLabel is nothing for 0 and singular for 1`() {
        val table = listOf(-1 to null, 0 to null, 1 to "1 item", 2 to "2 items", 42 to "42 items")
        for ((count, expected) in table) assertEquals("$count", expected, Locations.itemsLabel(count))
    }

    @Test
    fun `PANT-01 validate trims, ignores case, skips the renamed place and names the existing place as stored`() {
        val rows = listOf(row("1", "Fridge", LocationKind.FRIDGE), row("2", " Garage Shelf ", LocationKind.OTHER))
        // (name, exceptId) -> expected
        val table = listOf(
            ("" to null) to LocationNameProblem.Empty,
            ("   " to null) to LocationNameProblem.Empty,
            ("Fridge" to null) to LocationNameProblem.Duplicate("Fridge"),
            ("  fridge  " to null) to LocationNameProblem.Duplicate("Fridge"),
            ("FRIDGE" to "2") to LocationNameProblem.Duplicate("Fridge"),
            ("garage shelf" to null) to LocationNameProblem.Duplicate("Garage Shelf"),
            ("Fridge" to "1") to null,
            ("Big fridge" to "1") to null,
            ("Fridg" to null) to null,
        )
        for ((input, expected) in table) assertEquals("$input", expected, Locations.validate(input.first, rows, input.second))
        assertEquals("Enter a name", LocationNameProblem.Empty.message)
        assertEquals("You already have a location called Fridge", LocationNameProblem.Duplicate("Fridge").message)
    }

    @Test
    fun `PANT-01 itemsIn keeps everything for All and only the place's items otherwise`() {
        data class Item(val id: Int, val location: String?)
        val items = listOf(Item(1, "l1"), Item(2, "l2"), Item(3, "l1"), Item(4, null))
        assertEquals(listOf(1, 2, 3, 4), Locations.itemsIn(items, null) { it.location }.map { it.id })
        assertEquals(listOf(1, 3), Locations.itemsIn(items, "l1") { it.location }.map { it.id })
        assertTrue(Locations.itemsIn(items, "gone") { it.location }.isEmpty())
    }

    @Test
    fun `PANT-01 an unknown or empty stored selection falls back to All`() {
        val rows = listOf(row("l1", "Fridge", LocationKind.FRIDGE))
        assertEquals("l1", Locations.selection("l1", rows))
        assertNull(Locations.selection("", rows))
        assertNull(Locations.selection("gone", rows))
        assertNull(Locations.selection("l1", emptyList()))
    }

    // --- writes ---

    private suspend fun locationOutbox() = registry.outboxForTesting().filter { it.tableName == "location" }

    private fun seedLocation(id: String, name: String, kind: String?, deletedAt: String? = null) = runBlocking {
        registry.withSearchDao { it.upsertLocation(LocationEntity(id, hid, name, deletedAt, kind)) }
    }

    @Test
    fun `PANT-01 AC4 createLocation stores the row and queues exactly one location upsert with the trimmed name and the kind`() = runBlocking<Unit> {
        registry.open(household)

        val id = registry.createLocation(household, "  Garage shelf ", "other", now, "n1")

        assertEquals("n1", id)
        val stored = registry.locationRows(household).first()
        assertEquals(listOf(LocationRecord("n1", "Garage shelf", "other")), stored)
        val queued = locationOutbox().single()
        assertEquals("upsert", queued.op)
        assertEquals("n1", queued.rowId)
        val data = Json.parseToJsonElement(queued.data).jsonObject
        assertEquals("Garage shelf", data["name"]!!.jsonPrimitive.content)
        assertEquals("other", data["kind"]!!.jsonPrimitive.content)
        // The server owns these, so they never go out.
        assertFalse(data.containsKey("updated_at"))
        assertFalse(data.containsKey("sync_seq"))
    }

    @Test
    fun `PANT-01 renameLocation queues a patch with name only and leaves the kind alone`() = runBlocking<Unit> {
        registry.open(household)
        seedLocation("l1", "Fridge", "fridge")

        registry.renameLocation(household, "l1", "  Big fridge ", now)

        assertEquals(listOf(LocationRecord("l1", "Big fridge", "fridge")), registry.locationRows(household).first())
        val queued = locationOutbox().single()
        assertEquals("upsert", queued.op)
        assertEquals("l1", queued.rowId)
        assertEquals(JsonObject(mapOf("name" to JsonPrimitive("Big fridge"))), Json.parseToJsonElement(queued.data).jsonObject)
    }

    @Test
    fun `PANT-01 locationRows leaves out a deleted location`() = runBlocking<Unit> {
        registry.open(household)
        seedLocation("l1", "Fridge", "fridge")
        seedLocation("l2", "Old", "other", deletedAt = "2026-01-01T00:00:00.000Z")

        assertEquals(listOf("l1"), registry.locationRows(household).first().map { it.id })
    }

    // --- the view model ---

    private fun viewModel(kicks: AtomicInteger = AtomicInteger(), gate: CompletableDeferred<Unit>? = null): PantryViewModel {
        val ids = AtomicInteger()
        return PantryViewModel(
            household, registry, kick = { kicks.incrementAndGet(); gate?.await() }, isOnline = MutableStateFlow(true),
            now = { now }, newId = { "n${ids.incrementAndGet()}" }, scope = scope,
        )
    }

    /** The state is shared while someone collects it, as both screens do; this stands in for them. */
    private suspend fun PantryViewModel.ready(rows: Int): PantryViewModel {
        scope.launch { state.collect { } }
        awaitUntil { state.value.loaded && state.value.rows.size == rows }
        return this
    }

    @Test
    fun `PANT-01 add writes one local row and one outbox upsert, then kicks, and the rows follow`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready(3)
        assertTrue(vm.state.value.isDefaultsOnly)

        val id = vm.add("  Garage shelf ", LocationKind.OTHER)

        assertEquals("n1", id)
        assertEquals(1, kicks.get())
        awaitUntil { vm.state.value.rows.map { it.name } == listOf("Fridge", "Freezer", "Pantry", "Garage shelf") }
        assertFalse(vm.state.value.isDefaultsOnly)
        assertEquals(1, locationOutbox().size)
    }

    @Test
    fun `PANT-01 add writes nothing for an empty name or a case-insensitive duplicate, and a deleted place's name is free`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        seedLocation("l9", "Cellar", "other", deletedAt = "2026-01-01T00:00:00.000Z")
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready(3)

        assertNull(vm.add("", LocationKind.OTHER))
        assertNull(vm.add("   ", LocationKind.OTHER))
        assertNull(vm.add("fridge", LocationKind.OTHER))
        assertEquals(0, locationOutbox().size)
        assertEquals(0, kicks.get())

        assertEquals("n1", vm.add("Cellar", LocationKind.OTHER))
        assertEquals(1, locationOutbox().size)
    }

    @Test
    fun `PANT-01 a second add while the first write is running does nothing`() = runBlocking<Unit> {
        registry.open(household)
        val gate = CompletableDeferred<Unit>()
        val kicks = AtomicInteger()
        val vm = viewModel(kicks, gate).ready(0)

        val first = async { vm.add("Garage shelf", LocationKind.OTHER) }
        // The first write is stored and is now inside kick, so it is still running.
        awaitUntil { kicks.get() == 1 }
        assertNull(vm.add("Wine fridge", LocationKind.FRIDGE))
        gate.complete(Unit)

        assertEquals("n1", first.await())
        delay(100)
        assertEquals(1, locationOutbox().size)
        assertEquals(1, kicks.get())
        // The guard is released: the next add goes through.
        assertEquals("n2", vm.add("Wine fridge", LocationKind.FRIDGE))
    }

    @Test
    fun `PANT-01 rename writes only the name and kicks, and a changed name shows in the rows`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready(3)

        assertTrue(vm.rename("l1", "Big fridge"))

        assertEquals(1, kicks.get())
        awaitUntil { vm.state.value.rows.map { it.name } == listOf("Big fridge", "Freezer", "Pantry") }
        assertEquals(JsonObject(mapOf("name" to JsonPrimitive("Big fridge"))), Json.parseToJsonElement(locationOutbox().single().data).jsonObject)
    }

    @Test
    fun `PANT-01 an unchanged rename writes nothing and does not kick sync`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready(3)

        assertTrue(vm.rename("l1", "Fridge"))
        assertTrue(vm.rename("l1", "  Fridge  "))

        assertEquals(0, locationOutbox().size)
        assertEquals(0, kicks.get())
    }

    @Test
    fun `PANT-01 rename refuses an empty name, a duplicate and an unknown id, and writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        seedDefaults(registry, hid)
        val kicks = AtomicInteger()
        val vm = viewModel(kicks).ready(3)

        assertFalse(vm.rename("l1", ""))
        assertFalse(vm.rename("l1", "freezer"))
        assertFalse(vm.rename("gone", "Anything"))

        assertEquals(0, locationOutbox().size)
        assertEquals(0, kicks.get())
    }
}

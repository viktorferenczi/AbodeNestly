package com.abodenestly.maintenance

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.HouseEntity
import com.abodenestly.sync.HouseRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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

/** MAINT-01 rules and the view model on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HouseTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val kicks = AtomicInteger()

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun model(online: Boolean = true, id: String = "h-new"): HouseViewModel = runBlocking {
        registry.open(household)
        HouseViewModel(household, registry, kick = { kicks.incrementAndGet() }, isOnline = MutableStateFlow(online), now = { now }, newId = { id }, scope = scope)
    }

    private fun seed(id: String, name: String, created: String) = runBlocking {
        registry.open(household)
        registry.withSearchDao { it.upsertHouse(HouseEntity(id, hid, name, createdAt = created)) }
    }

    @Test
    fun `MAINT-01 a name is required and a build year, when given, is four digits`() {
        assertEquals(listOf(HouseProblem.EmptyName), Houses.problems(HouseForm()))
        assertTrue(Houses.problems(HouseForm(name = "Home", buildYear = "1987")).isEmpty())
        assertEquals(listOf(HouseProblem.BadYear), Houses.problems(HouseForm(name = "Home", buildYear = "87")))
        assertEquals(listOf(HouseProblem.BadYear), Houses.problems(HouseForm(name = "Home", buildYear = "0999")))
        assertEquals(listOf(HouseProblem.BadYear), Houses.problems(HouseForm(name = "Home", buildYear = "19a7")))
    }

    @Test
    fun `MAINT-01 the four fields trim and an empty optional field becomes null`() {
        val all = Houses.fields(HouseForm(" Home ", " 1 Main St ", "1987", "Roof 2015"))
        assertEquals("Home", all["name"]!!.jsonPrimitive.content)
        assertEquals("1 Main St", all["address"]!!.jsonPrimitive.content)
        assertEquals(1987, all["build_year"]!!.jsonPrimitive.content.toInt())
        val bare = Houses.fields(HouseForm(name = "Home"))
        assertTrue(bare["address"] is kotlinx.serialization.json.JsonNull)
        assertTrue(bare["build_year"] is kotlinx.serialization.json.JsonNull)
        assertTrue(bare["notes"] is kotlinx.serialization.json.JsonNull)
    }

    @Test
    fun `MAINT-01 AC2 a new house keeps every field and queues exactly one upsert`() = runBlocking<Unit> {
        val vm = model()
        assertTrue(vm.save(null, HouseForm("Home", "1 Main St", "1987", "Roof 2015")))
        awaitUntil { vm.state.value.houses.size == 1 }
        assertEquals(listOf(HouseRecord("h-new", "Home", "1 Main St", 1987, "Roof 2015")), vm.state.value.houses)
        val queued = registry.outboxForTesting().filter { it.tableName == "house" }
        assertEquals(1, queued.size)
        assertEquals("upsert", queued.single().op)
        assertEquals("h-new", queued.single().rowId)
        assertEquals(1987, Json.parseToJsonElement(queued.single().data).jsonObject["build_year"]!!.jsonPrimitive.content.toInt())
        assertEquals(1, kicks.get())
    }

    @Test
    fun `MAINT-01 AC4 offline an edit of the name is kept locally and queues one upsert of the four fields`() = runBlocking<Unit> {
        seed("h1", "Old", "2026-01-01T00:00:00.000Z")
        val vm = model(online = false)
        awaitUntil { vm.state.value.houses.size == 1 }
        assertFalse(vm.state.value.online)
        assertTrue(vm.save("h1", HouseForm(name = "New name")))
        awaitUntil { vm.state.value.houses.single().name == "New name" }
        val queued = registry.outboxForTesting().filter { it.tableName == "house" }
        assertEquals(1, queued.size)
        assertEquals("h1", queued.single().rowId)
        val data = Json.parseToJsonElement(queued.single().data).jsonObject
        assertEquals("New name", data["name"]!!.jsonPrimitive.content)
        assertEquals(setOf("name", "address", "build_year", "notes"), data.keys)
    }

    @Test
    fun `MAINT-01 a form with a problem writes nothing`() = runBlocking<Unit> {
        val vm = model()
        assertFalse(vm.save(null, HouseForm(name = "  ")))
        assertFalse(vm.save(null, HouseForm(name = "Home", buildYear = "87")))
        assertTrue(registry.outboxForTesting().isEmpty())
        assertNull(vm.state.value.houses.firstOrNull())
    }

    @Test
    fun `MAINT-01 AC3 two houses are listed oldest first`() = runBlocking<Unit> {
        seed("h2", "Cabin", "2026-02-01T00:00:00.000Z")
        seed("h1", "Main house", "2026-01-01T00:00:00.000Z")
        val vm = model()
        awaitUntil { vm.state.value.houses.size == 2 }
        assertEquals(listOf("Main house", "Cabin"), vm.state.value.houses.map { it.name })
    }

    @Test
    fun `MAINT-01 the row detail reads address and year`() {
        assertEquals("2 Lake Rd · built 1975", Houses.detail(HouseRecord("a", "Cabin", "2 Lake Rd", 1975)))
        assertEquals("built 1975", Houses.detail(HouseRecord("a", "Cabin", null, 1975)))
        assertNull(Houses.detail(HouseRecord("a", "Cabin")))
    }
}

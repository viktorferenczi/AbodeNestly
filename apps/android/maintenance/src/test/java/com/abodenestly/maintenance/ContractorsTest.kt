package com.abodenestly.maintenance

import android.content.Context
import com.abodenestly.sync.ContractorEntity
import com.abodenestly.sync.ContractorRecord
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
import java.util.concurrent.atomic.AtomicInteger

/** MAINT-09 rules and the view model on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContractorsTest {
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

    private fun model(online: Boolean = true, id: String = "c-new"): ContractorsViewModel = runBlocking {
        registry.open(household)
        ContractorsViewModel(household, registry, kick = { kicks.incrementAndGet() }, isOnline = MutableStateFlow(online), now = { now }, newId = { id }, scope = scope)
    }

    @Test
    fun `MAINT-09 a name is required and an email, when given, has one at sign with text each side`() {
        assertEquals(listOf(ContractorProblem.EmptyName), Contractors.problems(ContractorForm()))
        assertTrue(Contractors.problems(ContractorForm(name = "Pat", email = "pat@example.com")).isEmpty())
        listOf("pat", "@example.com", "pat@", "a@b@c", "pa t@example.com").forEach {
            assertEquals(it, listOf(ContractorProblem.BadEmail), Contractors.problems(ContractorForm(name = "Pat", email = it)))
        }
    }

    @Test
    fun `MAINT-09 AC2 the dial link keeps digits and a leading plus, and is null without digits`() {
        assertEquals("tel:+3612345678", Contractors.dialUri(" +36 (1) 234-5678 "))
        assertEquals("tel:0612345678", Contractors.dialUri("06 12 345 678"))
        assertNull(Contractors.dialUri("call me"))
        assertNull(Contractors.dialUri(null))
    }

    @Test
    fun `MAINT-09 AC3 the mail link is mailto for an email and null otherwise`() {
        assertEquals("mailto:pat@example.com", Contractors.mailUri(" pat@example.com "))
        assertNull(Contractors.mailUri("pat"))
        assertNull(Contractors.mailUri(null))
    }

    @Test
    fun `MAINT-09 the five fields trim and an empty optional field becomes null`() {
        val all = Contractors.fields(ContractorForm(" Pat ", " Plumber ", " 0612 ", " pat@example.com ", " Cheap "))
        assertEquals(listOf("Pat", "Plumber", "0612", "pat@example.com", "Cheap"), listOf("name", "trade", "phone", "email", "notes").map { all[it]!!.jsonPrimitive.content })
        val bare = Contractors.fields(ContractorForm(name = "Pat"))
        listOf("trade", "phone", "email", "notes").forEach { assertTrue(it, bare[it] is JsonNull) }
        assertEquals("Plumber", Contractors.subtitle(ContractorRecord("c", "Pat", trade = " Plumber ")))
        assertNull(Contractors.subtitle(ContractorRecord("c", "Pat", trade = " ")))
    }

    @Test
    fun `MAINT-09 AC4 offline a new contractor is stored and queues exactly one upsert`() = runBlocking<Unit> {
        val vm = model(online = false)
        assertFalse(vm.state.value.online)
        assertTrue(vm.save(null, ContractorForm("Pat", "Plumber", "0612", "pat@example.com", "Cheap")))
        awaitUntil { vm.state.value.contractors.size == 1 }
        assertEquals(ContractorRecord("c-new", "Pat", "Plumber", "0612", "pat@example.com", "Cheap"), vm.state.value.contractors.single())
        val queued = registry.outboxForTesting().filter { it.tableName == "contractor" }
        assertEquals(1, queued.size)
        assertEquals("upsert", queued.single().op)
        assertEquals("c-new", queued.single().rowId)
        assertEquals("Plumber", Json.parseToJsonElement(queued.single().data).jsonObject["trade"]!!.jsonPrimitive.content)
        assertEquals(1, kicks.get())
    }

    @Test
    fun `MAINT-09 an edit queues one upsert of the five editable fields only`() = runBlocking<Unit> {
        registry.open(household)
        registry.withSearchDao { it.upsertContractor(ContractorEntity("c1", hid, "Old", trade = "Roofer")) }
        val vm = model()
        awaitUntil { vm.state.value.contractors.size == 1 }
        assertTrue(vm.save("c1", ContractorForm(name = "New", trade = "Roofer")))
        awaitUntil { vm.state.value.contractors.single().name == "New" }
        val data = Json.parseToJsonElement(registry.outboxForTesting().single { it.tableName == "contractor" }.data).jsonObject
        assertEquals(setOf("name", "trade", "phone", "email", "notes"), data.keys)
    }

    @Test
    fun `MAINT-09 contractors are listed by name`() = runBlocking<Unit> {
        registry.open(household)
        registry.withSearchDao {
            it.upsertContractor(ContractorEntity("c1", hid, "zed"))
            it.upsertContractor(ContractorEntity("c2", hid, "Alice"))
        }
        val vm = model()
        awaitUntil { vm.state.value.contractors.size == 2 }
        assertEquals(listOf("Alice", "zed"), vm.state.value.contractors.map { it.name })
    }

    @Test
    fun `MAINT-09 a form with a problem writes nothing`() = runBlocking<Unit> {
        val vm = model()
        assertFalse(vm.save(null, ContractorForm(name = " ")))
        assertFalse(vm.save(null, ContractorForm(name = "Pat", email = "nope")))
        assertTrue(registry.outboxForTesting().isEmpty())
    }
}

package com.abodenestly.shopping

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.HouseholdScope
import com.abodenestly.sync.ListRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import java.util.Locale

/** SHOP-15: the assistant shortcut's rules and replies. Twin: iOS `AssistantShortcutTests`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantShortcutTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val user = uuid(7)
    private val now = Instant.parse("2026-11-28T08:00:00Z")

    @After
    fun tearDown() = runBlocking { registry.close() }

    private suspend fun add(text: String, id: java.util.UUID? = household, cachedShopping: Boolean? = null): AssistantResult =
        AssistantShortcut.add(text, id, user, registry, now, moduleShopping = cachedShopping, locale = Locale.US) { "i1" }

    private suspend fun itemsOn(listId: String) = registry.observeListDetail(household, listId).first().items

    private suspend fun listItemOutbox() = registry.outboxForTesting().filter { it.tableName == "list_item" }

    private fun record(id: String, name: String, createdAt: String? = null, template: Boolean = false, archivedAt: String? = null) =
        ListRecord(id = id, name = name, storeId = null, isTemplate = template, archivedAt = archivedAt, createdAt = createdAt)

    @Test
    fun `SHOP-15 AC1 add milk writes one item on Groceries and one outbox row`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, true, pulledList("l1", "Groceries"))

        val result = add("milk")

        assertEquals(AssistantResult.Added("Milk", "Groceries"), result)
        val items = itemsOn("l1")
        assertEquals(listOf("Milk"), items.map { it.name })
        assertNull(items.single().quantity)
        val queued = listItemOutbox()
        assertEquals(1, queued.size)
        assertEquals("i1", queued.single().rowId)
    }

    @Test
    fun `SHOP-15 AC1 quantity and unit are kept`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, true, pulledList("l1", "Groceries"))

        val result = add("2 litres of milk")

        assertEquals(AssistantResult.Added("Milk", "Groceries"), result)
        val item = itemsOn("l1").single()
        assertEquals(2.0, item.quantity!!, 0.0)
        assertEquals("l", item.unit)
    }

    @Test
    fun `SHOP-15 AC2 a blank phrase writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, true, pulledList("l1", "Groceries"))

        for (text in listOf("", "   ", "\n")) assertEquals(text, AssistantResult.NoItem, add(text))

        assertEquals(emptyList<Any>(), itemsOn("l1"))
        assertEquals(0, listItemOutbox().size)
    }

    @Test
    fun `SHOP-15 AC2 a phrase with only a quantity writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, true, pulledList("l1", "Groceries"))

        assertEquals(AssistantResult.NoItem, add("2 litres"))

        assertEquals(emptyList<Any>(), itemsOn("l1"))
        assertEquals(0, listItemOutbox().size)
    }

    @Test
    fun `SHOP-15 AC4 shopping off writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, false, pulledList("l1", "Groceries"))

        assertEquals(AssistantResult.ShoppingOff, add("milk"))

        assertEquals(emptyList<Any>(), itemsOn("l1"))
        assertEquals(0, listItemOutbox().size)
    }

    @Test
    fun `SHOP-15 the cached flag being off beats a local flag that is still on`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, true, pulledList("l1", "Groceries"))

        assertEquals(AssistantResult.ShoppingOff, add("milk", cachedShopping = false))

        assertEquals(emptyList<Any>(), itemsOn("l1"))
        assertEquals(0, listItemOutbox().size)
    }

    @Test
    fun `SHOP-15 the local flag being off beats a cached flag that is on`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, false, pulledList("l1", "Groceries"))

        assertEquals(AssistantResult.ShoppingOff, add("milk", cachedShopping = true))

        assertEquals(0, listItemOutbox().size)
    }

    @Test
    fun `SHOP-15 a cached flag that is on lets the add through`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, null, pulledList("l1", "Groceries"))

        assertEquals(AssistantResult.Added("Milk", "Groceries"), add("milk", cachedShopping = true))
    }

    @Test
    fun `SHOP-15 householdFor only accepts a household of the signed in person`() {
        val mine = listOf(uuid(1), uuid(2))
        assertEquals(uuid(2), AssistantShortcut.householdFor(uuid(2), mine))
        assertNull(AssistantShortcut.householdFor(uuid(9), mine))
        assertNull(AssistantShortcut.householdFor(uuid(1), emptyList()))
        assertNull(AssistantShortcut.householdFor(null, mine))
    }

    @Test
    fun `SHOP-15 a household row that is not pulled yet is trusted`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, null, pulledList("l1", "Groceries"))

        assertEquals(AssistantResult.Added("Milk", "Groceries"), add("milk"))
        assertEquals(1, listItemOutbox().size)
    }

    @Test
    fun `SHOP-15 the list named Groceries in any case wins over an older list`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(
            household, true,
            pulledList("l1", "Party", createdAt = "2025-01-01T00:00:00.000Z"),
            pulledList("l2", " groceries ", createdAt = "2026-02-01T00:00:00.000Z"),
        )

        assertEquals(AssistantResult.Added("Milk", "groceries"), add("milk"))
        assertEquals(listOf("Milk"), itemsOn("l2").map { it.name })
        assertEquals(emptyList<Any>(), itemsOn("l1"))
    }

    @Test
    fun `SHOP-15 without Groceries the oldest active non-template list gets the item`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(
            household, true,
            pulledList("l1", "Old template", createdAt = "2024-01-01T00:00:00.000Z", template = true),
            pulledList("l2", "Archived", createdAt = "2024-02-01T00:00:00.000Z", archivedAt = "2025-01-01T00:00:00.000Z"),
            pulledList("l3", "Party", createdAt = "2025-01-01T00:00:00.000Z"),
            pulledList("l4", "Hardware", createdAt = "2026-01-01T00:00:00.000Z"),
        )

        assertEquals(AssistantResult.Added("Milk", "Party"), add("milk"))
        assertEquals(listOf("Milk"), itemsOn("l3").map { it.name })
    }

    @Test
    fun `SHOP-15 pickList never takes an archived list or a template, even one named Groceries`() {
        val lists = listOf(
            record("a", "Groceries", template = true),
            record("b", "Groceries", archivedAt = "2026-01-01T00:00:00.000Z"),
        )
        assertNull(AssistantShortcut.pickList(lists))
        assertEquals("c", AssistantShortcut.pickList(lists + record("c", "Weekly", createdAt = "2026-01-01T00:00:00.000Z"))?.id)
    }

    @Test
    fun `SHOP-15 pickList breaks a creation time tie by id`() {
        val lists = listOf(record("b", "Two", "2026-01-01T00:00:00.000Z"), record("a", "One", "2026-01-01T00:00:00.000Z"))
        assertEquals("a", AssistantShortcut.pickList(lists)?.id)
    }

    @Test
    fun `SHOP-15 no household answers with the sign in reply and writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, true, pulledList("l1", "Groceries"))

        assertEquals(AssistantResult.NoHousehold, add("milk", id = null))

        assertEquals(0, listItemOutbox().size)
    }

    @Test
    fun `SHOP-15 a blank phrase is reported before a missing household`() = runBlocking<Unit> {
        assertEquals(AssistantResult.NoItem, add("", id = null))
    }

    @Test
    fun `SHOP-15 no lists answers with the no list reply and writes nothing`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, true)

        assertEquals(AssistantResult.NoList, add("milk"))

        assertEquals(0, listItemOutbox().size)
    }

    @Test
    fun `SHOP-15 a failing database answers with the failed reply`() = runBlocking<Unit> {
        val failing = object : DatabaseRegistry(context) {
            override suspend fun <T> openAndRun(id: java.util.UUID, block: suspend (HouseholdScope) -> T): T = throw IllegalStateException("disk full")
        }

        assertEquals(AssistantResult.Failed, AssistantShortcut.add("milk", household, user, failing, now, locale = Locale.US) { "i1" })
    }

    @Test
    fun `SHOP-15 a close racing the add waits for the one lock and cannot split it`() = runBlocking<Unit> {
        registry.open(household)
        registry.pullHousehold(household, true, pulledList("l1", "Groceries"))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        // The add holds the registry lock between its reads and its write...
        val adding = async(Dispatchers.IO) {
            registry.openAndRun(household) { scope ->
                assertEquals(true, scope.shoppingModuleEnabled())
                entered.complete(Unit)
                release.await()
                addItem(scope, QuickAdd.row("i1", "l1", "Milk", user, now), now)
            }
        }
        entered.await()
        // ...so a sign-out close() arriving now has to queue behind it.
        val closing = async(Dispatchers.IO) { registry.close() }
        Thread.sleep(200)
        assertTrue(closing.isActive)
        assertEquals(household, registry.current.value)

        release.complete(Unit)
        adding.await()
        closing.await()

        assertEquals(null, registry.current.value)
        registry.open(household)
        assertEquals(listOf("i1"), listItemOutbox().map { it.rowId })
        assertEquals(listOf("Milk"), itemsOn("l1").map { it.name })
    }

    @Test
    fun `SHOP-15 every reply uses the same words as iOS`() {
        assertEquals("Added Milk to Groceries.", AssistantResult.Added("Milk", "Groceries").reply)
        assertEquals("I didn't catch an item. Nothing was added.", AssistantResult.NoItem.reply)
        assertEquals("Shopping is turned off for this household. Nothing was added.", AssistantResult.ShoppingOff.reply)
        assertEquals("Open AbodeNestly and sign in first.", AssistantResult.NoHousehold.reply)
        assertEquals("There's no shopping list to add to.", AssistantResult.NoList.reply)
        assertEquals("Couldn't add that. Try again in the app.", AssistantResult.Failed.reply)
    }
}

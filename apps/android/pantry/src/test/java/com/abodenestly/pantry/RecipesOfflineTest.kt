package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LiveSyncEngine
import com.abodenestly.sync.ShoppingList
import com.abodenestly.sync.SyncFailure
import com.abodenestly.sync.SyncPhase
import com.abodenestly.sync.SyncPullPage
import com.abodenestly.sync.SyncPushBody
import com.abodenestly.sync.SyncPushResult
import com.abodenestly.sync.SyncResult
import com.abodenestly.sync.SyncTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** What the network does: refuses (as `HttpApiService` reports an `IOException`) or accepts everything. */
private class RecipesTransport : SyncTransport {
    @Volatile var offline = true

    /** What the first pulls bring, as the server hands the recipes over before the network goes. */
    @Volatile var pulled: Map<String, List<kotlinx.serialization.json.JsonObject>> = emptyMap()
    val pushes = CopyOnWriteArrayList<SyncPushBody>()

    override suspend fun push(body: SyncPushBody): SyncResult<SyncPushResult> {
        pushes += body
        return if (offline) SyncResult.Failure(SyncFailure.Network) else SyncResult.Success(SyncPushResult(applied = body.mutations.map { it.id }))
    }

    override suspend fun pull(householdId: String, since: Long, limit: Int): SyncResult<SyncPullPage> =
        if (offline) SyncResult.Failure(SyncFailure.Network) else SyncResult.Success(SyncPullPage(cursor = since + 1, changes = if (since == 0L) pulled else emptyMap()))

    override suspend fun refreshSession() = Unit
}

/**
 * TESTING §6 for PANT-12 (AC6): the recipes and the pantry were pulled earlier and the network is gone. The match is computed from the
 * local quantities, a new recipe and Add missing to list are stored in one local transaction each and queued, the kick fails on the
 * network, and once it is back the queued writes are pushed in order.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecipesOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-05T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        try {
            scope.cancel()
        } finally {
            registry.close()
        }
    }

    private fun pulledRecipe(id: String, name: String) = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("household_id", JsonPrimitive(hid))
        put("name", JsonPrimitive(name))
        put("sync_seq", JsonPrimitive(1))
    }

    private fun pulledIngredient(id: String, recipe: String, name: String, quantity: Double?, unit: String?, at: String) = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("household_id", JsonPrimitive(hid))
        put("recipe_id", JsonPrimitive(recipe))
        put("name", JsonPrimitive(name))
        put("name_key", JsonPrimitive(name.lowercase()))
        if (quantity != null) put("quantity", JsonPrimitive(quantity))
        if (unit != null) put("unit", JsonPrimitive(unit))
        put("created_at", JsonPrimitive(at))
        put("sync_seq", JsonPrimitive(1))
    }

    @Test
    fun `PANT-12 AC6 offline the match uses the local quantities, writes queue, and the next sync pushes them in order`() = runBlocking<Unit> {
        registry.open(household)
        seedItem(registry, hid, "p1", "Flour", unit = "g", quantity = 300.0)
        seedItem(registry, hid, "p2", "Eggs", quantity = 6.0)
        seedItem(registry, hid, "p3", "Salt", quantity = 1.0)
        registry.insertList(ShoppingList(uuid(7), household, "Groceries"))
        val transport = RecipesTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        transport.pulled = mapOf(
            "recipe" to listOf(pulledRecipe("r1", "Pancakes"), pulledRecipe("r2", "Brine")),
            "recipe_ingredient" to listOf(
                pulledIngredient("i1", "r1", "Flour", 500.0, "g", "2026-12-01T08:00:00.000Z"),
                pulledIngredient("i2", "r1", "Eggs", 2.0, null, "2026-12-01T08:00:00.001Z"),
                pulledIngredient("i3", "r2", "Salt", null, null, "2026-12-01T08:00:00.000Z"),
                pulledIngredient("i4", "r2", "Water", null, null, "2026-12-01T08:00:00.001Z"),
            ),
        )
        // The first sync brings the recipes; then the network goes.
        transport.offline = false
        engine.run()
        transport.offline = true
        var n = 0
        val vm = RecipesViewModel(
            household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(false), userId = "u1",
            now = { now }, newId = { "n${++n}" }, scope = scope,
        )
        scope.launch { vm.state.collect { } }
        awaitUntil { vm.state.value.loaded && vm.state.value.summaries.size == 2 && vm.state.value.target != null }

        // The match comes from the local rows alone: Pancakes is short of flour, Brine of water.
        assertEquals(listOf("Brine" to false, "Pancakes" to false), vm.state.value.summaries.map { it.recipe.name to it.canMake })
        assertEquals(listOf(1 to 2, 1 to 2), vm.state.value.summaries.map { it.have to it.total })
        assertFalse(vm.state.value.online)
        assertEquals(0, registry.outboxForTesting().size)

        // A local quantity changes the match at once (AC6): water is now in stock.
        seedItem(registry, hid, "p4", "Water", unit = "l", quantity = 2.0)
        awaitUntil { vm.state.value.summaries.first { it.id == "r2" }.canMake }
        assertEquals(listOf("Brine"), PantryRecipes.filter(vm.state.value.summaries, RecipeFilter.CanMake).map { it.recipe.name })

        // Add missing to list while offline: the item is stored locally and queued; the kick fails on the network.
        val pancakes = vm.state.value.summaries.first { it.id == "r1" }
        assertEquals(1, vm.addMissing(pancakes))
        awaitUntil { engine.phase.value == SyncPhase.Offline }
        var queued = registry.outboxForTesting()
        assertEquals(listOf("list_item"), queued.map { it.tableName })
        assertEquals(listOf("upsert"), queued.map { it.op })

        // A new recipe while offline: the recipe first, then its ingredients.
        val id = vm.save(null, "Soup", "Simmer.", listOf(RecipeIngredientDraft(name = "Leek", quantity = "2"), RecipeIngredientDraft(name = "Stock", quantity = "1", unit = "l")))
        queued = registry.outboxForTesting()
        assertEquals(listOf("list_item", "recipe", "recipe_ingredient", "recipe_ingredient"), queued.map { it.tableName })
        awaitUntil { vm.state.value.summaries.any { it.id == id } }
        assertEquals(2, vm.state.value.summaries.first { it.id == id }.total)

        // Back online: the recording fake accepts everything, in the order written.
        transport.offline = false
        engine.run()
        val sent = transport.pushes.last().mutations
        assertEquals(listOf("list_item", "recipe", "recipe_ingredient", "recipe_ingredient"), sent.map { it.table })
        val item = sent.first()
        assertEquals("Flour", item.data!!["name"]!!.jsonPrimitive.content)
        assertEquals(200.0, item.data!!["quantity"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals("g", item.data!!["unit"]!!.jsonPrimitive.content)
        assertEquals("manual", item.data!!["source"]!!.jsonPrimitive.content)
        assertEquals(uuid(7).toString(), item.data!!["list_id"]!!.jsonPrimitive.content)
        val recipe = sent[1]
        assertEquals("Soup", recipe.data!!["name"]!!.jsonPrimitive.content)
        assertTrue(sent.drop(2).all { it.data!!["recipe_id"]!!.jsonPrimitive.content == id })
        assertEquals(0, registry.outboxForTesting().size)
        assertEquals(SyncPhase.Idle, engine.phase.value)
    }
}

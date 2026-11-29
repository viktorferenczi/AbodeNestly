package com.abodenestly.sync

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** PANT-07: `pantryHistory` on a real Room file: the item's pulled movements and queued or failed deltas, and its re-emission. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PantryHistoryReadTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val now = Instant.parse("2026-11-29T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun movement(id: String, item: String, delta: Double, reason: String, at: String, seq: Int, deletedAt: String? = null): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("household_id", JsonPrimitive(household.toString()))
        put("pantry_item_id", JsonPrimitive(item))
        put("delta", JsonPrimitive(delta))
        put("reason", JsonPrimitive(reason))
        put("created_at", JsonPrimitive(at))
        put("sync_seq", JsonPrimitive(seq))
        put("deleted_at", if (deletedAt == null) JsonNull else JsonPrimitive(deletedAt))
    }

    private suspend fun pull(vararg rows: JsonObject) {
        registry.applyPull(household, SyncPullPage(cursor = 1, changes = mapOf("pantry_movement" to rows.toList())))
    }

    @Test
    fun `PANT-07 the history holds the pulled movements of the item and leaves out other items and soft-deleted ones`() = runBlocking<Unit> {
        registry.open(household)
        pull(
            movement("m1", "p1", 2.0, "added", "2026-11-28T09:00:00.000Z", 1),
            movement("m2", "p1", -1.0, "used", "2026-11-28T10:00:00.000Z", 2),
            movement("m3", "p1", -5.0, "discarded", "2026-11-28T11:00:00.000Z", 3, deletedAt = "2026-11-28T12:00:00.000Z"),
            movement("m4", "p2", 1.0, "added", "2026-11-28T09:00:00.000Z", 4),
        )
        val source = registry.pantryHistory(household, "p1").first()
        assertEquals(listOf("m1", "m2"), source.pulled.map { it.id }.sorted())
        assertEquals(emptyList<QueuedDeltaRecord>(), source.queued)
    }

    @Test
    fun `PANT-07 AC3 a delta queued offline is in the history and a failed one stays in it`() = runBlocking<Unit> {
        registry.open(household)
        registry.delta(household, "p1", -1.0, "used", now)
        registry.delta(household, "p1", 0.5, "restocked", now.plusSeconds(60))
        registry.delta(household, "p2", -3.0, "used", now)
        // The server turned the first one down: it moves to outbox_failed and still counts as this item's change.
        val first = registry.outboxForTesting().first()
        registry.settlePush(household, emptyList(), listOf(SyncRejected(first.id, "rls_denied", null)), now)

        val source = registry.pantryHistory(household, "p1").first()
        assertEquals(setOf(-1.0 to "used", 0.5 to "restocked"), source.queued.map { it.delta to it.reason }.toSet())
        assertEquals(setOf(now, now.plusSeconds(60)), source.queued.map { it.date }.toSet())
        assertEquals(emptyList<PantryMovementRecord>(), source.pulled)
    }

    @Test
    fun `PANT-07 the history is emitted again after a pull and after a new delta`() = runBlocking<Unit> {
        registry.open(household)
        val seen = CopyOnWriteArrayList<PantryHistorySource>()
        scope.launch { registry.pantryHistory(household, "p1").collect { seen += it } }
        awaitUntil { seen.isNotEmpty() }

        registry.delta(household, "p1", -1.0, "used", now)
        awaitUntil { seen.last().queued.size == 1 }
        pull(movement("m1", "p1", 2.0, "added", "2026-11-28T09:00:00.000Z", 1))
        awaitUntil { seen.last().pulled.size == 1 }
        assertEquals(1, seen.last().queued.size)
    }

    @Test
    fun `PANT-07 nothing is emitted for a household that is not open`() = runBlocking<Unit> {
        registry.open(household)
        val other = uuid(2)
        val seen = CopyOnWriteArrayList<PantryHistorySource>()
        scope.launch { registry.pantryHistory(other, "p1").collect { seen += it } }
        registry.delta(household, "p1", -1.0, "used", now)
        kotlinx.coroutines.delay(200)
        assertEquals(0, seen.size)
    }
}

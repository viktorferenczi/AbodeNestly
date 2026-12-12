package com.abodenestly.sync

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap

/** Tables the server accepts in `POST /sync` today (SHOP-08-api). Everything else stays queued and is never sent. */
val PUSHABLE_TABLES: Set<String> = setOf("store", "shopping_list", "list_item", "location", "item_price", "pantry_item", "category", "recipe", "recipe_ingredient", "notification", "house", "asset", "maint_task", "contractor", "maint_log")

/** The household-scoped tables SPEC §6.2 lets a client write. Names go into SQL, so [Outbox] checks against this set. */
internal val WRITABLE_TABLES: Set<String> = PUSHABLE_TABLES

/** Columns the server owns; they never go out in `data` (SPEC §6.2). */
internal val SERVER_OWNED_KEYS: Set<String> = setOf("id", "household_id", "created_at", "updated_at", "sync_seq", "name_key", "share_token", "qr_code")

/** Tables whose `name_key` is a real, client-sent column (the item_price key); elsewhere the server derives it. Mirrors push.ts. */
internal val CLIENT_NAME_KEY_TABLES: Set<String> = setOf("item_price")

/**
 * Columns a client never sends for a table, whatever the caller put in the row: the server rejects the push (PANT-02).
 * `pantry_item.quantity` only changes through a movement or delta (SPEC §5), so the local row may carry its default of 1
 * but the outbox never does. Mirrors web `NEVER_SENT` and iOS `SyncTables.neverSent`.
 */
internal val NEVER_SENT: Map<String, Set<String>> = mapOf("pantry_item" to setOf("quantity"))

/** The fields of a write for [table] that may go to the server: [fields] minus the columns the server owns and the ones never sent. */
internal fun sendableFields(table: String, fields: JsonObject): JsonObject {
    val owned: Set<String> =
        if (table in CLIENT_NAME_KEY_TABLES) SERVER_OWNED_KEYS - "name_key" else SERVER_OWNED_KEYS
    return fields.without(owned + NEVER_SENT[table].orEmpty())
}

/** The chip's numbers: queued writes the server accepts, and failed ones. */
data class SyncCounts(val pending: Int, val failed: Int)

/** A change the server turned down, as the sheet lists it. [reason] is the wire text (`rls_denied`, …). */
data class FailedChange(val seq: Long, val table: String, val op: String, val rowId: String, val reason: String, val detail: String?)

// Writes (SPEC §6.1): the local row and the outbox row in one transaction, so the two cannot diverge. Callers kick sync.

/**
 * Upserts [row] (must carry `id`) into the local [table] and queues the SPEC §6.2 upsert. An existing local row keeps
 * the columns [row] does not name. Throws [DatabaseNotOpenException] when [householdId] is not the open household.
 */
suspend fun DatabaseRegistry.upsert(householdId: UUID, table: String, row: JsonObject, now: Instant = Instant.now()) {
    requireWritable(table)
    rowIdOf(row) // fail on a row without an id before the lock is taken
    withOpenFor(householdId) { db -> upsertIn(db, householdId, table, row, now) }
}

/** The one [upsert] write, on an open database: [DatabaseRegistry.upsert] and [HouseholdScope.upsert] both end here. */
internal fun upsertIn(db: HouseholdDatabase, householdId: UUID, table: String, row: JsonObject, now: Instant) {
    requireWritable(table)
    val rowId = rowIdOf(row)
    db.runInTransaction(Callable {
        storeUpsert(db.openHelper.writableDatabase, table, householdId, rowId, row, now)
    })
}

/**
 * [upsert] for many rows of one table in a single transaction (SHOP-11 "Add all"): every local row and every queued
 * mutation is stored, or, when one fails, none is. An empty list does nothing. Callers kick sync once afterwards.
 */
suspend fun DatabaseRegistry.upsertAll(householdId: UUID, table: String, rows: List<JsonObject>, now: Instant = Instant.now()) {
    requireWritable(table)
    if (rows.isEmpty()) return
    val ids = rows.map(::rowIdOf)
    withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            val raw = db.openHelper.writableDatabase
            rows.forEachIndexed { i, row -> storeUpsert(raw, table, householdId, ids[i], row, now) }
        })
    }
}

private fun rowIdOf(row: JsonObject): String =
    (row["id"] as? JsonPrimitive)?.contentOrNull ?: throw IllegalArgumentException("A row needs an id")

/** The one write both [upsert] and [upsertAll] make; the caller owns the transaction. */
private fun storeUpsert(raw: SupportSQLiteDatabase, table: String, householdId: UUID, rowId: String, row: JsonObject, now: Instant) {
    // Queue first: a local row that cannot be stored (NOT NULL) must take the queued mutation back with it.
    queue(raw, table, "upsert", rowId, sendableFields(table, row), now)
    writeLocal(raw, table, householdId, rowId, row)
}

/**
 * Stores rows the server already holds (the answer of `POST /tasks/{id}/done`): the local row is written or merged and nothing is
 * queued, because there is nothing to push. One transaction for all [rows] of one [table].
 */
suspend fun DatabaseRegistry.storeServerRows(householdId: UUID, table: String, rows: List<JsonObject>) {
    requireWritable(table)
    if (rows.isEmpty()) return
    val ids = rows.map(::rowIdOf)
    withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            val raw = db.openHelper.writableDatabase
            rows.forEachIndexed { i, row -> writeLocal(raw, table, householdId, ids[i], row) }
        })
    }
}

/**
 * Changes some columns of one row: updates the local row and queues a partial upsert (the server merges it, so a
 * rename made elsewhere survives). With [localOnly] only the local row changes, for columns the server does not hold.
 */
suspend fun DatabaseRegistry.patch(householdId: UUID, table: String, id: String, fields: JsonObject, now: Instant = Instant.now(), localOnly: Boolean = false) {
    requireWritable(table)
    withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            storePatch(db.openHelper.writableDatabase, table, id, fields, now, localOnly)
        })
    }
}

private fun storePatch(raw: SupportSQLiteDatabase, table: String, id: String, fields: JsonObject, now: Instant, localOnly: Boolean) {
    val cv = contentValues(raw, table, fields.without(setOf("id")))
    // A table with a local copy but no such row: nothing changed, so nothing is queued (a bare partial upsert would insert a bare row on the server).
    if (hasLocalTable(raw, table) && !rowExists(raw, table, id)) return
    if (cv.size() > 0) raw.update(table, SQLiteDatabase.CONFLICT_NONE, cv, "id = ?", arrayOf(id))
    // Nothing left after dropping server-owned columns (SPEC §6.2): nothing to send.
    val sendable = sendableFields(table, fields)
    if (!localOnly && sendable.isNotEmpty()) queue(raw, table, "upsert", id, sendable, now)
}

/**
 * PANT-16 AC3: sets `read_at` on every listed notice that is still unread and queues one `{ read_at }` upsert for each, all in one
 * transaction (the web `markRead`). Returns how many were marked; the caller kicks sync when it is above 0. Twin: iOS `markNoticesRead`.
 */
suspend fun DatabaseRegistry.markNoticesRead(householdId: UUID, ids: List<String>, now: Instant = Instant.now()): Int {
    requireWritable("notification")
    if (ids.isEmpty()) return 0
    return withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            val raw = db.openHelper.writableDatabase
            val fields = buildJsonObject { put("read_at", JsonPrimitive(syncStamp(now))) }
            var marked = 0
            for (id in ids) {
                val unread = raw.query("SELECT read_at FROM notification WHERE id = ?", arrayOf(id)).use { it.moveToFirst() && it.isNull(0) }
                if (!unread) continue
                storePatch(raw, "notification", id, fields, now, localOnly = false)
                marked += 1
            }
            marked
        })
    }
}

/** The `list_item` half of [writeItem]: a whole new row, or only the changed columns of an existing one. */
sealed interface ItemChange {
    data class Upsert(val row: JsonObject) : ItemChange
    data class Patch(val id: String, val fields: JsonObject) : ItemChange
}

/**
 * A `list_item` change and an optional new `item_price` row (SHOP-12) in ONE transaction: both local rows and both
 * queued mutations are stored, or, when one fails, none is. Nothing to do when both are null. Callers kick sync once
 * afterwards, so a push never runs ahead of the rows. Twin: iOS `HouseholdDatabase.writeItem`, web `saveWithPrice`.
 */
suspend fun DatabaseRegistry.writeItem(householdId: UUID, change: ItemChange?, price: JsonObject?, now: Instant = Instant.now()) {
    if (change == null && price == null) return
    requireWritable("list_item")
    requireWritable("item_price")
    val itemId = (change as? ItemChange.Upsert)?.let { rowIdOf(it.row) }
    val priceId = price?.let(::rowIdOf)
    withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            val raw = db.openHelper.writableDatabase
            when (change) {
                is ItemChange.Upsert -> storeUpsert(raw, "list_item", householdId, itemId!!, change.row, now)
                is ItemChange.Patch -> storePatch(raw, "list_item", change.id, change.fields, now, localOnly = false)
                null -> Unit
            }
            if (price != null) storeUpsert(raw, "item_price", householdId, priceId!!, price, now)
            Unit
        })
    }
}

/** Soft delete (`deleted_at`), locally and as a queued `delete`. */
suspend fun DatabaseRegistry.remove(householdId: UUID, table: String, id: String, now: Instant = Instant.now()) {
    requireWritable(table)
    withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            storeRemove(db.openHelper.writableDatabase, table, id, now)
        })
    }
}

/** The body of [remove], for a caller that has its own transaction (a pantry delete that queues a movement first). */
internal fun storeRemove(raw: SupportSQLiteDatabase, table: String, id: String, now: Instant) {
    if (hasLocalTable(raw, table) && !rowExists(raw, table, id)) return
    if (columnsOf(raw, table).contains("deleted_at")) {
        val cv = ContentValues().apply { put("deleted_at", DatabaseRegistry.stamp(now.atOffset(java.time.ZoneOffset.UTC))) }
        raw.update(table, SQLiteDatabase.CONFLICT_NONE, cv, "id = ?", arrayOf(id))
    }
    queue(raw, table, "delete", id, null, now)
}

/**
 * Moves a pantry quantity by [delta] (SPEC §6.2). Never write `pantry_item.quantity` directly. The local quantity changes
 * at once and the movement is queued in the same transaction, so the row and the outbox agree offline. The delta and the
 * resulting quantity are rounded to 3 decimals, so repeated taps leave no float noise. Twin: iOS `HouseholdDatabase.delta`.
 */
suspend fun DatabaseRegistry.delta(householdId: UUID, pantryItemId: String, delta: Double, reason: String, now: Instant = Instant.now()) {
    withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            applyDelta(db.openHelper.writableDatabase, pantryItemId, delta, reason, now)
        })
    }
}

/** PANT-15: the delta of a restock is the list quantity, or 1 when it has none (web `restockDelta`). */
fun restockDelta(quantity: Double?): Double = if (quantity != null && quantity > 0) quantity else 1.0

/**
 * PANT-15: Yes on "Restock pantry?". Queues one `restocked` delta against the live pantry item the list line came from and moves
 * the local quantity in the same transaction, offline too. False (and nothing written) when there is no live item. Twin: iOS `HouseholdDatabase.restock`.
 */
suspend fun DatabaseRegistry.restock(householdId: UUID, pantryItemId: String, quantity: Double?, now: Instant = Instant.now()): Boolean =
    withOpenFor(householdId) { db ->
        db.runInTransaction(Callable {
            val raw = db.openHelper.writableDatabase
            val live = raw.query("SELECT 1 FROM pantry_item WHERE id = ? AND deleted_at IS NULL", arrayOf(pantryItemId)).use { it.moveToFirst() }
            if (live) applyDelta(raw, pantryItemId, restockDelta(quantity), "restocked", now)
            live
        })
    }

/** The body of [delta], for a caller that has its own transaction (a read that decides the delta, or a delete). */
internal fun applyDelta(raw: SupportSQLiteDatabase, pantryItemId: String, delta: Double, reason: String, now: Instant) {
    val rounded = round3(delta)
    if ("quantity" in columnsOf(raw, "pantry_item")) {
        raw.execSQL("UPDATE pantry_item SET quantity = ROUND(COALESCE(quantity, 1) + ?, 3) WHERE id = ?", arrayOf<Any>(rounded, pantryItemId))
    }
    val data = buildJsonObject { put("field", "quantity"); put("delta", rounded); put("reason", reason) }
    queue(raw, "pantry_item", "delta", pantryItemId, data, now)
}

/** Rounds to 3 decimals, the precision of `pantry_item.quantity`. */
internal fun round3(value: Double): Double = Math.round(value * 1000.0) / 1000.0

/** The stored quantity of a pantry row: 0 when there is no such row, 1 when the row has no quantity yet (as [PantryItemRecord] reads it). Read inside the caller's transaction. */
internal fun pantryQuantity(raw: SupportSQLiteDatabase, id: String): Double =
    raw.query("SELECT quantity FROM pantry_item WHERE id = ?", arrayOf(id)).use { c -> if (!c.moveToFirst()) 0.0 else if (c.isNull(0)) 1.0 else c.getDouble(0) }

private fun requireWritable(table: String) = require(table in WRITABLE_TABLES) { "Not a syncable table: $table" }

private fun JsonObject.without(keys: Set<String>): JsonObject = JsonObject(filterKeys { it !in keys })

private fun queue(raw: SupportSQLiteDatabase, table: String, op: String, rowId: String, data: JsonObject?, now: Instant) {
    val cv = ContentValues().apply {
        put("id", UUID.randomUUID().toString())
        put("table_name", table)
        put("op", op)
        put("row_id", rowId)
        put("data", (data ?: JsonObject(emptyMap())).toString())
        put("client_ts", now.toString())
    }
    raw.insert("outbox", SQLiteDatabase.CONFLICT_ABORT, cv)
}

private fun hasLocalTable(raw: SupportSQLiteDatabase, table: String) = columnsOf(raw, table).isNotEmpty()

private fun rowExists(raw: SupportSQLiteDatabase, table: String, id: String): Boolean =
    raw.query("SELECT 1 FROM `$table` WHERE id = ?", arrayOf(id)).use { it.moveToFirst() }

private fun writeLocal(raw: SupportSQLiteDatabase, table: String, householdId: UUID, rowId: String, row: JsonObject) {
    val columns = columnsOf(raw, table)
    if (columns.isEmpty()) return // a table with no local copy yet (pantry, …): only the queued write matters
    val cv = contentValues(raw, table, row.without(setOf("id")))
    if ("household_id" in columns) cv.put("household_id", householdId.toString())
    if (rowExists(raw, table, rowId)) {
        if (cv.size() > 0) raw.update(table, SQLiteDatabase.CONFLICT_NONE, cv, "id = ?", arrayOf(rowId))
    } else {
        cv.put("id", rowId)
        raw.insert(table, SQLiteDatabase.CONFLICT_ABORT, cv)
    }
}

// JSON → SQLite

private val PLAIN_NAME = Regex("[a-z_][a-z0-9_]*")

private val columnCache = ConcurrentHashMap<String, Set<String>>()

/** The columns of a local table (empty when the table does not exist), read once per database file. */
internal fun columnsOf(raw: SupportSQLiteDatabase, table: String): Set<String> =
    // Pulled table names come from the server and go into SQL: only plain identifiers get that far (same gate as iOS).
    if (!PLAIN_NAME.matches(table)) emptySet() else columnCache.getOrPut("${raw.path}#$table") {
        raw.query("PRAGMA table_info(`$table`)").use { c ->
            val name = c.getColumnIndexOrThrow("name")
            buildSet { while (c.moveToNext()) add(c.getString(name)) }
        }
    }

/** [row]'s keys the local [table] has, as SQLite values. Unknown keys are ignored (a newer server may send more). */
internal fun contentValues(raw: SupportSQLiteDatabase, table: String, row: JsonObject): ContentValues {
    val columns = columnsOf(raw, table)
    return ContentValues().apply {
        row.forEach { (key, value) ->
            if (key !in columns) return@forEach
            val money = if (((table == "item_price" && key == "price") || (table == "asset" && key == "purchase_price") || (table == "maint_log" && key == "cost")) && value is JsonPrimitive && value !is JsonNull) value.content.toBigDecimalOrNull() else null
            // Money is stored as its canonical digit text, never through a Double (AGENTS.md §4); a pulled number or string lands the same.
            if (money != null) put(key, priceText(money)) else putJson(key, value)
        }
    }
}

private fun ContentValues.putJson(key: String, value: JsonElement) {
    when {
        value is JsonNull -> putNull(key)
        value is JsonPrimitive && value.isString ->
            put(key, if (key.endsWith("_at")) DatabaseRegistry.normalizeStamp(value.content) else value.content)
        value is JsonPrimitive -> {
            val bool = value.booleanOrNull
            val long = value.longOrNull
            val double = value.doubleOrNull
            when {
                bool != null -> put(key, if (bool) 1L else 0L)
                long != null -> put(key, long)
                double != null -> put(key, double)
                else -> put(key, value.content)
            }
        }
        else -> put(key, value.toString()) // arrays and objects are stored as JSON text
    }
}

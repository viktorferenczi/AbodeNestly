package com.abodenestly.scanner

import android.content.Context
import com.abodenestly.core.api.ProductLookupResult
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.NameKey
import com.abodenestly.sync.itemIdentity
import com.abodenestly.sync.patch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.URI
import java.util.UUID

/** SHOP-10 pure helpers. Twins: iOS `Barcode`, web `Barcode.ts`; keep the rules in step. */
object Barcode {
    const val CODE_ERROR = "Enter 8 to 14 digits"

    /** Same rule as the API (`api/_lib/products.ts`): 8 to 14 digits, no check-digit test. */
    fun isBarcode(code: String): Boolean = code.length in 8..14 && code.all { it in '0'..'9' }

    /**
     * A UPC-A code arrives from the camera as EAN-13 with a leading 0. Dropping it gives the 12-digit form that Open
     * Food Facts and the web client store. Camera reads only: a typed code is looked up as typed.
     */
    fun normalize(raw: String): String = if (raw.length == 13 && raw.startsWith("0")) raw.drop(1) else raw

    /** The product image is shown only for an https URL. */
    fun imageUrl(url: String?): String? {
        if (url == null) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        return url.takeIf { uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty() }
    }
}

/** A name typed for a code the API does not know (DESIGN C7 not-found). */
data class NameEntry(val code: String, val name: String)

/**
 * A lookup queued while offline: the item carries the code as its name until the lookup resolves. [table] is the row's
 * table: [LIST_ITEM] or [PANTRY_ITEM]. An entry queued before pantry scanning has none and is read as a list item.
 */
data class PendingLookup(val householdId: String, val itemId: String, val code: String, val table: String? = null) {
    val tableOrDefault: String get() = table ?: LIST_ITEM

    companion object {
        const val LIST_ITEM = "list_item"
        const val PANTRY_ITEM = "pantry_item"
    }
}

/**
 * The per-device name cache and the lookup queue (web: `localStorage`, iOS: `UserDefaults`). Both are JSON arrays under
 * the web keys. [read] and [write] are the one seam to the platform, so tests pass an in-memory pair and the app passes
 * [forContext]. One lock for the process: the scanner and the drainer both read-modify-write the same keys.
 */
class BarcodeStore(private val read: (String) -> String?, private val write: (String, String) -> Unit) {
    // An ordered array, not a map, so eviction follows insertion order whatever the codes look like.
    fun names(): List<NameEntry> = synchronized(LOCK) { load(NAMES_KEY) { o -> NameEntry(o.str("code") ?: return@load null, o.str("name") ?: return@load null) } }

    fun cachedName(code: String): String? = names().firstOrNull { it.code == code }?.name

    /** Remembers `code → name` on this device, newest last; the oldest entries beyond [NAMES_CAP] are dropped. */
    fun cacheName(code: String, name: String) = synchronized(LOCK) {
        val list = load(NAMES_KEY) { o -> NameEntry(o.str("code") ?: return@load null, o.str("name") ?: return@load null) }
            .filter { it.code != code } + NameEntry(code, name)
        save(NAMES_KEY, list.takeLast(NAMES_CAP).map { buildJsonObject { put("code", it.code); put("name", it.name) } })
    }

    fun pending(): List<PendingLookup> = synchronized(LOCK) { loadPending() }

    fun appendPending(entry: PendingLookup) = synchronized(LOCK) { savePending(loadPending() + entry) }

    /** Re-reads the queue first, since it may have grown while a lookup was in flight. */
    fun removePending(householdId: String, itemId: String) = synchronized(LOCK) {
        savePending(loadPending().filterNot { it.householdId == householdId && it.itemId == itemId })
    }

    private fun loadPending(): List<PendingLookup> = load(LOOKUPS_KEY) { o ->
        PendingLookup(o.str("householdId") ?: return@load null, o.str("itemId") ?: return@load null, o.str("code") ?: return@load null, o.str("table"))
    }

    private fun savePending(list: List<PendingLookup>) =
        save(
            LOOKUPS_KEY,
            // `table` is written only when set, so an entry for a list item stays what SHOP-10 stored.
            list.map { buildJsonObject { put("householdId", it.householdId); put("itemId", it.itemId); put("code", it.code); it.table?.let { t -> put("table", t) } } },
        )

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Reads entry by entry, so one bad entry does not drop the rest. */
    private fun <T : Any> load(key: String, entry: (JsonObject) -> T?): List<T> {
        val array = runCatching { Json.parseToJsonElement(read(key) ?: return emptyList()) as? JsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { (it as? JsonObject)?.let(entry) }
    }

    private fun save(key: String, entries: List<JsonObject>) {
        // The cache and the queue are conveniences; the list item itself is already stored.
        runCatching { write(key, buildJsonArray { entries.forEach { add(it) } }.toString()) }
    }

    companion object {
        const val NAMES_KEY = "abodenestly.barcodeNames"
        const val LOOKUPS_KEY = "abodenestly.barcodeLookups"
        const val NAMES_CAP = 200
        private val LOCK = Any()
        private const val PREFS = "abodenestly.barcode"

        fun inMemory(): BarcodeStore {
            val map = HashMap<String, String>()
            return BarcodeStore({ synchronized(map) { map[it] } }, { k, v -> synchronized(map) { map[k] = v } })
        }

        /** SharedPreferences, private to the app (the queue is device-local, like web's `localStorage`). */
        fun forContext(context: Context): BarcodeStore {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return BarcodeStore({ prefs.getString(it, null) }, { k, v -> prefs.edit().putString(k, v).apply() })
        }
    }
}

/**
 * What one drain asks for. [tables] are the tables whose entries may be resolved now: a module that is switched off
 * never has its table written (its entries wait). [onRenamed] runs after a pass renamed at least one item, so the change is pushed.
 */
class DrainRequest(
    val database: DatabaseRegistry,
    val householdId: UUID,
    val lookup: suspend (String) -> ProductLookupResult,
    val isOnline: () -> Boolean,
    val store: BarcodeStore,
    val onRenamed: suspend () -> Unit = {},
    val tables: Set<String> = setOf(PendingLookup.LIST_ITEM, PendingLookup.PANTRY_ITEM),
)

/** The household whose queue is draining is no longer the open one (a switch during the pass). */
class HouseholdClosedException : IllegalStateException("The household closed during the drain")

/**
 * Resolves the queued lookups. Twins: iOS `BarcodeLookupDrainer`, web `drainLookups`.
 *
 * A product renames the item and sets its barcode, but only while the item still exists and is still named after the
 * code, so a rename by the person wins. A 404 or any other non-transient result drops the entry; a network failure or
 * 502 keeps it for the next drain. Entries of other households wait until that household is open.
 * A call during a pass is remembered (the latest one wins) and runs as one more pass when the current one ends, even if
 * it threw (a household switch closes the database). For the same household that pass skips the entries that just
 * failed transiently, so they are not fetched twice back to back.
 */
class BarcodeLookupDrainer(private val now: () -> java.time.Instant = java.time.Instant::now) {
    companion object {
        /** One per process: the scanner screen and the app shell both feed the same queue. */
        val shared = BarcodeLookupDrainer()
    }

    private var running = false
    private var latest: DrainRequest? = null

    /** Runs a follow-up whose pass was cancelled before it could pick it up; it outlives the cancelled caller. */
    private val handoff = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    suspend fun drain(request: DrainRequest) {
        synchronized(this) {
            if (running) {
                latest = request
                return
            }
            running = true
        }
        var failure: Exception? = null
        var released = false
        try {
            var current: DrainRequest? = request
            var skip = emptySet<String>()
            while (current != null) {
                val pass: DrainRequest = current
                synchronized(this) { latest = null }
                var failedNow = emptySet<String>()
                try {
                    failedNow = run(pass, skip)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (pass === request) failure = e
                }
                // A call during the pass may have set it. Deciding to stop and letting go happen together, so a call
                // that arrives in between is either seen here or starts its own drain.
                val next = synchronized(this) {
                    latest.also {
                        if (it == null) {
                            running = false
                            released = true
                        }
                    }
                }
                skip = if (next != null && next.householdId == pass.householdId) failedNow else emptySet()
                current = next
            }
        } finally {
            if (!released) {
                val orphan = synchronized(this) {
                    running = false
                    latest.also { latest = null }
                }
                // Cancelled (a household switch cancels its effect) after a follow-up handed itself over and returned:
                // run that request on its own, or it would be lost until the next sync or reconnect.
                if (orphan != null) {
                    handoff.launch {
                        try {
                            drain(orphan)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Like any drain, a failed follow-up keeps its entries for the next one.
                        }
                    }
                }
            }
        }
        failure?.let { throw it }
    }

    /** One pass over the queue; returns the item ids that failed transiently. */
    private suspend fun run(request: DrainRequest, skip: Set<String>): Set<String> {
        val failedNow = HashSet<String>()
        if (!request.isOnline()) return failedNow
        if (request.database.current.value != request.householdId) throw HouseholdClosedException()
        val household = request.householdId.toString()
        var renamed = false
        for (entry in request.store.pending().filter { it.householdId == household && it.itemId !in skip && it.tableOrDefault in request.tables }) {
            val result = lookupSafely(request.lookup, entry.code)
            // Keep the entry only for failures that can pass; anything else would be retried forever.
            if (result is ProductLookupResult.Offline) {
                failedNow += entry.itemId
                continue
            }
            if (result is ProductLookupResult.Found) {
                // A switch during the lookup must not read the other household's file as "no such item".
                if (request.database.current.value != request.householdId) throw HouseholdClosedException()
                val item = request.database.itemIdentity(request.householdId, entry.tableOrDefault, entry.itemId)
                if (item != null && item.deletedAt == null && item.name == entry.code) {
                    val product = result.product
                    // name_key is local only: patch writes it locally and never queues it (SPEC §6.2).
                    val fields = buildJsonObject {
                        put("name", product.name)
                        put("barcode", product.barcode)
                        put("name_key", NameKey.make(product.name))
                    }
                    request.database.patch(request.householdId, entry.tableOrDefault, entry.itemId, fields, now())
                    renamed = true
                }
            }
            request.store.removePending(entry.householdId, entry.itemId)
        }
        if (renamed) request.onRenamed()
        return failedNow
    }
}

/** A lookup that throws is read like the API would have answered: a network error passes by itself, anything else does not. */
internal suspend fun lookupSafely(lookup: suspend (String) -> ProductLookupResult, code: String): ProductLookupResult = try {
    lookup(code)
} catch (e: CancellationException) {
    throw e
} catch (e: IOException) {
    ProductLookupResult.Offline
} catch (e: Exception) {
    ProductLookupResult.Failed
}

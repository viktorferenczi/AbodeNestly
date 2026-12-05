package com.abodenestly.pantry

import androidx.lifecycle.ViewModel
import com.abodenestly.sync.CategoryRecord
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LocationRecord
import com.abodenestly.sync.PantryHistorySource
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.sync.UnitConversionRecord
import com.abodenestly.sync.putUnitConversion
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.ApiService
import com.abodenestly.sync.UsageMovement
import com.abodenestly.sync.addPantryItem
import com.abodenestly.sync.consumePantryItem
import com.abodenestly.core.api.ProductLookupResult
import com.abodenestly.core.attachments.AttachmentEntity
import com.abodenestly.core.attachments.AttachmentPicker
import com.abodenestly.scanner.BarcodeScannerModel
import com.abodenestly.scanner.BarcodeStore
import com.abodenestly.scanner.PendingLookup
import com.abodenestly.scanner.ScannerDevice
import com.abodenestly.sync.createCategory
import com.abodenestly.sync.createLocation
import com.abodenestly.sync.createPantryItem
import com.abodenestly.sync.deleteCategory
import com.abodenestly.sync.finishPantryItem
import com.abodenestly.sync.renameLocation
import com.abodenestly.sync.updateCategory
import com.abodenestly.sync.updatePantryItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** The D2 sheet, when open. [Edit] holds the row as it was when the sheet opened, so a pull cannot change which columns the save writes. */
sealed interface ItemSheetState {
    /** A new item, starting in [locationId] (null: No location). */
    data class New(val locationId: String?) : ItemSheetState

    data class Edit(val item: PantryItemRecord) : ItemSheetState
}

/**
 * How an item is finished: D1's delete, or D3's Used and Discard (PANT-05). A delete and a discard both queue a `discarded`
 * movement; they differ in the toast. Twin: iOS `FinishReason`.
 */
enum class FinishReason(val verb: String) {
    Deleted("Deleted"),
    Used("Used"),
    Discarded("Discarded");

    /** The movement reason queued with what is left. */
    val movement: String get() = if (this == Used) "used" else "discarded"
}

/** A finish inside its undo window. The row is already hidden and is soft-deleted when the window ends (DESIGN A6). Named for D1's delete, which it began as. */
data class PendingItemDelete(val id: String, val name: String, val reason: FinishReason = FinishReason.Deleted) {
    /** "Deleted Milk", "Used Milk" or "Discarded Milk". */
    val message: String get() = "${reason.verb} $name"
}

/**
 * What D1, D2 and D4 show. [loaded] is false until the locations, the categories and the items were all read, so nothing flashes
 * (a screen that waits for one stream only shows the other's empty state first). [categories] are every stored category,
 * soft-deleted ones flagged: D4 lists [Categories.rows] of them and D2 names a deleted one it still points at.
 * [rows] are the live locations, defaults first in kind order, then by name, each with its live item count. [items] are
 * the live items without those waiting to be deleted. [pending] are the Undo toasts (newest first). [sheet] is the D2
 * sheet, when open. [today] is the local date the expiry captions are read against.
 */
data class PantryUiState(
    val rows: List<LocationRow> = emptyList(),
    val loaded: Boolean = false,
    val online: Boolean = true,
    val items: List<PantryItemRecord> = emptyList(),
    val pending: List<PendingItemDelete> = emptyList(),
    val sheet: ItemSheetState? = null,
    val today: LocalDate = LocalDate.of(1970, 1, 1),
    /** The trimmed search text once its debounce has passed (PANT-06); blank means no search. [items] are not filtered by it. */
    val query: String = "",
    val categories: List<CategoryRecord> = emptyList(),
    /** PANT-13: the household's unit conversions, for D4's list and D2's converted figure. */
    val unitConversions: List<UnitConversionRecord> = emptyList(),
) {
    val isDefaultsOnly: Boolean get() = Locations.isDefaultsOnly(rows)

    /** D4's Categories `defaults-only` state (PANT-08). */
    val categoriesDefaultsOnly: Boolean get() = Categories.isDefaultsOnly(categories)
}

private data class Controls(val waiting: Waiting, val sheet: ItemSheetState?, val query: String)

/**
 * Deletes waiting out their window, those whose write has begun (no toast and no Undo, row still hidden), and those
 * [settling]: written, but the item read has not re-emitted without the row yet, so the row stays hidden until it does.
 */
private data class Waiting(
    val pending: List<PendingItemDelete> = emptyList(),
    val writing: Set<String> = emptySet(),
    val settling: Set<String> = emptySet(),
)

/**
 * DESIGN D1 (items and the location segment), D2 (item sheet) and D4 (Locations). One view model serves all three
 * screens, so only one observation of the local rows runs while Pantry settings is open over the overview, and a rename
 * shows on the segment at once. Reads only the local database, so it works offline; every write goes through the outbox in
 * one local transaction and then [kick]s sync. A location cannot be deleted: items reference them. A delete of an item
 * waits [PantryItems.UNDO_MILLIS] (through [delayer], so tests do not wait in real time) before it is written; Undo inside
 * the window writes nothing. Twins: iOS `PantrySettingsModel` and `PantryItemsModel`, web `PantryOverview.tsx`.
 */
class PantryViewModel(
    private val householdId: UUID,
    private val database: DatabaseRegistry,
    private val kick: suspend () -> Unit,
    isOnline: StateFlow<Boolean>,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val delayer: suspend (Long) -> Unit = { delay(it) },
    private val today: () -> LocalDate = { LocalDate.now() },
    /** The search debounce wait, apart from [delayer] so a test can hold the undo window and the search apart. */
    private val searchDelayer: suspend (Long) -> Unit = { delay(it) },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    /** PANT-13: writes a unit conversion straight to the server (the table has no `id`, so `/sync` cannot carry it); `null` makes every conversion save fail. */
    private val api: ApiService? = null,
) : ViewModel(scope) {
    /** A write is running: a second tap on Save does nothing. */
    private val busy = AtomicBoolean(false)

    private val waiting = MutableStateFlow(Waiting())
    private val sheet = MutableStateFlow<ItemSheetState?>(null)

    /** Deletes still inside their window, by item id. A delete leaves this map when it is undone, flushed or written. */
    private val timers = ConcurrentHashMap<String, Job>()

    /** Ids whose write has begun, so the timer and a flush can never both queue it. */
    private val committing = ConcurrentHashMap.newKeySet<String>()

    /** `null` until the first read of the open household's rows. */
    private val source: Flow<List<LocationRecord>?> = flow {
        emit(null)
        emitAll(database.locationRows(householdId))
    }

    private val categorySource: Flow<List<CategoryRecord>?> = flow {
        emit(null)
        emitAll(database.categoryRows(householdId))
    }

    /** The categories and the unit conversions, read together; conversions start empty so they never hold up `loaded`. */
    private val lookups: Flow<Pair<List<CategoryRecord>?, List<UnitConversionRecord>>> = combine(
        categorySource,
        flow {
            emit(emptyList())
            emitAll(database.unitConversionRows(householdId))
        },
    ) { categories, conversions -> categories to conversions }

    private val itemSource: Flow<List<PantryItemRecord>?> = flow {
        emit(null)
        emitAll(database.pantryItemRows(householdId))
    }

    // Declared before [state], which closes the stepper when a search hides its row.
    private val adjustingId = MutableStateFlow<String?>(null)

    // --- search (D1, PANT-06) ---

    private val searchTextFlow = MutableStateFlow("")
    private val queryFlow = MutableStateFlow("")
    private var searchJob: Job? = null

    /** What the search field shows, typed or not yet applied. */
    val searchText: StateFlow<String> = searchTextFlow

    /**
     * Sets the field text. The trimmed text becomes the query [PantryItems.SEARCH_DEBOUNCE_MS] later, so typing does not
     * re-filter on every key; a blank text applies at once, so clearing the field never waits. Twin: iOS `PantryItemsModel`.
     */
    fun setSearch(text: String) {
        searchTextFlow.value = text
        val trimmed = text.trim()
        synchronized(this) {
            searchJob?.cancel()
            searchJob = null
            if (trimmed.isEmpty()) {
                queryFlow.value = ""
                return
            }
            searchJob = scope.launch {
                searchDelayer(PantryItems.SEARCH_DEBOUNCE_MS)
                ensureActive()
                queryFlow.value = trimmed
            }
        }
    }

    /** D2's History for [itemId] (PANT-07): the local movements and queued deltas, from the local database only, so it reads offline. */
    fun history(itemId: String): Flow<PantryHistorySource> = database.pantryHistory(householdId, itemId)

    /** D5's Usage (PANT-11): every movement of the household, pulled or queued, from the local database only. `null` until the first read. */
    val usageMovements: Flow<List<UsageMovement>?> = flow {
        emit(null)
        emitAll(database.pantryUsageMovements(householdId))
    }

    /** The clock Usage reads "now" from, the same one the view model stamps its writes with. */
    fun clockNow(): Instant = now()

    private val controls = combine(waiting, sheet, queryFlow) { w, s, q -> Controls(w, s, q) }

    /** One upstream however many screens collect it; it stops five seconds after the last one goes away. */
    val state: StateFlow<PantryUiState> = combine(source, itemSource, lookups, isOnline, controls) { records, stored, lookup, online, control ->
        val (stockedCategories, conversions) = lookup
        val wait = control.waiting
        val open = control.sheet
        val hidden = wait.pending.mapTo(HashSet()) { it.id } + wait.writing + wait.settling
        // A settling delete is done once the read no longer has the row; clearing re-runs this combine, harmlessly.
        if (stored != null && wait.settling.any { id -> stored.none { it.id == id } }) {
            waiting.update { w -> w.copy(settling = w.settling.filterTo(HashSet()) { id -> stored.any { it.id == id } }) }
        }
        val items = stored.orEmpty().filter { it.id !in hidden }
        // An open edit sheet closes when a pull (or anything else) soft-deletes its row; its own delete closed it already.
        if (stored != null && open is ItemSheetState.Edit && stored.none { it.id == open.item.id }) sheet.compareAndSet(open, null)
        // An open stepper closes only when the search hides its row, so typing never leaves a stepper on a row that is gone.
        if (control.query.isNotEmpty()) {
            val shown = PantryItems.filter(items, control.query)
            adjustingId.update { id -> if (id != null && shown.none { it.id == id }) null else id }
        }
        val counts = items.groupingBy { it.locationId }.eachCount()
        PantryUiState(
            rows = Locations.rows(records.orEmpty()).map { it.copy(items = counts[it.id] ?: 0) },
            loaded = records != null && stored != null && stockedCategories != null,
            online = online,
            items = items,
            pending = wait.pending.filter { it.id !in wait.writing },
            sheet = open,
            today = today(),
            query = control.query,
            categories = stockedCategories.orEmpty(),
            unitConversions = conversions,
        )
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), PantryUiState(online = isOnline.value, today = today()))

    // --- the row stepper (D1) ---

    /** The one row whose inline stepper is open, if any (DESIGN D1). Opening another row closes this one. */
    val adjusting: StateFlow<String?> = adjustingId

    /** Opens the stepper on [id], or closes it when it is the open one. */
    fun toggleAdjust(id: String) {
        adjustingId.update { open -> if (open == id) null else id }
    }

    /**
     * Minus: one unit as `used` (never more than is left), then a sync kick. At 0 or less nothing is written. Each tap is its own
     * movement. A failed write is swallowed, as a row delete is.
     */
    fun consumeOne(id: String) {
        scope.launch {
            if (attempt { database.consumePantryItem(householdId, id, now()) }) kick()
        }
    }

    /** Plus: one unit as `added`, then a sync kick. */
    fun addOne(id: String) {
        scope.launch {
            if (attempt { database.addPantryItem(householdId, id, now()); true }) kick()
        }
    }

    // --- the D2 sheet ---

    /** Opens D2 as `new`, starting in [selected] (the first location in D1 order under All). */
    fun openNew(selected: String?) {
        sheet.value = ItemSheetState.New(selected ?: state.value.rows.firstOrNull()?.id)
    }

    /** Opens D2 for [item], as it is now. */
    fun open(item: PantryItemRecord) {
        sheet.value = ItemSheetState.Edit(item)
    }

    fun closeSheet() {
        sheet.value = null
    }

    // --- locations (D4) ---

    /**
     * Saves a new location and returns its id, or null when the name is not valid, a write is already running or the
     * write failed. The location exists locally and in the outbox before this returns (AC4); a write that has started
     * finishes even if the caller is cancelled.
     */
    suspend fun add(name: String, kind: LocationKind): String? {
        if (Locations.validate(name, state.value.rows) != null) return null
        if (!busy.compareAndSet(false, true)) return null
        try {
            val id = newId()
            if (!write { database.createLocation(householdId, name, kind.wire, now(), id) }) return null
            kick()
            return id
        } finally {
            busy.set(false)
        }
    }

    /**
     * Renames a location; only `name` is written and queued. A name equal to the current one writes nothing and does not
     * kick sync. True when the sheet may close, false when the name is not valid, a write is already running or the write failed.
     */
    suspend fun rename(id: String, name: String): Boolean {
        val rows = state.value.rows
        val current = rows.firstOrNull { it.id == id } ?: return false
        if (Locations.validate(name, rows, exceptId = id) != null) return false
        if (name.trim() == current.name) return true
        if (!busy.compareAndSet(false, true)) return false
        try {
            if (!write { database.renameLocation(householdId, id, name, now()) }) return false
            kick()
            return true
        } finally {
            busy.set(false)
        }
    }

    // --- categories (D4, PANT-08) ---

    /**
     * Saves a new category and returns its id, or null when the name is not valid, a write is already running or the write
     * failed. [shelfDays] is null for no shelf life, otherwise 1 to 3650; anything else is refused and queues nothing. The category exists locally and in the outbox before this returns (AC4).
     */
    suspend fun addCategory(name: String, shelfDays: Int?): String? {
        if (Categories.validate(name, state.value.categories) != null || !Categories.validShelfDays(shelfDays)) return null
        if (!busy.compareAndSet(false, true)) return null
        try {
            val id = newId()
            if (!write { database.createCategory(householdId, name, shelfDays, now(), id) }) return null
            kick()
            return id
        } finally {
            busy.set(false)
        }
    }

    /**
     * Saves an edit of category [id]; only the changed columns (`name`, `default_shelf_days`) are written and queued. An unchanged
     * save writes nothing and does not kick sync. True when the sheet may close, false when the name or shelf days are not valid, the category
     * is gone, a write is already running or the write failed.
     */
    suspend fun saveCategory(id: String, name: String, shelfDays: Int?): Boolean {
        val all = state.value.categories
        val current = all.firstOrNull { it.id == id && !it.isDeleted } ?: return false
        if (Categories.validate(name, all, exceptId = id) != null || !Categories.validShelfDays(shelfDays)) return false
        val changes = LinkedHashMap<String, JsonElement>()
        if (name.trim() != current.name) changes["name"] = JsonPrimitive(name.trim())
        if (shelfDays != current.defaultShelfDays) changes["default_shelf_days"] = if (shelfDays == null) JsonNull else JsonPrimitive(shelfDays)
        if (changes.isEmpty()) return true
        if (!busy.compareAndSet(false, true)) return false
        try {
            if (!attempt { database.updateCategory(householdId, id, JsonObject(changes), now()) }) return false
            kick()
            return true
        } finally {
            busy.set(false)
        }
    }

    /** Soft-deletes category [id]. Items keep their `category_id`; D2 then names it "(deleted)". True when it was written. */
    suspend fun removeCategory(id: String): Boolean {
        if (state.value.categories.none { it.id == id && !it.isDeleted }) return false
        if (!busy.compareAndSet(false, true)) return false
        try {
            if (!write { database.deleteCategory(householdId, id, now()) }) return false
            kick()
            return true
        } finally {
            busy.set(false)
        }
    }

    // --- unit conversions (D4, PANT-13) ---

    /**
     * Saves one conversion: a direct write to the server (SPEC §7: `unit_conversion` has no `id`, so `/sync` cannot carry it), then, once
     * that succeeds, the local row so the list updates at once. The units are trimmed; a pair that exists gets the new factor. Nothing is
     * queued. True when the sheet may close; false, with nothing written locally, when the input is not valid, a write is already running,
     * there is no API, or the server did not accept it, which includes being offline.
     */
    suspend fun saveConversion(from: String, to: String, factor: Double): Boolean {
        val api = api ?: return false
        val fromUnit = from.trim()
        val toUnit = to.trim()
        if (!factor.isFinite() || factor <= 0.0 || Units.validate(fromUnit, toUnit, FactorParse.Value(factor)) != null) return false
        if (!busy.compareAndSet(false, true)) return false
        try {
            if (api.upsertUnitConversion(householdId, fromUnit, toUnit, factor) !is ApiResult.Success) return false
            // The server has it; if the local write fails the next pull brings the row.
            write { database.putUnitConversion(householdId, UnitConversionRecord(fromUnit, toUnit, factor)) }
            return true
        } finally {
            busy.set(false)
        }
    }

    // --- items (D1, D2) ---

    /**
     * Stores a new item and returns its id, or null when the name is blank, the threshold is not a number, a write is already running or the write
     * failed (the sheet then stays open with its own message). The item exists locally and in the outbox before this
     * returns (AC4). The upsert carries no `quantity`: the server owns it.
     */
    suspend fun createItem(draft: ItemDraft): String? {
        if (PantryItems.validate(draft.name) != null || PantryItems.validateThreshold(draft.lowThreshold) != null) return null
        if (!busy.compareAndSet(false, true)) return null
        try {
            val id = newId()
            val fields = PantryItems.fields(draft, state.value.rows, today())
            if (!write { database.createPantryItem(householdId, fields, now(), id) }) return null
            kick()
            return id
        } finally {
            busy.set(false)
        }
    }

    // --- Barcode scan (PANT-09) ---

    /**
     * Adds a scanned or looked-up item and returns its id (null when the name is blank, a write is already running or the
     * write failed). Only the name, the place (the [locationId] when it still exists, else the first one) and today are
     * set; the rest are the D2 defaults. [barcode] only for a product a lookup found (the foreign key needs its row).
     * [beforeKick] runs after the row is stored and before sync is kicked, so a lookup queued there is seen by the drain
     * that follows that sync run. The whole write finishes even if the scanner closes meanwhile.
     */
    suspend fun addScanned(name: String, barcode: String?, locationId: String?, beforeKick: (String) -> Unit = {}): String? {
        val rows = state.value.rows
        // A place that was deleted meanwhile (or none chosen) falls back to the first one, as "+" does.
        val draft = ItemDraft(name = name, locationId = locationId?.takeIf { id -> rows.any { it.id == id } } ?: rows.firstOrNull()?.id)
        if (PantryItems.validate(draft.name) != null) return null
        if (!busy.compareAndSet(false, true)) return null
        try {
            val id = newId()
            val fields = PantryItems.fields(draft, rows, today())
            // Closing the scanner mid-add must not leave a stored row without its queued lookup, so the row, the hook and the kick all finish.
            return withContext(NonCancellable) {
                if (!write { database.createPantryItem(householdId, fields, now(), id, barcode) }) return@withContext null
                beforeKick(id)
                kick()
                id
            }
        } finally {
            busy.set(false)
        }
    }

    /** The household's database registry, for the photo control (PANT-10), which reads the attachment rows itself. */
    internal val registry: DatabaseRegistry get() = database

    /** The household this model serves, for the photo control (PANT-10). */
    internal val household: UUID get() = householdId

    /** PANT-10: the photo control's picker for [itemId]: photos only, queued in this household's database, signed only once the item row is pushed. */
    internal fun photoPicker(itemId: String, setup: PantryPhotoSetup): AttachmentPicker = AttachmentPicker(
        householdId = householdId,
        entity = AttachmentEntity.PantryItem,
        entityId = UUID.fromString(itemId),
        userId = setup.userId,
        photoOnly = true,
        registry = database,
        api = setup.api,
        isOnline = { state.value.online },
    )

    /** The scanner for the place [selected] reads when an item is added (null is All, the first place): its adds go through [addScanned]; offline is read from this screen's connectivity. */
    fun makeScanner(
        selected: () -> String?,
        device: ScannerDevice,
        lookup: suspend (String) -> ProductLookupResult,
        store: BarcodeStore,
        scannerScope: CoroutineScope,
    ): BarcodeScannerModel = BarcodeScannerModel(
        householdId = householdId.toString(),
        device = device,
        lookup = lookup,
        isOnline = { state.value.online },
        store = store,
        add = { name, barcode, beforeKick -> addScanned(name, barcode, selected(), beforeKick) },
        scope = scannerScope,
        pendingTable = PendingLookup.PANTRY_ITEM,
    )

    /**
     * Saves an edit against [before], the row as the sheet opened. Only the changed columns are written and queued; an
     * unchanged save writes nothing and does not kick sync. True when the sheet may close.
     */
    suspend fun saveItem(before: PantryItemRecord, draft: ItemDraft): Boolean {
        if (PantryItems.validate(draft.name) != null || PantryItems.validateThreshold(draft.lowThreshold) != null) return false
        val changes = PantryItems.changes(before, PantryItems.fields(draft, state.value.rows, today()))
        if (changes.isEmpty()) return true
        if (!busy.compareAndSet(false, true)) return false
        try {
            if (!write { database.updatePantryItem(householdId, before.id, changes, now()) }) return false
            kick()
            return true
        } finally {
            busy.set(false)
        }
    }

    // --- delete with undo (DESIGN A6) ---

    /** D1's delete: [finish] with [FinishReason.Deleted]. */
    fun delete(item: PantryItemRecord) = finish(item, FinishReason.Deleted)

    /**
     * The row leaves the list now; what is left is queued as a movement for [reason] and the item is soft-deleted after the
     * undo window, unless [undo] comes first. Closes its sheet.
     */
    fun finish(item: PantryItemRecord, reason: FinishReason) {
        sheet.update { open -> if (open is ItemSheetState.Edit && open.item.id == item.id) null else open }
        adjustingId.update { open -> if (open == item.id) null else open }
        // A delete whose write has begun has nothing left to wait for.
        if (item.id in committing) return
        // A second delete of the same item replaces the first, so only one write is ever queued.
        timers.remove(item.id)?.cancel()
        waiting.update { w -> w.copy(pending = listOf(PendingItemDelete(item.id, item.name, reason)) + w.pending.filter { it.id != item.id }) }
        // Lazy, so the job is registered before it can run (a dispatcher that runs it at once would otherwise finish first).
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delayer(PantryItems.UNDO_MILLIS)
            // A cancelled wait (Undo, flush, a second delete) must not write, whatever the injected delayer did.
            ensureActive()
            timers.remove(item.id)
            commit(item.id, kickAfter = true)
        }
        timers[item.id] = job
        job.start()
    }

    /** Undo inside the window: nothing was written. Once the window ends the write has begun and Undo is gone. */
    fun undo(id: String) {
        val job = timers.remove(id) ?: return
        job.cancel()
        waiting.update { w -> w.copy(pending = w.pending.filter { it.id != id }) }
    }

    /** Leaving the screen or the app writes what is still waiting rather than dropping it. Fire and forget; see [flushNow]. */
    fun flush() {
        scope.launch { flushNow() }
    }

    /**
     * Writes every delete still inside its window and returns once the local writes are done (the kick that follows runs
     * on its own, so a slow network never holds the caller). The household switch awaits this before it opens the next
     * household's file: a delete that waited for the timer past the switch would find its own household closed and be
     * dropped. A delete whose write has already begun is waited for rather than started twice.
     */
    suspend fun flushNow() {
        val ids = waiting.value.pending.map { it.id }
        ids.forEach { timers.remove(it)?.cancel() }
        // Cancelling the caller (or the scope) mid-flush must not leave the rest of the deletes unwritten.
        val wrote = withContext(NonCancellable) { ids.map { id -> commit(id) } }
        if (wrote.any { it }) scope.launch { kick() }
    }

    /** True when this call wrote the delete (so the caller kicks); false when it was already being written, or failed. */
    private suspend fun commit(id: String, kickAfter: Boolean = false): Boolean {
        if (!committing.add(id)) {
            // The timer got there first: wait for its write instead of racing it.
            waiting.first { w -> id !in w.writing && w.pending.none { it.id == id } }
            return false
        }
        try {
            val reason = waiting.value.pending.firstOrNull { it.id == id }?.reason ?: FinishReason.Deleted
            // A write that has started finishes even when the view model is cleared right after a flush (back out of the app).
            val wrote = withContext(NonCancellable) {
                waiting.update { w -> w.copy(writing = w.writing + id) }
                // Scoped to this household: after a switch the registry refuses it and nothing is touched.
                val stored = write { database.finishPantryItem(householdId, id, reason.movement, now()) }
                // The row stays hidden until the write is done and the read has dropped it, so it never flickers back.
                // A failed write settles nothing: the row reappears.
                waiting.update { w ->
                    w.copy(
                        pending = w.pending.filter { it.id != id },
                        writing = w.writing - id,
                        settling = if (stored) w.settling + id else w.settling,
                    )
                }
                stored
            }
            if (wrote && kickAfter) kick()
            return wrote
        } finally {
            committing.remove(id)
        }
    }

    /** Runs a local write; false when it could not be stored. Only a save in the sheet shows that, so the timer path swallows it. */
    private suspend fun write(block: suspend () -> Unit): Boolean = withContext(NonCancellable) {
        try {
            block()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /** Runs a local write that says whether it wrote anything; false when it did not or could not be stored. */
    private suspend fun attempt(block: suspend () -> Boolean): Boolean = withContext(NonCancellable) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
}

package com.abodenestly.pantry

import androidx.lifecycle.ViewModel
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LocationRecord
import com.abodenestly.sync.createLocation
import com.abodenestly.sync.renameLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What D1 and D4 show. [loaded] is false until the first read, so nothing flashes. [rows] are the live locations, defaults
 * first in kind order, then by name.
 */
data class PantryUiState(
    val rows: List<LocationRow> = emptyList(),
    val loaded: Boolean = false,
    val online: Boolean = true,
) {
    val isDefaultsOnly: Boolean get() = Locations.isDefaultsOnly(rows)
}

/**
 * DESIGN D1 (location segment) and D4 (Locations). One view model serves both screens, so only one observation of the
 * local rows runs while Pantry settings is open over the overview, and a rename shows on the segment at once. Reads only
 * the local database, so it works offline; every write goes through the outbox in one local transaction and then [kick]s
 * sync. There is no delete: items reference locations (PANT-02). Twins: iOS `PantrySettingsModel`, web `PantrySettings.tsx`.
 */
class PantryViewModel(
    private val householdId: UUID,
    private val database: DatabaseRegistry,
    private val kick: suspend () -> Unit,
    isOnline: StateFlow<Boolean>,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {
    /** A write is running: a second tap on Save does nothing. */
    private val busy = AtomicBoolean(false)

    /** `null` until the first read of the open household's rows. */
    private val source: Flow<List<LocationRecord>?> = flow {
        emit(null)
        emitAll(database.locationRows(householdId))
    }

    /** One upstream however many screens collect it; it stops five seconds after the last one goes away. */
    val state: StateFlow<PantryUiState> = combine(source, isOnline) { records, online ->
        PantryUiState(rows = Locations.rows(records.orEmpty()), loaded = records != null, online = online)
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), PantryUiState(online = isOnline.value))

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
}

package com.abodenestly.maintenance

import androidx.lifecycle.ViewModel
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.HouseRecord
import com.abodenestly.sync.patch
import com.abodenestly.sync.upsert
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID

/** What the E12 screen shows. [loaded] is false until the first read, so the form does not flash before the list. */
data class HouseUiState(
    val houses: List<HouseRecord> = emptyList(),
    val loaded: Boolean = false,
    val online: Boolean = true,
    val writeFailed: Boolean = false,
)

/**
 * DESIGN E12. Reads only the local database, so it works offline; every write goes through the outbox in one local
 * transaction and then [kick]s sync. Twins: iOS `HouseModel`, web `House.tsx`.
 */
class HouseViewModel(
    private val householdId: UUID,
    private val database: DatabaseRegistry,
    private val kick: suspend () -> Unit,
    isOnline: StateFlow<Boolean>,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {
    private val mutableState = MutableStateFlow(HouseUiState(online = isOnline.value))
    val state: StateFlow<HouseUiState> = mutableState.asStateFlow()

    init {
        scope.launch { database.observeHouses(householdId).collect { rows -> mutableState.update { it.copy(houses = rows, loaded = true) } } }
        scope.launch { isOnline.collect { online -> mutableState.update { it.copy(online = online) } } }
    }

    /**
     * Saves a new house ([id] null) or the four fields of an existing one. True once it is stored locally and queued; a form
     * with a problem is not written. A write that has started finishes even if the caller is cancelled.
     */
    suspend fun save(id: String?, form: HouseForm): Boolean {
        if (Houses.problems(form).isNotEmpty()) return false
        val saved = withContext(NonCancellable) {
            try {
                if (id != null) {
                    // Only the four fields travel, so another device's edit of a different column is not overwritten.
                    database.patch(householdId, "house", id, Houses.fields(form), now())
                } else {
                    database.upsert(householdId, "house", Houses.row(newId(), householdId, form, now()), now())
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        mutableState.update { it.copy(writeFailed = !saved) }
        if (!saved) return false
        kick()
        return true
    }
}

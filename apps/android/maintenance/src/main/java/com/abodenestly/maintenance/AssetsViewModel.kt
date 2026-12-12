package com.abodenestly.maintenance

import androidx.lifecycle.ViewModel
import com.abodenestly.sync.AssetRecord
import com.abodenestly.sync.DatabaseRegistry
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

/** What the E8 and E11 screens shows. [loaded] is false until the first read. */
data class AssetsUiState(
    val assets: List<AssetRecord> = emptyList(),
    val loaded: Boolean = false,
    val online: Boolean = true,
)

/**
 * DESIGN E8 and E11. Reads only the local database, so it works offline; every write goes through the outbox in one local
 * transaction and then [kick]s sync. Twin: iOS `AssetsModel`.
 */
class AssetsViewModel(
    private val householdId: UUID,
    private val database: DatabaseRegistry,
    private val kick: suspend () -> Unit,
    isOnline: StateFlow<Boolean>,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {
    private val mutableState = MutableStateFlow(AssetsUiState(online = isOnline.value))
    val state: StateFlow<AssetsUiState> = mutableState.asStateFlow()

    init {
        scope.launch { database.observeAssets(householdId).collect { rows -> mutableState.update { it.copy(assets = rows, loaded = true) } } }
        scope.launch { isOnline.collect { online -> mutableState.update { it.copy(online = online) } } }
    }

    /** Saves a new asset ([id] null) or the editable fields of an existing one. True once stored locally and queued. */
    suspend fun save(id: String?, form: AssetForm): Boolean {
        if (Assets.problems(form).isNotEmpty()) return false
        val saved = withContext(NonCancellable) {
            try {
                if (id != null) {
                    database.patch(householdId, "asset", id, Assets.fields(form), now())
                } else {
                    database.upsert(householdId, "asset", Assets.row(newId(), householdId, form, now()), now())
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        if (!saved) return false
        kick()
        return true
    }
}

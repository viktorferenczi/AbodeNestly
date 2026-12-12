package com.abodenestly.maintenance

import androidx.lifecycle.ViewModel
import com.abodenestly.sync.AssetRecord
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.TaskRecord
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
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** What the tasks screen shows. [loaded] is false until the first read. [assets] fill the form's asset picker. */
data class TasksUiState(
    val tasks: List<TaskRecord> = emptyList(),
    val assets: List<AssetRecord> = emptyList(),
    val loaded: Boolean = false,
    val online: Boolean = true,
)

/**
 * DESIGN E2, E3, E5. Reads only the local database, so it works offline; every write goes through the outbox in one local
 * transaction and then [kick]s sync. Dates are UTC days, as `next_due` is a date with no zone. Twin: iOS `TasksModel`.
 */
class TasksViewModel(
    private val householdId: UUID,
    private val database: DatabaseRegistry,
    private val kick: suspend () -> Unit,
    isOnline: StateFlow<Boolean>,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {
    private val mutableState = MutableStateFlow(TasksUiState(online = isOnline.value))
    val state: StateFlow<TasksUiState> = mutableState.asStateFlow()

    init {
        scope.launch { database.observeTasks(householdId).collect { rows -> mutableState.update { it.copy(tasks = rows, loaded = true) } } }
        scope.launch { database.observeAssets(householdId).collect { rows -> mutableState.update { it.copy(assets = rows) } } }
        scope.launch { isOnline.collect { online -> mutableState.update { it.copy(online = online) } } }
    }

    private fun today(): LocalDate = now().atOffset(ZoneOffset.UTC).toLocalDate()

    /** Saves a new task ([id] null) or the editable fields of an existing one. True once stored locally and queued. */
    suspend fun save(id: String?, form: TaskForm): Boolean {
        if (Tasks.problems(form).isNotEmpty()) return false
        val saved = withContext(NonCancellable) {
            try {
                if (id != null) {
                    database.patch(householdId, "maint_task", id, Tasks.fields(form, today()), now())
                } else {
                    database.upsert(householdId, "maint_task", Tasks.row(newId(), householdId, form, today(), now()), now())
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

package com.abodenestly.maintenance

import androidx.lifecycle.ViewModel
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.ApiService
import com.abodenestly.sync.AssetRecord
import com.abodenestly.sync.ContractorRecord
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.TaskRecord
import com.abodenestly.sync.patch
import com.abodenestly.sync.storeServerRows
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
    val contractors: List<ContractorRecord> = emptyList(),
    /** The signed-in member, who a completion is by unless changed; null when not known. */
    val meId: UUID? = null,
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
    private val api: ApiService? = null,
    private val meId: UUID? = null,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {
    private val mutableState = MutableStateFlow(TasksUiState(online = isOnline.value, meId = meId))
    val state: StateFlow<TasksUiState> = mutableState.asStateFlow()

    init {
        scope.launch { database.observeTasks(householdId).collect { rows -> mutableState.update { it.copy(tasks = rows, loaded = true) } } }
        scope.launch { database.observeAssets(householdId).collect { rows -> mutableState.update { it.copy(assets = rows) } } }
        scope.launch { database.observeContractors(householdId).collect { rows -> mutableState.update { it.copy(contractors = rows) } } }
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

    /** The starting values of the mark-done sheet (AC1): today, and the signed-in member. */
    fun initialDone(): DoneForm = MarkDone.initial(today(), meId)

    /**
     * MAINT-05: records that [task] was done. Online, the server writes the log and rolls the date (`POST /tasks/{id}/done`) and the
     * answer is stored here without queueing. Offline, or when the network fails, the log is stored and queued and the date is rolled
     * on this device (AC3); the server rolls it again when the log arrives. Any other refusal writes nothing.
     */
    suspend fun markDone(task: TaskRecord, form: DoneForm): DoneOutcome {
        val problems = MarkDone.problems(form)
        if (problems.isNotEmpty()) return DoneOutcome.Invalid(problems)
        val service = api
        if (service != null && mutableState.value.online) {
            when (val result = service.doneTask(task.id, MarkDone.input(form))) {
                is ApiResult.Success -> return withContext(NonCancellable) {
                    try {
                        database.storeServerRows(householdId, "maint_log", listOf(result.value.log))
                        database.storeServerRows(householdId, "maint_task", listOf(result.value.task))
                        DoneOutcome.Saved((result.value.task["next_due"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        DoneOutcome.Failed
                    }
                }
                is ApiResult.Failure -> if (result.failure != ApiFailure.Network) return DoneOutcome.Failed
            }
        }
        return queueDone(task, form)
    }

    private suspend fun queueDone(task: TaskRecord, form: DoneForm): DoneOutcome {
        val rolled = MarkDone.rolled(task, form)?.toString()
        val outcome = withContext(NonCancellable) {
            try {
                database.upsert(householdId, "maint_log", MarkDone.row(newId(), householdId, task, form, now()), now())
                // A one-off keeps its date and an unreadable rule is left to the server: nothing to patch then.
                if (rolled != null && rolled != task.nextDue) {
                    database.patch(householdId, "maint_task", task.id, buildJsonObject {
                        put("next_due", JsonPrimitive(rolled))
                    }, now())
                }
                DoneOutcome.Queued(rolled ?: task.nextDue)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                DoneOutcome.Failed
            }
        }
        if (outcome is DoneOutcome.Queued) kick()
        return outcome
    }
}

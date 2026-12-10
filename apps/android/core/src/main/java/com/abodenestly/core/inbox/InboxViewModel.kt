package com.abodenestly.core.inbox

import androidx.lifecycle.ViewModel
import com.abodenestly.sync.DatabaseNotOpenException
import com.abodenestly.sync.NoticeRecord
import com.abodenestly.sync.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * What B10 shows. [loaded] is false until the first read, so the empty state does not flash. [canAsk] is true while the system
 * notification permission is missing, which shows "Turn on notifications".
 */
data class InboxUiState(
    val loaded: Boolean = false,
    val rows: List<NoticeRecord> = emptyList(),
    val canAsk: Boolean = false,
    val now: Instant = Instant.EPOCH,
) {
    val unread: Int get() = Inbox.unreadCount(rows)
}

sealed interface InboxEvent {
    data object MarkAllRead : InboxEvent
    data class Open(val notice: NoticeRecord) : InboxEvent
    data object TurnOn : InboxEvent

    /** The screen came back to the foreground: the permission may have changed. */
    data object Resumed : InboxEvent
}

/**
 * DESIGN B10. Reads the household's notices from the local database, so it works offline. Mark read writes locally and queues the
 * `read_at` upsert in one transaction ([markRead]), then kicks sync.
 *
 * @param notices `DatabaseRegistry.noticeRows`.
 * @param markRead `DatabaseRegistry.markNoticesRead`; returns how many rows it marked.
 * @param permissionMissing true while the system notification permission is not granted.
 * @param onOpen receives where a tapped notice leads.
 */
class InboxViewModel(
    notices: Flow<List<NoticeRecord>>,
    private val pantryOn: Boolean,
    private val markRead: suspend (ids: List<String>, now: Instant) -> Int,
    private val sync: SyncEngine,
    private val permissionMissing: () -> Boolean,
    private val onOpen: (Inbox.Target) -> Unit,
    private val now: () -> Instant = Instant::now,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {
    private val mutableState = MutableStateFlow(InboxUiState(canAsk = permissionMissing(), now = now()))
    val state: StateFlow<InboxUiState> = mutableState.asStateFlow()

    init {
        scope.launch {
            notices.collect { rows -> mutableState.update { it.copy(loaded = true, rows = rows, now = now()) } }
        }
    }

    fun onEvent(event: InboxEvent) {
        when (event) {
            InboxEvent.MarkAllRead -> mark(mutableState.value.rows.filter { it.isUnread }.map { it.id })
            is InboxEvent.Open -> {
                if (event.notice.isUnread) mark(listOf(event.notice.id))
                Inbox.target(event.notice, pantryOn)?.let(onOpen)
            }
            // The system prompt needs an activity, so the screen asks; it sends Resumed once the person answered.
            InboxEvent.TurnOn -> Unit
            InboxEvent.Resumed -> mutableState.update { it.copy(canAsk = permissionMissing()) }
        }
    }

    private fun mark(ids: List<String>) {
        if (ids.isEmpty()) return
        scope.launch {
            // A household switch can close the database under an in-flight write; the rows stay as last emitted.
            val marked = try {
                markRead(ids, now())
            } catch (_: DatabaseNotOpenException) {
                return@launch
            }
            if (marked > 0) sync.kick()
        }
    }
}

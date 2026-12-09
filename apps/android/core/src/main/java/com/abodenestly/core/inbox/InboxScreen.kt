package com.abodenestly.core.inbox

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abodenestly.core.push.PushRegistrar
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.SyncEngine
import com.abodenestly.sync.markNoticesRead
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * DESIGN B10 Notification inbox. States: empty, populated. [pantryOn] is the household's Pantry flag: with it off an eat-soon row
 * only marks itself read. [onOpen] receives where a tapped notice leads. [push] registers the device once the person allows
 * notifications from here.
 */
@Composable
fun InboxScreen(
    householdId: UUID,
    pantryOn: Boolean,
    database: DatabaseRegistry,
    sync: SyncEngine,
    onOpen: (Inbox.Target) -> Unit,
    modifier: Modifier = Modifier,
    push: PushRegistrar? = null,
) {
    val context = LocalContext.current
    val vm: InboxViewModel = viewModel(key = "inbox.$householdId.$pantryOn") {
        InboxViewModel(
            database.noticeRows(householdId), pantryOn,
            markRead = { ids, now -> database.markNoticesRead(householdId, ids, now) }, sync,
            permissionMissing = { !NotificationManagerCompat.from(context).areNotificationsEnabled() },
            onOpen = onOpen,
        )
    }
    // Android 13+ asks with the system prompt; before that, and after two refusals, only the system settings can turn it on.
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && push != null) scope.launch { push.register() }
        vm.onEvent(InboxEvent.Resumed)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME, LocalLifecycleOwner.current) { vm.onEvent(InboxEvent.Resumed) }
    val ui by vm.state.collectAsState()
    InboxContent(
        ui, onEvent = { event ->
            if (event == InboxEvent.TurnOn) {
                if (Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                else context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } else vm.onEvent(event)
        },
        modifier,
    )
}

@Composable
internal fun InboxContent(ui: InboxUiState, onEvent: (InboxEvent) -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalTokens.current
    Column(modifier.fillMaxSize().padding(horizontal = Tokens.ScreenPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Notifications", style = MaterialTheme.typography.titleLarge, color = tokens.text,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            TextButton(
                onClick = { onEvent(InboxEvent.MarkAllRead) }, enabled = ui.unread > 0,
                modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("inbox.markAll"),
            ) { Text("Mark all read") }
        }
        if (ui.canAsk) {
            OutlinedButton(
                onClick = { onEvent(InboxEvent.TurnOn) },
                modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("inbox.enable"),
            ) { Text("Turn on notifications") }
        }
        when {
            !ui.loaded -> Unit
            ui.rows.isEmpty() -> Column(
                Modifier.fillMaxSize().padding(Tokens.ScreenPadding).testTag("inbox.empty"),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("No notifications", style = MaterialTheme.typography.titleMedium, color = tokens.text)
                Text("Reminders, like food that expires soon, show up here.", color = tokens.text2)
            }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(ui.rows, key = { it.id }) { notice ->
                    val unread = notice.isUnread
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)
                            .clickable(role = Role.Button) { onEvent(InboxEvent.Open(notice)) }
                            .padding(vertical = 8.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = "${if (unread) "Unread. " else ""}${notice.title}. ${notice.body}"
                            }
                            .testTag(if (unread) "inbox.row.unread" else "inbox.row"),
                        verticalAlignment = Alignment.Top,
                    ) {
                        // DESIGN B10: an icon by type (decorative; the row's description says what it is).
                        Icon(iconFor(notice.type), contentDescription = null, tint = tokens.accent, modifier = Modifier.padding(end = 12.dp, top = 2.dp))
                        Column(Modifier.weight(1f)) {
                            Text(notice.title, color = tokens.text, fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal)
                            Text(notice.body, color = tokens.text2, style = MaterialTheme.typography.bodyMedium)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(Inbox.timeText(notice.createdAt, ui.now), color = tokens.text2, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

/** The row icon of a notice type; an unknown type gets the bell. */
private fun iconFor(type: String): ImageVector = when (type) {
    "eat_soon" -> Icons.Filled.DateRange
    "low_stock" -> Icons.Filled.Warning
    "task_due" -> Icons.Filled.Build
    "warranty" -> Icons.Filled.Info
    "activity" -> Icons.Filled.Email
    else -> Icons.Filled.Notifications
}

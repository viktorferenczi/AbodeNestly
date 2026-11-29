package com.abodenestly.pantry

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens
import com.abodenestly.ui.UndoToast
import java.time.LocalDate
import kotlin.math.max

/**
 * DESIGN D3, "Eat soon" (PANT-05): items expiring within 7 days under Today, Tomorrow and This week, each with Used and
 * Discard. Both finish the item as D1's delete does, through the same view model: the row hides at once, the shared undo
 * toast shows, and the movement and soft delete are written when the window ends or the screen is left. Reads only the
 * local database, so it works offline. A row is not tappable: D2's sheet belongs to D1. [onBack] returns to D1.
 */
@Composable
fun EatSoonScreen(viewModel: PantryViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ui by viewModel.state.collectAsState()
    // Leaving the screen (or the app) writes what is still waiting; a rotation is not leaving, as on D1.
    val activity = LocalContext.current.findActivity()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, LocalLifecycleOwner.current) {
        if (activity?.isChangingConfigurations != true) viewModel.flush()
    }
    DisposableEffect(viewModel) { onDispose { if (activity?.isChangingConfigurations != true) viewModel.flush() } }
    EatSoonContent(ui, onBack, onFinish = viewModel::finish, onUndo = viewModel::undo, modifier = modifier)
}

/** DESIGN D3 states: `empty`, `populated` and the offline note. Pure of the view model, so component tests drive it with plain state. */
@Composable
internal fun EatSoonContent(
    ui: PantryUiState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onFinish: (PantryItemRecord, FinishReason) -> Unit = { _, _ -> },
    onUndo: (String) -> Unit = {},
) {
    val tokens = LocalTokens.current
    val groups = PantryItems.eatSoonGroups(ui.items, ui.today)
    Box(modifier.fillMaxSize().background(tokens.bg).testTag("eatsoon.screen")) {
        Column(Modifier.fillMaxSize()) {
            TextButton(
                onClick = onBack,
                modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).heightIn(min = Tokens.MinTouchTarget).testTag("eatsoon.back"),
            ) { Text("Back", color = tokens.accent) }
            Text(
                "Eat soon", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).testTag("eatsoon.title").semantics { heading() },
            )
            if (!ui.online) {
                OfflineBanner("You're offline. Changes will sync when you reconnect.", Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp))
            }
            if (ui.loaded) {
                if (groups.isEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(Tokens.ScreenPadding).testTag("eatsoon.empty"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Nothing expiring this week", style = MaterialTheme.typography.titleMedium, color = tokens.text, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().semantics { heading() },
                        )
                        Text(
                            "Items that expire within 7 days show up here.", style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("eatsoon.list"), contentPadding = PaddingValues(bottom = 96.dp)) {
                        groups.forEach { group ->
                            item(key = "h.${group.key}") {
                                Text(
                                    group.title, style = MaterialTheme.typography.titleSmall, color = tokens.text2,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp)
                                        .testTag("eatsoon.group.${group.key}").semantics { heading() },
                                )
                            }
                            items(group.items, key = { it.id }) { item -> EatSoonRow(item, ui.today, onFinish) }
                        }
                    }
                }
            }
        }
        // Newest on top (DESIGN A6).
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            ui.pending.forEach { action ->
                key(action.id) { UndoToast(action.message, onUndo = { onUndo(action.id) }) }
            }
        }
    }
}

/**
 * One item: the name, the expiry caption in words (coloured as well), "qty unit", and the buttons Used and Discard, each at
 * least 48 dp. TalkBack gets the same two as custom actions on the row. A quantity below 0 from the server shows as 0.
 */
@Composable
private fun EatSoonRow(item: PantryItemRecord, today: LocalDate, onFinish: (PantryItemRecord, FinishReason) -> Unit) {
    val tokens = LocalTokens.current
    val caption = PantryItems.expiryCaption(item.expiresAt, today)
    // Text says it as well as colour (DESIGN Part G).
    val color = when (PantryItems.expiryState(item.expiresAt, today)) {
        ExpiryState.Expired -> tokens.danger
        ExpiryState.Soon -> tokens.warn
        null -> tokens.text2
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenPadding, vertical = 4.dp).testTag("eatsoon.row.${item.id}").semantics {
            customActions = listOf(
                CustomAccessibilityAction("Used") { onFinish(item, FinishReason.Used); true },
                CustomAccessibilityAction("Discard") { onFinish(item, FinishReason.Discarded); true },
            )
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.bodyLarge, color = tokens.text)
                if (caption != null) {
                    Text(caption, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.testTag("eatsoon.row.${item.id}.expiry"))
                }
            }
            Text(
                PantryItems.quantityLabel(max(0.0, item.quantity), item.unit), style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                modifier = Modifier.testTag("eatsoon.row.${item.id}.quantity"),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = { onFinish(item, FinishReason.Used) },
                modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("eatsoon.row.${item.id}.used")
                    .semantics { contentDescription = "Used ${item.name}" },
            ) { Text("Used", color = tokens.accent) }
            TextButton(
                onClick = { onFinish(item, FinishReason.Discarded) },
                modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("eatsoon.row.${item.id}.discard")
                    .semantics { contentDescription = "Discard ${item.name}" },
            ) { Text("Discard", color = tokens.danger) }
        }
    }
}

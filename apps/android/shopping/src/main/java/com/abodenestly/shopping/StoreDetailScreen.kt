package com.abodenestly.shopping

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abodenestly.ui.ListRow
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch

/** What C5 says when a move or reset could not be written and the device is offline. */
const val ORDER_OFFLINE = "You're offline. Changing the order needs a connection."

/**
 * DESIGN C5 Store detail (SHOP-06). Opened from a Stores row; [onBack] returns to Stores. The learned stops show first stop first,
 * each with Move up and Move down (also TalkBack actions); "Reset learning" asks before it forgets.
 */
@Composable
fun StoreDetailScreen(viewModel: StoreDetailViewModel, name: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ui by viewModel.state.collectAsState()
    val scope = rememberCoroutineScope()
    StoreDetailContent(
        ui, name, onBack,
        onMove = { from, to -> scope.launch { viewModel.move(from, to) } },
        onAskReset = viewModel::askReset, onCancelReset = viewModel::cancelReset,
        onReset = { scope.launch { viewModel.resetLearning() } },
        modifier = modifier,
    )
}

/** DESIGN C5 states: `no-data`, `populated`, `offline`, confirm-reset. Pure of the view model, so component tests drive it with plain state. */
@Composable
internal fun StoreDetailContent(
    ui: StoreDetailUiState,
    name: String,
    onBack: () -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    onAskReset: () -> Unit,
    onCancelReset: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalTokens.current
    Column(modifier.fillMaxSize().background(tokens.bg).testTag("storeDetail.screen")) {
        TextButton(
            onClick = onBack,
            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).heightIn(min = Tokens.MinTouchTarget).testTag("storeDetail.back"),
        ) { Text("Back", color = tokens.accent) }
        Row(Modifier.fillMaxWidth().padding(start = Tokens.ScreenPadding, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                name, style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                modifier = Modifier.weight(1f).testTag("storeDetail.title").semantics { heading() },
            )
            TextButton(onClick = onAskReset, enabled = ui.rows.isNotEmpty(), modifier = Modifier.testTag("storeDetail.reset")) {
                Text("Reset learning", color = if (ui.rows.isNotEmpty()) tokens.danger else tokens.text2)
            }
        }
        if (!ui.online) {
            OfflineBanner("You're offline. Moving stops and resetting need a connection.", Modifier.padding(horizontal = Tokens.ScreenPadding).testTag("storeDetail.offline"))
        }
        if (ui.writeFailed) {
            Text(
                if (ui.online) SAVE_ERROR else ORDER_OFFLINE, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenPadding).testTag("storeDetail.error")
                    .semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (ui.loaded) {
            if (ui.rows.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(Tokens.ScreenPadding).testTag("storeDetail.empty"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Nothing learned yet", style = MaterialTheme.typography.titleMedium, color = tokens.text, textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        "Check items off at this store and the order you walk it is learned here.",
                        style = MaterialTheme.typography.bodyMedium, color = tokens.text2, textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("storeDetail.list")) {
                    itemsIndexed(ui.rows, key = { _, row -> row.nameKey }) { index, row ->
                        val last = ui.rows.lastIndex
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            ListRow(
                                title = row.name,
                                modifier = Modifier.weight(1f).testTag("storeDetail.row.${row.nameKey}").semantics {
                                    customActions = buildList {
                                        if (index > 0) add(CustomAccessibilityAction("Move up") { onMove(index, index - 1); true })
                                        if (index < last) add(CustomAccessibilityAction("Move down") { onMove(index, index + 1); true })
                                    }
                                },
                            )
                            IconButton(
                                onClick = { onMove(index, index - 1) }, enabled = index > 0 && !ui.busy,
                                modifier = Modifier.testTag("storeDetail.row.${row.nameKey}.up"),
                            ) { Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move ${row.name} up", tint = tokens.accent) }
                            IconButton(
                                onClick = { onMove(index, index + 1) }, enabled = index < last && !ui.busy,
                                modifier = Modifier.testTag("storeDetail.row.${row.nameKey}.down"),
                            ) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move ${row.name} down", tint = tokens.accent) }
                        }
                    }
                }
            }
        }
    }
    if (ui.confirmingReset) {
        AlertDialog(
            onDismissRequest = onCancelReset,
            title = { Text("Forget the learned order of $name?") },
            text = { Text("Lists for this store go back to oldest first until it is learned again.") },
            confirmButton = { TextButton(onClick = onReset, modifier = Modifier.testTag("storeDetail.reset.confirm")) { Text("Reset") } },
            dismissButton = { TextButton(onClick = onCancelReset, modifier = Modifier.testTag("storeDetail.reset.cancel")) { Text("Cancel") } },
            modifier = Modifier.testTag("storeDetail.reset.dialog"),
        )
    }
}

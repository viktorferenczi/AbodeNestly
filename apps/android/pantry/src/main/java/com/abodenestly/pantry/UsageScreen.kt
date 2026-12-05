package com.abodenestly.pantry

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens
import java.util.Locale

/**
 * DESIGN D5, "Usage" (PANT-11): per item the weekly consumption, the last restocked date and eight weekly bars. Computed from
 * the local items and movements only (never `GET /pantry/usage`), so it works offline. No chart library: the bars are boxes.
 */
@Composable
fun UsageScreen(viewModel: PantryViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ui by viewModel.state.collectAsState()
    val movements by remember(viewModel) { viewModel.usageMovements }.collectAsState(initial = null)
    // Nothing shows until both reads have come back, so "Not enough history" does not flash before the movements arrive.
    // "Now" is read again whenever the screen comes back to the foreground, so a screen left open across the 14-day line recomputes.
    var now by remember(viewModel) { mutableStateOf(viewModel.clockNow()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME, LocalLifecycleOwner.current) { now = viewModel.clockNow() }
    val model = if (ui.loaded && movements != null) remember(ui.items, movements, now) { Usage.model(ui.items, movements.orEmpty(), now) } else null
    UsageContent(model, ui.online, onBack, modifier)
}

/** DESIGN D5 states: `insufficient-data` and `populated` (null model: still reading). Pure of the view model, so component tests drive it with plain state. */
@Composable
internal fun UsageContent(
    model: UsageModel?,
    online: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    locale: Locale = Locale.getDefault(),
) {
    val tokens = LocalTokens.current
    Box(modifier.fillMaxSize().background(tokens.bg).testTag("usage.screen")) {
        Column(Modifier.fillMaxSize()) {
            TextButton(
                onClick = onBack,
                modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).heightIn(min = Tokens.MinTouchTarget).testTag("usage.back"),
            ) { Text("Back", color = tokens.accent) }
            Text(
                "Usage", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).testTag("usage.title").semantics { heading() },
            )
            if (!online) {
                OfflineBanner("You're offline. Usage is worked out from what is on this device.", Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp))
            }
            if (model != null) {
                if (!model.populated) {
                    Column(Modifier.fillMaxWidth().padding(Tokens.ScreenPadding).testTag("usage.insufficient"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Not enough history yet", style = MaterialTheme.typography.titleMedium, color = tokens.text, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().semantics { heading() },
                        )
                        Text(
                            "Usage shows once you have two weeks of adding and using food.", style = MaterialTheme.typography.bodyMedium,
                            color = tokens.text2, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("usage.list"), contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(model.rows, key = { it.nameKey }) { row -> UsageRowView(row, locale) }
                    }
                }
            }
        }
    }
}

@Composable
private fun UsageRowView(row: UsageRow, locale: Locale) {
    val tokens = LocalTokens.current
    val tag = "usage.row.${row.nameKey}"
    val figure = Usage.perWeekLabel(row.perWeek, row.unit, locale)
    val restocked = Usage.restockedLabel(row.lastRestocked, locale)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).testTag(tag)
            .semantics(mergeDescendants = true) { contentDescription = "${row.name}, $figure, $restocked. ${Usage.barsDescription(row.bars, locale)}" },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(row.name, style = MaterialTheme.typography.bodyLarge, color = tokens.text, modifier = Modifier.weight(1f).testTag("$tag.name"))
            Text(figure, style = MaterialTheme.typography.bodyMedium, color = tokens.text, modifier = Modifier.testTag("$tag.figure"))
        }
        Text(restocked, style = MaterialTheme.typography.bodySmall, color = tokens.text2, modifier = Modifier.testTag("$tag.restocked"))
        Row(Modifier.fillMaxWidth().height(32.dp).padding(top = 4.dp).testTag("$tag.bars"), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
            Usage.barPercents(row.bars).forEachIndexed { i, percent ->
                // At least a sliver, so an empty week still reads as a week.
                Box(
                    Modifier.weight(1f).fillMaxHeight(maxOf(percent, 4) / 100f).background(tokens.pantry).testTag("$tag.bar.$i"),
                )
            }
        }
    }
}

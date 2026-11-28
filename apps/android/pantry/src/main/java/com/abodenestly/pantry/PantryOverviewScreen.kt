package com.abodenestly.pantry

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens

/**
 * DESIGN D1, location part only (PANT-01): the Pantry tab root. [stored] is the saved selection (a location id, or ""
 * for All); an id that names no live location falls back to All. Items, the summary chips, search and quick add arrive
 * with PANT-02, -05 and -06.
 */
@Composable
fun PantryOverviewScreen(
    viewModel: PantryViewModel,
    stored: String,
    onSelect: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui by viewModel.state.collectAsState()
    PantryOverviewContent(ui, Locations.selection(stored, ui.rows), { onSelect(it.orEmpty()) }, onOpenSettings, modifier)
}

/** DESIGN D1 states: `empty` (until PANT-02 adds items) and `offline`. [selected] is a location id, or null for All. */
@Composable
internal fun PantryOverviewContent(ui: PantryUiState, selected: String?, onSelect: (String?) -> Unit, onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalTokens.current
    Column(modifier.fillMaxSize().background(tokens.bg).testTag("pantry.screen")) {
        Row(Modifier.fillMaxWidth().padding(start = Tokens.ScreenPadding, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Pantry", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                modifier = Modifier.weight(1f).testTag("pantry.title").semantics { heading() },
            )
            IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("pantry.settings")) {
                Icon(Icons.Filled.Settings, contentDescription = "Pantry settings", tint = tokens.accent)
            }
        }
        if (!ui.online) {
            OfflineBanner("You're offline. Changes will sync when you reconnect.", Modifier.padding(horizontal = Tokens.ScreenPadding))
        }
        if (ui.loaded) {
            // A scrolling row of chips rather than a segmented control: a household can add any number of places, and a
            // fixed control truncates their names past about four.
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).testTag("pantry.segments"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LocationChip("All", selected == null, "pantry.chip.all") { onSelect(null) }
                ui.rows.forEach { row -> LocationChip(row.name, selected == row.id, "pantry.chip.loc.${row.id}") { onSelect(row.id) } }
            }
            Column(
                Modifier.fillMaxWidth().padding(Tokens.ScreenPadding).testTag("pantry.empty"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Add what's in your fridge", style = MaterialTheme.typography.titleMedium, color = tokens.text, textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    "Keep track of what you have at home, and what is about to run out.",
                    style = MaterialTheme.typography.bodyMedium, color = tokens.text2, textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** One segment: at least 48 dp tall, and TalkBack announces whether it is selected. */
@Composable
private fun LocationChip(label: String, isSelected: Boolean, tag: String, onClick: () -> Unit) {
    val tokens = LocalTokens.current
    FilterChip(
        selected = isSelected,
        onClick = onClick,
        label = { Text(label, maxLines = 1) },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = tokens.surface2, labelColor = tokens.text,
            selectedContainerColor = tokens.accentBg, selectedLabelColor = tokens.accent,
        ),
        modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).semantics { selected = isSelected }.testTag(tag),
    )
}

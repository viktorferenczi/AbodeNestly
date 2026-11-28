package com.abodenestly.pantry

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.abodenestly.ui.ListRow
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens

/** The location sheet as [PantrySettingsHost] mounts it; tests mount the sheet's body inline instead of a popup. */
internal typealias LocationSheetSlot = @Composable (
    rows: List<LocationRow>,
    editing: LocationRow?,
    onSave: suspend (String, LocationKind) -> Boolean,
    onClose: () -> Unit,
) -> Unit

/** What the saved sheet flag holds for a new location; any other non-empty value is the id of the location being renamed. */
private const val NEW_LOCATION = "new"

/** DESIGN D4 Pantry settings (Locations). Opened from the settings button on D1; [onBack] returns to it. */
@Composable
fun PantrySettingsScreen(viewModel: PantryViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    PantrySettingsHost(viewModel, onBack, modifier) { rows, editing, onSave, onClose -> LocationSheet(rows, editing, onSave, onClose) }
}

@Composable
internal fun PantrySettingsHost(viewModel: PantryViewModel, onBack: () -> Unit, modifier: Modifier = Modifier, sheet: LocationSheetSlot) {
    val ui by viewModel.state.collectAsState()
    // Saved, so a rotation keeps the sheet open: "" is closed, NEW_LOCATION adds, anything else renames that id.
    var open by rememberSaveable { mutableStateOf("") }
    PantrySettingsContent(ui, onBack, onNew = { open = NEW_LOCATION }, onEdit = { open = it.id }, modifier = modifier)
    val editing = ui.rows.firstOrNull { it.id == open }
    // A rename whose location is gone (it cannot be deleted, but a pull may change the rows) opens nothing.
    if (open == NEW_LOCATION || editing != null) {
        sheet(
            ui.rows,
            editing,
            { name, kind ->
                val saved = if (editing == null) viewModel.add(name, kind) != null else viewModel.rename(editing.id, name)
                if (saved) open = ""
                saved
            },
            { open = "" },
        )
    }
}

/** DESIGN D4 states: `defaults-only`, `custom`, and the offline note. Pure of the view model, so component tests drive it with plain state. */
@Composable
internal fun PantrySettingsContent(ui: PantryUiState, onBack: () -> Unit, onNew: () -> Unit, onEdit: (LocationRow) -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalTokens.current
    Column(modifier.fillMaxSize().background(tokens.bg).testTag("pantrysettings.screen")) {
        TextButton(
            onClick = onBack,
            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).heightIn(min = Tokens.MinTouchTarget).testTag("pantrysettings.back"),
        ) { Text("Back", color = tokens.accent) }
        Text(
            "Pantry settings", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).testTag("pantrysettings.title").semantics { heading() },
        )
        if (!ui.online) {
            OfflineBanner("You're offline. Changes will sync when you reconnect.", Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp))
        }
        Row(Modifier.fillMaxWidth().padding(start = Tokens.ScreenPadding, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Locations", style = MaterialTheme.typography.titleMedium, color = tokens.text,
                modifier = Modifier.weight(1f).testTag("pantrysettings.locations").semantics { heading() },
            )
            IconButton(onClick = onNew, modifier = Modifier.testTag("pantrysettings.new")) {
                Icon(Icons.Filled.Add, contentDescription = "Add location", tint = tokens.accent)
            }
        }
        if (ui.loaded) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("pantrysettings.list"), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(ui.rows, key = { it.id }) { row -> LocationListRow(row, onEdit) }
                if (ui.isDefaultsOnly) {
                    item(key = "caption") {
                        Text(
                            Locations.DEFAULTS_CAPTION, style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 12.dp).testTag("pantrysettings.caption"),
                        )
                    }
                }
            }
        }
    }
}

/** One location: the name, "N items" only when N > 0, and the kind icon. A tap opens the sheet to rename it. */
@Composable
private fun LocationListRow(row: LocationRow, onEdit: (LocationRow) -> Unit) {
    val tokens = LocalTokens.current
    val items = Locations.itemsLabel(row.items)
    ListRow(
        title = row.name,
        subtitle = items?.let { text ->
            @Composable {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = tokens.text2, modifier = Modifier.testTag("pantrysettings.row.${row.name}.items"))
            }
        },
        trailing = {
            // No description when the name already says the kind, so TalkBack never reads "Fridge, Fridge".
            Icon(
                KindIcons.of(row.kind), contentDescription = Locations.kindDescription(row), tint = tokens.text2,
                modifier = Modifier.testTag("pantrysettings.row.${row.name}.kind"),
            )
        },
        onClick = { onEdit(row) },
        modifier = Modifier.testTag("pantrysettings.row.${row.name}"),
    )
}

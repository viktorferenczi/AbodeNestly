package com.abodenestly.pantry

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.runtime.LaunchedEffect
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
import com.abodenestly.sync.CategoryRecord
import com.abodenestly.sync.UnitConversionRecord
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

/** The category sheet as [PantrySettingsHost] mounts it; tests mount the sheet's body inline instead of a popup. */
internal typealias CategorySheetSlot = @Composable (
    categories: List<CategoryRecord>,
    editing: CategoryRecord?,
    onSave: suspend (String, Int?) -> Boolean,
    onDelete: (suspend () -> Boolean)?,
    onClose: () -> Unit,
) -> Unit

/** The conversion sheet as [PantrySettingsHost] mounts it (PANT-13); tests mount the sheet's body inline instead of a popup. */
internal typealias UnitSheetSlot = @Composable (
    editing: UnitConversionRecord?,
    online: Boolean,
    onSave: suspend (String, String, Double) -> Boolean,
    onClose: () -> Unit,
) -> Unit

/** What the saved sheet flag holds for a new location; any other non-empty value is the id of the location being renamed. */
private const val NEW_LOCATION = "new"

/** DESIGN D4 Pantry settings (Locations and Categories). Opened from the settings button on D1; [onBack] returns to it. */
@Composable
fun PantrySettingsScreen(viewModel: PantryViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    PantrySettingsHost(
        viewModel, onBack, modifier,
        categorySheet = { categories, editing, onSave, onDelete, onClose -> CategorySheet(categories, editing, onSave, onDelete, onClose) },
        unitSheet = { editing, online, onSave, onClose -> UnitSheet(editing, online, onSave, onClose) },
    ) { rows, editing, onSave, onClose -> LocationSheet(rows, editing, onSave, onClose) }
}

@Composable
internal fun PantrySettingsHost(
    viewModel: PantryViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    categorySheet: CategorySheetSlot = { categories, editing, onSave, onDelete, onClose -> CategorySheet(categories, editing, onSave, onDelete, onClose) },
    unitSheet: UnitSheetSlot = { editing, online, onSave, onClose -> UnitSheet(editing, online, onSave, onClose) },
    sheet: LocationSheetSlot,
) {
    val ui by viewModel.state.collectAsState()
    // Saved, so a rotation keeps the sheet open: "" is closed, NEW_LOCATION adds, anything else renames that id.
    var open by rememberSaveable { mutableStateOf("") }
    // The same flag for categories (PANT-08): "" is closed, NEW_LOCATION adds, anything else edits that id.
    var openCategory by rememberSaveable { mutableStateOf("") }
    // And for unit conversions (PANT-13): "" is closed, NEW_LOCATION adds, anything else changes the factor of that "from\u0000to" pair.
    var openUnit by rememberSaveable { mutableStateOf("") }
    PantrySettingsContent(
        ui, onBack, onNew = { open = NEW_LOCATION }, onEdit = { open = it.id }, modifier = modifier,
        onNewCategory = { openCategory = NEW_LOCATION }, onEditCategory = { openCategory = it.id },
        onNewUnit = { openUnit = NEW_LOCATION }, onEditUnit = { openUnit = unitKeyOf(it) },
    )
    val editingUnit = ui.unitConversions.firstOrNull { unitKeyOf(it) == openUnit }
    if (openUnit == NEW_LOCATION || editingUnit != null) {
        unitSheet(
            editingUnit,
            ui.online,
            { from, to, factor ->
                val saved = viewModel.saveConversion(from, to, factor)
                if (saved) openUnit = ""
                saved
            },
            { openUnit = "" },
        )
    }
    val editingCategory = ui.categories.firstOrNull { it.id == openCategory && !it.isDeleted }
    // A pull that deletes the category being edited closes its sheet, so Save cannot patch a dead row. Not before the first read: an empty list is not "gone".
    LaunchedEffect(openCategory, editingCategory, ui.loaded) {
        if (ui.loaded && openCategory.isNotEmpty() && openCategory != NEW_LOCATION && editingCategory == null) openCategory = ""
    }
    if (openCategory == NEW_LOCATION || editingCategory != null) {
        val deleteCategory: (suspend () -> Boolean)? = editingCategory?.let { category ->
            suspend {
                val deleted = viewModel.removeCategory(category.id)
                if (deleted) openCategory = ""
                deleted
            }
        }
        categorySheet(
            ui.categories,
            editingCategory,
            { name, days ->
                val saved = if (editingCategory == null) viewModel.addCategory(name, days) != null else viewModel.saveCategory(editingCategory.id, name, days)
                if (saved) openCategory = ""
                saved
            },
            deleteCategory,
            { openCategory = "" },
        )
    }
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

/**
 * DESIGN D4 states: `defaults-only`, `custom`, and the offline note, for Locations and, below them, Categories (PANT-08, its own `defaults-only`). Pure of the view model, so component tests drive it with plain state. */
@Composable
internal fun PantrySettingsContent(
    ui: PantryUiState,
    onBack: () -> Unit,
    onNew: () -> Unit,
    onEdit: (LocationRow) -> Unit,
    modifier: Modifier = Modifier,
    onNewCategory: () -> Unit = {},
    onEditCategory: (CategoryRecord) -> Unit = {},
    onNewUnit: () -> Unit = {},
    onEditUnit: (UnitConversionRecord) -> Unit = {},
) {
    val tokens = LocalTokens.current
    val categoryRows = Categories.rows(ui.categories)
    val unitRows = Units.rows(ui.unitConversions)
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
            IconButton(onClick = onNew, modifier = Modifier.sizeIn(minWidth = Tokens.MinTouchTarget, minHeight = Tokens.MinTouchTarget).testTag("pantrysettings.new")) {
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
                item(key = "categories.heading") {
                    Row(Modifier.fillMaxWidth().padding(start = Tokens.ScreenPadding, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Categories", style = MaterialTheme.typography.titleMedium, color = tokens.text,
                            modifier = Modifier.weight(1f).testTag("pantrysettings.categories").semantics { heading() },
                        )
                        IconButton(onClick = onNewCategory, modifier = Modifier.sizeIn(minWidth = Tokens.MinTouchTarget, minHeight = Tokens.MinTouchTarget).testTag("pantrysettings.newCategory")) {
                            Icon(Icons.Filled.Add, contentDescription = "Add category", tint = tokens.accent)
                        }
                    }
                }
                items(categoryRows, key = { "category.${it.id}" }) { category -> CategoryListRow(category, onEditCategory) }
                if (Categories.isDefaultsOnly(ui.categories)) {
                    item(key = "categories.caption") {
                        Text(
                            Categories.DEFAULTS_CAPTION, style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 12.dp).testTag("pantrysettings.categoriesCaption"),
                        )
                    }
                }
                item(key = "units.heading") {
                    Row(Modifier.fillMaxWidth().padding(start = Tokens.ScreenPadding, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Unit conversions", style = MaterialTheme.typography.titleMedium, color = tokens.text,
                            modifier = Modifier.weight(1f).testTag("pantrysettings.units").semantics { heading() },
                        )
                        IconButton(onClick = onNewUnit, modifier = Modifier.sizeIn(minWidth = Tokens.MinTouchTarget, minHeight = Tokens.MinTouchTarget).testTag("pantrysettings.newUnit")) {
                            Icon(Icons.Filled.Add, contentDescription = "Add conversion", tint = tokens.accent)
                        }
                    }
                }
                items(unitRows, key = { "unit.${unitKeyOf(it)}" }) { row -> UnitListRow(row, onEditUnit) }
                if (Units.isDefaultsOnly(ui.unitConversions)) {
                    item(key = "units.caption") {
                        Text(
                            Units.DEFAULTS_CAPTION, style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 12.dp).testTag("pantrysettings.unitsCaption"),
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

/** One category: the name and its shelf life. A tap opens the sheet to edit it. */
@Composable
private fun CategoryListRow(row: CategoryRecord, onEdit: (CategoryRecord) -> Unit) {
    val tokens = LocalTokens.current
    ListRow(
        title = row.name,
        subtitle = {
            Text(
                Categories.shelfLabel(row.defaultShelfDays), style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                modifier = Modifier.testTag("pantrysettings.category.${row.name}.shelf"),
            )
        },
        onClick = { onEdit(row) },
        modifier = Modifier.testTag("pantrysettings.category.${row.name}"),
    )
}

/** The key of a conversion: its two units, as the server keys it. */
private fun unitKeyOf(row: UnitConversionRecord): String = "${row.fromUnit}\u0000${row.toUnit}"

/** One conversion: "1 kg = 1000 g". A tap opens the sheet to change its factor. */
@Composable
private fun UnitListRow(row: UnitConversionRecord, onEdit: (UnitConversionRecord) -> Unit) {
    ListRow(
        title = Units.label(row),
        onClick = { onEdit(row) },
        modifier = Modifier.testTag("pantrysettings.unit.${row.fromUnit}.${row.toUnit}"),
    )
}

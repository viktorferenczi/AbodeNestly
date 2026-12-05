package com.abodenestly.pantry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.CategoryRecord
import com.abodenestly.sync.UnitConversionRecord
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.QuantityStepper
import com.abodenestly.ui.QuantityText
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * DESIGN D2 in a [ModalBottomSheet]: name, unit, location, added, expiry, note and the low-stock settings, with Delete on an existing item.
 * Dismissing it (swipe, scrim, Back) is Cancel. The category picker and Suggest came with PANT-08; the photo (PANT-10) is the [photo] slot, shown first on an edit.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PantryItemSheet(
    sheet: ItemSheetState,
    places: List<LocationRow>,
    today: LocalDate,
    onSave: suspend (ItemDraft) -> Boolean,
    onDelete: (() -> Unit)?,
    onClose: () -> Unit,
    shoppingOn: Boolean,
    history: HistoryState? = null,
    categories: List<CategoryRecord> = emptyList(),
    photo: (@Composable (PantryItemRecord) -> Unit)? = null,
    conversions: List<UnitConversionRecord> = emptyList(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState, containerColor = LocalTokens.current.bg) {
        PantryItemSheetContent(sheet, places, today, onSave, onDelete, onClose, shoppingOn, history, categories, photo, conversions)
    }
}

/**
 * The sheet's body: Name (focused on open), inline problem, Quantity as read-only text (never a field: only a movement
 * changes it, PANT-03's stepper), Unit, Location (D1 order, then "No location"), Added, Expires, Note, an `expired` line
 * at the top when the expiry is before [today], and Cancel, Save and (on an edit) Delete. [sheet] is the row as it was
 * when the sheet opened, so a pull cannot change what the save writes. Save is off while the name is blank and while a
 * save is in flight. An empty name is not nagged about until something was typed or the keyboard's action was pressed,
 * which then says "Enter a name". The "Low stock" section (PANT-04) holds the threshold stepper (blank is none) and, only while
 * [shoppingOn], the auto-add switch; a `low` row (judged on [sheet]'s stored row, not the form) gets a banner at the top.
 * Save is also off for a threshold that is not a number. On an edit, [history] (PANT-07) is the item's movements, shown after the
 * low-stock settings; null until the first read, and never shown for a new item. Category (PANT-08) follows Location: "No category", then the
 * live [categories] by name, and a chosen one that was deleted elsewhere (or is not known locally) stays chosen as "<name> (deleted)" so an
 * edit never silently clears it. "Suggest" under Expires sets it to Added plus the chosen category's shelf days, and is off, with a hint, when
 * there are none to use; it reads the local rows only, so it works offline. [onSave] answers whether the item was stored; the sheet stays open with its own message
 * when it was not, so the failure shows nowhere else. Tested directly so Robolectric never drives the popup.
 */
@Composable
internal fun PantryItemSheetContent(
    sheet: ItemSheetState,
    places: List<LocationRow>,
    today: LocalDate,
    onSave: suspend (ItemDraft) -> Boolean,
    onDelete: (() -> Unit)?,
    onClose: () -> Unit,
    shoppingOn: Boolean = false,
    history: HistoryState? = null,
    categories: List<CategoryRecord> = emptyList(),
    photo: (@Composable (PantryItemRecord) -> Unit)? = null,
    /** PANT-13: the household's conversions; a matching one shows the quantity in the other unit beside the stored one. */
    conversions: List<UnitConversionRecord> = emptyList(),
) {
    val tokens = LocalTokens.current
    val editing = (sheet as? ItemSheetState.Edit)?.item
    val start = remember(sheet) { PantryItems.draftFor(editing, (sheet as? ItemSheetState.New)?.locationId, today) }
    val identity = editing?.id ?: "new"
    // Each field is saved on its own (a `Saver` for the whole draft would be one more thing to keep in step).
    var name by rememberSaveable(identity) { mutableStateOf(start.name) }
    var unit by rememberSaveable(identity) { mutableStateOf(start.unit) }
    // "" is No location; a location deleted elsewhere is not offered, so it reads No location as well.
    var locationId by rememberSaveable(identity) { mutableStateOf(start.locationId.orEmpty()) }
    // "" is No category; one deleted elsewhere stays chosen (see [Categories.isOrphan]).
    var categoryId by rememberSaveable(identity) { mutableStateOf(start.categoryId.orEmpty()) }
    var addedAt by rememberSaveable(identity) { mutableStateOf(start.addedAt) }
    var expiresAt by rememberSaveable(identity) { mutableStateOf(start.expiresAt.orEmpty()) }
    var note by rememberSaveable(identity) { mutableStateOf(start.note) }
    var lowThreshold by rememberSaveable(identity) { mutableStateOf(start.lowThreshold) }
    var autoAdd by rememberSaveable(identity) { mutableStateOf(start.autoAdd) }
    var touched by rememberSaveable(identity) { mutableStateOf(false) }
    var picking by rememberSaveable(identity) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var failureCount by remember { mutableIntStateOf(0) }
    var problemCount by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val save by rememberUpdatedState(onSave)
    val problem = PantryItems.validate(name)
    val shown = if (touched) problem else null
    val thresholdProblem = PantryItems.validateThreshold(lowThreshold)
    val noThreshold = PantryItems.parseThreshold(lowThreshold) == QuantityText.Parse.Blank
    val lowBanner = editing?.let { PantryItems.lowBanner(it, shoppingOn) }
    val offered = if (places.any { it.id == locationId }) locationId else ""
    val chosenCategory = categoryId.ifEmpty { null }
    val categoryChoices = Categories.rows(categories)
    val orphan = Categories.isOrphan(chosenCategory, categories)
    val shelfDays = Categories.shelfDays(chosenCategory, categories)
    val suggestHint = Categories.suggestHint(chosenCategory, categories)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val expired = PantryItems.expiryState(expiresAt.ifEmpty { null }, today) == ExpiryState.Expired
    fun submit() {
        // The keyboard's action reaches here even while Save is off, so an empty name still says why.
        touched = true
        if (problem != null) problemCount++
        if (problem != null || thresholdProblem != null || saving) return
        saving = true
        failed = false
        val draft = ItemDraft(name, unit, offered.ifEmpty { null }, addedAt, expiresAt.ifEmpty { null }, note, lowThreshold, autoAdd, chosenCategory)
        scope.launch {
            val saved = save(draft)
            saving = false
            failed = !saved
            if (!saved) failureCount++
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = Tokens.ScreenPadding).padding(bottom = Tokens.ScreenPadding).testTag("itemsheet"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            if (editing == null) "New item" else "Edit item",
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = tokens.text,
            modifier = Modifier.semantics { heading() },
        )
        if (expired) {
            Text(
                "Expired", style = MaterialTheme.typography.titleSmall, color = tokens.danger,
                modifier = Modifier.testTag("itemsheet.expired"),
            )
        }
        lowBanner?.let {
            Text(it, style = MaterialTheme.typography.titleSmall, color = tokens.warn, modifier = Modifier.testTag("itemsheet.low"))
        }
        // PANT-10: the item's photo comes first on an edit; a new item has no row to attach to yet, so it says so.
        if (photo != null) {
            if (editing != null) {
                photo(editing)
            } else {
                Text(
                    PHOTO_HINT, style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                    modifier = Modifier.testTag("photo.hint"),
                )
            }
        }
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                touched = true
            },
            label = { Text("Name") },
            singleLine = true,
            isError = shown != null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).focusRequester(focus).testTag("itemsheet.name"),
        )
        shown?.let {
            // A fresh node per submit attempt, so TalkBack announces a repeated Done on an empty name again.
            key(problemCount) {
                Text(
                    it.message, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("itemsheet.problem").semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        }
        // Read-only text: the only quantity control will be PANT-03's stepper (AC5).
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Quantity", color = tokens.text)
            Text(
                PantryItems.quantityLabel(editing?.quantity ?: 1.0, unit), color = tokens.text2,
                modifier = Modifier.testTag("itemsheet.quantity"),
            )
        }
        // PANT-13 AC3: the same amount in the household's other units, judged on the unit as typed.
        Units.convertedFigures(editing?.quantity ?: 1.0, unit.trim().ifEmpty { null }, conversions).forEach { figure ->
            Text(
                Units.figureLabel(figure), color = tokens.text2,
                modifier = Modifier.fillMaxWidth().testTag("itemsheet.converted.${figure.unit}"),
                textAlign = TextAlign.End,
            )
        }
        OutlinedTextField(
            value = unit,
            onValueChange = { unit = it },
            label = { Text("Unit") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("itemsheet.unit"),
        )
        Column(Modifier.selectableGroup().testTag("itemsheet.location")) {
            Text("Location", style = MaterialTheme.typography.labelLarge, color = tokens.text2)
            places.forEach { place -> LocationOption(place.name, offered == place.id, "itemsheet.location.${place.id}") { locationId = place.id } }
            LocationOption("No location", offered.isEmpty(), "itemsheet.location.none") { locationId = "" }
        }
        Column(Modifier.selectableGroup().testTag("itemsheet.category")) {
            Text("Category", style = MaterialTheme.typography.labelLarge, color = tokens.text2)
            LocationOption("No category", chosenCategory == null, "itemsheet.category.none") { categoryId = "" }
            categoryChoices.forEach { category -> LocationOption(category.name, chosenCategory == category.id, "itemsheet.category.${category.id}") { categoryId = category.id } }
            if (orphan && chosenCategory != null) {
                LocationOption(Categories.orphanLabel(chosenCategory, categories), true, "itemsheet.category.deleted") { categoryId = chosenCategory }
            }
        }
        DateRow("Added", PantryItems.dateLabel(addedAt), "itemsheet.added", onPick = { picking = "added" })
        DateRow(
            "Expires", expiresAt.ifEmpty { null }?.let { PantryItems.dateLabel(it) } ?: "No expiry", "itemsheet.expires",
            onPick = { picking = "expires" }, onClear = if (expiresAt.isEmpty()) null else ({ expiresAt = "" }),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = { Categories.suggestExpiry(PantryItems.parse(addedAt), shelfDays)?.let { expiresAt = it.toString() } },
                enabled = shelfDays != null,
                modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("itemsheet.suggest")
                    .semantics { stateDescription = suggestHint },
            ) { Text("Suggest", color = if (shelfDays != null) tokens.accent else tokens.text2) }
            Text(
                suggestHint, color = tokens.text2, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).padding(start = 8.dp).testTag("itemsheet.suggestHint"),
            )
        }
        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text("Note") },
            minLines = 1,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("itemsheet.note"),
        )
        LowStockSection(
            threshold = lowThreshold, onThreshold = { lowThreshold = it }, problem = thresholdProblem, noThreshold = noThreshold,
            shoppingOn = shoppingOn, autoAdd = autoAdd, onAutoAdd = { autoAdd = it },
        )
        if (editing != null && history != null) HistorySection(history, identity)
        if (failed) {
            // A fresh node per failure, so TalkBack announces a repeat failure again.
            key(failureCount) {
                Text(
                    "Could not save the item. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("itemsheet.error").semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("itemsheet.cancel"),
            ) { Text("Cancel", color = tokens.accent) }
            Button(
                onClick = { submit() },
                enabled = problem == null && thresholdProblem == null && !saving,
                colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("itemsheet.save"),
            ) { Text("Save") }
        }
        if (editing != null && onDelete != null) {
            // Destructive, but no confirm dialog: closing the sheet starts the 5 s undo toast (DESIGN A6).
            TextButton(
                onClick = onDelete,
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("itemsheet.delete"),
            ) { Text("Delete", color = tokens.danger) }
        }
    }
    when (picking) {
        "added" -> DatePickDialog(PantryItems.parse(addedAt) ?: today, { addedAt = it.toString() }, { picking = "" })
        "expires" -> DatePickDialog(PantryItems.parse(expiresAt) ?: today, { expiresAt = it.toString() }, { picking = "" })
    }
}

/**
 * DESIGN D2 History (PANT-07): the newest [PantryHistory.HISTORY_PAGE] rows of [history], "Show older" for 20 more, or "No history yet".
 * Each row is one TalkBack element read as a sentence; a queued row adds "Waiting to sync". The page count is saved per [identity].
 */
@Composable
private fun HistorySection(history: HistoryState, identity: String) {
    val tokens = LocalTokens.current
    var pages by rememberSaveable(identity) { mutableStateOf(1) }
    val shown = history.rows.take(pages * PantryHistory.HISTORY_PAGE)
    Column(Modifier.fillMaxWidth().testTag("itemsheet.history"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "History", style = MaterialTheme.typography.labelLarge, color = tokens.text2,
            modifier = Modifier.semantics { heading() },
        )
        if (history.rows.isEmpty()) {
            Text("No history yet", color = tokens.text2, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("itemsheet.history.empty"))
        }
        shown.forEach { row ->
            Column(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = PantryHistory.summary(row, history) }
                    .testTag("itemsheet.history.row.${row.id}"),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        PantryHistory.whenText(row.date, history.locale, history.zone), color = tokens.text2,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("itemsheet.history.row.${row.id}.date"),
                    )
                    Text(
                        PantryHistory.deltaLabel(row.delta, history.unit, history.locale), color = tokens.text, fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("itemsheet.history.row.${row.id}.delta"),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(PantryHistory.reasonWord(row.reason), color = tokens.text, modifier = Modifier.testTag("itemsheet.history.row.${row.id}.reason"))
                    Text(row.who, color = tokens.text2, modifier = Modifier.testTag("itemsheet.history.row.${row.id}.who"))
                }
                if (row.pending) {
                    Text(
                        "Waiting to sync", color = tokens.text2, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("itemsheet.history.row.${row.id}.pending"),
                    )
                }
            }
        }
        if (history.rows.size > shown.size) {
            TextButton(
                onClick = { pages++ },
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("itemsheet.history.older"),
            ) { Text("Show older", color = tokens.accent) }
        }
    }
}

/**
 * PANT-04: the threshold stepper (empty means none; 0 is allowed) with its helper or inline problem, and, when [shoppingOn],
 * the auto-add switch. With shopping off nothing here touches `auto_add`. The switch stays enabled with no threshold; its
 * caption sits inside the toggleable row, so TalkBack reads "Set a threshold to use this" on the switch itself.
 */
@Composable
private fun LowStockSection(
    threshold: String,
    onThreshold: (String) -> Unit,
    problem: ThresholdProblem?,
    noThreshold: Boolean,
    shoppingOn: Boolean,
    autoAdd: Boolean,
    onAutoAdd: (Boolean) -> Unit,
) {
    val tokens = LocalTokens.current
    Column(Modifier.fillMaxWidth().testTag("itemsheet.lowstock"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Low stock", style = MaterialTheme.typography.labelLarge, color = tokens.text2,
            modifier = Modifier.semantics { heading() },
        )
        QuantityStepper(
            value = threshold, onValueChange = onThreshold, modifier = Modifier.testTag("itemsheet.threshold"),
            isError = problem != null, label = "Low stock threshold", allowZero = true,
        )
        if (problem != null) {
            Text(
                problem.message, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("itemsheet.thresholdProblem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        } else {
            Text(
                "Leave empty to never add it automatically", color = tokens.text2, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("itemsheet.thresholdHint"),
            )
        }
        if (shoppingOn) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget)
                    .toggleable(value = autoAdd, role = Role.Switch, onValueChange = onAutoAdd)
                    .testTag("itemsheet.autoAdd"),
                verticalArrangement = Arrangement.Center,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Add to shopping list automatically", Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge, color = tokens.text,
                    )
                    Switch(checked = autoAdd, onCheckedChange = null)
                }
                if (noThreshold) {
                    Text("Set a threshold to use this", color = tokens.text2, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("itemsheet.autoAddHint"))
                }
            }
        }
    }
}

/** One place to keep the item: the row is the one control, and the button only draws the dot. */
@Composable
private fun LocationOption(label: String, selected: Boolean, tag: String, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, color = LocalTokens.current.text, modifier = Modifier.padding(start = 12.dp))
    }
}

/** A labelled date with a button that opens the picker, and an optional Clear (the expiry is optional). */
@Composable
private fun DateRow(label: String, value: String, tag: String, onPick: () -> Unit, onClear: (() -> Unit)? = null) {
    val tokens = LocalTokens.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = tokens.text, modifier = Modifier.weight(1f))
        TextButton(
            onClick = onPick,
            modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag(tag)
                .semantics { contentDescription = "$label, $value" },
        ) { Text(value, color = tokens.accent) }
        if (onClear != null) {
            TextButton(
                onClick = onClear,
                modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("$tag.clear")
                    .semantics { contentDescription = "Clear $label" },
            ) { Text("Clear", color = tokens.accent) }
        }
    }
}

/** Material's date picker in a dialog. It reads and answers midnight UTC, so no zone moves the day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DatePickDialog(initial: LocalDate, onPick: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    state.selectedDateMillis?.let { millis -> onPick(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()) }
                    onDismiss()
                },
                modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("itemsheet.date.ok"),
            ) { Text("OK") }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("itemsheet.date.cancel"),
            ) { Text("Cancel") }
        },
    ) { DatePicker(state = state) }
}

/** PANT-10: what a new item's sheet says where the photo goes. */
internal const val PHOTO_HINT = "Save the item to add a photo"

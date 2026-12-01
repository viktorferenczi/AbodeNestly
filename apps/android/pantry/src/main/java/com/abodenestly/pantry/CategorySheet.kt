package com.abodenestly.pantry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.CategoryRecord
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch

/**
 * DESIGN D4 category sheet in a [ModalBottomSheet] (PANT-08): a Name field, the shelf life in days and, when editing, Delete.
 * [editing] is the category being changed, or null for a new one. Dismissing it (swipe, scrim, Back) is Cancel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategorySheet(
    categories: List<CategoryRecord>,
    editing: CategoryRecord?,
    onSave: suspend (String, Int?) -> Boolean,
    onDelete: (suspend () -> Boolean)?,
    onClose: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState, containerColor = LocalTokens.current.bg) {
        CategorySheetContent(categories, editing, onSave, onDelete, onClose)
    }
}

/**
 * The sheet's body: Name (focused on open) with its inline problem, "Shelf life (days)" (number keyboard; empty is none, otherwise whole
 * days from 1 to 3650) with its inline problem, Cancel and Save, and "Delete category" when editing. Save is off while either field is
 * not valid and while a save is in flight. An empty name is not nagged about until something was typed or the keyboard's action was
 * pressed. [onSave] answers whether the category was stored and [onDelete] whether it was deleted; the sheet stays open with its own
 * message when not. Tested directly so Robolectric never drives the popup. Twin: iOS `CategorySheet`, web `CategorySheet`.
 */
@Composable
internal fun CategorySheetContent(
    categories: List<CategoryRecord>,
    editing: CategoryRecord?,
    onSave: suspend (String, Int?) -> Boolean,
    onDelete: (suspend () -> Boolean)?,
    onClose: () -> Unit,
) {
    val tokens = LocalTokens.current
    var name by rememberSaveable(editing?.id) { mutableStateOf(editing?.name.orEmpty()) }
    var shelf by rememberSaveable(editing?.id) { mutableStateOf(editing?.defaultShelfDays?.toString().orEmpty()) }
    var touched by rememberSaveable(editing?.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var failureCount by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val save by rememberUpdatedState(onSave)
    val delete by rememberUpdatedState(onDelete)
    val problem = Categories.validate(name, categories, exceptId = editing?.id)
    val shown = if (touched) problem else problem.takeUnless { it == CategoryNameProblem.Empty }
    val parsed = Categories.parseShelfDays(shelf)
    val shelfInvalid = parsed == ShelfDaysParse.Invalid
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun submit() {
        // The keyboard's action reaches here even while Save is off, so an empty name still says why.
        touched = true
        if (problem != null || shelfInvalid || saving) return
        saving = true
        failed = false
        val days = (parsed as? ShelfDaysParse.Days)?.days
        scope.launch {
            val saved = save(name, days)
            saving = false
            failed = !saved
            if (!saved) failureCount++
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = Tokens.ScreenPadding).padding(bottom = Tokens.ScreenPadding).testTag("categorysheet"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            if (editing == null) "Add category" else "Edit category",
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = tokens.text,
            modifier = Modifier.semantics { heading() },
        )
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                touched = true
            },
            label = { Text("Name") },
            singleLine = true,
            isError = shown != null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).focusRequester(focus).testTag("categorysheet.name"),
        )
        shown?.let {
            Text(
                it.message, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("categorysheet.problem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        OutlinedTextField(
            value = shelf,
            onValueChange = { shelf = it },
            label = { Text("Shelf life (days)") },
            singleLine = true,
            isError = shelfInvalid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("categorysheet.shelf"),
        )
        if (shelfInvalid) {
            Text(
                Categories.SHELF_PROBLEM, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("categorysheet.shelfProblem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (failed) {
            // A fresh node per failure, so TalkBack announces a repeat failure again.
            key(failureCount) {
                Text(
                    "Could not save the category. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("categorysheet.error").semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("categorysheet.cancel"),
            ) { Text("Cancel", color = tokens.accent) }
            Button(
                onClick = { submit() },
                enabled = problem == null && !shelfInvalid && !saving,
                colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("categorysheet.save"),
            ) { Text("Save") }
        }
        if (editing != null && onDelete != null) {
            // Destructive, but no confirm dialog: items keep their category and D2 marks it "(deleted)", so nothing is lost.
            TextButton(
                onClick = {
                    saving = true
                    failed = false
                    scope.launch {
                        val deleted = delete?.invoke() ?: false
                        saving = false
                        failed = !deleted
                        if (!deleted) failureCount++
                    }
                },
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("categorysheet.delete"),
            ) { Text("Delete category", color = tokens.danger) }
        }
    }
}

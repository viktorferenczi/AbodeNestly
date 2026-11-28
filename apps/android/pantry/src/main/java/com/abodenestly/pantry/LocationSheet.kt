package com.abodenestly.pantry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch

/**
 * DESIGN D4 sheet in a [ModalBottomSheet]: a Name field, and for a new location a Kind choice. [editing] is the location
 * being renamed (name only), or null for a new one. Dismissing it (swipe, scrim, Back) is Cancel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationSheet(rows: List<LocationRow>, editing: LocationRow?, onSave: suspend (String, LocationKind) -> Boolean, onClose: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState, containerColor = LocalTokens.current.bg) {
        LocationSheetContent(rows, editing, onSave, onClose)
    }
}

/**
 * The sheet's body: Name (focused on open), inline problem, Kind (new locations only, default Other), Cancel and Save.
 * Save is off while the name is not valid and while a save is in flight. An empty field is not nagged about until
 * something was typed or the keyboard's action was pressed, which then says "Enter a name". [onSave] answers whether the
 * location was stored; the sheet stays open with its own message when it was not, so the failure shows nowhere else.
 * Tested directly so Robolectric never drives the popup.
 */
@Composable
internal fun LocationSheetContent(rows: List<LocationRow>, editing: LocationRow?, onSave: suspend (String, LocationKind) -> Boolean, onClose: () -> Unit) {
    val tokens = LocalTokens.current
    var name by rememberSaveable(editing?.id) { mutableStateOf(editing?.name.orEmpty()) }
    var kind by rememberSaveable(editing?.id) { mutableStateOf(LocationKind.OTHER) }
    var touched by rememberSaveable(editing?.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var failureCount by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val save by rememberUpdatedState(onSave)
    val problem = Locations.validate(name, rows, exceptId = editing?.id)
    val shown = if (touched) problem else problem.takeUnless { it == LocationNameProblem.Empty }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun submit() {
        // The keyboard's action reaches here even while Save is off, so an empty name still says why.
        touched = true
        if (problem != null || saving) return
        saving = true
        failed = false
        scope.launch {
            val saved = save(name, kind)
            saving = false
            failed = !saved
            if (!saved) failureCount++
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = Tokens.ScreenPadding).padding(bottom = Tokens.ScreenPadding).testTag("locationsheet"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            if (editing == null) "Add location" else "Rename location",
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
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).focusRequester(focus).testTag("locationsheet.name"),
        )
        shown?.let {
            Text(
                it.message, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("locationsheet.problem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (editing == null) {
            Column(Modifier.selectableGroup().testTag("locationsheet.kind")) {
                Text("Kind", style = MaterialTheme.typography.labelLarge, color = tokens.text2)
                LocationKind.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget)
                            .selectable(selected = kind == option, onClick = { kind = option }, role = Role.RadioButton)
                            .testTag("locationsheet.kind.${option.label}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The row is the one control; the button only draws the dot.
                        RadioButton(selected = kind == option, onClick = null)
                        Text(option.label, color = tokens.text, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
        if (failed) {
            // A fresh node per failure, so TalkBack announces a repeat failure again.
            key(failureCount) {
                Text(
                    "Could not save the location. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("locationsheet.error").semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("locationsheet.cancel"),
            ) { Text("Cancel", color = tokens.accent) }
            Button(
                onClick = { submit() },
                enabled = problem == null && !saving,
                colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("locationsheet.save"),
            ) { Text("Save") }
        }
    }
}

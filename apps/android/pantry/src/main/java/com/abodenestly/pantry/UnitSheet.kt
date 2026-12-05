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
import com.abodenestly.sync.UnitConversionRecord
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch

/**
 * DESIGN D4 conversion sheet in a [ModalBottomSheet] (PANT-13): "1 [From unit] = [Equals] [To unit]". [editing] is the conversion being
 * changed (its units are then fixed: they are its key), or null for a new one. Dismissing it (swipe, scrim, Back) is Cancel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnitSheet(
    editing: UnitConversionRecord?,
    online: Boolean,
    onSave: suspend (String, String, Double) -> Boolean,
    onClose: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState, containerColor = LocalTokens.current.bg) {
        UnitSheetContent(editing, online, onSave, onClose)
    }
}

/**
 * The sheet's body: From unit, Equals (decimal keyboard, a comma is accepted), To unit, an inline problem, Cancel and Save. Save is off
 * while the pair or the factor is not valid, while a save is in flight and while [online] is false: the table is written straight to the
 * server (SPEC §7), so offline the sheet says "Needs a connection to add a conversion". "Choose two different units" shows at once; the
 * other messages wait until something was typed or the keyboard's action was pressed. [onSave] answers whether the conversion was stored;
 * the sheet stays open with its own message when not. Tested directly so Robolectric never drives the popup. Twins: iOS `UnitSheet`, web `UnitSheet`.
 */
@Composable
internal fun UnitSheetContent(
    editing: UnitConversionRecord?,
    online: Boolean,
    onSave: suspend (String, String, Double) -> Boolean,
    onClose: () -> Unit,
) {
    val tokens = LocalTokens.current
    val identity = editing?.let { "${it.fromUnit}\u0000${it.toUnit}" } ?: "new"
    var from by rememberSaveable(identity) { mutableStateOf(editing?.fromUnit.orEmpty()) }
    var to by rememberSaveable(identity) { mutableStateOf(editing?.toUnit.orEmpty()) }
    var factor by rememberSaveable(identity) { mutableStateOf(editing?.let { Units.formatFactor(it.factor) }.orEmpty()) }
    var touched by rememberSaveable(identity) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var failureCount by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val save by rememberUpdatedState(onSave)
    val parsed = Units.parseFactor(factor)
    val problem = Units.validate(from, to, parsed)
    val shown = problem?.takeIf { it == ConversionProblem.Same || touched }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun submit() {
        touched = true
        val value = (parsed as? FactorParse.Value)?.factor
        if (!online || problem != null || value == null || saving) return
        saving = true
        failed = false
        scope.launch {
            val saved = save(from.trim(), to.trim(), value)
            saving = false
            failed = !saved
            if (!saved) failureCount++
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = Tokens.ScreenPadding).padding(bottom = Tokens.ScreenPadding).testTag("unitsheet"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            if (editing == null) "New conversion" else "Edit conversion",
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = tokens.text,
            modifier = Modifier.semantics { heading() },
        )
        if (!online) {
            Text(
                Units.OFFLINE_NOTE, color = tokens.text2, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("unitsheet.offline").semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        OutlinedTextField(
            value = from,
            onValueChange = {
                from = it
                touched = true
            },
            label = { Text("From unit (1 of)") },
            placeholder = { Text("kg") },
            singleLine = true,
            readOnly = editing != null,
            isError = shown == ConversionProblem.From || shown == ConversionProblem.Same,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).focusRequester(focus).testTag("unitsheet.from"),
        )
        OutlinedTextField(
            value = factor,
            onValueChange = {
                factor = it
                touched = true
            },
            label = { Text("Equals") },
            placeholder = { Text("1000") },
            singleLine = true,
            isError = shown == ConversionProblem.Factor,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("unitsheet.factor"),
        )
        OutlinedTextField(
            value = to,
            onValueChange = {
                to = it
                touched = true
            },
            label = { Text("To unit") },
            placeholder = { Text("g") },
            singleLine = true,
            readOnly = editing != null,
            isError = shown == ConversionProblem.To || shown == ConversionProblem.Same,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("unitsheet.to"),
        )
        shown?.let {
            Text(
                it.message, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("unitsheet.problem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (failed) {
            // A fresh node per failure, so TalkBack announces a repeat failure again.
            key(failureCount) {
                Text(
                    "Could not save the conversion. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("unitsheet.error").semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("unitsheet.cancel"),
            ) { Text("Cancel", color = tokens.accent) }
            Button(
                onClick = { submit() },
                enabled = online && problem == null && !saving,
                colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("unitsheet.save"),
            ) { Text("Save") }
        }
    }
}

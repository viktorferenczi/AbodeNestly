package com.abodenestly.maintenance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.ContractorRecord
import com.abodenestly.sync.TaskRecord
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch

private val DoneFormSaver = listSaver<DoneForm, String>(
    save = { f -> listOf(f.doneAt, f.doneBy.orEmpty(), f.contractorId.orEmpty(), f.cost, f.notes) },
    restore = { v -> DoneForm(v[0], v[1].ifEmpty { null }, v[2].ifEmpty { null }, v[3], v[4]) },
)

/**
 * DESIGN E4 mark done. The date starts as today and "who" is the person using the app (AC1); the cost, a contractor and notes are
 * optional. Save is off while a problem remains or a save is in flight (AC5). When it ends, the sheet says what the task's next due
 * date is, and, when it was saved offline, that it is queued. Photos (AC4) come with the attachment queue in a later story.
 */
@Composable
internal fun MarkDoneSheet(
    task: TaskRecord,
    initial: DoneForm,
    contractors: List<ContractorRecord>,
    onMarkDone: suspend (TaskRecord, DoneForm) -> DoneOutcome,
    onClose: () -> Unit,
    onFinished: () -> Unit,
) {
    val tokens = LocalTokens.current
    var form by rememberSaveable(task.id, stateSaver = DoneFormSaver) { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<DoneOutcome?>(null) }
    var contractorMenu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val problems = MarkDone.problems(form)
    val finished = outcome as? DoneOutcome.Saved ?: outcome as? DoneOutcome.Queued
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Tokens.ScreenPadding).testTag("markDone.sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Mark done", style = MaterialTheme.typography.titleLarge, color = tokens.text,
            modifier = Modifier.semantics { heading() }.testTag("markDone.title"),
        )
        Text(task.title, style = MaterialTheme.typography.titleMedium, color = tokens.text2, modifier = Modifier.testTag("markDone.task"))
        if (finished != null) {
            val next = when (finished) {
                is DoneOutcome.Saved -> finished.nextDue
                is DoneOutcome.Queued -> finished.nextDue
                else -> null
            }
            Text(
                if (finished is DoneOutcome.Queued) "Saved on this device. It will sync when you reconnect." else "Marked done.",
                color = tokens.text, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("markDone.result").semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(
                Tasks.schedule(task.rrule, next), color = tokens.text2, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("markDone.nextDue"),
            )
            Button(
                onClick = onFinished,
                colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("markDone.finish"),
            ) { Text("Done") }
            return@Column
        }
        OutlinedTextField(
            value = form.doneAt, onValueChange = { form = form.copy(doneAt = it) }, label = { Text("Done on (YYYY-MM-DD)") }, singleLine = true,
            isError = DoneProblem.BadDate in problems,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("markDone.date"),
        )
        Text(
            "By: you", color = tokens.text2,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("markDone.who"),
        )
        Box {
            val picked = contractors.firstOrNull { it.id == form.contractorId }
            OutlinedButton(
                onClick = { contractorMenu = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("markDone.contractor"),
            ) { Text("Contractor: ${picked?.name ?: "None"}", color = tokens.accent) }
            DropdownMenu(expanded = contractorMenu, onDismissRequest = { contractorMenu = false }) {
                DropdownMenuItem(text = { Text("None") }, onClick = { form = form.copy(contractorId = null); contractorMenu = false })
                contractors.forEach { contractor ->
                    DropdownMenuItem(
                        text = { Text(contractor.name) },
                        onClick = { form = form.copy(contractorId = contractor.id); contractorMenu = false },
                        modifier = Modifier.testTag("markDone.contractor.${contractor.name}"),
                    )
                }
            }
        }
        OutlinedTextField(
            value = form.cost, onValueChange = { form = form.copy(cost = it) }, label = { Text("Cost (optional)") }, singleLine = true,
            isError = DoneProblem.BadCost in problems, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("markDone.cost"),
        )
        OutlinedTextField(
            value = form.notes, onValueChange = { form = form.copy(notes = it) }, label = { Text("Notes (optional)") }, minLines = 2,
            modifier = Modifier.fillMaxWidth().testTag("markDone.notes"),
        )
        problems.forEach { problem ->
            Text(
                problem.message, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("markDone.problem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (outcome is DoneOutcome.Failed) {
            Text(
                "Could not mark it done. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("markDone.error").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onClose, enabled = !saving,
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("markDone.cancel"),
            ) { Text("Cancel", color = tokens.accent) }
            Button(
                onClick = {
                    saving = true
                    outcome = null
                    scope.launch {
                        outcome = onMarkDone(task, form)
                        saving = false
                    }
                },
                enabled = problems.isEmpty() && !saving,
                colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("markDone.save"),
            ) { Text(if (saving) "Saving…" else "Save") }
        }
    }
}

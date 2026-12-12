package com.abodenestly.maintenance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.AssetRecord
import com.abodenestly.sync.TaskRecord
import com.abodenestly.ui.ListRow
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * DESIGN E2 Tasks, E3 recurring and E5 task edit. Empty: a prompt and the form; otherwise the tasks soonest due first, each with
 * its schedule line (a tap edits one), and "+" adds one. Fully offline: it only reads and writes the local database.
 */
@Composable
fun TasksScreen(
    viewModel: TasksViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    today: () -> LocalDate = { LocalDate.now(ZoneOffset.UTC) },
    initialEditing: String? = null,
) {
    val ui by viewModel.state.collectAsState()
    TasksContent(
        ui, onSave = viewModel::save, onBack = onBack, today = today, modifier = modifier, initialEditing = initialEditing,
        onMarkDone = viewModel::markDone, initialDone = viewModel::initialDone,
    )
}

/** DESIGN E2, E3, E5 states: `empty`, `populated` (the list), `editing` (new or existing). Pure of the view model so component tests drive it with plain state. */
@Composable
internal fun TasksContent(
    ui: TasksUiState,
    onSave: suspend (String?, TaskForm) -> Boolean,
    onBack: () -> Unit,
    today: () -> LocalDate = { LocalDate.now(ZoneOffset.UTC) },
    modifier: Modifier = Modifier,
    initialEditing: String? = null,
    onMarkDone: (suspend (TaskRecord, DoneForm) -> DoneOutcome)? = null,
    initialDone: () -> DoneForm = { DoneForm(doneAt = today().toString()) },
) {
    val tokens = LocalTokens.current
    var editing by rememberSaveable { mutableStateOf(initialEditing) }
    // E4: the task being marked done; null shows the task form.
    var marking by rememberSaveable(editing) { mutableStateOf(false) }
    Column(modifier.fillMaxSize().background(tokens.bg).testTag("tasks.screen")) {
        TextButton(
            onClick = onBack,
            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).heightIn(min = Tokens.MinTouchTarget).testTag("tasks.back"),
        ) { Text("Back", color = tokens.accent) }
        Row(Modifier.fillMaxWidth().padding(start = Tokens.ScreenPadding, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Tasks", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                modifier = Modifier.weight(1f).testTag("tasks.title").semantics { heading() },
            )
            if (ui.tasks.isNotEmpty() && editing == null) {
                IconButton(onClick = { editing = NEW }, modifier = Modifier.testTag("tasks.new")) {
                    Icon(Icons.Filled.Add, contentDescription = "New task", tint = tokens.accent)
                }
            }
        }
        if (!ui.online) {
            OfflineBanner("You're offline. Changes will sync when you reconnect.", Modifier.padding(horizontal = Tokens.ScreenPadding))
        }
        if (ui.loaded) {
            val target = editing
            when {
                ui.tasks.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Add a job that repeats, like servicing the boiler or cleaning the gutters.", color = tokens.text2,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).testTag("tasks.empty"),
                    )
                    TaskFormFields(null, TaskForm(), ui.assets, null, onSave, onCancel = null, tag = "tasks.first")
                }
                target != null -> {
                    val task = ui.tasks.firstOrNull { it.id == target }
                    if (task != null && onMarkDone != null && marking) {
                        MarkDoneSheet(
                            task, initialDone(), ui.contractors, onMarkDone,
                            onClose = { marking = false }, onFinished = { marking = false; editing = null },
                        )
                    } else {
                        if (task != null && onMarkDone != null) {
                            Button(
                                onClick = { marking = true },
                                colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                                modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("tasks.markDone"),
                            ) { Text("Mark done") }
                        }
                        TaskFormFields(
                            task?.id, task?.let { TaskForm.of(it) } ?: TaskForm(), ui.assets, task,
                            { id, form -> onSave(id, form).also { saved -> if (saved) editing = null } },
                            onCancel = { editing = null }, tag = "tasks.form",
                        )
                    }
                }
                else -> {
                    val now = today()
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("tasks.list")) {
                        items(ui.tasks, key = { it.id }) { task -> TaskRow(task, now) { editing = task.id } }
                    }
                }
            }
        }
    }
}

private const val NEW = "new"

@Composable
private fun TaskRow(task: TaskRecord, today: LocalDate, onOpen: () -> Unit) {
    val tokens = LocalTokens.current
    val overdue = Tasks.isOverdue(task.nextDue, today)
    ListRow(
        title = task.title,
        subtitle = {
            Text(
                Tasks.schedule(task.rrule, task.nextDue), style = MaterialTheme.typography.bodyMedium,
                color = if (overdue) tokens.danger else tokens.text2, modifier = Modifier.testTag("tasks.row.${task.id}.schedule"),
            )
        },
        onClick = onOpen,
        modifier = Modifier.testTag("tasks.row.${task.title}"),
    )
}

private val TaskFormSaver = listSaver<TaskForm, String>(
    save = { f -> listOf(f.title, f.description, f.assetId.orEmpty(), f.frequency.name, f.customInterval, f.customUnit.name, f.nextDue) },
    restore = { v ->
        TaskForm(v[0], v[1], v[2].ifEmpty { null }, TaskFrequency.valueOf(v[3]), v[4], RecurrenceUnit.valueOf(v[5]), v[6])
    },
)

/**
 * The E5 fields with the RRulePicker. Save is off while a problem remains or a save is in flight. An empty title is not nagged
 * about until something was typed. [task], when editing, adds its current schedule line on top (E3).
 */
@Composable
internal fun TaskFormFields(
    id: String?,
    initial: TaskForm,
    assets: List<AssetRecord>,
    task: TaskRecord?,
    onSave: suspend (String?, TaskForm) -> Boolean,
    onCancel: (() -> Unit)?,
    tag: String,
) {
    val tokens = LocalTokens.current
    var form by rememberSaveable(id, stateSaver = TaskFormSaver) { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var assetMenu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val problems = Tasks.problems(form)
    val shown = problems.filter { it != TaskProblem.EmptyTitle || form.title.isNotEmpty() }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Tokens.ScreenPadding).testTag(tag),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (task != null) {
            Text(
                Tasks.schedule(task.rrule, task.nextDue), style = MaterialTheme.typography.titleMedium, color = tokens.text,
                modifier = Modifier.testTag("tasks.form.schedule"),
            )
        }
        OutlinedTextField(
            value = form.title, onValueChange = { form = form.copy(title = it) }, label = { Text("Title") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("tasks.form.title"),
        )
        OutlinedTextField(
            value = form.description, onValueChange = { form = form.copy(description = it) }, label = { Text("Description") }, minLines = 2,
            modifier = Modifier.fillMaxWidth().testTag("tasks.form.description"),
        )
        Box {
            val picked = assets.firstOrNull { it.id == form.assetId }
            OutlinedButton(
                onClick = { assetMenu = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("tasks.form.asset"),
            ) { Text("Asset: ${picked?.name ?: "None"}", color = tokens.accent) }
            DropdownMenu(expanded = assetMenu, onDismissRequest = { assetMenu = false }) {
                DropdownMenuItem(text = { Text("None") }, onClick = { form = form.copy(assetId = null); assetMenu = false })
                assets.forEach { asset ->
                    DropdownMenuItem(
                        text = { Text(asset.name) },
                        onClick = { form = form.copy(assetId = asset.id); assetMenu = false },
                        modifier = Modifier.testTag("tasks.form.asset.${asset.name}"),
                    )
                }
            }
        }
        Text("Repeats", style = MaterialTheme.typography.titleSmall, color = tokens.text2, modifier = Modifier.semantics { heading() })
        TaskFrequency.entries.chunked(3).forEach { rowItems ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowItems.forEach { freq ->
                    ChoiceButton(freq.title, form.frequency == freq, "tasks.form.freq.${freq.name}", Modifier.weight(1f)) { form = form.copy(frequency = freq) }
                }
            }
        }
        if (form.frequency == TaskFrequency.Custom) {
            OutlinedTextField(
                value = form.customInterval, onValueChange = { form = form.copy(customInterval = it) }, label = { Text("Every") }, singleLine = true,
                isError = TaskProblem.BadInterval in shown, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("tasks.form.interval"),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RecurrenceUnit.entries.forEach { unit ->
                    ChoiceButton(unit.noun, form.customUnit == unit, "tasks.form.unit.${unit.name}", Modifier.weight(1f)) { form = form.copy(customUnit = unit) }
                }
            }
        }
        OutlinedTextField(
            value = form.nextDue, onValueChange = { form = form.copy(nextDue = it) },
            label = { Text(if (form.frequency == TaskFrequency.OneOff) "Due on (YYYY-MM-DD)" else "Next due (YYYY-MM-DD, optional)") }, singleLine = true,
            isError = TaskProblem.BadDate in shown || TaskProblem.NeedsDate in shown,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("tasks.form.nextDue"),
        )
        shown.forEach { problem ->
            Text(
                problem.message, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("tasks.form.problem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (failed) {
            Text(
                "Could not save the task. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("tasks.form.error").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onCancel != null) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("tasks.form.cancel"),
                ) { Text("Cancel", color = tokens.accent) }
            }
            Button(
                onClick = {
                    saving = true
                    failed = false
                    scope.launch {
                        val saved = onSave(id, form)
                        saving = false
                        failed = !saved
                    }
                },
                enabled = problems.isEmpty() && !saving,
                colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("tasks.form.save"),
            ) { Text("Save") }
        }
    }
}

/** A picker choice: filled when selected, outlined otherwise. */
@Composable
private fun ChoiceButton(label: String, selected: Boolean, tag: String, modifier: Modifier, onClick: () -> Unit) {
    val tokens = LocalTokens.current
    val base = modifier.heightIn(min = Tokens.MinTouchTarget).testTag(tag).semantics { this.selected = selected }
    if (selected) {
        Button(onClick = onClick, modifier = base, colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface)) { Text(label, maxLines = 1) }
    } else {
        OutlinedButton(onClick = onClick, modifier = base) { Text(label, color = tokens.accent, maxLines = 1) }
    }
}

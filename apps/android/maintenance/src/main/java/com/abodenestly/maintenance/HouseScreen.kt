package com.abodenestly.maintenance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.HouseRecord
import com.abodenestly.ui.ListRow
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch

/**
 * DESIGN E12 House. With no house the form is shown empty; once there is one the houses are listed (a tap edits one) and "+"
 * opens an empty form. Fully offline: it only reads and writes the local database. [onBack] returns to the Maintenance list.
 */
@Composable
fun HouseScreen(viewModel: HouseViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ui by viewModel.state.collectAsState()
    HouseContent(ui, onSave = viewModel::save, onBack = onBack, modifier = modifier)
}

/** DESIGN E12 states: `empty` (the form), `populated` (the list), `editing` (the form over a house). Pure of the view model, so component tests drive it with plain state. */
@Composable
internal fun HouseContent(ui: HouseUiState, onSave: suspend (String?, HouseForm) -> Boolean, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalTokens.current
    // The house being edited, `NEW`, or null while the list shows.
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    Column(modifier.fillMaxSize().background(tokens.bg).testTag("house.screen")) {
        TextButton(
            onClick = onBack,
            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).heightIn(min = Tokens.MinTouchTarget).testTag("house.back"),
        ) { Text("Back", color = tokens.accent) }
        Row(Modifier.fillMaxWidth().padding(start = Tokens.ScreenPadding, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "House", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                modifier = Modifier.weight(1f).testTag("house.title").semantics { heading() },
            )
            if (ui.houses.isNotEmpty() && editing == null) {
                IconButton(onClick = { editing = NEW }, modifier = Modifier.testTag("house.new")) {
                    Icon(Icons.Filled.Add, contentDescription = "New house", tint = tokens.accent)
                }
            }
        }
        if (ui.writeFailed) {
            Text(
                "Could not save the house. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenPadding).testTag("house.error")
                    .semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (!ui.online) {
            OfflineBanner("You're offline. Changes will sync when you reconnect.", Modifier.padding(horizontal = Tokens.ScreenPadding))
        }
        if (ui.loaded) {
            val target = editing
            when {
                ui.houses.isEmpty() -> HouseFormFields(null, HouseForm(), onSave, onCancel = null, tag = "house.first")
                target != null -> {
                    val house = ui.houses.firstOrNull { it.id == target }
                    HouseFormFields(
                        house?.id, house?.let { HouseForm.of(it) } ?: HouseForm(),
                        { id, form -> onSave(id, form).also { saved -> if (saved) editing = null } },
                        onCancel = { editing = null }, tag = "house.form",
                    )
                }
                else -> LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("house.list")) {
                    items(ui.houses, key = { it.id }) { house -> HouseRow(house) { editing = house.id } }
                }
            }
        }
    }
}

private const val NEW = "new"

@Composable
private fun HouseRow(house: HouseRecord, onOpen: () -> Unit) {
    val tokens = LocalTokens.current
    val detail = Houses.detail(house)
    ListRow(
        title = house.name,
        subtitle = detail?.let { text -> { Text(text, style = MaterialTheme.typography.bodyMedium, color = tokens.text2, modifier = Modifier.testTag("house.row.detail")) } },
        onClick = onOpen,
        modifier = Modifier.testTag("house.row.${house.name}"),
    )
}

/**
 * The E12 fields. Save is off while a problem remains and while a save is in flight; [onSave] answers whether the house was
 * stored, and the form stays with a message when it was not. An empty name is not nagged about until something was typed.
 */
@Composable
internal fun HouseFormFields(id: String?, initial: HouseForm, onSave: suspend (String?, HouseForm) -> Boolean, onCancel: (() -> Unit)?, tag: String) {
    val tokens = LocalTokens.current
    var name by rememberSaveable(id) { mutableStateOf(initial.name) }
    var address by rememberSaveable(id) { mutableStateOf(initial.address) }
    var year by rememberSaveable(id) { mutableStateOf(initial.buildYear) }
    var notes by rememberSaveable(id) { mutableStateOf(initial.notes) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val form = HouseForm(name, address, year, notes)
    val problems = Houses.problems(form)
    val shown = problems.filter { it != HouseProblem.EmptyName || name.isNotEmpty() }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Tokens.ScreenPadding).testTag(tag),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("house.form.name"),
        )
        OutlinedTextField(
            value = address, onValueChange = { address = it }, label = { Text("Address") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("house.form.address"),
        )
        OutlinedTextField(
            value = year, onValueChange = { year = it }, label = { Text("Build year") }, singleLine = true,
            isError = HouseProblem.BadYear in shown,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("house.form.year"),
        )
        OutlinedTextField(
            value = notes, onValueChange = { notes = it }, label = { Text("Notes") }, minLines = 3,
            modifier = Modifier.fillMaxWidth().testTag("house.form.notes"),
        )
        shown.forEach { problem ->
            Text(
                problem.message, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("house.form.problem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (failed) {
            Text(
                "Could not save the house. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("house.form.error").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onCancel != null) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("house.form.cancel"),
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
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("house.form.save"),
            ) { Text("Save") }
        }
    }
}

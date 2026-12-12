package com.abodenestly.maintenance

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abodenestly.sync.ContractorRecord
import com.abodenestly.ui.ListRow
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch

/**
 * DESIGN E13 Contractors. Empty: a prompt and the form; otherwise the contractors by name (a tap on the row edits one), a phone
 * opens the dialer and an email the mail composer, and "+" adds one. Fully offline: it only reads and writes the local database.
 */
@Composable
fun ContractorsScreen(viewModel: ContractorsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ui by viewModel.state.collectAsState()
    ContractorsContent(ui, onSave = viewModel::save, onBack = onBack, modifier = modifier)
}

/** Opens [uri] for the platform to handle (`tel:` dialer, `mailto:` composer). A device with no app for it does nothing. */
internal fun openUri(context: Context, action: String, uri: String) {
    try {
        context.startActivity(Intent(action, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // No dialer or mail app on this device.
    }
}

/** DESIGN E13 states: `empty`, `populated` (the list), `editing`. Pure of the view model so component tests drive it with plain state. */
@Composable
internal fun ContractorsContent(ui: ContractorsUiState, onSave: suspend (String?, ContractorForm) -> Boolean, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalTokens.current
    val context = LocalContext.current
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    Column(modifier.fillMaxSize().background(tokens.bg).testTag("contractors.screen")) {
        TextButton(
            onClick = onBack,
            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).heightIn(min = Tokens.MinTouchTarget).testTag("contractors.back"),
        ) { Text("Back", color = tokens.accent) }
        Row(Modifier.fillMaxWidth().padding(start = Tokens.ScreenPadding, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Contractors", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                modifier = Modifier.weight(1f).testTag("contractors.title").semantics { heading() },
            )
            if (ui.contractors.isNotEmpty() && editing == null) {
                IconButton(onClick = { editing = NEW }, modifier = Modifier.testTag("contractors.new")) {
                    Icon(Icons.Filled.Add, contentDescription = "New contractor", tint = tokens.accent)
                }
            }
        }
        if (!ui.online) {
            OfflineBanner("You're offline. Changes will sync when you reconnect.", Modifier.padding(horizontal = Tokens.ScreenPadding))
        }
        if (ui.loaded) {
            val target = editing
            when {
                ui.contractors.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Keep the plumber, the electrician and the roofer where you can call them.", color = tokens.text2,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).testTag("contractors.empty"),
                    )
                    ContractorFormFields(null, ContractorForm(), onSave, onCancel = null, tag = "contractors.first")
                }
                target != null -> {
                    val contractor = ui.contractors.firstOrNull { it.id == target }
                    ContractorFormFields(
                        contractor?.id, contractor?.let { ContractorForm.of(it) } ?: ContractorForm(),
                        { id, form -> onSave(id, form).also { saved -> if (saved) editing = null } },
                        onCancel = { editing = null }, tag = "contractors.form",
                    )
                }
                else -> LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("contractors.list")) {
                    items(ui.contractors, key = { it.id }) { contractor ->
                        ContractorRow(
                            contractor, onOpen = { editing = contractor.id },
                            onDial = { openUri(context, Intent.ACTION_DIAL, it) }, onMail = { openUri(context, Intent.ACTION_SENDTO, it) },
                        )
                    }
                }
            }
        }
    }
}

private const val NEW = "new"

@Composable
private fun ContractorRow(contractor: ContractorRecord, onOpen: () -> Unit, onDial: (String) -> Unit, onMail: (String) -> Unit) {
    val tokens = LocalTokens.current
    val subtitle = Contractors.subtitle(contractor)
    val dial = Contractors.dialUri(contractor.phone)
    val mail = Contractors.mailUri(contractor.email)
    Column {
        ListRow(
            title = contractor.name,
            subtitle = subtitle?.let { text -> { Text(text, style = MaterialTheme.typography.bodyMedium, color = tokens.text2, modifier = Modifier.testTag("contractors.row.trade")) } },
            onClick = onOpen,
            modifier = Modifier.testTag("contractors.row.${contractor.name}"),
        )
        if (dial != null || mail != null) {
            Row(Modifier.padding(horizontal = Tokens.ScreenPadding), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (dial != null) {
                    TextButton(onClick = { onDial(dial) }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("contractors.row.${contractor.id}.phone")) {
                        Text(contractor.phone!!.trim(), color = tokens.accent)
                    }
                }
                if (mail != null) {
                    TextButton(onClick = { onMail(mail) }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("contractors.row.${contractor.id}.email")) {
                        Text(contractor.email!!.trim(), color = tokens.accent)
                    }
                }
            }
        }
    }
}

private val ContractorFormSaver = listSaver<ContractorForm, String>(
    save = { f -> listOf(f.name, f.trade, f.phone, f.email, f.notes) },
    restore = { v -> ContractorForm(v[0], v[1], v[2], v[3], v[4]) },
)

/** The E13 fields. Save is off while a problem remains or a save is in flight. An empty name is not nagged about until something was typed. */
@Composable
internal fun ContractorFormFields(id: String?, initial: ContractorForm, onSave: suspend (String?, ContractorForm) -> Boolean, onCancel: (() -> Unit)?, tag: String) {
    val tokens = LocalTokens.current
    var form by rememberSaveable(id, stateSaver = ContractorFormSaver) { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val problems = Contractors.problems(form)
    val shown = problems.filter { it != ContractorProblem.EmptyName || form.name.isNotEmpty() }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Tokens.ScreenPadding).testTag(tag),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = form.name, onValueChange = { form = form.copy(name = it) }, label = { Text("Name") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("contractors.form.name"),
        )
        OutlinedTextField(
            value = form.trade, onValueChange = { form = form.copy(trade = it) }, label = { Text("Trade (plumber, electrician…)") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("contractors.form.trade"),
        )
        OutlinedTextField(
            value = form.phone, onValueChange = { form = form.copy(phone = it) }, label = { Text("Phone") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("contractors.form.phone"),
        )
        OutlinedTextField(
            value = form.email, onValueChange = { form = form.copy(email = it) }, label = { Text("Email") }, singleLine = true,
            isError = ContractorProblem.BadEmail in shown, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("contractors.form.email"),
        )
        OutlinedTextField(
            value = form.notes, onValueChange = { form = form.copy(notes = it) }, label = { Text("Notes") }, minLines = 3,
            modifier = Modifier.fillMaxWidth().testTag("contractors.form.notes"),
        )
        shown.forEach { problem ->
            Text(
                problem.message, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("contractors.form.problem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (failed) {
            Text(
                "Could not save the contractor. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("contractors.form.error").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onCancel != null) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("contractors.form.cancel"),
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
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("contractors.form.save"),
            ) { Text("Save") }
        }
    }
}

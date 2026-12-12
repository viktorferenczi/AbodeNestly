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
import androidx.compose.ui.unit.dp
import com.abodenestly.scanner.ScannerDevice
import com.abodenestly.sync.AssetRecord
import com.abodenestly.ui.ListRow
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * DESIGN E8 Assets and E11 Asset edit. Empty: a prompt and the form; otherwise the assets grouped by room (a tap edits one) and "+" adds one.
 * Fully offline: it only reads and writes the local database.
 */
@Composable
fun AssetsScreen(
    viewModel: AssetsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    today: () -> LocalDate = LocalDate::now,
    labels: LabelActions? = null,
    scanner: (@Composable () -> ScannerDevice)? = null,
) {
    val ui by viewModel.state.collectAsState()
    AssetsContent(ui, onSave = viewModel::save, onBack = onBack, today = today, modifier = modifier, labels = labels, scanner = scanner)
}

/** DESIGN E8 and E11 states: `empty`, `populated` (grouped list), `editing`. Pure of the view model so component tests drive it with plain state. */
@Composable
internal fun AssetsContent(
    ui: AssetsUiState,
    onSave: suspend (String?, AssetForm) -> Boolean,
    onBack: () -> Unit,
    today: () -> LocalDate = LocalDate::now,
    modifier: Modifier = Modifier,
    labels: LabelActions? = null,
    scanner: (@Composable () -> ScannerDevice)? = null,
) {
    val tokens = LocalTokens.current
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    // E10: the asset whose QR label is open; null shows the asset form.
    var qrOpen by rememberSaveable(editing) { mutableStateOf(false) }
    // E8: the Scan QR camera is open.
    var scanning by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxSize().background(tokens.bg).testTag("assets.screen")) {
        TextButton(
            onClick = onBack,
            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).heightIn(min = Tokens.MinTouchTarget).testTag("assets.back"),
        ) { Text("Back", color = tokens.accent) }
        Row(Modifier.fillMaxWidth().padding(start = Tokens.ScreenPadding, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Assets", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                modifier = Modifier.weight(1f).testTag("assets.title").semantics { heading() },
            )
            if (scanner != null && ui.assets.isNotEmpty() && editing == null && !scanning) {
                TextButton(onClick = { scanning = true }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("assets.scanQr")) {
                    Text("Scan QR", color = tokens.accent)
                }
            }
            if (ui.assets.isNotEmpty() && editing == null && !scanning) {
                IconButton(onClick = { editing = NEW }, modifier = Modifier.testTag("assets.new")) {
                    Icon(Icons.Filled.Add, contentDescription = "New asset", tint = tokens.accent)
                }
            }
        }
        if (!ui.online) {
            OfflineBanner("You're offline. Changes will sync when you reconnect.", Modifier.padding(horizontal = Tokens.ScreenPadding))
        }
        if (ui.loaded) {
            val target = editing
            when {
                scanning && scanner != null -> QrScanSheet(
                    scanner(), ui.assets, onOpen = { id -> scanning = false; editing = id }, onClose = { scanning = false },
                )
                ui.assets.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Add the things you maintain: the boiler, the fridge, the roof.", color = tokens.text2,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).testTag("assets.empty"),
                    )
                    AssetFormFields(null, AssetForm(), onSave, onCancel = null, tag = "assets.first")
                }
                target != null -> {
                    val asset = ui.assets.firstOrNull { it.id == target }
                    if (asset != null && labels != null && qrOpen) {
                        QrLabelSheet(asset.id, asset.name, labels, onClose = { qrOpen = false })
                    } else {
                        if (asset != null && labels != null) {
                            OutlinedButton(
                                onClick = { qrOpen = true },
                                modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("assets.qr"),
                            ) { Text("QR label", color = tokens.accent) }
                        }
                        AssetFormFields(
                            asset?.id, asset?.let { AssetForm.of(it) } ?: AssetForm(),
                            { id, form -> onSave(id, form).also { saved -> if (saved) editing = null } },
                            onCancel = { editing = null }, tag = "assets.form",
                        )
                    }
                }
                else -> {
                    val groups = Assets.grouped(ui.assets)
                    val now = today()
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("assets.list")) {
                        groups.forEach { group ->
                            item(key = "room.${group.room}") {
                                Text(
                                    group.room, style = MaterialTheme.typography.titleSmall, color = tokens.text2,
                                    modifier = Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).semantics { heading() },
                                )
                            }
                            groupItems(group.assets, now) { editing = it }
                        }
                    }
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.groupItems(assets: List<AssetRecord>, today: LocalDate, onOpen: (String) -> Unit) {
    items(assets.size, key = { assets[it].id }) { index -> AssetRow(assets[index], today) { onOpen(assets[index].id) } }
}

private const val NEW = "new"

@Composable
private fun AssetRow(asset: AssetRecord, today: LocalDate, onOpen: () -> Unit) {
    val tokens = LocalTokens.current
    val subtitle = Assets.subtitle(asset)
    val warranty = Assets.warranty(asset, today)
    ListRow(
        title = asset.name,
        subtitle = if (subtitle == null && warranty.caption == null) null else {
            {
                Column {
                    subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = tokens.text2, modifier = Modifier.testTag("assets.row.detail")) }
                    warranty.caption?.let {
                        val colour = when (warranty.state) {
                            WarrantyState.Expiring -> tokens.warn
                            WarrantyState.Expired -> tokens.danger
                            else -> tokens.text2
                        }
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colour, modifier = Modifier.testTag("assets.row.warranty.${warranty.state.name}"))
                    }
                }
            }
        },
        onClick = onOpen,
        modifier = Modifier.testTag("assets.row.${asset.name}"),
    )
}

/** The E11 fields. Save is off while a problem remains or a save is in flight. An empty name is not nagged about until something was typed. */
@Composable
internal fun AssetFormFields(id: String?, initial: AssetForm, onSave: suspend (String?, AssetForm) -> Boolean, onCancel: (() -> Unit)?, tag: String) {
    val tokens = LocalTokens.current
    var form by rememberSaveable(id, stateSaver = androidx.compose.runtime.saveable.listSaver(
        save = { f -> listOf(f.name, f.kind, f.brand, f.model, f.serial, f.room, f.purchaseDate, f.price, f.warrantyUntil, f.notes) },
        restore = { v -> AssetForm(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9]) },
    )) { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val problems = Assets.problems(form)
    val shown = problems.filter { it != AssetProblem.EmptyName || form.name.isNotEmpty() }
    @Composable
    fun field(label: String, key: String, value: String, error: Boolean = false, minLines: Int = 1, set: (String) -> Unit) {
        OutlinedTextField(
            value = value, onValueChange = set, label = { Text(label) }, singleLine = minLines == 1, minLines = minLines, isError = error,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("assets.form.$key"),
        )
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Tokens.ScreenPadding).testTag(tag),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        field("Name", "name", form.name) { form = form.copy(name = it) }
        field("Kind (boiler, appliance…)", "kind", form.kind) { form = form.copy(kind = it) }
        field("Brand", "brand", form.brand) { form = form.copy(brand = it) }
        field("Model", "model", form.model) { form = form.copy(model = it) }
        field("Serial number", "serial", form.serial) { form = form.copy(serial = it) }
        field("Room", "room", form.room) { form = form.copy(room = it) }
        field("Purchase date (YYYY-MM-DD)", "purchaseDate", form.purchaseDate, AssetProblem.BadDate in shown) { form = form.copy(purchaseDate = it) }
        field("Price", "price", form.price, AssetProblem.BadPrice in shown) { form = form.copy(price = it) }
        field("Warranty until (YYYY-MM-DD)", "warrantyUntil", form.warrantyUntil, AssetProblem.BadDate in shown) { form = form.copy(warrantyUntil = it) }
        field("Notes", "notes", form.notes, minLines = 3) { form = form.copy(notes = it) }
        shown.forEach { problem ->
            Text(
                problem.message, color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("assets.form.problem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (failed) {
            Text(
                "Could not save the asset. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("assets.form.error").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onCancel != null) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("assets.form.cancel"),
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
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("assets.form.save"),
            ) { Text("Save") }
        }
    }
}

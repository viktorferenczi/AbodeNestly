package com.abodenestly.pantry

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.abodenestly.scanner.BarcodeScannerDialog
import com.abodenestly.scanner.ScannerSetup
import com.abodenestly.sync.CategoryRecord
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.ui.BarcodeIcon
import com.abodenestly.ui.EmptyState
import com.abodenestly.ui.ListRow
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens
import com.abodenestly.ui.UndoToast
import java.time.LocalDate
import kotlin.math.max

/** The D2 sheet as [PantryOverviewHost] mounts it; tests mount the sheet's body inline instead of a popup. */
internal typealias ItemSheetSlot = @Composable (
    sheet: ItemSheetState,
    places: List<LocationRow>,
    today: LocalDate,
    onSave: suspend (ItemDraft) -> Boolean,
    onDelete: (() -> Unit)?,
    onClose: () -> Unit,
    shoppingOn: Boolean,
    categories: List<CategoryRecord>,
) -> Unit

/**
 * DESIGN D1 (PANT-01, PANT-02): the Pantry tab root, with the D2 item sheet over it. [stored] is the saved selection (a
 * location id, or "" for All); an id that names no live location falls back to All. The search field (PANT-06) filters the
 * rows by name beside the chips; [storedSearch] is its saved text, restored into the view model once, and [onSearchChange] saves each edit. D3 opens from the Eat soon button. [shoppingOn] is the household's Shopping module flag: the D2 auto-add switch shows only then.
 */
@Composable
fun PantryOverviewScreen(
    viewModel: PantryViewModel,
    stored: String,
    onSelect: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    shoppingOn: Boolean = false,
    onOpenEatSoon: () -> Unit = {},
    /** PANT-11: opens D5's Usage from the header. */
    onOpenUsage: () -> Unit = {},
    /** PANT-12: opens D6's Recipes from the header. */
    onOpenRecipes: () -> Unit = {},
    storedSearch: String = "",
    onSearchChange: (String) -> Unit = {},
    people: PantryPeople = PantryPeople(),
    /** PANT-09: the barcode scanner's camera, lookup and storage; `null` hides the header's scan button. */
    scanner: ScannerSetup? = null,
    /** PANT-10: the item photo's API, loader and user; `null` leaves the photo out of the D2 sheet. */
    photos: PantryPhotoSetup? = null,
) {
    PantryOverviewHost(viewModel, stored, onSelect, onOpenSettings, modifier, shoppingOn, onOpenEatSoon, storedSearch, onSearchChange, scanner, onOpenUsage = onOpenUsage, onOpenRecipes = onOpenRecipes) { sheet, places, today, onSave, onDelete, onClose, shopping, categories ->
        // D2's History (PANT-07) follows the open item's movements; a new item has none.
        val history = (sheet as? ItemSheetState.Edit)?.let { rememberHistory(viewModel, it.item, people) }
        val photo: (@Composable (PantryItemRecord) -> Unit)? =
            if (photos != null) ({ item -> PantryItemPhoto(viewModel, item, photos) }) else null
        val pantry by viewModel.state.collectAsState()
        PantryItemSheet(sheet, places, today, onSave, onDelete, onClose, shopping, history, categories, photo, pantry.unitConversions)
    }
}

/** The History state of [item] for the sheet, or null until the first read comes back. */
@Composable
private fun rememberHistory(viewModel: PantryViewModel, item: PantryItemRecord, people: PantryPeople): HistoryState? {
    val source by remember(viewModel, item.id) { viewModel.history(item.id) }.collectAsState(null)
    return remember(source, people, item.unit) {
        source?.let { HistoryState(PantryHistory.rows(it.pulled, it.queued, people.meId, people.names), item.unit) }
    }
}

@Composable
internal fun PantryOverviewHost(
    viewModel: PantryViewModel,
    stored: String,
    onSelect: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    shoppingOn: Boolean = false,
    onOpenEatSoon: () -> Unit = {},
    storedSearch: String = "",
    onSearchChange: (String) -> Unit = {},
    scanner: ScannerSetup? = null,
    onOpenUsage: () -> Unit = {},
    onOpenRecipes: () -> Unit = {},
    sheet: ItemSheetSlot,
) {
    val ui by viewModel.state.collectAsState()
    val searchText by viewModel.searchText.collectAsState()
    // After process death the saved text comes back; while the process lives the view model already has it.
    LaunchedEffect(viewModel) { if (storedSearch.isNotEmpty() && viewModel.searchText.value.isEmpty()) viewModel.setSearch(storedSearch) }
    val adjusting by viewModel.adjusting.collectAsState()
    // A configuration change (rotation, font scale) is not leaving: the same view model keeps its timers, so the undo
    // window stays open. A real stop, or leaving the overview for Pantry settings, writes the deletes that are waiting.
    val activity = LocalContext.current.findActivity()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, LocalLifecycleOwner.current) {
        if (activity?.isChangingConfigurations != true) viewModel.flush()
    }
    DisposableEffect(viewModel) { onDispose { if (activity?.isChangingConfigurations != true) viewModel.flush() } }
    val selected = Locations.selection(stored, ui.rows)
    var scanning by rememberSaveable { mutableStateOf(false) }
    PantryOverviewContent(
        ui, selected, { onSelect(it.orEmpty()) }, onOpenSettings,
        onAdd = { viewModel.openNew(selected) }, onOpen = viewModel::open, onUndo = viewModel::undo, modifier = modifier,
        adjusting = adjusting, onToggleAdjust = viewModel::toggleAdjust, onMinus = viewModel::consumeOne, onPlus = viewModel::addOne,
        onOpenEatSoon = onOpenEatSoon, onOpenUsage = onOpenUsage, onOpenRecipes = onOpenRecipes,
        searchText = searchText, onSearch = { viewModel.setSearch(it); onSearchChange(it) },
        onScan = if (scanner != null) ({ scanning = true }) else null,
    )
    // PANT-09: the scanner is a full-screen modal over the overview; Add closes it and the new row shows through the live query.
    if (scanning && scanner != null) {
        val device = scanner.device()
        val scannerScope = rememberCoroutineScope()
        // The scanner outlives recompositions, so it reads the place when an item is added, not when it opened (the rows may still have been loading).
        val latestSelected by rememberUpdatedState(selected)
        val model = remember { viewModel.makeScanner({ latestSelected }, device, scanner.lookup, scanner.store, scannerScope) }
        BarcodeScannerDialog(model, device, scanner.images, onClose = { scanning = false })
    }
    ui.sheet?.let { open ->
        // A new sheet for another item (or a new item) starts from its own fields.
        key(if (open is ItemSheetState.Edit) open.item.id else "new") {
            sheet(
                open, ui.rows, ui.today,
                { draft ->
                    val saved = when (open) {
                        is ItemSheetState.New -> viewModel.createItem(draft) != null
                        is ItemSheetState.Edit -> viewModel.saveItem(open.item, draft)
                    }
                    if (saved) viewModel.closeSheet()
                    saved
                },
                (open as? ItemSheetState.Edit)?.let { edit -> { viewModel.delete(edit.item) } },
                viewModel::closeSheet,
                shoppingOn,
                ui.categories,
            )
        }
    }
}

/**
 * DESIGN D1 states: `empty` (no items at all), `filtered-empty` (a place or a search with none), `populated` and `offline`. [selected]
 * is a location id, or null for All. Pure of the view model, so component tests drive it with plain state.
 */
@Composable
internal fun PantryOverviewContent(
    ui: PantryUiState,
    selected: String?,
    onSelect: (String?) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onAdd: () -> Unit = {},
    onOpen: (PantryItemRecord) -> Unit = {},
    onUndo: (String) -> Unit = {},
    adjusting: String? = null,
    onToggleAdjust: (String) -> Unit = {},
    onMinus: (String) -> Unit = {},
    onPlus: (String) -> Unit = {},
    onOpenEatSoon: () -> Unit = {},
    onOpenUsage: () -> Unit = {},
    onOpenRecipes: () -> Unit = {},
    searchText: String = "",
    onSearch: (String) -> Unit = {},
    onScan: (() -> Unit)? = null,
) {
    val tokens = LocalTokens.current
    Box(modifier.fillMaxSize().background(tokens.bg).testTag("pantry.screen")) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = Tokens.ScreenPadding, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Pantry", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("pantry.title").semantics { heading() },
                )
                // Text rather than an icon: only the core icon set is a dependency, and it has none for this.
                // Tight padding and one line each, so two text buttons and three icons leave the title room on a 360 dp phone.
                TextButton(onClick = onOpenEatSoon, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("pantry.eatsoon")) {
                    Text("Eat soon", color = tokens.accent, maxLines = 1)
                }
                TextButton(onClick = onOpenUsage, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("pantry.usage")) {
                    Text("Usage", color = tokens.accent, maxLines = 1)
                }
                TextButton(onClick = onOpenRecipes, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("pantry.recipes")) {
                    Text("Recipes", color = tokens.accent, maxLines = 1)
                }
                if (onScan != null) {
                    IconButton(onClick = onScan, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("pantry.scan")) {
                        Icon(BarcodeIcon, contentDescription = "Scan barcode", tint = tokens.accent)
                    }
                }
                IconButton(onClick = onAdd, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("pantry.add")) {
                    Icon(Icons.Filled.Add, contentDescription = "Add item", tint = tokens.accent)
                }
                IconButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("pantry.settings")) {
                    Icon(Icons.Filled.Settings, contentDescription = "Pantry settings", tint = tokens.accent)
                }
            }
            if (!ui.online) {
                OfflineBanner("You're offline. Changes will sync when you reconnect.", Modifier.padding(horizontal = Tokens.ScreenPadding))
            }
            if (ui.loaded) {
                // A scrolling row of chips rather than a segmented control: a household can add any number of places, and a
                // fixed control truncates their names past about four.
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).testTag("pantry.segments"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LocationChip("All", selected == null, "pantry.chip.all") { onSelect(null) }
                    ui.rows.forEach { row -> LocationChip(row.name, selected == row.id, "pantry.chip.loc.${row.id}") { onSelect(row.id) } }
                }
                // The search narrows the rows before they are grouped, so it combines with the chips; D3 reads ui.items whole.
                val groups = PantryItems.rows(PantryItems.filter(ui.items, ui.query), ui.rows, selected)
                if (ui.items.isNotEmpty()) SearchField(searchText, onSearch)
                if (ui.items.isEmpty()) {
                    EmptyState(
                        "Add what's in your fridge", "Add item", onAdd, Modifier.testTag("pantry.empty"),
                        hint = "Keep track of what you have at home, and what is about to run out.", actionTag = "pantry.empty.add",
                    )
                } else if (groups.isEmpty() || groups.all { it.items.isEmpty() }) {
                    // Items exist, but not in this place.
                    val place = ui.rows.firstOrNull { it.id == selected }?.name
                    val searching = ui.query.isNotEmpty()
                    Column(Modifier.fillMaxWidth().padding(Tokens.ScreenPadding), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            if (searching) PantryItems.noMatchTitle(ui.query) else PantryItems.filteredEmptyTitle(place),
                            style = MaterialTheme.typography.titleMedium, color = tokens.text, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().testTag("pantry.filtered-empty").semantics { heading() },
                        )
                        if (searching) {
                            Text(PantryItems.NO_MATCH_HINT, style = MaterialTheme.typography.bodyMedium, color = tokens.text2, textAlign = TextAlign.Center, modifier = Modifier.testTag("pantry.filtered-empty.hint"))
                        }
                    }
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("pantry.list"), contentPadding = PaddingValues(bottom = 96.dp)) {
                        groups.forEach { group ->
                            // Under a single place the chip already says where the rows are.
                            if (selected == null) {
                                item(key = "h.${group.key}") { GroupHeader(group.name, "pantry.group.${group.key}") }
                            }
                            items(group.items, key = { it.id }) { item -> ItemRow(item, ui.today, item.id == adjusting, onOpen, onToggleAdjust, onMinus, onPlus) }
                        }
                    }
                }
            }
        }
        // Newest on top (DESIGN A6).
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            ui.pending.forEach { action ->
                key(action.id) { UndoToast(action.message, onUndo = { onUndo(action.id) }) }
            }
        }
    }
}

/**
 * DESIGN D1 search field, under the chips: at least 48 dp, a search icon, and a clear button while it has text. The keyboard's
 * Search action only puts the keyboard away: the list already follows the text.
 */
@Composable
private fun SearchField(text: String, onChange: (String) -> Unit) {
    val tokens = LocalTokens.current
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).padding(horizontal = Tokens.ScreenPadding).testTag("pantry.search"),
        placeholder = { Text("Search pantry") },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = tokens.text2) },
        trailingIcon = if (text.isEmpty()) {
            null
        } else {
            @Composable {
                IconButton(
                    onClick = { onChange("") },
                    modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("pantry.search.clear"),
                ) { Icon(Icons.Filled.Clear, contentDescription = "Clear search", tint = tokens.text2) }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    )
}

@Composable
private fun GroupHeader(text: String, tag: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = LocalTokens.current.text2,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).testTag(tag).semantics { heading() },
    )
}

/**
 * One item: the name, the expiry caption in words (coloured as well), and "qty unit" trailing. A tap on the title opens D2
 * for editing. Swiping right (never left: delete is in D2) opens the inline stepper, and so does the TalkBack action
 * "Adjust quantity", so it is reachable without swiping. The swipe never dismisses the row: it toggles and springs back.
 * A quantity below 0 from the server shows as 0.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ItemRow(
    item: PantryItemRecord,
    today: LocalDate,
    adjusting: Boolean,
    onOpen: (PantryItemRecord) -> Unit,
    onToggleAdjust: (String) -> Unit,
    onMinus: (String) -> Unit,
    onPlus: (String) -> Unit,
) {
    val tokens = LocalTokens.current
    val toggle by rememberUpdatedState { onToggleAdjust(item.id) }
    val caption = PantryItems.expiryCaption(item.expiresAt, today)
    // Text says it as well as colour (DESIGN Part G).
    val color = when (PantryItems.expiryState(item.expiresAt, today)) {
        ExpiryState.Expired -> tokens.danger
        ExpiryState.Soon -> tokens.warn
        null -> tokens.text2
    }
    val quantity = PantryItems.quantityLabel(max(0.0, item.quantity), item.unit)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { target ->
            if (target == SwipeToDismissBoxValue.StartToEnd) toggle()
            // Only the settled state is kept: a swipe never removes the row, it springs back.
            target == SwipeToDismissBoxValue.Settled
        },
    )
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = true,
        enableDismissFromEndToStart = false,
        backgroundContent = {
            val showing = dismissState.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Box(
                Modifier.fillMaxSize().background(if (showing) tokens.accent else Color.Transparent).padding(horizontal = Tokens.ScreenPadding),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (showing) Text("Adjust", color = tokens.surface, fontWeight = FontWeight.SemiBold)
            }
        },
    ) {
        val trailing: (@Composable () -> Unit)? = if (adjusting) {
            null
        } else {
            @Composable {
                Text(quantity, style = MaterialTheme.typography.bodyMedium, color = tokens.text2, modifier = Modifier.testTag("pantry.item.${item.id}.quantity"))
            }
        }
        Row(Modifier.fillMaxWidth().background(tokens.bg), verticalAlignment = Alignment.CenterVertically) {
            ListRow(
                title = item.name,
                subtitle = caption?.let { text ->
                    @Composable {
                        Text(text, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.testTag("pantry.item.${item.id}.expiry"))
                    }
                },
                // While the stepper is open it shows the quantity, so the row does not say it twice.
                trailing = trailing,
                onClick = { onOpen(item) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("pantry.item.${item.id}")
                    .semantics { customActions = listOf(CustomAccessibilityAction("Adjust quantity") { toggle(); true }) },
            )
            if (adjusting) RowStepper(item, quantity, onMinus, onPlus)
        }
    }
}

/**
 * DESIGN D1 row stepper: minus, the quantity, plus, in place of the quantity. Each button is at least 48 dp. Minus is off at
 * 0 or less. The quantity is a polite live region, so TalkBack says the new number after a tap. The buttons sit beside the
 * row's own click target, so a tap on one cannot also open D2.
 */
@Composable
private fun RowStepper(item: PantryItemRecord, quantity: String, onMinus: (String) -> Unit, onPlus: (String) -> Unit) {
    val tokens = LocalTokens.current
    val canUse = item.quantity > 0
    Row(Modifier.padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = { onMinus(item.id) },
            enabled = canUse,
            modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("pantry.item.${item.id}.minus"),
        ) {
            Icon(MinusIcon, contentDescription = "Use one ${item.name}", tint = if (canUse) tokens.accent else tokens.text2)
        }
        Text(
            quantity, style = MaterialTheme.typography.bodyMedium, color = tokens.text,
            modifier = Modifier.testTag("pantry.item.${item.id}.quantity").semantics { liveRegion = LiveRegionMode.Polite },
        )
        IconButton(
            onClick = { onPlus(item.id) },
            modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).testTag("pantry.item.${item.id}.plus"),
        ) {
            Icon(Icons.Filled.Add, contentDescription = "Add one ${item.name}", tint = tokens.accent)
        }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** One segment: at least 48 × 48 dp, and TalkBack announces whether it is selected. */
@Composable
private fun LocationChip(label: String, isSelected: Boolean, tag: String, onClick: () -> Unit) {
    val tokens = LocalTokens.current
    FilterChip(
        selected = isSelected,
        onClick = onClick,
        label = { Text(label, maxLines = 1) },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = tokens.surface2, labelColor = tokens.text,
            selectedContainerColor = tokens.accentBg, selectedLabelColor = tokens.accent,
        ),
        modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).widthIn(min = Tokens.MinTouchTarget).semantics { selected = isSelected }.testTag(tag),
    )
}

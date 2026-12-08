package com.abodenestly.pantry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch

/** The form's ingredient rows survive a rotation or process death: five strings per row, flat. */
private val DraftRowsSaver = listSaver<SnapshotStateList<RecipeIngredientDraft>, String>(
    save = { rows -> rows.flatMap { listOf(it.key, it.existingId.orEmpty(), it.name, it.quantity, it.unit) } },
    restore = { flat ->
        flat.chunked(5).map { RecipeIngredientDraft(it[0], it[1].ifEmpty { null }, it[2], it[3], it[4]) }.toMutableStateList()
    },
)

/**
 * DESIGN D7 edit state and D6 "+" in a [ModalBottomSheet] (PANT-12). [editing] is the recipe being changed, or null for a new one.
 * Dismissing it (swipe, scrim, Back) is Cancel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecipeSheet(
    editing: RecipeSummary?,
    onSave: suspend (String, String, List<RecipeIngredientDraft>) -> Boolean,
    onDelete: (suspend () -> Boolean)?,
    onClose: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState, containerColor = LocalTokens.current.bg) {
        RecipeSheetContent(editing, onSave, onDelete, onClose)
    }
}

/**
 * The sheet's body: Name, Instructions and ingredient rows (Name, Amount, Unit, remove) with "Add ingredient", and "Delete recipe" when
 * editing. [onSave] and [onDelete] answer whether the change was stored; the sheet stays open with a message when it was not. A row left
 * blank is ignored; an amount must be above 0 or empty (a comma is accepted). Problems show once Save was pressed or something was typed.
 * Tested directly so Robolectric never drives the popup. Twins: iOS `RecipeSheet`, web `RecipeSheet`.
 */
@Composable
internal fun RecipeSheetContent(
    editing: RecipeSummary?,
    onSave: suspend (String, String, List<RecipeIngredientDraft>) -> Boolean,
    onDelete: (suspend () -> Boolean)?,
    onClose: () -> Unit,
) {
    val tokens = LocalTokens.current
    val identity = editing?.id ?: "new"
    var name by rememberSaveable(identity) { mutableStateOf(editing?.recipe?.name.orEmpty()) }
    var instructions by rememberSaveable(identity) { mutableStateOf(editing?.recipe?.instructions.orEmpty()) }
    val rows = rememberSaveable(identity, saver = DraftRowsSaver) {
        val saved = PantryRecipes.drafts(editing?.lines?.map { it.ingredient }.orEmpty())
        (saved.ifEmpty { listOf(RecipeIngredientDraft()) }).toMutableStateList()
    }
    var dirty by rememberSaveable(identity) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var failureCount by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val save by rememberUpdatedState(onSave)
    val delete by rememberUpdatedState(onDelete)
    val check = PantryRecipes.validate(name, rows)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun submit() {
        dirty = true
        if (!check.isValid || busy) return
        busy = true
        failed = false
        scope.launch {
            val saved = save(name, instructions, rows.toList())
            busy = false
            failed = !saved
            if (!saved) failureCount++
        }
    }

    fun remove() {
        val action = delete ?: return
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            val done = action()
            busy = false
            failed = !done
            if (!done) failureCount++
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = Tokens.ScreenPadding).padding(bottom = Tokens.ScreenPadding).testTag("recipesheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (editing == null) "New recipe" else "Edit recipe",
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = tokens.text,
            modifier = Modifier.semantics { heading() },
        )
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                dirty = true
            },
            label = { Text("Name") },
            singleLine = true,
            isError = dirty && check.nameEmpty,
            modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).focusRequester(focus).testTag("recipesheet.name"),
        )
        if (dirty && check.nameEmpty) {
            Text(
                "Enter a name", color = tokens.danger, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("recipesheet.nameProblem").semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        OutlinedTextField(
            value = instructions,
            onValueChange = { instructions = it },
            label = { Text("Instructions") },
            minLines = 3,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth().testTag("recipesheet.instructions"),
        )
        Text(
            "Ingredients", style = MaterialTheme.typography.titleMedium, color = tokens.text,
            modifier = Modifier.semantics { heading() },
        )
        rows.forEachIndexed { index, row ->
            key(row.key) {
                val number = index + 1
                val issue = if (dirty && index < check.issues.size) check.issues[index] else RecipeIngredientIssue()
                Column(Modifier.fillMaxWidth().testTag("recipesheet.ingredient.$index"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = row.name,
                            onValueChange = { rows[index] = row.copy(name = it) },
                            label = { Text("Name") },
                            singleLine = true,
                            isError = issue.nameEmpty,
                            modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).semantics { contentDescription = "Ingredient $number name" }
                                .testTag("recipesheet.ingredient.$index.name"),
                        )
                        OutlinedTextField(
                            value = row.quantity,
                            onValueChange = { rows[index] = row.copy(quantity = it) },
                            label = { Text("Amount") },
                            singleLine = true,
                            isError = issue.quantityInvalid,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.width(96.dp).heightIn(min = Tokens.MinTouchTarget).semantics { contentDescription = "Ingredient $number amount" }
                                .testTag("recipesheet.ingredient.$index.quantity"),
                        )
                        OutlinedTextField(
                            value = row.unit,
                            onValueChange = { rows[index] = row.copy(unit = it) },
                            label = { Text("Unit") },
                            singleLine = true,
                            modifier = Modifier.width(80.dp).heightIn(min = Tokens.MinTouchTarget).semantics { contentDescription = "Ingredient $number unit" }
                                .testTag("recipesheet.ingredient.$index.unit"),
                        )
                        IconButton(
                            onClick = { rows.removeAt(index) },
                            modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).width(Tokens.MinTouchTarget).testTag("recipesheet.ingredient.$index.remove"),
                        ) { Icon(MinusIcon, contentDescription = "Remove ingredient $number", tint = tokens.danger) }
                    }
                    if (issue.nameEmpty) {
                        Text(
                            "Enter a name for ingredient $number", color = tokens.danger, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("recipesheet.ingredient.$index.nameProblem").semantics { liveRegion = LiveRegionMode.Assertive },
                        )
                    }
                    if (issue.quantityInvalid) {
                        Text(
                            "Enter an amount above 0 for ingredient $number, or leave it empty", color = tokens.danger, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("recipesheet.ingredient.$index.quantityProblem").semantics { liveRegion = LiveRegionMode.Assertive },
                        )
                    }
                }
            }
        }
        TextButton(
            onClick = { rows.add(RecipeIngredientDraft()) },
            modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("recipesheet.addIngredient"),
        ) { Text("Add ingredient", color = tokens.accent) }
        if (failed) {
            // A fresh node per failure, so TalkBack announces a repeat failure again.
            key(failureCount) {
                Text(
                    "Could not save the recipe. Try again.", color = tokens.danger, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("recipesheet.error").semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("recipesheet.cancel"),
            ) { Text("Cancel", color = tokens.accent) }
            Button(
                onClick = { submit() },
                enabled = !busy && !(dirty && !check.isValid),
                colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("recipesheet.save"),
            ) { Text("Save") }
        }
        if (editing != null && onDelete != null) {
            TextButton(
                onClick = { remove() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("recipesheet.delete"),
            ) { Text("Delete recipe", color = tokens.danger) }
        }
    }
}

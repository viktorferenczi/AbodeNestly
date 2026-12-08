package com.abodenestly.pantry

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.OfflineBanner
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.launch
import java.util.Locale

private const val OFFLINE_NOTE = "You're offline. Recipes are matched against what is on this device."

/**
 * DESIGN D6, "Recipes" (PANT-12): an All / Can make segment, rows of the name and "7 of 9 in stock", and "+" for a new recipe. The match is
 * computed from the local pantry, so it works offline. [onOpen] opens D7 for a recipe id. Twins: iOS `RecipesView`, web `RecipeList`.
 */
@Composable
fun RecipesScreen(viewModel: RecipesViewModel, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val ui by viewModel.state.collectAsState()
    val filter by viewModel.filter.collectAsState()
    var creating by rememberSaveable { mutableStateOf(false) }
    RecipesListContent(ui, filter, viewModel::setFilter, onBack, onAdd = { creating = true }, onOpen = onOpen, modifier = modifier)
    if (creating) {
        RecipeSheet(
            editing = null,
            onSave = { name, instructions, rows ->
                val id = viewModel.save(null, name, instructions, rows)
                if (id != null) {
                    creating = false
                    onOpen(id)
                }
                id != null
            },
            onDelete = null,
            onClose = { creating = false },
        )
    }
}

/** D6's states: `empty`, `can-make-empty`, `populated` (not loaded: nothing yet). Plain state in, so component tests need no database. */
@Composable
internal fun RecipesListContent(
    ui: RecipesUiState,
    filter: RecipeFilter,
    onFilter: (RecipeFilter) -> Unit,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalTokens.current
    val rows = PantryRecipes.filter(ui.summaries, filter)
    Box(modifier.fillMaxSize().background(tokens.bg).testTag("recipes.screen")) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenPadding), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("recipes.back")) {
                    Text("Back", color = tokens.accent)
                }
                Text(
                    "Recipes", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                    modifier = Modifier.weight(1f).testTag("recipes.title").semantics { heading() },
                )
                TextButton(onClick = onAdd, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("recipes.add")) {
                    Text("Add", color = tokens.accent)
                }
            }
            if (!ui.online) OfflineBanner(OFFLINE_NOTE, Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp))
            if (ui.loaded) {
                if (ui.summaries.isEmpty()) {
                    EmptyRecipes(onAdd)
                } else {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).testTag("recipes.filter"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = filter == RecipeFilter.All, onClick = { onFilter(RecipeFilter.All) },
                            label = { Text("All") }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("recipes.filter.all"),
                        )
                        FilterChip(
                            selected = filter == RecipeFilter.CanMake, onClick = { onFilter(RecipeFilter.CanMake) },
                            label = { Text("Can make") }, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("recipes.filter.canmake"),
                        )
                    }
                    if (rows.isEmpty()) {
                        Column(Modifier.fillMaxWidth().padding(Tokens.ScreenPadding).testTag("recipes.canMakeEmpty"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                "Nothing to cook right now", style = MaterialTheme.typography.titleMedium, color = tokens.text, textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().semantics { heading() },
                            )
                            Text(
                                "You are missing something for every recipe. Pick All to see what each one needs.",
                                style = MaterialTheme.typography.bodyMedium, color = tokens.text2, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("recipes.list")) {
                            items(rows, key = { it.id }) { row -> RecipeRow(row, onOpen) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecipeRow(row: RecipeSummary, onOpen: (String) -> Unit) {
    val tokens = LocalTokens.current
    val tag = "recipes.row.${row.id}"
    val stock = PantryRecipes.stockLabel(row.have, row.total)
    Row(
        Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).clickable { onOpen(row.id) }.padding(horizontal = Tokens.ScreenPadding, vertical = 12.dp)
            .testTag(tag).semantics(mergeDescendants = true) { contentDescription = "${row.recipe.name}, $stock" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(row.recipe.name, style = MaterialTheme.typography.bodyLarge, color = tokens.text, modifier = Modifier.weight(1f).testTag("$tag.name"))
        Text(
            stock, style = MaterialTheme.typography.bodyMedium, color = if (row.canMake) tokens.accent else tokens.text2,
            modifier = Modifier.padding(start = 12.dp).testTag("$tag.stock"),
        )
    }
}

@Composable
private fun EmptyRecipes(onAdd: () -> Unit) {
    val tokens = LocalTokens.current
    Column(
        Modifier.fillMaxWidth().padding(Tokens.ScreenPadding).testTag("recipes.empty"),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "No recipes yet", style = MaterialTheme.typography.titleMedium, color = tokens.text, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().semantics { heading() },
        )
        Text(
            "Save the recipes you cook, and see which ones you can make from what is in your pantry.",
            style = MaterialTheme.typography.bodyMedium, color = tokens.text2, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = onAdd,
            colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
            modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("recipes.first"),
        ) { Text("Add your first recipe") }
    }
}

/**
 * DESIGN D7, a recipe (PANT-12): the ingredients with "In stock" or a highlighted "Missing", then the instructions. Edit opens the form;
 * deleting there closes this screen. [shoppingOn] is the household's Shopping flag. Twins: iOS `RecipeDetailView`, web `RecipeDetail`.
 */
@Composable
fun RecipeDetailScreen(viewModel: RecipesViewModel, recipeId: String, shoppingOn: Boolean, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ui by viewModel.state.collectAsState()
    var editing by rememberSaveable(recipeId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(recipeId) { viewModel.clearNotice() }
    val summary = ui.summary(recipeId)
    RecipeDetailContent(
        summary, ui.loaded, shoppingOn, ui.target, ui.notice, ui.online, onBack, noticeCount = ui.noticeCount,
        onEdit = { editing = true }, onAddMissing = { if (summary != null) scope.launch { viewModel.addMissing(summary) } },
        modifier = modifier,
    )
    if (editing && summary != null) {
        RecipeSheet(
            editing = summary,
            onSave = { name, instructions, rows ->
                val saved = viewModel.save(summary, name, instructions, rows) != null
                if (saved) editing = false
                saved
            },
            onDelete = {
                val deleted = viewModel.delete(summary.id)
                if (deleted) {
                    editing = false
                    onBack()
                }
                deleted
            },
            onClose = { editing = false },
        )
    }
}

/** D7's states: `in-stock`/`missing-some` lines, `all-in-stock`, no ingredients, and a recipe that is gone. Plain state in. */
@Composable
internal fun RecipeDetailContent(
    summary: RecipeSummary?,
    loaded: Boolean,
    shoppingOn: Boolean,
    target: com.abodenestly.sync.RecipeTargetList?,
    notice: String?,
    online: Boolean,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onAddMissing: () -> Unit,
    modifier: Modifier = Modifier,
    locale: Locale = Locale.getDefault(),
    noticeCount: Int = 0,
) {
    val tokens = LocalTokens.current
    Box(modifier.fillMaxSize().background(tokens.bg).testTag("recipe.screen")) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenPadding), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("recipe.back")) {
                    Text("Back", color = tokens.accent)
                }
                Text(
                    summary?.recipe?.name ?: "Recipe", style = MaterialTheme.typography.headlineSmall, color = tokens.text, maxLines = 2,
                    modifier = Modifier.weight(1f).testTag("recipe.title").semantics { heading() },
                )
                if (summary != null) {
                    TextButton(onClick = onEdit, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget).testTag("recipe.edit")) {
                        Text("Edit", color = tokens.accent)
                    }
                }
            }
            if (!online) OfflineBanner(OFFLINE_NOTE, Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp))
            if (summary != null) {
                val missing = summary.lines.count { !it.inStock }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
                    item {
                        val caption = when {
                            summary.total == 0 -> "No ingredients yet"
                            missing == 0 -> "You have everything"
                            else -> PantryRecipes.stockLabel(summary.have, summary.total)
                        }
                        Text(
                            caption, style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).testTag("recipe.caption"),
                        )
                    }
                    if (summary.lines.isNotEmpty()) {
                        item {
                            Text(
                                "Ingredients", style = MaterialTheme.typography.titleMedium, color = tokens.text,
                                modifier = Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).semantics { heading() },
                            )
                        }
                        items(summary.lines, key = { it.id }) { line -> IngredientRow(line, locale) }
                    }
                    val instructions = summary.recipe.instructions
                    if (!instructions.isNullOrEmpty()) {
                        item {
                            Text(
                                "Instructions", style = MaterialTheme.typography.titleMedium, color = tokens.text,
                                modifier = Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).semantics { heading() },
                            )
                            Text(
                                instructions, style = MaterialTheme.typography.bodyMedium, color = tokens.text,
                                modifier = Modifier.padding(horizontal = Tokens.ScreenPadding).testTag("recipe.instructions"),
                            )
                        }
                    }
                    if (shoppingOn && missing > 0) {
                        item {
                            Column(Modifier.fillMaxWidth().padding(Tokens.ScreenPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (target != null) {
                                    Button(
                                        onClick = onAddMissing,
                                        colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                                        modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("recipe.addMissing"),
                                    ) { Text("Add missing to list") }
                                } else {
                                    Text(
                                        "Create a shopping list to add what is missing.", style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                                        modifier = Modifier.testTag("recipe.noList"),
                                    )
                                }
                                if (notice != null) {
                                    // A fresh node per notice, so TalkBack announces the same text again after a repeat tap.
                                    key(noticeCount) {
                                        Text(
                                            notice, style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                                            modifier = Modifier.testTag("recipe.notice").semantics { liveRegion = LiveRegionMode.Polite },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (loaded) {
                Column(Modifier.fillMaxWidth().padding(Tokens.ScreenPadding).testTag("recipe.notFound"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Recipe not found", style = MaterialTheme.typography.titleMedium, color = tokens.text, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().semantics { heading() },
                    )
                    Text(
                        "It may have been deleted on another device.", style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun IngredientRow(line: RecipeLine, locale: Locale) {
    val tokens = LocalTokens.current
    val tag = "recipe.ingredient.${line.id}"
    val label = PantryRecipes.ingredientLabel(line.ingredient, locale)
    val status = if (line.inStock) "In stock" else "Missing"
    Row(
        Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).testTag(tag)
            .semantics(mergeDescendants = true) { contentDescription = "$label, $status" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, style = MaterialTheme.typography.bodyLarge, fontWeight = if (line.inStock) FontWeight.Normal else FontWeight.SemiBold,
            color = if (line.inStock) tokens.text else tokens.warn, modifier = Modifier.weight(1f).testTag("$tag.label"),
        )
        Text(status, style = MaterialTheme.typography.bodySmall, color = tokens.text2, modifier = Modifier.padding(start = 12.dp).testTag("$tag.status"))
    }
}

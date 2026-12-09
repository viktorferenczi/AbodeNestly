package com.abodenestly.pantry

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abodenestly.core.api.ApiService
import com.abodenestly.core.members.MembersCache
import com.abodenestly.scanner.ScannerSetup
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.SyncEngine
import com.abodenestly.ui.LocalPendingFlushes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/**
 * The Pantry tab: the module's one entry point, mounted by the app shell only while the Pantry module is on. It owns its
 * sub-navigation until the NavHost lands with the tab shell (X7): Pantry settings, Eat soon (D3), Usage (D5) and Recipes (D6, with a recipe D7 over it) are saved flags with a back handler, like
 * the Shopping tab's Stores. [shoppingOn] is the household's Shopping flag (the D2 auto-add switch needs it). Reads and writes go to the local database, so everything works offline. [meId] and [membersCache] name who moved the stock in D2's History.
 */
@Composable
fun PantryTab(
    householdId: UUID,
    database: DatabaseRegistry,
    sync: SyncEngine,
    isOnline: StateFlow<Boolean>,
    shoppingOn: Boolean,
    modifier: Modifier = Modifier,
    meId: UUID? = null,
    membersCache: MembersCache? = null,
    /** PANT-09: the barcode scanner (lookup, camera, storage); `null` hides the overview's scan button. */
    scanner: ScannerSetup? = null,
    /** PANT-10: the item photo's API, loader and user; `null` leaves the photo out of the D2 sheet. */
    photos: PantryPhotoSetup? = null,
    /** PANT-13: writes a unit conversion straight to the server; `null` makes the conversion sheet's Save fail. */
    api: ApiService? = null,
    /** PANT-16: the id of an item a tapped notice names; the tab opens its D2 sheet once the items have loaded, then calls [onItemOpened]. */
    openItemId: String? = null,
    onItemOpened: () -> Unit = {},
) {
    // Keyed by household: the screens follow that household's database, and a switch starts a fresh model. One model
    // serves D1, D2 and D4, so a rename shows on the segment at once and only one observation runs.
    val pantry: PantryViewModel = viewModel(key = "pantry.locations.$householdId") {
        PantryViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline, api = api)
    }
    // The household switch awaits this before it opens the next household's file, so a delete waiting out its undo window
    // is written to this household and not dropped. The ON_STOP and dispose flush in the overview stays as the fallback.
    val flushes = LocalPendingFlushes.current
    DisposableEffect(pantry, flushes) {
        val hook: suspend () -> Unit = { pantry.flushNow() }
        flushes?.pantry = hook
        onDispose { if (flushes != null && flushes.pantry === hook) flushes.pantry = null }
    }
    // D2's History names who moved the stock from the cached members list; without it, "Member" (PANT-07).
    var people by remember(householdId, meId, membersCache) { mutableStateOf(PantryPeople(meId)) }
    LaunchedEffect(householdId, meId, membersCache) {
        val cached = if (membersCache == null) null else try {
            membersCache.read(householdId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        people = PantryPeople.of(meId, cached)
    }
    var settingsOpen by rememberSaveable(householdId) { mutableStateOf(false) }
    var eatSoonOpen by rememberSaveable(householdId) { mutableStateOf(false) }
    var usageOpen by rememberSaveable(householdId) { mutableStateOf(false) }
    // PANT-12: D6 is a saved flag, D7 the saved id of the open recipe ("" is the list).
    var recipesOpen by rememberSaveable(householdId) { mutableStateOf(false) }
    var recipeId by rememberSaveable(householdId) { mutableStateOf("") }
    // The selected location, saved with the instance state so it survives process death ("" is All).
    var location by rememberSaveable(householdId) { mutableStateOf("") }
    // The search text, saved the same way: the view model holds it while the process lives, this brings it back after process death.
    var search by rememberSaveable(householdId) { mutableStateOf("") }
    // PANT-16 AC2: a tapped eat-soon notice opens the item it names, over whichever Pantry screen was showing. An id that is
    // not a live item (deleted since) opens nothing; either way the request is consumed.
    val pantryUi by pantry.state.collectAsState()
    LaunchedEffect(openItemId, pantryUi.loaded, pantryUi.items) {
        val wanted = openItemId ?: return@LaunchedEffect
        if (!pantryUi.loaded) return@LaunchedEffect
        settingsOpen = false
        eatSoonOpen = false
        usageOpen = false
        recipesOpen = false
        recipeId = ""
        pantryUi.items.firstOrNull { it.id == wanted }?.let(pantry::open)
        onItemOpened()
    }
    Box(modifier.fillMaxSize().testTag("tab.pantry.content")) {
        if (settingsOpen) {
            BackHandler { settingsOpen = false }
            PantrySettingsScreen(pantry, onBack = { settingsOpen = false })
        } else if (eatSoonOpen) {
            BackHandler { eatSoonOpen = false }
            EatSoonScreen(pantry, onBack = { eatSoonOpen = false })
        } else if (recipesOpen) {
            // One model serves D6 and D7, so the list and a recipe opened over it share one observation of the local rows.
            val recipes: RecipesViewModel = viewModel(key = "pantry.recipes.$householdId") {
                RecipesViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline, userId = meId?.toString())
            }
            if (recipeId.isNotEmpty()) {
                BackHandler { recipeId = "" }
                RecipeDetailScreen(recipes, recipeId, shoppingOn, onBack = { recipeId = "" })
            } else {
                BackHandler { recipesOpen = false }
                RecipesScreen(recipes, onBack = { recipesOpen = false }, onOpen = { recipeId = it })
            }
        } else if (usageOpen) {
            BackHandler { usageOpen = false }
            UsageScreen(pantry, onBack = { usageOpen = false })
        } else {
            PantryOverviewScreen(
                pantry, stored = location, onSelect = { location = it }, onOpenSettings = { settingsOpen = true }, shoppingOn = shoppingOn,
                onOpenEatSoon = { eatSoonOpen = true }, onOpenUsage = { usageOpen = true }, onOpenRecipes = { recipesOpen = true },
                storedSearch = search, onSearchChange = { search = it }, people = people, scanner = scanner, photos = photos,
            )
        }
    }
}

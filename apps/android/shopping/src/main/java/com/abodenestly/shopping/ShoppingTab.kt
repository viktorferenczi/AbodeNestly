package com.abodenestly.shopping

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abodenestly.core.api.ApiService
import com.abodenestly.scanner.ScannerSetup
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.SyncEngine
import java.util.UUID
import kotlinx.coroutines.flow.StateFlow

/**
 * The Shopping tab: the module's one entry point, mounted by the app shell only while the Shopping module is on. It owns
 * its sub-navigation until the NavHost lands with the tab shell (X7): an open list and the Stores screen are saved flags with back handlers,
 * like Members and Settings. Reads and writes go to the local database, so everything works offline.
 */
@Composable
fun ShoppingTab(
    householdId: UUID,
    database: DatabaseRegistry,
    sync: SyncEngine,
    isOnline: StateFlow<Boolean>,
    /** The signed-in user, recorded as `created_by` on the items they add. */
    userId: UUID?,
    modifier: Modifier = Modifier,
    /** SHOP-10: the barcode scanner (lookup, camera, storage); `null` hides the quick-add bar's scan button. */
    scanner: ScannerSetup? = null,
    /** SHOP-13: the share link's origin and API calls; `null` hides "Share" from the List actions menu. */
    share: ShareSetup? = null,
    /** SHOP-14: the microphone and recognizer; `null` hides the quick-add bar's mic button. */
    voice: VoiceSetup? = null,
    /** SHOP-16: the pantry module is on, for the "from pantry" badge and the restock prompt. */
    pantryOn: Boolean = false,
    /** SHOP-06: the direct writes behind C5 (`store_item_order` has no id, so `/sync` cannot carry them); `null` makes a move or reset fail as offline. */
    api: ApiService? = null,
) {
    // Keyed by household: the overview follows that household's database, and a switch starts a fresh model.
    val lists: ListsViewModel = viewModel(key = "shopping.lists.$householdId") {
        ListsViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline)
    }
    var openListId by rememberSaveable(householdId) { mutableStateOf<String?>(null) }
    // Stores sits above Lists and the open list (SHOP-05): back returns to where it was opened.
    var storesOpen by rememberSaveable(householdId) { mutableStateOf(false) }
    // C5 sits above Stores (SHOP-06): the store's id and name, or null.
    var openStoreId by rememberSaveable(householdId) { mutableStateOf<String?>(null) }
    var openStoreName by rememberSaveable(householdId) { mutableStateOf("") }
    Box(modifier.fillMaxSize().testTag("tab.shopping.content")) {
        val id = openListId
        val storeId = openStoreId
        if (storesOpen && storeId != null) {
            BackHandler { openStoreId = null }
            val detail: StoreDetailViewModel = viewModel(key = "shopping.store.$householdId.$storeId") {
                StoreDetailViewModel(householdId, storeId, database, api, isOnline = isOnline)
            }
            StoreDetailScreen(detail, openStoreName, onBack = { openStoreId = null })
        } else if (storesOpen) {
            BackHandler { storesOpen = false }
            val stores: StoresViewModel = viewModel(key = "shopping.stores.$householdId") {
                StoresViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline)
            }
            StoresScreen(stores, onBack = { storesOpen = false }, onOpen = { row -> openStoreName = row.name; openStoreId = row.id })
        } else if (id == null) {
            ListsScreen(lists, onOpen = { openListId = it }, onOpenStores = { storesOpen = true })
        } else {
            BackHandler { openListId = null }
            // Keyed by household and list: each open list reads its own rows and keeps its own typed text.
            val detail: ListDetailViewModel = viewModel(key = "shopping.list.$householdId.$id") {
                ListDetailViewModel(householdId, id, userId, database, kick = { sync.kick() }, isOnline = isOnline, api = api)
            }
            LaunchedEffect(pantryOn) { detail.setPantryOn(pantryOn) }
            ListDetailScreen(detail, onBack = { openListId = null }, onManageStores = { storesOpen = true }, scanner = scanner, share = share, voice = voice)
        }
    }
}

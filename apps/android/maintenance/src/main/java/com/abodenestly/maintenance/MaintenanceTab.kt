package com.abodenestly.maintenance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.SyncEngine
import com.abodenestly.ui.ListRow
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.Tokens
import java.util.UUID
import kotlinx.coroutines.flow.StateFlow

/**
 * The Maintenance tab: the module's one entry point, mounted by the app shell only while the Maintenance module is on. It
 * lists its screens (so far the house profile, MAINT-01) and owns their navigation with a saved flag and a back handler, like
 * the other tabs. Reads and writes go to the local database, so everything works offline.
 */
@Composable
fun MaintenanceTab(
    householdId: UUID,
    database: DatabaseRegistry,
    sync: SyncEngine,
    isOnline: StateFlow<Boolean>,
    modifier: Modifier = Modifier,
) {
    var houseOpen by rememberSaveable(householdId) { mutableStateOf(false) }
    var assetsOpen by rememberSaveable(householdId) { mutableStateOf(false) }
    var tasksOpen by rememberSaveable(householdId) { mutableStateOf(false) }
    var contractorsOpen by rememberSaveable(householdId) { mutableStateOf(false) }
    Box(modifier.fillMaxSize().testTag("tab.maintenance.content")) {
        if (contractorsOpen) {
            BackHandler { contractorsOpen = false }
            val contractors: ContractorsViewModel = viewModel(key = "maintenance.contractors.$householdId") {
                ContractorsViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline)
            }
            ContractorsScreen(contractors, onBack = { contractorsOpen = false })
        } else if (tasksOpen) {
            BackHandler { tasksOpen = false }
            val tasks: TasksViewModel = viewModel(key = "maintenance.tasks.$householdId") {
                TasksViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline)
            }
            TasksScreen(tasks, onBack = { tasksOpen = false })
        } else if (assetsOpen) {
            BackHandler { assetsOpen = false }
            val assets: AssetsViewModel = viewModel(key = "maintenance.assets.$householdId") {
                AssetsViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline)
            }
            AssetsScreen(assets, onBack = { assetsOpen = false })
        } else if (houseOpen) {
            BackHandler { houseOpen = false }
            // Keyed by household: the screen follows that household's database, and a switch starts a fresh model.
            val house: HouseViewModel = viewModel(key = "maintenance.house.$householdId") {
                HouseViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline)
            }
            HouseScreen(house, onBack = { houseOpen = false })
        } else {
            MaintenanceHome(onOpenHouse = { houseOpen = true }, onOpenAssets = { assetsOpen = true }, onOpenTasks = { tasksOpen = true }, onOpenContractors = { contractorsOpen = true })
        }
    }
}

@Composable
internal fun MaintenanceHome(onOpenHouse: () -> Unit, onOpenAssets: () -> Unit = {}, onOpenTasks: () -> Unit = {}, onOpenContractors: () -> Unit = {}) {
    val tokens = LocalTokens.current
    Column(Modifier.fillMaxSize().background(tokens.bg).testTag("maintenance.home")) {
        Text(
            "Maintenance", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
            modifier = Modifier.fillMaxWidth().padding(Tokens.ScreenPadding).semantics { heading() },
        )
        ListRow(title = "House", onClick = onOpenHouse, modifier = Modifier.testTag("maintenance.house"))
        ListRow(title = "Assets", onClick = onOpenAssets, modifier = Modifier.testTag("maintenance.assets"))
        ListRow(title = "Tasks", onClick = onOpenTasks, modifier = Modifier.testTag("maintenance.tasks"))
        ListRow(title = "Contractors", onClick = onOpenContractors, modifier = Modifier.testTag("maintenance.contractors"))
    }
}

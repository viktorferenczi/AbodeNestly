package com.abodenestly.maintenance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import com.abodenestly.scanner.rememberCameraXScannerDevice
import com.abodenestly.sync.TaskRecord
import com.abodenestly.ui.OfflineBanner
import java.time.LocalDate
import java.time.ZoneOffset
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
 * shows the dashboard (E1, MAINT-07) with links to its screens and owns their navigation with a saved flag and a back handler, like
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
    // The task the dashboard opened (E3); null opens the task list.
    var taskTarget by rememberSaveable(householdId) { mutableStateOf<String?>(null) }
    var contractorsOpen by rememberSaveable(householdId) { mutableStateOf(false) }
    // The dashboard and the task screens read the same local tasks, so they share one model.
    val tasks: TasksViewModel = viewModel(key = "maintenance.tasks.$householdId") {
        TasksViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline)
    }
    Box(modifier.fillMaxSize().testTag("tab.maintenance.content")) {
        if (contractorsOpen) {
            BackHandler { contractorsOpen = false }
            val contractors: ContractorsViewModel = viewModel(key = "maintenance.contractors.$householdId") {
                ContractorsViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline)
            }
            ContractorsScreen(contractors, onBack = { contractorsOpen = false })
        } else if (tasksOpen) {
            BackHandler { tasksOpen = false; taskTarget = null }
            TasksScreen(tasks, onBack = { tasksOpen = false; taskTarget = null }, initialEditing = taskTarget)
        } else if (assetsOpen) {
            BackHandler { assetsOpen = false }
            val assets: AssetsViewModel = viewModel(key = "maintenance.assets.$householdId") {
                AssetsViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline)
            }
            val context = androidx.compose.ui.platform.LocalContext.current
            val labels = remember(context) { AndroidLabelActions(context) }
            AssetsScreen(assets, onBack = { assetsOpen = false }, labels = labels, scanner = { rememberCameraXScannerDevice(qr = true) })
        } else if (houseOpen) {
            BackHandler { houseOpen = false }
            // Keyed by household: the screen follows that household's database, and a switch starts a fresh model.
            val house: HouseViewModel = viewModel(key = "maintenance.house.$householdId") {
                HouseViewModel(householdId, database, kick = { sync.kick() }, isOnline = isOnline)
            }
            HouseScreen(house, onBack = { houseOpen = false })
        } else {
            val ui by tasks.state.collectAsState()
            MaintenanceHome(
                ui,
                onOpenTask = { taskTarget = it; tasksOpen = true },
                onOpenHouse = { houseOpen = true },
                onOpenAssets = { assetsOpen = true },
                onOpenTasks = { taskTarget = null; tasksOpen = true },
                onOpenContractors = { contractorsOpen = true },
            )
        }
    }
}

/**
 * DESIGN E1 dashboard: Overdue (danger), Due this month and Upcoming from the local tasks, so it works offline; the states are
 * `empty`, `nothing-due`, `populated` and `offline`. A tap opens the task (E3). Swipe-right Done (E4) comes with MAINT-05.
 */
@Composable
internal fun MaintenanceHome(
    ui: TasksUiState,
    onOpenTask: (String) -> Unit = {},
    onOpenHouse: () -> Unit = {},
    onOpenAssets: () -> Unit = {},
    onOpenTasks: () -> Unit = {},
    onOpenContractors: () -> Unit = {},
    today: () -> LocalDate = { LocalDate.now(ZoneOffset.UTC) },
) {
    val tokens = LocalTokens.current
    val now = today()
    val sections = Dashboard.sections(ui.tasks, now)
    val state = Dashboard.state(sections, ui.tasks.size, ui.assets.size)
    LazyColumn(Modifier.fillMaxSize().background(tokens.bg).testTag("maintenance.home")) {
        item {
            Text(
                "Maintenance", style = MaterialTheme.typography.headlineSmall, color = tokens.text,
                modifier = Modifier.fillMaxWidth().padding(Tokens.ScreenPadding).semantics { heading() },
            )
        }
        if (!ui.online) {
            item { OfflineBanner("You're offline. Changes will sync when you reconnect.", Modifier.padding(horizontal = Tokens.ScreenPadding)) }
        }
        if (ui.loaded) {
            if (state == DashboardState.Empty) {
                item {
                    Text(
                        "Add your first asset or task. Keep track of what needs doing around the house, and when it is next due.",
                        style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                        modifier = Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).testTag("dashboard.empty"),
                    )
                }
                item { ListRow(title = "Add an asset", onClick = onOpenAssets, modifier = Modifier.testTag("dashboard.addAsset")) }
                item { ListRow(title = "Add a task", onClick = onOpenTasks, modifier = Modifier.testTag("dashboard.addTask")) }
            } else {
                section("Overdue", sections.overdue, now, danger = true, onOpenTask = onOpenTask)
                section("Due this month", sections.thisMonth, now, danger = false, onOpenTask = onOpenTask)
                if (state == DashboardState.NothingDue) {
                    item {
                        Text(
                            "Nothing is due this month. Enjoy it.", style = MaterialTheme.typography.bodyMedium, color = tokens.text2,
                            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).testTag("dashboard.nothingDue"),
                        )
                    }
                }
                section("Upcoming", sections.upcoming, now, danger = false, onOpenTask = onOpenTask)
            }
        }
        item { ListRow(title = "House", onClick = onOpenHouse, modifier = Modifier.testTag("maintenance.house")) }
        item { ListRow(title = "Assets", onClick = onOpenAssets, modifier = Modifier.testTag("maintenance.assets")) }
        item { ListRow(title = "Tasks", onClick = onOpenTasks, modifier = Modifier.testTag("maintenance.tasks")) }
        item { ListRow(title = "Contractors", onClick = onOpenContractors, modifier = Modifier.testTag("maintenance.contractors")) }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(
    title: String,
    tasks: List<TaskRecord>,
    today: LocalDate,
    danger: Boolean,
    onOpenTask: (String) -> Unit,
) {
    if (tasks.isEmpty()) return
    item(key = "section.$title") {
        val tokens = LocalTokens.current
        Text(
            "$title (${tasks.size})", style = MaterialTheme.typography.titleSmall, color = if (danger) tokens.danger else tokens.text2,
            modifier = Modifier.padding(horizontal = Tokens.ScreenPadding, vertical = 8.dp).testTag("dashboard.section.$title").semantics { heading() },
        )
    }
    items(tasks, key = { "$title.${it.id}" }) { task ->
        val tokens = LocalTokens.current
        ListRow(
            title = task.title,
            subtitle = {
                Text(
                    Tasks.schedule(task.rrule, task.nextDue), style = MaterialTheme.typography.bodyMedium,
                    color = if (danger) tokens.danger else tokens.text2, modifier = Modifier.testTag("dashboard.row.${task.id}.schedule"),
                )
            },
            onClick = { onOpenTask(task.id) },
            modifier = Modifier.testTag("dashboard.row.${task.id}"),
        )
    }
}

import Foundation
import Sync

/// SHOP-17: a line sent from a maintenance task says which job it is for, "for: Boiler service". The title comes from the
/// local `maint_task` row, so a rename shows after the next pull (AC2) and the badge works offline (AC4). A manual line has
/// none (AC3). It ignores the module switches: a maintenance-sourced row is a shopping row and keeps its badge when
/// maintenance is switched off (AC5). A task this device has not pulled yet shows no badge rather than a guess.
/// Web twin: `web/src/shopping/TaskBadge.ts`.
enum TaskBadge {
    static func badge(for item: ListItemRecord, titles: [UUID: String]) -> String? {
        guard item.source == "maintenance", let task = item.maintTaskId, let title = titles[task], !title.isEmpty else { return nil }
        return "for: \(title)"
    }
}

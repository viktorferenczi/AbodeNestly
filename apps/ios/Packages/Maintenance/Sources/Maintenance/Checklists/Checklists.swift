import Foundation
import Sync

/// Why a checklists call did not work, as the screen words it (MAINT-12).
public enum ChecklistsFailure: Error, Equatable, Sendable {
    case offline
    case notFound
    case moduleDisabled
    case other

    public var message: String {
        switch self {
        case .offline: "No connection. Applying a checklist needs the internet."
        case .notFound: "That checklist is gone. Pull to refresh the list."
        case .moduleDisabled: "Maintenance is off for this household."
        case .other: "Couldn't apply the checklist. Try again."
        }
    }
}

/// DESIGN E14 states: `globalOnly` while no household template exists, `withCustom` once one does. `applying` is the
/// model's in-flight flag, not a list state. Pure and table-testable. Web twin: `web/src/maintenance/Templates.ts`.
public enum Checklists {
    public enum State: Equatable, Sendable { case globalOnly, withCustom }

    public static func global(_ templates: [ChecklistTemplateRow]) -> [ChecklistTemplateRow] {
        templates.filter(\.isGlobal)
    }

    public static func household(_ templates: [ChecklistTemplateRow]) -> [ChecklistTemplateRow] {
        templates.filter { !$0.isGlobal }
    }

    public static func state(_ templates: [ChecklistTemplateRow]) -> State {
        household(templates).isEmpty ? .globalOnly : .withCustom
    }

    /// A global template is not synced, so its preview needs a network; a household template can be previewed from what
    /// was read earlier in the session (DESIGN E14, MAINT-12-db default).
    public static func canPreview(_ template: ChecklistTemplateRow, isOnline: Bool) -> Bool {
        isOnline || !template.isGlobal
    }

    /// Apply is an API call: it needs a network, and one at a time.
    public static func canApply(isOnline: Bool, applying: Bool) -> Bool {
        isOnline && !applying
    }

    /// "Added 3 tasks", "Added 1 task".
    public static func toast(created: Int) -> String {
        created == 1 ? "Added 1 task" : "Added \(created) tasks"
    }

    /// "Spring" for `spring`; nothing for a template without a season.
    public static func seasonLabel(_ season: String?) -> String? {
        guard let season = season?.trimmingCharacters(in: .whitespacesAndNewlines), !season.isEmpty else { return nil }
        return season.prefix(1).uppercased() + season.dropFirst()
    }

    /// The house the Apply button targets: the chosen one when it still exists, else the first, else none.
    public static func target(selected: UUID?, houses: [HouseRow]) -> UUID? {
        if let selected, houses.contains(where: { $0.id == selected }) { return selected }
        return houses.first?.id
    }
}

import Foundation
import Observation
import Sync

/// DESIGN E14. Checklists are not in `/sync`, so they are read online and kept in memory for the session; houses come from
/// the local database. Apply is an API call, then a sync kick so the created tasks arrive. The closures are the app's
/// `ApiService` (the module does not link Core). Web twin: `web/src/maintenance/Templates.tsx`.
@Observable
@MainActor
public final class ChecklistsModel {
    public private(set) var templates: [ChecklistTemplateRow] = []
    public private(set) var houses: [HouseRow] = []
    /// `false` until the first read has finished (success or not), so the empty state does not flash.
    public private(set) var loaded = false
    /// The last read failed and there is nothing cached to show.
    public private(set) var loadFailed = false
    /// The template being applied, so its button shows the in-flight state.
    public private(set) var applying: UUID?
    public private(set) var failure: ChecklistsFailure?
    /// "Added 3 tasks" after a successful apply; the view clears it with `dismissToast()`.
    public private(set) var toast: String?
    public var selectedHouseId: UUID?

    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let fetchTemplates: @Sendable (UUID) async -> Result<[ChecklistTemplateRow], ChecklistsFailure>
    @ObservationIgnored private let applyTemplate: @Sendable (UUID, UUID?, UUID) async -> Result<Int, ChecklistsFailure>
    @ObservationIgnored private let kick: @Sendable () async -> Void

    public init(
        householdId: UUID, database: HouseholdDatabase,
        fetchTemplates: @escaping @Sendable (UUID) async -> Result<[ChecklistTemplateRow], ChecklistsFailure>,
        applyTemplate: @escaping @Sendable (UUID, UUID?, UUID) async -> Result<Int, ChecklistsFailure>,
        kick: @escaping @Sendable () async -> Void
    ) {
        self.householdId = householdId
        self.database = database
        self.fetchTemplates = fetchTemplates
        self.applyTemplate = applyTemplate
        self.kick = kick
    }

    public var state: Checklists.State { Checklists.state(templates) }

    public var targetHouseId: UUID? { Checklists.target(selected: selectedHouseId, houses: houses) }

    /// Follows the local houses until the view goes away or the household's database closes.
    public func followHouses() async {
        for await rows in await database.observeHouses(householdId: householdId) { houses = rows }
    }

    /// Reads the templates. A failed read keeps what an earlier read cached.
    public func load() async {
        switch await fetchTemplates(householdId) {
        case .success(let rows):
            templates = rows
            loadFailed = false
        case .failure:
            loadFailed = templates.isEmpty
        }
        loaded = true
    }

    public func template(id: UUID) -> ChecklistTemplateRow? { templates.first { $0.id == id } }

    /// Applies a template to the chosen house (or the household when there is none). `true` once the tasks exist; the
    /// toast says how many. A second tap while one apply runs does nothing.
    @discardableResult
    public func apply(_ template: ChecklistTemplateRow) async -> Bool {
        guard applying == nil else { return false }
        applying = template.id
        failure = nil
        defer { applying = nil }
        switch await applyTemplate(template.id, targetHouseId, householdId) {
        case .success(let created):
            toast = Checklists.toast(created: created)
            await kick()
            return true
        case .failure(let reason):
            failure = reason
            return false
        }
    }

    public func dismissToast() { toast = nil }
    public func dismissFailure() { failure = nil }
}

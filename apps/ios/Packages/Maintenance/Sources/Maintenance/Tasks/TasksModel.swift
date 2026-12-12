import Contract
import Foundation
import Observation
import Sync

/// DESIGN E2, E3 and E5. Reads only the local database, so it works offline; every write goes through the outbox in one
/// local transaction and then kicks sync. Web twin: `web/src/maintenance/Tasks.tsx`.
@Observable
@MainActor
public final class TasksModel {
    public private(set) var tasks: [MaintTaskRow] = []
    /// The household's assets, for the picker and the asset chip.
    public private(set) var assets: [AssetRow] = []
    /// `false` until the first read, so the empty state does not flash before the list.
    public private(set) var loaded = false
    /// Set when a write could not be stored locally.
    public private(set) var writeFailed = false

    @ObservationIgnored public let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let kick: @Sendable () async -> Void
    @ObservationIgnored private let now: @MainActor () -> Date
    @ObservationIgnored private let makeId: @MainActor () -> UUID
    @ObservationIgnored private let calendar: Calendar
    @ObservationIgnored private let peopleSource: @MainActor () -> MaintenancePeople

    public init(
        householdId: UUID, database: HouseholdDatabase, kick: @escaping @Sendable () async -> Void,
        now: @escaping @MainActor () -> Date = { Date() }, makeId: @escaping @MainActor () -> UUID = { UUID() },
        calendar: Calendar = .current, people: @escaping @MainActor () -> MaintenancePeople = { MaintenancePeople() }
    ) {
        self.householdId = householdId
        self.database = database
        self.kick = kick
        self.now = now
        self.makeId = makeId
        self.calendar = calendar
        self.peopleSource = people
    }

    /// Today as the UTC day of the device's calendar date, the zone `next_due` is compared in.
    public var today: Date { Assets.localToday(now: now(), calendar: calendar) }

    /// The household's members as last read from the members cache (MAINT-15); read when a screen builds, so a refreshed
    /// list shows without reopening the household.
    public var people: MaintenancePeople { peopleSource() }

    /// Who a task is assigned to; nil when it is for everyone.
    public func assignee(_ row: MaintTaskRow) -> Assignee? { Tasks.assignee(of: row.assignedTo, people: people) }

    public func task(_ id: UUID) -> MaintTaskRow? { tasks.first { $0.id == id } }

    public func assetName(_ id: UUID?) -> String? { id.flatMap { id in assets.first { $0.id == id }?.name } }

    public func schedule(_ row: MaintTaskRow) -> String { Tasks.schedule(rrule: row.rrule, nextDue: row.nextDue) }

    public func isOverdue(_ row: MaintTaskRow) -> Bool { Tasks.isOverdue(nextDue: row.nextDue, today: today) }

    /// Follows the local rows until the view goes away or the household's database closes.
    public func start() async {
        for await rows in await database.observeMaintTasks(householdId: householdId) {
            tasks = rows
            loaded = true
        }
        // A stream that ended at once (database not open): nothing cached to show.
        loaded = true
    }

    /// Follows the household's assets for the picker.
    public func startAssets() async {
        for await rows in await database.observeAssets(householdId: householdId) { assets = rows }
    }

    /// Saves a new task (`id` nil) or the fields of an existing one. `true` once it is stored locally and queued; a form
    /// with a problem is not written.
    @discardableResult
    public func save(id: UUID?, form: TaskForm) async -> Bool {
        guard Tasks.problems(form).isEmpty else { return false }
        do {
            if let id {
                try await database.patch(table: "maint_task", id: id, fields: Tasks.fields(form, today: today), now: now())
            } else {
                try await database.upsert(
                    table: "maint_task",
                    row: Tasks.row(id: makeId(), householdId: householdId, form: form, today: today, now: now()), now: now()
                )
            }
            writeFailed = false
        } catch {
            writeFailed = true
            return false
        }
        await kick()
        return true
    }
}

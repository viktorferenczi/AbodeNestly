import Contract
import Foundation
import Observation
import Sync

/// DESIGN E4. Writes the log and the task's new date in one local transaction through the outbox, online or not, then
/// kicks sync: the server's sync handler writes the activity row and the pull confirms the date (it uses the same rule).
/// Web twin: `web/src/maintenance/MarkDoneSheet.tsx`.
@Observable
@MainActor
public final class MarkDoneModel: Identifiable {
    public enum Phase: Equatable {
        case new
        case saving
        case done(MarkDoneOutcome)
    }

    public private(set) var phase: Phase = .new
    /// Set when the write could not be stored locally.
    public private(set) var failed = false
    public private(set) var contractors: [ContractorRow] = []
    public var form: MarkDoneForm

    @ObservationIgnored public let task: MaintTaskRow
    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let kick: @Sendable () async -> Void
    @ObservationIgnored private let isOnline: @MainActor () -> Bool
    @ObservationIgnored private let now: @MainActor () -> Date
    @ObservationIgnored private let makeId: @MainActor () -> UUID

    public init(
        task: MaintTaskRow, householdId: UUID, me: UUID?, database: HouseholdDatabase,
        kick: @escaping @Sendable () async -> Void, isOnline: @escaping @MainActor () -> Bool = { true },
        now: @escaping @MainActor () -> Date = { Date() }, makeId: @escaping @MainActor () -> UUID = { UUID() },
        calendar: Calendar = .current
    ) {
        self.task = task
        self.householdId = householdId
        self.database = database
        self.kick = kick
        self.isOnline = isOnline
        self.now = now
        self.makeId = makeId
        form = .new(today: Assets.localToday(now: now(), calendar: calendar), me: me)
    }

    public var problems: [MarkDoneProblem] { MarkDone.problems(form) }

    /// The contractor picker's rows.
    public func startContractors() async {
        for await rows in await database.observeContractors(householdId: householdId) { contractors = rows }
    }

    #if DEBUG
        /// For component tests: the `saving` state lasts only as long as a local write.
        func setPhaseForTesting(_ phase: Phase) { self.phase = phase }
    #endif

    /// Saves the log. `true` once it is stored locally and queued; a form with a problem is not written.
    @discardableResult
    public func save() async -> Bool {
        guard phase == .new, problems.isEmpty else { return false }
        phase = .saving
        failed = false
        let logId = makeId()
        let nextDue = MarkDone.rolled(rrule: task.rrule, nextDue: task.nextDue, doneAt: form.doneAt)
        do {
            try await database.recordTaskDone(
                log: MarkDone.row(id: logId, householdId: householdId, task: task, form: form, now: now()),
                taskId: task.id, nextDue: nextDue, now: now()
            )
        } catch {
            failed = true
            phase = .new
            return false
        }
        await kick()
        phase = .done(MarkDoneOutcome(logId: logId, nextDue: nextDue ?? task.nextDue, queued: !isOnline()))
        return true
    }
}

import Contract
import Foundation
import Observation
import Sync

/// DESIGN E13. Reads only the local database, so it works offline; every write goes through the outbox in one local
/// transaction and then kicks sync. Web twin: `web/src/maintenance/Contractors.tsx`.
@Observable
@MainActor
public final class ContractorsModel {
    public private(set) var contractors: [ContractorRow] = []
    /// `false` until the first read, so the empty state does not flash before the list.
    public private(set) var loaded = false
    /// Set when a write could not be stored locally.
    public private(set) var writeFailed = false

    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let kick: @Sendable () async -> Void
    @ObservationIgnored private let now: @MainActor () -> Date
    @ObservationIgnored private let makeId: @MainActor () -> UUID

    public init(
        householdId: UUID, database: HouseholdDatabase, kick: @escaping @Sendable () async -> Void,
        now: @escaping @MainActor () -> Date = { Date() }, makeId: @escaping @MainActor () -> UUID = { UUID() }
    ) {
        self.householdId = householdId
        self.database = database
        self.kick = kick
        self.now = now
        self.makeId = makeId
    }

    /// Follows the local rows until the view goes away or the household's database closes.
    public func start() async {
        for await rows in await database.observeContractors(householdId: householdId) {
            contractors = rows
            loaded = true
        }
        // A stream that ended at once (database not open): nothing cached to show.
        loaded = true
    }

    /// Saves a new contractor (`id` nil) or the fields of an existing one. `true` once it is stored locally and queued; a
    /// form with a problem is not written.
    @discardableResult
    public func save(id: UUID?, form: ContractorForm) async -> Bool {
        guard Contractors.problems(form).isEmpty else { return false }
        do {
            if let id {
                try await database.patch(table: "contractor", id: id, fields: Contractors.fields(form), now: now())
            } else {
                try await database.upsert(
                    table: "contractor",
                    row: Contractors.row(id: makeId(), householdId: householdId, form: form, now: now()), now: now()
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

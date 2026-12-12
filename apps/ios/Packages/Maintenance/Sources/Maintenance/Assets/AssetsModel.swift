import Contract
import Foundation
import Observation
import Sync

/// DESIGN E8, E9 and E11. Reads only the local database, so it works offline; every write goes through the outbox in
/// one local transaction and then kicks sync. Web twin: `web/src/maintenance/Assets.tsx`.
@Observable
@MainActor
public final class AssetsModel {
    public private(set) var assets: [AssetRow] = []
    /// `false` until the first read, so the empty state does not flash before the list.
    public private(set) var loaded = false
    /// Set when a write could not be stored locally.
    public private(set) var writeFailed = false
    public private(set) var currency = "EUR"
    /// The household's houses, for the E11 picker.
    public private(set) var houses: [HouseRow] = []

    @ObservationIgnored public let householdId: UUID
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

    public var groups: [AssetGroup] { Assets.groups(assets) }

    public func asset(_ id: UUID) -> AssetRow? { assets.first { $0.id == id } }

    /// The warranty line of `row` as of now.
    public func warranty(_ row: AssetRow) -> WarrantyStatus { Assets.warranty(until: row.warrantyUntil, now: now()) }

    /// Follows the local rows until the view goes away or the household's database closes.
    public func start() async {
        currency = await database.householdCurrency(householdId: householdId)
        for await rows in await database.observeAssets(householdId: householdId) {
            assets = rows
            loaded = true
        }
        // A stream that ended at once (database not open): nothing cached to show.
        loaded = true
    }

    /// Follows the household's houses for the picker.
    public func startHouses() async {
        for await rows in await database.observeHouses(householdId: householdId) { houses = rows }
    }

    /// Saves a new asset (`id` nil) or the fields of an existing one. `true` once it is stored locally and queued; a
    /// form with a problem is not written.
    @discardableResult
    public func save(id: UUID?, form: AssetForm) async -> Bool {
        guard Assets.problems(form).isEmpty else { return false }
        do {
            if let id {
                try await database.patch(table: "asset", id: id, fields: Assets.fields(form), now: now())
            } else {
                try await database.upsert(
                    table: "asset", row: Assets.row(id: makeId(), householdId: householdId, form: form, now: now()), now: now()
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

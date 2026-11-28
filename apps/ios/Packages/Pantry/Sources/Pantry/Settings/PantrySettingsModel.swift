import Foundation
import Observation
import Sync

/// DESIGN D4 and D1's location segment. Reads only the local database, so it works offline; every write goes through
/// the outbox in one local transaction and then kicks sync. There is no delete: items reference locations (PANT-02).
/// Web twin: `web/src/pantry/PantrySettings.tsx`.
@Observable
@MainActor
public final class PantrySettingsModel {
    public private(set) var stored: [LocationRow] = []
    /// `false` until the first read, so the empty state does not flash.
    public private(set) var loaded = false
    /// Set when a write could not be stored locally.
    public private(set) var writeFailed = false

    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let kick: @Sendable () async -> Void
    @ObservationIgnored private let now: @MainActor () -> Date
    @ObservationIgnored private let makeId: @MainActor () -> UUID
    /// A write is running: a second tap on Save does nothing.
    @ObservationIgnored private var busy = false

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

    /// Live locations, defaults first, then by name.
    public var rows: [LocationRow] { Locations.sorted(stored) }

    public var isDefaultsOnly: Bool { Locations.isDefaultsOnly(stored) }

    /// Follows the local rows until the view goes away or the household's database closes.
    public func start() async {
        for await rows in await database.observeLocations(householdId: householdId) {
            stored = rows
            loaded = true
        }
        // A stream that ended at once (database not open): nothing cached to show.
        loaded = true
    }

    /// Saves a new location and returns its id, or `nil` when the name is not valid, a write is already running or
    /// the write failed. The location exists locally and in the outbox before this returns (AC4).
    @discardableResult
    public func create(name: String, kind: LocationKind) async -> UUID? {
        guard !busy, Locations.validate(name: name, existing: stored) == nil else { return nil }
        busy = true
        defer { busy = false }
        let id = makeId()
        do {
            try await database.createLocation(householdId: householdId, id: id, name: name, kind: kind, now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return nil
        }
        await kick()
        return id
    }

    /// Renames a location; only `name` is written and queued. A name equal to the current one closes without writing
    /// or kicking sync. `true` when the sheet may close, `false` when the name is invalid or the write failed.
    public func rename(id: UUID, name: String) async -> Bool {
        guard !busy, let current = stored.first(where: { $0.id == id }),
            Locations.validate(name: name, existing: stored, exceptId: id) == nil
        else { return false }
        if name.trimmingCharacters(in: .whitespacesAndNewlines) == current.name { return true }
        busy = true
        defer { busy = false }
        do {
            try await database.renameLocation(id: id, name: name, now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return false
        }
        await kick()
        return true
    }
}

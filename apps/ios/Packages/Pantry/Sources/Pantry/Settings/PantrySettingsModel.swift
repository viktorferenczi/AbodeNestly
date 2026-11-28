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
    /// The one stream follower, shared by every `start()` caller (the overview and D4 are both on screen while D4 is pushed).
    @ObservationIgnored private var observation: Task<Void, Never>?
    @ObservationIgnored private var waiters: [UUID: AsyncStream<Void>.Continuation] = [:]
    /// How many follower tasks have been started; tests read it to see that two callers share one.
    @ObservationIgnored private(set) var observationsStarted = 0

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

    /// Follows the local rows until the last caller goes away or the household's database closes. Callers share one
    /// observation: a second `start()` joins it instead of opening another, and the observation stops only when every
    /// caller has been cancelled, so one view disappearing does not stop the other's updates.
    public func start() async {
        let id = UUID()
        let (stream, continuation) = AsyncStream<Void>.makeStream()
        waiters[id] = continuation
        if observation == nil {
            observationsStarted += 1
            let generation = observationsStarted
            observation = Task { await self.observe(generation: generation) }
        }
        // Ends when the observation finishes or this caller is cancelled.
        for await _ in stream {}
        waiters[id] = nil
        if waiters.isEmpty {
            observation?.cancel()
            observation = nil
        }
    }

    private func observe(generation: Int) async {
        for await rows in await database.observeLocations(householdId: householdId) {
            stored = rows
            loaded = true
        }
        // A stream that ended at once (database not open): nothing cached to show.
        loaded = true
        guard generation == observationsStarted else { return }
        observation = nil
        let ending = waiters.values
        waiters = [:]
        for continuation in ending { continuation.finish() }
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

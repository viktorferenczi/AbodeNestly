import Contract
import Foundation
import Observation
import Sync

/// DESIGN D4, D1's location segment and D2's category picker. Reads only the local database, so it works offline; every
/// write goes through the outbox in one local transaction and then kicks sync. There is no location delete: items
/// reference locations (PANT-02); a category can be soft-deleted (PANT-08).
/// Web twin: `web/src/pantry/PantrySettings.tsx`.
@Observable
@MainActor
public final class PantrySettingsModel {
    public private(set) var stored: [LocationRow] = []
    /// Every stored category, soft-deleted ones included (D2 keeps naming a category that was deleted elsewhere).
    public private(set) var storedCategories: [CategoryRow] = []
    /// PANT-13: the household's unit conversions (read-only locally; a save is a direct write, see `saveConversion`).
    public private(set) var storedConversions: [UnitConversionRow] = []
    /// `false` until the first read of both locations and categories (or until either stream has ended), so neither the
    /// empty state flashes nor D2 sees an empty category list and shows a live category as "(deleted)".
    public var loaded: Bool { locationsLoaded && categoriesLoaded }
    private var locationsLoaded = false
    private var categoriesLoaded = false
    /// Set when a write could not be stored locally.
    public private(set) var writeFailed = false

    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let kick: @Sendable () async -> Void
    @ObservationIgnored private let now: @MainActor () -> Date
    @ObservationIgnored private let makeId: @MainActor () -> UUID
    /// Writes one conversion straight to the server (SPEC §7: `unit_conversion` has no `id`, so `/sync` cannot carry it).
    /// The app supplies it; `nil` (tests, previews) makes every conversion save fail.
    @ObservationIgnored private let writeConversion: (@Sendable (String, String, Double) async -> Bool)?
    /// A write is running: a second tap on Save does nothing.
    @ObservationIgnored private var busy = false
    /// The one stream follower, shared by every `start()` caller (the overview and D4 are both on screen while D4 is pushed).
    @ObservationIgnored private var observation: Task<Void, Never>?
    @ObservationIgnored private var waiters: [UUID: AsyncStream<Void>.Continuation] = [:]
    /// How many follower tasks have been started; tests read it to see that two callers share one.
    @ObservationIgnored private(set) var observationsStarted = 0

    public init(
        householdId: UUID, database: HouseholdDatabase, kick: @escaping @Sendable () async -> Void,
        now: @escaping @MainActor () -> Date = { Date() }, makeId: @escaping @MainActor () -> UUID = { UUID() },
        writeConversion: (@Sendable (String, String, Double) async -> Bool)? = nil
    ) {
        self.writeConversion = writeConversion
        self.householdId = householdId
        self.database = database
        self.kick = kick
        self.now = now
        self.makeId = makeId
    }

    /// Live locations, defaults first, then by name.
    public var rows: [LocationRow] { Locations.sorted(stored) }

    public var isDefaultsOnly: Bool { Locations.isDefaultsOnly(stored) }

    /// Live categories by name, ignoring case (D4's list and D2's picker).
    public var categoryRows: [CategoryRow] { Categories.rows(storedCategories) }

    /// DESIGN D4 `defaults-only` for categories: exactly the ten seeded ones.
    public var categoriesDefaultsOnly: Bool { Categories.isDefaultsOnly(storedCategories) }

    /// Conversions by from-unit then to-unit (D4's list).
    public var conversionRows: [UnitConversionRow] { Units.rows(storedConversions) }

    /// DESIGN D4 `defaults-only` for conversions: none added yet.
    public var conversionsDefaultsOnly: Bool { Units.isDefaultsOnly(storedConversions) }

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
        async let followingCategories: Void = observeCategories()
        async let followingConversions: Void = observeConversions()
        for await rows in await database.observeLocations(householdId: householdId) {
            stored = rows
            locationsLoaded = true
        }
        // A stream that ended at once (database not open): nothing cached to show.
        locationsLoaded = true
        await followingCategories
        await followingConversions
        guard generation == observationsStarted else { return }
        observation = nil
        let ending = waiters.values
        waiters = [:]
        for continuation in ending { continuation.finish() }
    }

    private func observeCategories() async {
        for await rows in await database.observeCategories(householdId: householdId) {
            storedCategories = rows
            categoriesLoaded = true
        }
        categoriesLoaded = true
    }

    private func observeConversions() async {
        for await rows in await database.observeUnitConversions(householdId: householdId) { storedConversions = rows }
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

    // MARK: Categories (PANT-08)

    /// Saves a new category and returns its id, or `nil` when the name or shelf life is not valid, a write is already
    /// running or the write failed. The category exists locally and in the outbox before this returns (AC4).
    @discardableResult
    public func createCategory(name: String, shelfDays: Int?) async -> UUID? {
        guard !busy, Categories.validate(name: name, existing: storedCategories) == nil, Self.valid(shelfDays: shelfDays) else {
            return nil
        }
        busy = true
        defer { busy = false }
        let id = makeId()
        do {
            try await database.createCategory(householdId: householdId, id: id, name: name, shelfDays: shelfDays, now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return nil
        }
        await kick()
        return id
    }

    /// Edits a category; only the changed columns are written and queued. A save that changes nothing closes without
    /// writing or kicking sync. `true` when the sheet may close, `false` when the input is invalid, the category is gone,
    /// or the write failed.
    public func updateCategory(id: UUID, name: String, shelfDays: Int?) async -> Bool {
        guard !busy, let current = categoryRows.first(where: { $0.id == id }),
            Categories.validate(name: name, existing: storedCategories, exceptId: id) == nil, Self.valid(shelfDays: shelfDays)
        else { return false }
        var changes: [String: JSONValue] = [:]
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed != current.name { changes["name"] = .string(trimmed) }
        if shelfDays != current.defaultShelfDays { changes["default_shelf_days"] = shelfDays.map { JSONValue.int($0) } ?? .null }
        if changes.isEmpty { return true }
        busy = true
        defer { busy = false }
        do {
            try await database.updateCategory(id: id, changes: changes, now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return false
        }
        await kick()
        return true
    }

    /// Soft-deletes a category; items keep their `category_id`. `true` when the sheet may close.
    public func deleteCategory(id: UUID) async -> Bool {
        guard !busy, categoryRows.contains(where: { $0.id == id }) else { return false }
        busy = true
        defer { busy = false }
        do {
            try await database.deleteCategory(id: id, now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return false
        }
        await kick()
        return true
    }

    // MARK: Unit conversions (PANT-13)

    /// Writes one conversion to the server and, once that succeeds, to the local table so the list updates at once. The
    /// units are trimmed. `false` (nothing written locally) when the input is not valid, a write is already running, the
    /// app gave no writer, or the server did not accept it, which includes being offline.
    public func saveConversion(from: String, to: String, factor: Double) async -> Bool {
        let fromUnit = from.trimmingCharacters(in: .whitespacesAndNewlines)
        let toUnit = to.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !busy, let writeConversion, factor.isFinite, factor > 0,
            Units.validate(from: fromUnit, to: toUnit, factor: .value(factor)) == nil
        else { return false }
        busy = true
        defer { busy = false }
        guard await writeConversion(fromUnit, toUnit, factor) else {
            writeFailed = true
            return false
        }
        do {
            try await database.putUnitConversion(
                householdId: householdId, UnitConversionRow(fromUnit: fromUnit, toUnit: toUnit, factor: factor)
            )
            writeFailed = false
        } catch {
            // The server has it; the next pull brings the row.
            writeFailed = true
        }
        return true
    }

    private static func valid(shelfDays: Int?) -> Bool {
        guard let shelfDays else { return true }
        return (Categories.minShelfDays...Categories.maxShelfDays).contains(shelfDays)
    }
}

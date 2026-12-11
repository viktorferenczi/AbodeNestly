import Foundation
import Observation
import Sync

/// The D2 sheet, when open. `edit` holds the row as it was when the sheet opened, so a pull that arrives while it is
/// open cannot change which columns the save writes.
public enum PantryItemSheetState: Identifiable, Equatable {
    case new(locationId: UUID?)
    case edit(PantryItemRow)

    public var id: String {
        switch self {
        case .new: "new"
        case .edit(let row): row.id.uuidString
        }
    }
}

/// How an item is finished: D1's delete, or D3's Used and Discard (PANT-05). A delete and a discard both queue a
/// `discarded` movement; they differ in the toast.
public enum FinishReason: Equatable, Sendable {
    case deleted, used, discarded

    /// The movement reason queued with what is left.
    public var movement: String { self == .used ? "used" : "discarded" }

    var verb: String {
        switch self {
        case .deleted: "Deleted"
        case .used: "Used"
        case .discarded: "Discarded"
        }
    }
}

/// A finish inside its undo window. The row is hidden at once and written when the window ends (DESIGN A6). Named for
/// D1's delete, which it began as; D3's Used and Discard share it.
public struct PendingItemDelete: Identifiable, Equatable, Sendable {
    public var id: UUID
    public var name: String
    public var reason: FinishReason

    public init(id: UUID, name: String, reason: FinishReason = .deleted) {
        self.id = id
        self.name = name
        self.reason = reason
    }

    /// "Deleted Milk", "Used Milk" or "Discarded Milk".
    public var message: String { "\(reason.verb) \(name)" }
}

/// DESIGN D1 items and D2. Reads only the local database, so it works offline; every write goes through the outbox in
/// one local transaction and then kicks sync. Locations come from the shared `PantrySettingsModel`, so one observation
/// of them serves D1, D2 and D4. Web twin: `web/src/pantry/PantryOverview.tsx`.
@Observable
@MainActor
public final class PantryItemsModel {
    public private(set) var stored: [PantryItemRow] = []
    /// `false` until the first read, so the empty state does not flash.
    public private(set) var loaded = false
    /// Set when a write could not be stored locally.
    public private(set) var writeFailed = false
    /// Deletes inside their undo window, newest first. Their rows are already hidden.
    public private(set) var pending: [PendingItemDelete] = []
    /// The D2 sheet, when open.
    public var sheet: PantryItemSheetState?
    /// The row whose inline stepper is open (DESIGN D1), at most one.
    public private(set) var adjusting: UUID?
    /// What the search field shows (DESIGN D1, PANT-06). Every edit restarts the debounce; emptying it applies at once.
    public var searchText = "" {
        didSet { if searchText != oldValue { restartSearchDebounce() } }
    }
    /// The trimmed search text the list is filtered by. It follows `searchText` after the debounce.
    public private(set) var query = ""

    /// Deletes whose window has ended and whose write is running: no toast, no Undo, row still hidden.
    private var writing: Set<UUID> = []

    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let locations: PantrySettingsModel
    @ObservationIgnored private let kick: @Sendable () async -> Void
    @ObservationIgnored private let now: @MainActor () -> Date
    @ObservationIgnored private let makeId: @MainActor () -> UUID
    @ObservationIgnored private let undoWindow: Duration
    @ObservationIgnored private let searchDebounce: Duration
    @ObservationIgnored private let people: @MainActor () -> PantryPeople
    /// The open sheet's History, kept so a re-render of the sheet neither restarts it nor forgets "Show older".
    @ObservationIgnored private var openHistory: PantryHistoryModel?
    @ObservationIgnored private var searchTask: Task<Void, Never>?
    @ObservationIgnored private var timers: [UUID: Task<Void, Never>] = [:]
    /// A write is running: a second tap on Save does nothing.
    @ObservationIgnored private var busy = false
    /// An item a push asked for before the first read finished (`requestOpen`).
    @ObservationIgnored private var wantedOpen: UUID?

    public init(
        householdId: UUID, database: HouseholdDatabase, locations: PantrySettingsModel,
        kick: @escaping @Sendable () async -> Void, now: @escaping @MainActor () -> Date = { Date() },
        makeId: @escaping @MainActor () -> UUID = { UUID() }, undoWindow: Duration = PantryItems.undoWindow,
        searchDebounce: Duration = .milliseconds(150), people: @escaping @MainActor () -> PantryPeople = { PantryPeople() }
    ) {
        self.householdId = householdId
        self.database = database
        self.locations = locations
        self.kick = kick
        self.now = now
        self.makeId = makeId
        self.undoWindow = undoWindow
        self.searchDebounce = searchDebounce
        self.people = people
    }

    /// Live locations, defaults first, then by name (the segment and the D2 picker).
    public var locationRows: [LocationRow] { locations.rows }

    /// Every stored category, deleted ones included, for D2's picker and Suggest (PANT-08).
    public var categories: [CategoryRow] { locations.storedCategories }

    /// PANT-13: the household's unit conversions, for D2's converted figure.
    public var conversions: [UnitConversionRow] { locations.storedConversions }

    /// Both the items and the locations have been read.
    public var isReady: Bool { loaded && locations.loaded }

    /// The local calendar date, for the added date and the expiry captions.
    public var today: String { PantryItems.todayISO(now: now()) }

    /// Live items without those waiting to be deleted.
    public var visible: [PantryItemRow] {
        let hidden = Set(pending.map(\.id))
        return stored.filter { !hidden.contains($0.id) }
    }

    /// The Undo toasts to show; a delete whose write has begun has none.
    public var toasts: [PendingItemDelete] { pending.filter { !writing.contains($0.id) } }

    /// DESIGN D3: the Today, Tomorrow and This week groups, without items being finished.
    public var eatSoon: [EatSoonGroup] { PantryItems.eatSoonGroups(visible, today: today) }

    /// The search field is offered only when the household has items to search.
    public var showsSearch: Bool { !visible.isEmpty }

    /// D1's groups: the visible items that match `query`, then grouped by place. D3 does not use this.
    public func groups(selected: UUID?) -> [ItemGroup] {
        PantryItems.rows(items: PantryItems.filter(visible, query: query), locations: locationRows, selected: selected)
    }

    private func restartSearchDebounce() {
        searchTask?.cancel()
        searchTask = nil
        if searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            applyQuery()
            return
        }
        let delay = searchDebounce
        searchTask = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled, let self else { return }
            self.applyQuery()
        }
    }

    private func applyQuery() {
        query = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        // An open stepper stays open unless the filter now hides its row.
        if let open = adjusting, !PantryItems.filter(visible, query: query).contains(where: { $0.id == open }) { adjusting = nil }
    }

    /// Follows the local items (and, through the settings model, the locations) until cancelled or the household's
    /// database closes. An open edit sheet closes when a pull soft-deletes its row.
    public func start() async {
        async let following: Void = locations.start()
        for await rows in await database.observePantryItems(householdId: householdId) {
            stored = rows
            loaded = true
            if let wanted = wantedOpen {
                wantedOpen = nil
                if let row = rows.first(where: { $0.id == wanted }) { open(row) }
            }
            if case .edit(let snapshot)? = sheet, !rows.contains(where: { $0.id == snapshot.id }) { sheet = nil }
        }
        // A stream that ended at once (database not open): nothing cached to show.
        loaded = true
        await following
    }

    // MARK: Sheet

    /// Opens D2 as `new`, starting in the selected place (the first default under All).
    public func openNew(selected: UUID?) {
        sheet = .new(locationId: selected ?? locationRows.first?.id)
    }

    public func open(_ item: PantryItemRow) {
        openHistory = nil
        sheet = .edit(item)
    }

    /// PANT-16 AC2: a tapped eat-soon push or inbox row names an item by id. Opens its D2 sheet now, or as soon as the local
    /// items have loaded (a cold start); an id that is not a live item opens nothing.
    public func requestOpen(_ id: UUID) {
        if let row = stored.first(where: { $0.id == id }) {
            open(row)
        } else if !loaded {
            wantedOpen = id
        }
    }

    public func closeSheet() {
        sheet = nil
        openHistory = nil
    }

    /// D2's History for `item` (PANT-07), the same model while its sheet stays open. `people` is read when it is made.
    public func historyModel(for item: PantryItemRow) -> PantryHistoryModel {
        if let openHistory, openHistory.itemId == item.id { return openHistory }
        let made = PantryHistoryModel(
            householdId: householdId, itemId: item.id, unit: item.unit, database: database, people: people()
        )
        openHistory = made
        return made
    }

    // MARK: Writes

    /// Stores a new item. `false` when the name is blank, a write is already running or the write failed; the sheet then
    /// stays open. The item exists locally and in the outbox before this returns (AC4).
    public func create(_ fields: PantryItemFields) async -> Bool {
        guard !busy, PantryItems.validate(name: fields.name) == nil else { return false }
        busy = true
        defer { busy = false }
        var fields = fields
        fields.name = fields.name.trimmingCharacters(in: .whitespacesAndNewlines)
        do {
            try await database.createPantryItem(householdId: householdId, id: makeId(), fields: fields, now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return false
        }
        await kick()
        return true
    }

    /// PANT-09: adds a scanned or looked-up item (DESIGN C7) and returns its id (`nil` when it could not be stored): the
    /// name, in `locationId`, added today, everything else empty. `barcode` only for a product a lookup found, since the
    /// column has a foreign key to `product`. `beforeKick` runs after the write and before sync, so a queued lookup is
    /// already recorded when the sync run ends.
    public func addScanned(
        name: String, barcode: String?, locationId: UUID?, beforeKick: @MainActor (UUID) -> Void = { _ in }
    ) async -> UUID? {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let id = makeId()
        let fields = PantryItemFields(
            name: trimmed, unit: nil, locationId: locationId, addedAt: today, expiresAt: nil, note: nil
        )
        do {
            try await database.createPantryItem(householdId: householdId, id: id, fields: fields, barcode: barcode, now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return nil
        }
        beforeKick(id)
        await kick()
        return id
    }

    /// The scanner for D1 (DESIGN C7): its adds go through `addScanned`, into the selected place (the first one under All).
    public func makeScanner(
        selected: UUID?, device: any ScannerDevice, lookup: @escaping @Sendable (String) async -> ProductLookupResult,
        isOnline: @escaping @MainActor () -> Bool, store: BarcodeStore = BarcodeStore()
    ) -> BarcodeScannerModel {
        let locationId = selected ?? locationRows.first?.id
        return BarcodeScannerModel(
            device: device, householdId: householdId, lookup: lookup, isOnline: isOnline, store: store,
            pendingTable: "pantry_item",
            add: { [weak self] name, barcode, beforeKick in
                await self?.addScanned(name: name, barcode: barcode, locationId: locationId, beforeKick: beforeKick)
            }
        )
    }

    /// Saves an edit against `before`, the row as the sheet opened. Only the changed columns are written and queued; an
    /// unchanged save writes nothing and does not kick sync. `true` when the sheet may close.
    public func save(_ before: PantryItemRow, _ fields: PantryItemFields) async -> Bool {
        guard !busy, PantryItems.validate(name: fields.name) == nil else { return false }
        var fields = fields
        fields.name = fields.name.trimmingCharacters(in: .whitespacesAndNewlines)
        let changes = PantryItems.changes(from: before, to: fields)
        if changes.isEmpty { return true }
        busy = true
        defer { busy = false }
        do {
            try await database.updatePantryItem(id: before.id, changes: changes, now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return false
        }
        await kick()
        return true
    }

    // MARK: Quick plus and minus (DESIGN D1, PANT-03)

    /// Opens the row's stepper, closing another row's, or closes it when it is the open one.
    public func toggleAdjust(_ id: UUID) { adjusting = adjusting == id ? nil : id }

    /// Minus: one unit as `used`, at most what is left. Nothing happens at 0. A failed write is swallowed, as for delete.
    public func consumeOne(_ item: PantryItemRow) async {
        let wrote: Bool
        do {
            wrote = try await database.consumePantryItem(householdId: householdId, id: item.id, now: now())
        } catch {
            wrote = false
        }
        if wrote { await kick() }
    }

    /// Plus: one unit as `added`.
    public func addOne(_ item: PantryItemRow) async {
        let wrote: Bool
        do {
            try await database.addPantryItem(householdId: householdId, id: item.id, now: now())
            wrote = true
        } catch {
            wrote = false
        }
        if wrote { await kick() }
    }

    // MARK: Delete with undo (DESIGN A6)

    /// D1's delete: `finish` with the `deleted` toast.
    public func delete(_ item: PantryItemRow) { finish(item, reason: .deleted) }

    /// The row leaves the list now and is written (the `reason` movement of what is left, then the soft delete) after the
    /// undo window, unless Undo comes first. Closes its sheet.
    public func finish(_ item: PantryItemRow, reason: FinishReason) {
        if case .edit(let open)? = sheet, open.id == item.id { sheet = nil }
        if adjusting == item.id { adjusting = nil }
        guard !writing.contains(item.id) else { return }
        timers.removeValue(forKey: item.id)?.cancel()
        pending.removeAll { $0.id == item.id }
        pending.insert(PendingItemDelete(id: item.id, name: item.name, reason: reason), at: 0)
        let window = undoWindow
        let id = item.id
        timers[id] = Task { [weak self] in
            try? await Task.sleep(for: window)
            guard !Task.isCancelled, let self else { return }
            self.timers[id] = nil
            await self.commit(id)
        }
    }

    /// Undo inside the window: nothing was written. Once the window ends the write has begun and Undo is gone.
    public func undo(_ id: UUID) {
        guard !writing.contains(id) else { return }
        timers.removeValue(forKey: id)?.cancel()
        pending.removeAll { $0.id == id }
    }

    /// Leaving the screen (or the app) writes what is still waiting rather than dropping it.
    public func flush() async {
        let waiting = pending.filter { !writing.contains($0.id) }
        for entry in waiting {
            timers.removeValue(forKey: entry.id)?.cancel()
            writing.insert(entry.id)
        }
        // Every local write first, so no later delete waits behind the network; then one kick.
        var wrote = false
        for entry in waiting {
            do {
                try await database.finishPantryItem(householdId: householdId, id: entry.id, reason: entry.reason.movement, now: now())
                wrote = true
            } catch {
                // Swallowed, as in `commit`: the toast ends and the row comes back.
            }
        }
        let done = Set(waiting.map(\.id))
        pending.removeAll { done.contains($0.id) }
        writing.subtract(done)
        if wrote { await kick() }
    }

    /// The write behind the window. A failed write is swallowed: the toast is gone and the row comes back, and
    /// only a save in the sheet shows an error.
    private func commit(_ id: UUID) async {
        guard let entry = pending.first(where: { $0.id == id }), !writing.contains(id) else { return }
        writing.insert(id)
        let wrote: Bool
        do {
            try await database.finishPantryItem(householdId: householdId, id: id, reason: entry.reason.movement, now: now())
            wrote = true
        } catch {
            wrote = false
        }
        // The row stays hidden until the write is visible, so it never flickers back.
        pending.removeAll { $0.id == id }
        writing.remove(id)
        // The kick waits on the network, so it runs after the toast and the pending state are gone.
        if wrote { await kick() }
    }
}

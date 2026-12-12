import Contract
import Foundation
import Observation
import Sync
import UIKit

/// DESIGN C2 (SHOP-02 slice). Reads only the local database, so it works offline; an add goes through the outbox in
/// one local transaction and then kicks sync. Web twin: `web/src/shopping/ListDetail.tsx`.
@Observable
@MainActor
public final class ListDetailModel {
    public private(set) var snapshot = ListDetailSnapshot()
    /// `false` until the first read, so "This list is gone" does not flash.
    public private(set) var loaded = false
    /// What the person has typed in the quick-add field.
    public var query = ""
    /// Set when a write could not be stored locally.
    public private(set) var writeFailed = false
    /// The item sheet, when open (SHOP-03).
    public var editing: ItemSheetState?
    /// Deletes, check-offs and clears inside their undo window, newest first. Deleted and cleared rows are already
    /// hidden from the list; a checked row shows ticked in place until its write lands.
    public private(set) var pendingActions: [PendingAction] = []
    /// The household's lists, for "Add all to…" (SHOP-11).
    public private(set) var lists: [ListRecord] = []
    /// The household's live prices and its currency (SHOP-12), read from the local table so a price written offline shows at once.
    public private(set) var priceSnapshot = ItemPriceSnapshot()
    /// The household's learned aisle positions (SHOP-06), read from the local table so the order works offline.
    public private(set) var storeOrders: [StoreOrderRow] = []
    /// The pantry module is on for this household (SHOP-16): shows the badge and asks "Restock pantry?". The screen keeps it current.
    public var pantryOn = false
    /// The pantry-sourced item just checked off, while "Restock pantry?" waits for Yes or No.
    public private(set) var restockPrompt: ListItemRecord?
    /// A plain status line (no Undo) that clears by itself: the result of "Add all to list".
    public private(set) var status: String?
    /// DESIGN C2 "reordering" (SHOP-07): the rows show drag handles until Done.
    public private(set) var reordering = false

    /// Actions whose window has ended and whose write is running: no toast, no Undo, row still hidden or ticked.
    private var writing: Set<UUID> = []

    @ObservationIgnored private let undoWindow: Duration
    @ObservationIgnored private let statusWindow: Duration
    @ObservationIgnored private var statusTimer: Task<Void, Never>?
    @ObservationIgnored private var timers: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let listId: UUID
    @ObservationIgnored private let userId: UUID?
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let kick: @Sendable () async -> Void
    @ObservationIgnored private let now: @MainActor () -> Date
    @ObservationIgnored private let makeId: @MainActor () -> UUID
    /// Writes one store-order teach to the server (`true` when it accepted it). `store_item_order` has no `id`, so `/sync`
    /// cannot carry it; a drag queues it locally and `drainOrders` sends it (SHOP-07).
    @ObservationIgnored private let placeOrder: @Sendable (UUID, String, Double, Int) async -> Bool
    @ObservationIgnored private var draining = false

    public init(
        householdId: UUID, listId: UUID, userId: UUID?, database: HouseholdDatabase,
        kick: @escaping @Sendable () async -> Void, now: @escaping @MainActor () -> Date = { Date() },
        makeId: @escaping @MainActor () -> UUID = { UUID() }, undoWindow: Duration = Lists.undoWindow,
        statusWindow: Duration = Lists.undoWindow,
        placeOrder: @escaping @Sendable (UUID, String, Double, Int) async -> Bool = { _, _, _, _ in false }
    ) {
        self.placeOrder = placeOrder
        self.undoWindow = undoWindow
        self.statusWindow = statusWindow
        self.householdId = householdId
        self.listId = listId
        self.userId = userId
        self.database = database
        self.kick = kick
        self.now = now
        self.makeId = makeId
    }

    /// SHOP-11: this list is a template, so it offers "Add all to list".
    public var isTemplate: Bool { snapshot.list?.isTemplate ?? false }
    /// The lists "Add all to…" offers: active, not templates, oldest first.
    public var targets: [ListRecord] { Templates.targets(lists: lists) }

    public var isGone: Bool { loaded && snapshot.list == nil }
    /// "Share" is offered only once the list row is here (SHOP-13): before the first observation, or on a gone list,
    /// the sheet would start off and a toggle would rotate a link that is already live.
    public var canShare: Bool { loaded && snapshot.list != nil }
    public var suggestions: [Suggestion] { QuickAdd.suggest(history: snapshot.history, query: query, listId: listId) }

    /// In the order the household walks the list's store (SHOP-06): learned items by position, the rest after them oldest
    /// first. A list without a store is plain oldest first, so a new item lands at the bottom; the id breaks ties.
    public var unchecked: [ListItemRecord] {
        AisleOrder.sort(
            snapshot.items.filter { !$0.checked && !isHidden($0) }, orders: storeOrders, storeId: snapshot.list?.storeId
        )
    }

    /// Newest check-off first.
    public var checked: [ListItemRecord] {
        snapshot.items.filter { $0.checked && !isHidden($0) }.sorted(by: CheckOff.newestFirst)
    }

    /// Unchecked rows waiting out their check-off window: rendered ticked and struck through, still among the unchecked.
    public func isPendingCheck(_ id: UUID) -> Bool {
        pendingActions.contains { if case .check(let pendingId, _) = $0 { pendingId == id } else { false } }
    }

    /// AC4: everything is checked.
    public var allChecked: Bool {
        CheckOff.allChecked(
            unchecked: unchecked.count, pending: pendingActions.filter { if case .check = $0 { true } else { false } }.count,
            checked: checked.count
        )
    }

    /// Follows the local rows until the view goes away or the household's database closes.
    public func start() async {
        let watcher = Task { await self.followLists() }
        let priceWatcher = Task { await self.followPrices() }
        let orderWatcher = Task { await self.followOrders() }
        // Teaches queued by an earlier drag, perhaps while offline (SHOP-07).
        Task { await self.drainOrders() }
        defer {
            watcher.cancel()
            priceWatcher.cancel()
            orderWatcher.cancel()
        }
        for await snapshot in await database.observeListDetail(householdId: householdId, listId: listId) {
            self.snapshot = snapshot
            loaded = true
            // Deleted on another device while open: close the sheet rather than save into a missing row.
            if case .edit(let item)? = editing, !snapshot.items.contains(where: { $0.id == item.id }) { editing = nil }
        }
        // A stream that ended at once (database not open): nothing cached to show.
        loaded = true
    }

    private func followLists() async {
        for await snapshot in await database.observeShoppingLists(householdId: householdId) {
            lists = snapshot.lists
        }
    }

    private func followOrders() async {
        for await rows in await database.observeStoreItemOrders(householdId: householdId) {
            storeOrders = rows
        }
    }

    private func followPrices() async {
        for await snapshot in await database.observeItemPrices(householdId: householdId) {
            priceSnapshot = snapshot
        }
    }

    /// The list's store while it is live: the price field is offered only with one (SHOP-12, AC3). A deleted store is none.
    public var priceStore: StoreRecord? {
        guard let storeId = snapshot.list?.storeId else { return nil }
        for store in snapshot.stores where store.id == storeId { return store }
        return nil
    }

    /// The last price of `name` by the C2 rule: at the list's store, or at any store when the list has none.
    public func lastBought(_ name: String) -> LastBought? {
        Price.lastBought(name: name, prices: priceSnapshot.prices, stores: snapshot.stores, listStoreId: priceStore?.id)
    }

    /// C2 caption under a row's name, e.g. "€1.20 · Test Market"; `nil` when there is no price.
    public func priceCaption(for item: ListItemRecord) -> String? {
        guard let last = lastBought(item.name) else { return nil }
        return Price.caption(last, currency: priceSnapshot.currency)
    }

    /// C3 line for the name typed so far, e.g. "Last bought: 3 Nov, €1.20 at Test Market".
    public func lastBoughtLine(for name: String) -> String? {
        guard let last = lastBought(name) else { return nil }
        return Price.lastBoughtLine(last, currency: priceSnapshot.currency)
    }

    /// The `item_price` row for a save that carries a price, or `nil` (no price, or the list has no live store).
    private func priceRow(_ fields: ItemFields) -> [String: JSONValue]? {
        guard let amount = fields.price, let store = priceStore else { return nil }
        return Price.row(id: makeId(), householdId: householdId, storeId: store.id, name: fields.name, price: amount, now: now())
    }

    /// SHOP-11: copies every live item of this template onto `target` in one local transaction, then kicks sync once
    /// (only when something was copied). An empty template writes nothing. The result's message shows as the status line.
    @discardableResult
    public func addAll(to target: ListRecord) async -> AddAllResult {
        let count: Int
        do {
            count = try await Templates.addAllToList(
                database: database, householdId: householdId, templateId: listId, targetListId: target.id, userId: userId,
                now: now(), uuid: { makeId() }
            )
        } catch {
            return .failed
        }
        let result: AddAllResult = count == 0 ? .empty : .added(count: count, listName: target.name)
        show(result.message)
        if count > 0 { await kick() }
        return result
    }

    private func show(_ message: String?) {
        statusTimer?.cancel()
        status = message
        guard message != nil else { return }
        let window = statusWindow
        statusTimer = Task { [weak self] in
            try? await Task.sleep(for: window)
            guard !Task.isCancelled, let self else { return }
            self.status = nil
        }
    }

    /// Adds `name` as typed. The row exists locally and in the outbox before this returns (AC4).
    public func add(_ name: String) async {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        await create(ItemFields(name: trimmed))
    }

    /// Adds a row with all four fields, the same shape as a quick add (AC1). Blank quantity, unit and note are null.
    @discardableResult
    public func create(_ fields: ItemFields) async -> Bool {
        let stamp = now().formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
        let row = QuickAdd.row(
            id: makeId(), householdId: householdId, listId: listId, name: fields.name, userId: userId, now: stamp,
            quantity: fields.quantity, unit: fields.unit, note: fields.note
        )
        do {
            // The price rides in the same local transaction as the item (SHOP-12).
            try await database.writeItem(change: .upsert(row: row), price: priceRow(fields), now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return false
        }
        query = ""
        await kick()
        return true
    }

    /// SHOP-10: adds a scanned or looked-up item and returns its id (`nil` when it could not be stored). Unlike `create`
    /// it leaves what is typed in the quick-add field alone. `barcode` only for a product a lookup found.
    public func addScanned(name: String, barcode: String?, beforeKick: @MainActor (UUID) -> Void = { _ in }) async -> UUID? {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let id = makeId()
        let stamp = now().formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
        let row = QuickAdd.row(
            id: id, householdId: householdId, listId: listId, name: trimmed, userId: userId, now: stamp, barcode: barcode
        )
        do {
            try await database.upsert(table: "list_item", row: row, now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return nil
        }
        beforeKick(id)
        await kick()
        return id
    }

    /// The scanner for this list (DESIGN C7): its adds go through `addScanned`.
    public func makeScanner(
        device: any ScannerDevice, lookup: @escaping @Sendable (String) async -> ProductLookupResult,
        isOnline: @escaping @MainActor () -> Bool, store: BarcodeStore = BarcodeStore()
    ) -> BarcodeScannerModel {
        BarcodeScannerModel(
            device: device, householdId: householdId, lookup: lookup, isOnline: isOnline, store: store,
            add: { [weak self] name, barcode, beforeKick in await self?.addScanned(name: name, barcode: barcode, beforeKick: beforeKick) }
        )
    }

    /// SHOP-14: adds a spoken item with its quantity and unit and returns its id (`nil` when it could not be stored). Like
    /// `addScanned` it leaves what is typed in the quick-add field alone; the write is a queued `list_item` row (SPEC §6.5).
    public func addSpoken(name: String, quantity: Double?, unit: String?) async -> UUID? {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let id = makeId()
        do {
            try await QuickAdd.write(
                database: database, householdId: householdId, listId: listId, name: trimmed, userId: userId, now: now(),
                id: id, quantity: quantity, unit: unit
            )
            writeFailed = false
        } catch {
            writeFailed = true
            return nil
        }
        await kick()
        return id
    }

    /// The voice sheet for this list (DESIGN C6): its adds go through `addSpoken`.
    public func makeVoice(
        recognizer: any SpeechRecognizer, isOnline: @escaping @MainActor () -> Bool, locale: Locale = .current
    ) -> VoiceAddModel {
        VoiceAddModel(
            recognizer: recognizer, isOnline: isOnline, locale: locale,
            add: { [weak self] name, quantity, unit in
                await self?.addSpoken(name: name, quantity: quantity, unit: unit) != nil
            }
        )
    }

    /// The share sheet for this list (DESIGN C8, SHOP-13). `share` and `stop` are the API calls; after each success the
    /// server's token (or `nil`) is written onto the local row, with no outbox entry because `share_token` is
    /// server-owned, and sync is kicked.
    public func makeShare(
        webBase: URL, share: @escaping @Sendable (UUID) async -> Result<String, ShareFailure>,
        stop: @escaping @Sendable (UUID) async -> Result<Void, ShareFailure>, isOnline: @escaping @MainActor () -> Bool,
        copy: @escaping @MainActor (String) -> Void = { UIPasteboard.general.string = $0 }
    ) -> ShareSheetModel {
        let id: UUID = listId
        return ShareSheetModel(
            initialToken: snapshot.list?.shareToken, webBase: webBase, share: { await share(id) },
            stop: { await stop(id) }, record: { [weak self] token in await self?.recordShare(token) },
            isOnline: isOnline, copy: copy
        )
    }

    private func recordShare(_ token: String?) async {
        // A failed local write is harmless: the server holds the truth and the next pull brings the same value.
        try? await database.setShareToken(listId: listId, token: token)
        await kick()
        // The kick can join a pull whose page was read before this change committed, and that page writes the old
        // token back. Write the server's answer again so it is the last local write.
        try? await database.setShareToken(listId: listId, token: token)
    }

    /// Writes only the changed columns; nothing at all when nothing changed (AC3, AC4).
    @discardableResult
    public func save(_ item: ListItemRecord, _ fields: ItemFields) async -> Bool {
        let changes = ItemSheetLogic.changes(before: item, after: fields)
        let price: [String: JSONValue]? = priceRow(fields)
        // A price-only save still writes (and the sheet closes); nothing at all when neither changed.
        guard !changes.fields.isEmpty || price != nil else { return true }
        var change: ItemChange?
        if !changes.fields.isEmpty { change = .patch(id: item.id, fields: changes.fields, localOnly: changes.localOnly) }
        do {
            try await database.writeItem(change: change, price: price, now: now())
            writeFailed = false
        } catch {
            writeFailed = true
            return false
        }
        await kick()
        return true
    }

    /// Creates a store from the picker's inline field and returns its id (the picker selects it). Same row and checks
    /// as the Stores screen.
    public func createStore(name: String) async -> UUID? {
        guard Stores.validate(name: name, stores: snapshot.stores) == nil else { return nil }
        let id = makeId()
        let stored = await write {
            try await database.upsert(
                table: "store", row: Stores.row(id: id, householdId: householdId, name: name, now: now()), now: now()
            )
        }
        guard stored else { return nil }
        await kick()
        return id
    }

    /// Points the list at a store, or at none. Only `store_id` is queued; nothing is written when it did not change.
    @discardableResult
    public func setStore(_ storeId: UUID?) async -> Bool {
        guard snapshot.list?.storeId != storeId else { return true }
        let fields: [String: JSONValue] = ["store_id": storeId.map { .string($0.uuidString.lowercased()) } ?? .null]
        guard await write({ try await database.patch(table: "shopping_list", id: listId, fields: fields, now: now()) }) else { return false }
        await kick()
        return true
    }

    /// Long-press on an unchecked row (SHOP-07 AC1): the rows show their drag handles until `endReordering`.
    public func beginReordering() { reordering = true }

    public func endReordering() { reordering = false }

    /// SHOP-07 AC2-AC4: the unchecked row at `from` is dropped at `to`. Every row takes its index as `manual_position`
    /// (only changed rows are written, one outbox upsert each) and, when the list has a store, the drop teaches it: the
    /// item's `store_item_order` becomes `mean_position` = `to` with 5 samples (the C5 rule). Both commit in one local
    /// transaction, so offline neither is lost; the teach is sent to the server by `drainOrders`.
    @discardableResult
    public func move(from: Int, to: Int) async -> Bool {
        let rows = unchecked
        let plan = AisleOrder.reorderPlan(rows, from: from, to: to)
        guard !plan.isEmpty, let target = AisleOrder.moveTarget(from: from, to: to, count: rows.count) else { return false }
        let teach: StoreOrderRow? = snapshot.list?.storeId.map {
            StoreOrderRow(storeId: $0, nameKey: NameKey.make(rows[from].name), meanPosition: Double(target), samples: AisleOrder.dragSamples)
        }
        guard await write({ try await database.moveListItems(householdId: householdId, plan: plan, teach: teach, now: now()) }) else { return false }
        await kick()
        await drainOrders()
        return true
    }

    /// Sends the queued teaches to the server, oldest first, stopping at the first one that fails (offline) so the rest
    /// stay for the next try. A teach replaced by a newer drag while its write was in flight stays queued. Runs when the
    /// list opens, after a drop, after a sync run and when the network returns.
    public func drainOrders() async {
        guard !draining else { return }
        draining = true
        defer { draining = false }
        for row in await database.queuedOrders(householdId: householdId) {
            guard await placeOrder(row.storeId, row.nameKey, row.meanPosition, row.samples) else { return }
            // The server's answer is also the local copy, so a pull that was read earlier cannot leave the old position.
            try? await database.putStoreItemOrder(householdId: householdId, row)
            try? await database.settleQueuedOrder(row)
        }
    }

    public func openNew(prefill: String) { editing = .new(prefill: prefill) }
    public func open(_ item: ListItemRecord) { editing = .edit(item) }
    public func closeSheet() { editing = nil }

    /// The row leaves the list now and is written after the undo window, unless Undo comes first.
    public func delete(_ item: ListItemRecord) {
        editing = nil
        // A delete supersedes a check-off still waiting on the same row.
        dropPending { if case .check(let id, _) = $0 { id == item.id } else { false } }
        begin(.delete(id: item.id, name: item.name))
    }

    /// Ticks the row in place and writes the check-off after the undo window, unless Undo comes first (AC1-AC3).
    public func check(_ item: ListItemRecord) {
        guard !item.checked, !isPendingCheck(item.id) else { return }
        begin(.check(id: item.id, name: item.name))
        if PantryBadge.offersRestock(item, pantryOn: pantryOn) { restockPrompt = item }
    }

    /// SHOP-16 / PANT-15: Yes queues one `restocked` movement of the list quantity (1 when empty) against the line's pantry
    /// item, applied to the local quantity at once, then kicks sync. No only closes the prompt and writes nothing.
    /// The check-off is not affected either way.
    /// Closing the prompt is immediate; the returned task is the queued write, which callers may await (tests do).
    @discardableResult
    public func answerRestock(yes: Bool) -> Task<Void, Never> {
        guard let item = restockPrompt else { return Task {} }
        restockPrompt = nil
        // X2: Yes writes only while the pantry module is on; if it was switched off while the prompt was open, nothing is queued.
        guard yes, pantryOn, let pantryItemId = item.pantryItemId else { return Task {} }
        return Task { [database, kick] in
            if (try? await database.restock(pantryItemId: pantryItemId, quantity: item.quantity)) == true { await kick() }
        }
    }

    /// The "from pantry" chip text of a row, or `nil`.
    public func pantryBadge(for item: ListItemRecord) -> String? { PantryBadge.badge(for: item, pantryOn: pantryOn) }

    /// SHOP-17: "for: Boiler service" on a maintenance-sourced row, from the local task title.
    public func taskBadge(for item: ListItemRecord) -> String? { TaskBadge.badge(for: item, titles: snapshot.taskTitles) }

    /// Unchecking is its own undo: written at once, no toast.
    public func uncheck(_ item: ListItemRecord) async {
        if await write({ try await database.patch(table: "list_item", id: item.id, fields: CheckOff.uncheckFields(), now: now()) }) {
            await kick()
        }
    }

    /// Hides the rows that are checked now and soft-deletes them after the window (AC5). A row checked during the
    /// window is not swept in.
    public func clearChecked() {
        let ids = checked.map(\.id)
        guard !ids.isEmpty else { return }
        begin(.clear(id: makeId(), itemIds: ids))
    }

    /// Undo inside the window: nothing was written. Once the window ends the write has begun and Undo is gone.
    public func undo(_ id: UUID) {
        guard !writing.contains(id) else { return }
        timers.removeValue(forKey: id)?.cancel()
        pendingActions.removeAll { $0.id == id }
    }

    /// Tapping a box that is ticked only because its check-off is still waiting takes the check back (web: `queue.undo`).
    public func undoCheck(_ itemId: UUID) {
        guard let action = pendingActions.first(where: { if case .check(let id, _) = $0 { id == itemId } else { false } }) else { return }
        undo(action.id)
    }

    /// The actions that still offer Undo. Once the window ends an action keeps hiding or ticking its row until the
    /// local write is visible, but its toast is gone.
    public var toasts: [PendingAction] { pendingActions.filter { !writing.contains($0.id) } }

    /// DESIGN C2 "empty": nothing to show. Not while a delete or clear hides the last rows, so the list and the toast stay up.
    public var showsEmptyState: Bool {
        unchecked.isEmpty && checked.isEmpty && !pendingActions.contains { !$0.hiddenIds.isEmpty }
    }

    /// Leaving the screen (or the app) writes what is still waiting rather than dropping it.
    public func flush() async {
        let waiting = pendingActions.filter { !writing.contains($0.id) }
        for action in waiting {
            timers.removeValue(forKey: action.id)?.cancel()
            writing.insert(action.id)
        }
        var wrote = false
        for action in waiting where await commit(action) { wrote = true }
        let done = Set(waiting.map(\.id))
        pendingActions.removeAll { done.contains($0.id) }
        writing.subtract(done)
        if wrote { await kick() }
    }

    private func begin(_ action: PendingAction) {
        undo(action.id)
        pendingActions.insert(action, at: 0)
        let window = undoWindow
        timers[action.id] = Task { [weak self] in
            try? await Task.sleep(for: window)
            guard !Task.isCancelled, let self else { return }
            self.timers[action.id] = nil
            guard self.pendingActions.contains(where: { $0.id == action.id }), !self.writing.contains(action.id) else { return }
            self.writing.insert(action.id)
            let wrote = await self.commit(action)
            // A check stays pending until its local write has landed, so the row never flickers back to unchecked.
            self.pendingActions.removeAll { $0.id == action.id }
            self.writing.remove(action.id)
            // The kick waits on the network, so it runs after the toast and the pending state are gone.
            if wrote { await kick() }
        }
    }

    private func dropPending(where match: (PendingAction) -> Bool) {
        for action in pendingActions where match(action) && !writing.contains(action.id) {
            timers.removeValue(forKey: action.id)?.cancel()
        }
        pendingActions.removeAll { match($0) && !writing.contains($0.id) }
    }

    private func isHidden(_ item: ListItemRecord) -> Bool { pendingActions.contains { $0.hiddenIds.contains(item.id) } }

    /// The local write only; the caller kicks sync. `true` when something was stored.
    private func commit(_ action: PendingAction) async -> Bool {
        switch action {
        case .delete(let id, _):
            return await write { try await database.remove(table: "list_item", id: id, now: now()) }
        case .check(let id, _):
            // Re-read the stored row, not the observed snapshot (which can lag a sync apply): a row deleted here or
            // checked on another device meanwhile must not be overwritten.
            guard let state = try? await database.listItemState(id: id), state.deletedAt == nil, !state.checked else { return false }
            let stamp = now().formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
            return await write { try await database.patch(table: "list_item", id: id, fields: CheckOff.checkFields(userId: userId, now: stamp), now: now()) }
        case .clear(_, let ids):
            var wrote = false
            for id in ids {
                if await write({ try await database.remove(table: "list_item", id: id, now: now()) }) { wrote = true }
            }
            return wrote
        }
    }

    /// One local write. `false` when it could not be stored.
    private func write(_ body: () async throws -> Void) async -> Bool {
        do {
            try await body()
            writeFailed = false
            return true
        } catch {
            writeFailed = true
            return false
        }
    }

    /// Tapping a suggestion adds its label, so the row shows the household's own casing (AC2).
    public func pick(_ suggestion: Suggestion) async { await add(suggestion.label) }

    /// Return adds exactly what was typed; a suggestion is only ever added by tapping it (AC3).
    public func submit() async { await add(query) }
}

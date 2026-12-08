import Foundation
import Observation
import Sync

/// One learned stop in C5.
public struct AisleRow: Equatable, Identifiable, Sendable {
    public var nameKey: String
    public var name: String
    public var samples: Int
    public var id: String { nameKey }
}

/// DESIGN C5 (SHOP-06). Shows the learned aisle order of one store and lets the person drag a stop to a new place or
/// forget what was learned. `store_item_order` has no `id`, so `/sync` cannot carry it: a change is written straight to
/// the server (SPEC §7, like PANT-13 conversions) and, once that succeeds, to the local table so the screen updates at
/// once. Offline nothing is written and the screen says so. Web twin: `web/src/shopping/StoreDetail.tsx`.
@Observable
@MainActor
public final class StoreDetailModel {
    public private(set) var rows: [AisleRow] = []
    /// `false` until the first read, so the empty state does not flash.
    public private(set) var loaded = false
    /// Set when the last change could not be saved (offline or refused).
    public private(set) var writeFailed = false
    /// "Reset learning" waits for the person to confirm.
    public var confirmingReset = false

    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let storeId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let place: @Sendable (_ nameKey: String, _ position: Double, _ samples: Int) async -> Bool
    @ObservationIgnored private let forget: @Sendable () async -> Bool

    public init(
        householdId: UUID, storeId: UUID, database: HouseholdDatabase,
        place: @escaping @Sendable (_ nameKey: String, _ position: Double, _ samples: Int) async -> Bool,
        forget: @escaping @Sendable () async -> Bool
    ) {
        self.householdId = householdId
        self.storeId = storeId
        self.database = database
        self.place = place
        self.forget = forget
    }

    /// Follows the local rows until the view goes away or the household's database closes.
    public func start() async {
        for await orders in await database.observeStoreItemOrders(householdId: householdId) {
            let names = AisleOrder.names(await database.itemNamesForOrders(householdId: householdId))
            rows = AisleOrder.rows(orders, storeId: storeId).map {
                AisleRow(nameKey: $0.nameKey, name: names[$0.nameKey] ?? $0.nameKey, samples: $0.samples)
            }
            loaded = true
        }
        // A stream that ended at once (database not open): nothing cached to show.
        loaded = true
    }

    /// Moves the stop at `from` to index `to` (AC4): the row takes a position between its new neighbours and counts as
    /// five samples (`AisleOrder.planMove`). `true` when the server accepted every write and the local rows were updated.
    @discardableResult
    public func move(from: Int, to: Int) async -> Bool {
        guard let target = AisleOrder.moveTarget(from: from, to: to, count: rows.count) else { return false }
        let current = await database.currentStoreOrders(householdId: householdId, storeId: storeId)
        for write in AisleOrder.planMove(AisleOrder.rows(current, storeId: storeId), from: from, to: target) {
            guard await place(write.nameKey, write.position, AisleOrder.dragSamples) else {
                writeFailed = true
                return false
            }
            do {
                try await database.putStoreItemOrder(
                    householdId: householdId,
                    StoreOrderRow(storeId: storeId, nameKey: write.nameKey, meanPosition: write.position, samples: AisleOrder.dragSamples)
                )
            } catch {
                writeFailed = true
                return false
            }
        }
        writeFailed = false
        return true
    }

    /// "Reset learning" after the confirmation (AC5): the server forgets the store's order, then the local table does.
    @discardableResult
    public func resetLearning() async -> Bool {
        confirmingReset = false
        guard await forget() else {
            writeFailed = true
            return false
        }
        do {
            try await database.deleteStoreItemOrders(householdId: householdId, storeId: storeId)
            writeFailed = false
            return true
        } catch {
            writeFailed = true
            return false
        }
    }
}

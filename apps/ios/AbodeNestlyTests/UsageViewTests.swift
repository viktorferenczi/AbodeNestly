import Contract
import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

@MainActor
private final class UsageHarness {
    let model: PantryUsageModel
    private var follower: Task<Void, Never>?

    /// Items as (name, unit) and movements as (item index, delta, reason, days ago).
    init(items: [(String, String?)], movements: [(Int, Double, String, Double)]) async throws {
        let household = UUID()
        let db = try await openSyncDatabase(household)
        var ids: [UUID] = []
        for item in items {
            let id = UUID()
            ids.append(id)
            try await db.upsert(table: "pantry_item", row: pantryRow(id, name: item.0, unit: item.1))
        }
        let key = household.uuidString.lowercased()
        let rows = movements.enumerated().map { index, m -> [String: JSONValue] in
            [
                "id": .string(UUID().uuidString.lowercased()), "household_id": .string(key),
                "pantry_item_id": .string(ids[m.0].uuidString.lowercased()), "delta": .double(m.1), "reason": .string(m.2),
                "created_at": .string(usageDaysAgo(m.3).formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))),
                "sync_seq": .int(index + 1),
            ]
        }
        if !rows.isEmpty {
            _ = try await db.applyPull(householdId: household, page: SyncPullPage(cursor: 1, hasMore: false, changes: ["pantry_movement": rows]))
        }
        model = PantryUsageModel(householdId: household, database: db, now: { usageNow })
        let model = model
        follower = Task { await model.start() }
        for _ in 0..<2000 where !model.loaded { try? await Task.sleep(for: .milliseconds(5)) }
    }

    func screen(online: Bool = true) throws -> InspectableView<ViewType.ClassifiedView> {
        try UsageView(model: model, isOnline: online).inspect()
    }

    deinit { follower?.cancel() }
}

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

@MainActor
private func texts(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) throws -> [String] {
    try view.findAll(ViewType.Text.self) { try $0.accessibilityIdentifier() == id }.map { try $0.string() }
}

/// Twin of `web/src/pantry/Usage.test.tsx`.
@MainActor
@Suite("PANT-11 usage view", .serialized)
struct UsageViewTests {
    @Test("PANT-11: AC1 under two weeks of history shows the empty state and no list")
    func insufficient() async throws {
        let h = try await UsageHarness(items: [("Milk", "l")], movements: [(0, -1, "used", 5)])
        let view = try h.screen()
        _ = try view.find(text: "Not enough history yet")
        #expect(has(view, "usage.empty") && !has(view, "usage.list"))
    }

    @Test("PANT-11: AC2 and AC3 a row shows the name, the per-week figure, the last restocked date and eight bars")
    func populated() async throws {
        let h = try await UsageHarness(
            items: [("Milk", "l")], movements: [(0, 10, "added", 14), (0, -2, "used", 10), (0, -3, "used", 3)]
        )
        let view = try h.screen()
        #expect(try texts(view, "usage.row.name") == ["Milk"])
        #expect(try texts(view, "usage.row.figure") == [PantryItems.perWeekLabel(2.5, unit: "l")])
        #expect(try texts(view, "usage.row.restocked") == [PantryItems.restockedLabel(usageDaysAgo(14))])
        #expect(h.model.result.rows.first?.bars.count == 8)
        let label = try view.find(viewWithAccessibilityIdentifier: "usage.bars").accessibilityLabel().string()
        #expect(label.contains("oldest first: 0, 0, 0, 0, 0, 0, 2, 3"))
        #expect(!has(view, "usage.empty"))
    }

    @Test("PANT-11: AC4 offline it still computes from the local movements and shows the banner")
    func offline() async throws {
        let h = try await UsageHarness(items: [("Rice", "kg")], movements: [(0, -4, "used", 14)])
        let view = try h.screen(online: false)
        #expect(try texts(view, "usage.row.name") == ["Rice"])
        #expect(try texts(view, "usage.row.restocked") == ["Never restocked"])
        _ = try view.find(text: "Offline — changes will sync when you're back online")
    }
}

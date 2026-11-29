import Contract
import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

private let base = Date(timeIntervalSince1970: 1_800_000_000)
private let anna = UUID(uuidString: "00000000-0000-0000-0000-00000000000B")!
private let en = Locale(identifier: "en_GB")
private let utc = TimeZone(secondsFromGMT: 0)!

/// A database with one milk item (unit "pcs") and its movements pulled, plus the History model for it, started.
@MainActor
private final class HistoryHarness {
    let household = UUID()
    let item = PantryItemRow(id: UUID(), name: "Milk", quantity: 3, unit: "pcs", addedAt: "2027-01-01")
    let db: HouseholdDatabase
    let history: PantryHistoryModel
    private var follower: Task<Void, Never>?

    /// `movements` are pulled rows: (id, minutes after `base`, delta, reason, actor).
    init(_ movements: [(String, Int, Double, String, UUID?)] = [], me: UUID? = nil) async throws {
        let householdId = household
        let householdKey = household.uuidString.lowercased()
        let itemKey = item.id.uuidString.lowercased()
        db = try await openSyncDatabase(householdId)
        let rows = movements.map { m -> [String: JSONValue] in
            let when = (base.addingTimeInterval(Double(m.1) * 60)).formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true, timeZone: .gmt))
            return [
                "id": .string(m.0), "household_id": .string(householdKey),
                "pantry_item_id": .string(itemKey), "delta": .double(m.2), "reason": .string(m.3),
                "actor_id": m.4.map { JSONValue.string($0.uuidString.lowercased()) } ?? .null, "created_at": .string(when),
                "sync_seq": .int(m.1),
            ]
        }
        if !rows.isEmpty {
            _ = try await db.applyPull(householdId: household, page: SyncPullPage(cursor: 1, hasMore: false, changes: ["pantry_movement": rows]))
        }
        history = PantryHistoryModel(
            householdId: household, itemId: item.id, unit: item.unit, database: db,
            people: PantryPeople(meId: me, names: [anna: "Anna"]), locale: en, timeZone: utc
        )
        let model = history
        follower = Task { await model.start() }
        await settle { model.loaded }
    }

    func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    func sheet(isNew: Bool = false) -> PantryItemSheet {
        let row: PantryItemRow? = isNew ? nil : item
        return PantryItemSheet(
            item: row, locations: [], defaultLocationId: nil, today: "2027-01-15", history: history,
            onSave: { _ in true }, onClose: {}
        )
    }

    deinit { follower?.cancel() }
}

/// The strings of the section's texts that carry `id`, top to bottom.
@MainActor
private func texts(_ section: InspectableView<ViewType.Section>, _ id: String) throws -> [String] {
    try section.findAll(ViewType.Text.self) { try $0.accessibilityIdentifier() == id }.map { try $0.string() }
}

@MainActor
private func rows(_ section: InspectableView<ViewType.Section>) throws -> [InspectableView<ViewType.HStack>] {
    try section.findAll(ViewType.HStack.self) { try $0.accessibilityIdentifier() == "history.row" }
}

@MainActor
private func older(_ section: InspectableView<ViewType.Section>) throws -> [InspectableView<ViewType.Button>] {
    try section.findAll(ViewType.Button.self) { try $0.accessibilityIdentifier() == "history.older" }
}

@MainActor
private func historySection(_ view: InspectableView<ViewType.ClassifiedView>) throws -> InspectableView<ViewType.Section> {
    try #require(view.findAll(ViewType.Section.self).first { (try? $0.header().find(text: "History")) != nil })
}

@MainActor
@Suite("PANT-07 history view", .serialized)
struct HistoryViewTests {
    @Test("PANT-07: AC1 a row shows the date, the delta with its unit, the reason and who")
    func row() async throws {
        let h = try await HistoryHarness([("m1", 5, -1, "used", anna)])
        let section = try historySection(try h.sheet().inspect())
        let lines = try rows(section)
        #expect(lines.count == 1)
        #expect(try texts(section, "history.delta") == ["−1 pcs"])
        #expect(try texts(section, "history.reason") == ["Used"])
        #expect(try texts(section, "history.who") == ["Anna"])
        let when = try #require(try texts(section, "history.when").first)
        #expect(when == PantryItems.historyWhen(base.addingTimeInterval(300), locale: en, timeZone: utc))
        #expect(when.contains("08:05"))
        #expect(try lines[0].accessibilityLabel().string() == "Used, −1 pcs, Anna, \(when)")
        #expect(try texts(section, "history.pending").isEmpty)
        #expect(try texts(section, "history.empty").isEmpty)
    }

    @Test("PANT-07: AC4 the newest row is first")
    func newestFirst() async throws {
        let h = try await HistoryHarness([("a", 1, 2, "added", nil), ("c", 3, -0.5, "used", nil), ("b", 2, 1, "restocked", nil)])
        let section = try historySection(try h.sheet().inspect())
        #expect(try texts(section, "history.delta") == ["−0.5 pcs", "+1 pcs", "+2 pcs"])
    }

    @Test("PANT-07: AC2 with no movements the section says No history yet")
    func empty() async throws {
        let h = try await HistoryHarness()
        let section = try historySection(try h.sheet().inspect())
        #expect(try texts(section, "history.empty") == ["No history yet"])
        #expect(try rows(section).isEmpty)
        #expect(try older(section).isEmpty)
    }

    @Test("PANT-07: a new item has no History section")
    func newItem() async throws {
        let h = try await HistoryHarness()
        let view = try h.sheet(isNew: true).inspect()
        #expect(view.findAll(ViewType.Section.self).allSatisfy { (try? $0.header().find(text: "History")) == nil })
        #expect((try? view.find(text: "No history yet")) == nil)
    }

    @Test("PANT-07: Show older adds 20 more rows, and goes away when there are no more")
    func showOlder() async throws {
        let many = (0..<45).map { ("m\($0)", $0, 1.0, "added", UUID?.none) }
        let h = try await HistoryHarness(many)
        func section() throws -> InspectableView<ViewType.Section> { try historySection(try h.sheet().inspect()) }
        #expect(try rows(section()).count == 20)
        try #require(try older(section()).first).tap()
        #expect(try rows(section()).count == 40)
        try #require(try older(section()).first).tap()
        #expect(try rows(section()).count == 45)
        #expect(try older(section()).isEmpty)
    }
}

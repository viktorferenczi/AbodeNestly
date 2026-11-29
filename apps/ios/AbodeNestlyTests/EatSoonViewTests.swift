import Contract
import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

private let harnessToday = PantryItems.todayISO(now: Date(timeIntervalSince1970: 1_800_000_000))

private func after(_ iso: String, days: Int) -> String {
    let start = PantryItems.date(iso)!
    return PantryItems.iso(Calendar.current.date(byAdding: .day, value: days, to: start)!)
}

@MainActor
private func screen(_ h: LocationsHarness, online: Bool = true) throws -> InspectableView<ViewType.ClassifiedView> {
    try EatSoonView(model: h.items, isOnline: online).inspect()
}

@MainActor
private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
    (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
}

/// Twin of `web/src/pantry/EatSoon.test.tsx`. No D2 tap test: a row is not tappable (see `EatSoonView`).
@MainActor
@Suite("PANT-05 eat soon view", .serialized)
struct EatSoonViewTests {
    private func seeded(_ rows: [(String, Int?)]) async throws -> LocationsHarness {
        let dated = rows.map { (name: $0.0, expires: $0.1.map { after(harnessToday, days: $0) }) }
        let h = try await LocationsHarness(seed: { db, _ in
            for row in dated { try await db.upsert(table: "pantry_item", row: pantryRow(name: row.name, expires: row.expires)) }
        })
        await h.settle { h.items.stored.count == rows.count }
        return h
    }

    @Test("PANT-05: AC1 an item expiring tomorrow shows under a Tomorrow heading, with its caption and quantity")
    func tomorrowSection() async throws {
        let h = try await seeded([("Milk", 1)])
        let view = try screen(h)
        let sections = try view.findAll(ViewType.Section.self)
        let section = try #require(sections.first { (try? $0.header().find(text: "Tomorrow")) != nil })
        _ = try section.find(text: "Milk")
        #expect(sections.count == 1)
        #expect(try view.find(viewWithAccessibilityIdentifier: "eatsoon.row.quantity").text().string() == "3")
        let caption = try view.find(viewWithAccessibilityIdentifier: "eatsoon.row.expiry").text().string()
        #expect(caption == PantryItems.expiryCaption(after(harnessToday, days: 1), today: h.items.today))
        #expect(!has(view, "eatsoon.empty"))
    }

    @Test("PANT-05: the groups are Today, Tomorrow and This week, and day 8 is not listed")
    func groupsAndWindow() async throws {
        let h = try await seeded([("Old", -2), ("Milk", 1), ("Eggs", 7), ("Jam", 8), ("Rice", nil)])
        let view = try screen(h)
        let sections = try view.findAll(ViewType.Section.self)
        for title in ["Today", "Tomorrow", "This week"] {
            #expect(sections.contains { (try? $0.header().find(text: title)) != nil })
        }
        let today = try #require(sections.first { (try? $0.header().find(text: "Today")) != nil })
        _ = try today.find(text: "Old")
        #expect((try? view.find(text: "Jam")) == nil && (try? view.find(text: "Rice")) == nil)
    }

    @Test("PANT-05: AC3 Used Milk hides the row, shows the Used Milk toast and writes after the window")
    func usedButton() async throws {
        let h = try await seeded([("Milk", 1)])
        let used = try screen(h).find(viewWithAccessibilityIdentifier: "eatsoon.row.used")
        #expect(try used.accessibilityLabel().string() == "Used Milk")
        try used.button().tap()
        #expect(h.items.pending.first?.reason == .used)
        #expect(h.items.toasts.map(\.message) == ["Used Milk"])
        #expect(!has(try screen(h), "eatsoon.row"))
        _ = try screen(h).find(text: "Nothing expiring this week")
    }

    @Test("PANT-05: AC4 Discard Milk finishes the row as discarded")
    func discardButton() async throws {
        let h = try await seeded([("Milk", 1)])
        let discard = try screen(h).find(viewWithAccessibilityIdentifier: "eatsoon.row.discard")
        #expect(try discard.accessibilityLabel().string() == "Discard Milk")
        try discard.button().tap()
        #expect(h.items.pending.first?.reason == .discarded)
        #expect(h.items.toasts.map(\.message) == ["Discarded Milk"])
    }

    @Test("PANT-05: Undo on the toast brings the row back and writes nothing")
    func undo() async throws {
        let h = try await seeded([("Milk", 1)])
        try screen(h).find(viewWithAccessibilityIdentifier: "eatsoon.row.used").button().tap()
        h.items.undo(try #require(h.items.pending.first).id)
        #expect(has(try screen(h), "eatsoon.row"))
        #expect(try await h.outbox("pantry_item").isEmpty)
    }

    @Test("PANT-05: AC5 with nothing expiring this week the screen says Nothing expiring this week")
    func empty() async throws {
        let h = try await seeded([("Jam", 8), ("Rice", nil)])
        let view = try screen(h)
        _ = try view.find(text: "Nothing expiring this week")
        #expect(has(view, "eatsoon.empty") && !has(view, "eatsoon.list"))
    }

    @Test("PANT-05: offline shows the same banner as D1, and online has none")
    func offlineBanner() async throws {
        let h = try await seeded([("Milk", 1)])
        _ = try screen(h, online: false).find(text: "Offline — changes will sync when you're back online")
        #expect((try? screen(h).find(text: "Offline — changes will sync when you're back online")) == nil)
    }

    @Test("PANT-05: D1 has an Eat soon button beside the gear that opens D3")
    func entryButton() async throws {
        let h = try await seeded([("Milk", 1)])
        var opened = 0
        let overview = try PantryOverviewContent(
            model: h.items, isOnline: true, selected: nil, onSelect: { _ in }, onOpenSettings: {}, onOpenEatSoon: { opened += 1 }
        ).inspect()
        let button = try overview.find(viewWithAccessibilityIdentifier: "pantry.eatsoon")
        #expect(try button.accessibilityLabel().string() == "Eat soon")
        try button.button().tap()
        #expect(opened == 1)
    }
}

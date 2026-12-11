import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Core
@testable import Sync

private actor Opened {
    var targets: [Inbox.Target] = []
    func add(_ target: Inbox.Target) { targets.append(target) }
}

/// DESIGN B10 states and interactions. Web twin: `web/src/pantry/Inbox.test.tsx`.
@MainActor
@Suite("PANT-16 inbox view", .serialized)
struct InboxViewTests {
    private let household = UUID()

    private func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    private func has(_ view: InspectableView<ViewType.ClassifiedView>, _ id: String) -> Bool {
        (try? view.find(viewWithAccessibilityIdentifier: id)) != nil
    }

    private func model(_ db: HouseholdDatabase, status: PushAuthorization = .authorized) -> InboxModel {
        InboxModel(
            householdId: household, pantryOn: true, database: db, kick: {}, now: { inboxNow },
            pushStatus: { status }, enablePush: { .authorized }
        )
    }

    @Test("PANT-16: AC4 an empty inbox shows the empty state and Mark all read is off")
    func empty() async throws {
        let db = try await openSyncDatabase(household)
        let m = model(db)
        let follower = Task { await m.start() }
        defer { follower.cancel() }
        await settle { m.loaded }
        let view = try InboxView(model: m, now: { inboxNow }, onOpen: { _ in }).inspect()
        #expect(has(view, "inbox.empty"))
        #expect(!has(view, "inbox.row") && !has(view, "inbox.row.unread"))
        #expect(try view.find(viewWithAccessibilityIdentifier: "inbox.markAll").button().isDisabled())
    }

    @Test("PANT-16: populated shows unread and read rows")
    func populated() async throws {
        let db = try await openSyncDatabase(household)
        try await seedNotices(db, household, [
            noticeRow(title: "Milk", seq: 1), noticeRow(title: "Old", read: "2027-01-14T08:00:00.000Z", seq: 2),
        ])
        let m = model(db)
        let follower = Task { await m.start() }
        defer { follower.cancel() }
        await settle { m.rows.count == 2 }
        let view = try InboxView(model: m, now: { inboxNow }, onOpen: { _ in }).inspect()
        #expect(has(view, "inbox.row.unread") && has(view, "inbox.row") && !has(view, "inbox.empty"))
        #expect(try view.find(viewWithAccessibilityIdentifier: "inbox.markAll").button().isDisabled() == false)
    }

    @Test("PANT-16: AC2 tapping an eat-soon row opens its item")
    func tap() async throws {
        let db = try await openSyncDatabase(household)
        let item = UUID()
        try await seedNotices(db, household, [noticeRow(household: household, item: item)])
        let m = model(db)
        let follower = Task { await m.start() }
        defer { follower.cancel() }
        await settle { m.rows.count == 1 }
        let opened = Opened()
        let view = try InboxView(model: m, now: { inboxNow }, onOpen: { target in Task { await opened.add(target) } }).inspect()
        try view.find(viewWithAccessibilityIdentifier: "inbox.row.unread").button().tap()
        for _ in 0..<2000 where await opened.targets.isEmpty { try? await Task.sleep(for: .milliseconds(5)) }
        #expect(await opened.targets == [.pantryItem(item)])
    }

    @Test("PANT-16: AC3 Mark all read clears the unread rows")
    func markAll() async throws {
        let db = try await openSyncDatabase(household)
        try await seedNotices(db, household, [noticeRow(household: household, seq: 1), noticeRow(household: household, seq: 2)])
        let m = model(db)
        let follower = Task { await m.start() }
        defer { follower.cancel() }
        await settle { m.rows.count == 2 }
        try InboxView(model: m, now: { inboxNow }, onOpen: { _ in }).inspect()
            .find(viewWithAccessibilityIdentifier: "inbox.markAll").button().tap()
        await settle { m.unread == 0 }
        #expect(m.unread == 0)
    }

    @Test("PANT-16: Turn on notifications shows only while the permission is undecided")
    func enableButton() async throws {
        let db = try await openSyncDatabase(household)
        let undecided = model(db, status: .notDetermined)
        let first = Task { await undecided.start() }
        defer { first.cancel() }
        await settle { undecided.permission == .notDetermined && undecided.loaded }
        #expect(has(try InboxView(model: undecided, onOpen: { _ in }).inspect(), "inbox.enable"))

        let granted = model(db)
        let second = Task { await granted.start() }
        defer { second.cancel() }
        await settle { granted.loaded }
        #expect(!has(try InboxView(model: granted, onOpen: { _ in }).inspect(), "inbox.enable"))
    }
}

import Contract
import Foundation
import Testing
@testable import Core
@testable import Pantry
@testable import Sync

let inboxNow = Date(timeIntervalSince1970: 1_800_000_000)

/// A `notification` row as a pull delivers it.
func noticeRow(
    _ id: UUID = UUID(), household: UUID = UUID(), type: String = "eat_soon", title: String = "Milk expires soon", body: String = "Use it by Friday",
    item: UUID? = nil, created: String = "2027-01-15T08:00:00.000Z", read: String? = nil, seq: Int = 1
) -> [String: JSONValue] {
    [
        "id": .string(id.uuidString.lowercased()), "household_id": .string(household.uuidString.lowercased()),
        "user_id": .string(UUID().uuidString.lowercased()), "type": .string(type), "title": .string(title), "body": .string(body),
        "data": item.map { .dictionary(["pantry_item_id": .string($0.uuidString.lowercased())]) } ?? .dictionary([:]),
        "created_at": .string(created), "sent_at": .string(created), "read_at": read.map { .string($0) } ?? .null,
        "updated_at": .string(created), "sync_seq": .int(seq),
    ]
}

func seedNotices(_ db: HouseholdDatabase, _ household: UUID, _ rows: [[String: JSONValue]]) async throws {
    // The rows belong to the household under test, whatever the helper that built them defaulted to.
    let own = rows.map { row -> [String: JSONValue] in
        var row = row
        row["household_id"] = .string(household.uuidString.lowercased())
        return row
    }
    let page = SyncPullPage(cursor: own.count, hasMore: false, changes: ["notification": own])
    #expect(try await db.applyPull(householdId: household, page: page))
}

@Suite("PANT-16 inbox logic")
struct InboxLogicTests {
    private func notice(_ type: String = "eat_soon", item: UUID? = UUID(), read: Date? = nil) -> NoticeRecord {
        NoticeRecord(id: UUID(), type: type, title: "t", body: "b", pantryItemId: item, createdAt: inboxNow, readAt: read)
    }

    @Test("PANT-16: the unread count ignores read notices")
    func unread() {
        #expect(Inbox.unreadCount([notice(), notice(read: inboxNow), notice()]) == 2)
        #expect(Inbox.unreadCount([]) == 0)
    }

    @Test("PANT-16: AC2 an eat-soon notice opens its item; with Pantry off or no item it opens nothing")
    func target() {
        let item = UUID()
        #expect(Inbox.target(for: notice(item: item), pantryOn: true) == .pantryItem(item))
        #expect(Inbox.target(for: notice(item: item), pantryOn: false) == nil)
        #expect(Inbox.target(for: notice(item: nil), pantryOn: true) == nil)
        #expect(Inbox.target(for: notice("activity", item: item), pantryOn: true) == nil)
    }

    @Test("PANT-16: time text and the bell label")
    func text() {
        #expect(Inbox.timeText(inboxNow, now: inboxNow) == "Just now")
        #expect(Inbox.timeText(inboxNow.addingTimeInterval(-300), now: inboxNow) == "5 min ago")
        #expect(Inbox.timeText(inboxNow.addingTimeInterval(-7200), now: inboxNow) == "2 h ago")
        #expect(Inbox.timeText(inboxNow.addingTimeInterval(-100_000), now: inboxNow) == "Yesterday")
        #expect(Inbox.bellLabel(unread: 0) == "Notifications")
        #expect(Inbox.bellLabel(unread: 3) == "Notifications, 3 unread")
        #expect(Inbox.symbol(for: "eat_soon") == "leaf")
        #expect(Inbox.symbol(for: "mystery") == "bell")
    }

    @Test("PANT-16: a push payload names its pantry item only for eat_soon")
    func payload() {
        let id = UUID()
        #expect(PushRouter.pantryItem(inPayload: ["type": "eat_soon", "pantry_item_id": id.uuidString]) == id)
        #expect(PushRouter.pantryItem(inPayload: ["type": "activity", "pantry_item_id": id.uuidString]) == nil)
        #expect(PushRouter.pantryItem(inPayload: ["type": "eat_soon"]) == nil)
    }

    @Test("PANT-16: the router hands an item out once")
    @MainActor func router() {
        let router = PushRouter()
        let id = UUID()
        router.openPantryItem(id)
        #expect(router.consumePantryItem() == id)
        #expect(router.consumePantryItem() == nil)
    }

    @Test("PANT-16: notification is pushable and known to sync")
    func tables() {
        #expect(SyncTables.pushable.contains("notification") && SyncTables.known.contains("notification"))
    }
}

@MainActor
@Suite("PANT-16 inbox model", .serialized)
struct InboxModelTests {
    private let household = UUID()

    private func make(_ db: HouseholdDatabase, kicks: KickCounter = KickCounter(), pantryOn: Bool = true) -> InboxModel {
        InboxModel(householdId: household, pantryOn: pantryOn, database: db, kick: { await kicks.add() }, now: { inboxNow })
    }

    private func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    @Test("PANT-16: AC5 notices pulled earlier are listed offline, newest first")
    func offlineCache() async throws {
        let db = try await openSyncDatabase(household)
        try await seedNotices(db, household, [
            noticeRow(title: "Old", created: "2027-01-10T08:00:00.000Z", seq: 1),
            noticeRow(title: "New", created: "2027-01-15T08:00:00.000Z", seq: 2),
        ])
        let model = make(db)
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 2 }
        #expect(model.rows.map(\.title) == ["New", "Old"])
        #expect(model.unread == 2)
    }

    @Test("PANT-16: AC3 mark all read writes read_at on each unread row and queues one upsert per row")
    func markAll() async throws {
        let db = try await openSyncDatabase(household)
        let readId = UUID()
        try await seedNotices(db, household, [
            noticeRow(title: "A", seq: 1), noticeRow(title: "B", seq: 2),
            noticeRow(readId, household: household, title: "C", read: "2027-01-14T08:00:00.000Z", seq: 3),
        ])
        let kicks = KickCounter()
        let model = make(db, kicks: kicks)
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 3 }
        let before = try await db.outboxForTesting().count

        await model.markAllRead()
        await settle { model.unread == 0 }
        #expect(model.unread == 0)
        let queued = try await db.outboxForTesting().dropFirst(before)
        #expect(queued.count == 2 && queued.allSatisfy { $0.table == "notification" && $0.op == "upsert" && $0.rowId != readId.uuidString.lowercased() })
        for row in queued {
            let data = try JSONDecoder().decode([String: JSONValue].self, from: Data(row.data.utf8))
            #expect(Set(data.keys) == ["read_at"])
        }
        #expect(await kicks.count == 1)
        let stored = try await db.queryForTesting("SELECT COUNT(*) AS n FROM notification WHERE read_at IS NULL")
        #expect(stored.first?["n"] == "0")
    }

    @Test("PANT-16: AC2 a tap marks the row read and returns its pantry item; a second tap writes nothing")
    func tap() async throws {
        let db = try await openSyncDatabase(household)
        let item = UUID()
        let id = UUID()
        try await seedNotices(db, household, [noticeRow(id, household: household, item: item)])
        let model = make(db)
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 1 }
        let before = try await db.outboxForTesting().count
        let first = try #require(model.rows.first)

        #expect(await model.open(first) == .pantryItem(item))
        await settle { model.unread == 0 }
        #expect(try await db.outboxForTesting().count == before + 1)
        let again = try #require(model.rows.first)
        #expect(await model.open(again) == .pantryItem(item))
        #expect(try await db.outboxForTesting().count == before + 1)
    }

    @Test("PANT-16: with Pantry off a tap only marks the notice read")
    func pantryOff() async throws {
        let db = try await openSyncDatabase(household)
        try await seedNotices(db, household, [noticeRow(household: household, item: UUID())])
        let model = make(db, pantryOn: false)
        let follower = Task { await model.start() }
        defer { follower.cancel() }
        await settle { model.rows.count == 1 }
        let first = try #require(model.rows.first)
        #expect(await model.open(first) == nil)
        await settle { model.unread == 0 }
        #expect(model.unread == 0)
    }

    @Test("PANT-16: the badge follows the unread count")
    func badge() async throws {
        let db = try await openSyncDatabase(household)
        try await seedNotices(db, household, [noticeRow(household: household, seq: 1), noticeRow(household: household, seq: 2)])
        let badge = InboxBadge()
        let follower = Task { await badge.follow(householdId: household, database: db) }
        defer { follower.cancel() }
        await settle { badge.unread == 2 }
        #expect(badge.unread == 2)
    }
}

// @unchecked Sendable: every mutable field is read and written under `lock`.
private final class FakePushPlatform: PushPlatform, @unchecked Sendable {
    private let lock = NSLock()
    private var status: PushAuthorization
    private let answer: PushAuthorization
    private var asked = 0
    private var registered = 0

    init(status: PushAuthorization, answer: PushAuthorization = .authorized) {
        self.status = status
        self.answer = answer
    }

    var registerCalls: Int { lock.withLock { registered } }
    var promptCalls: Int { lock.withLock { asked } }

    func authorization() async -> PushAuthorization { lock.withLock { status } }
    func requestAuthorization() async -> PushAuthorization {
        lock.withLock {
            asked += 1
            status = answer
            return answer
        }
    }
    @MainActor func registerForRemoteNotifications() { lock.withLock { registered += 1 } }
}

@Suite("PANT-16 push registration")
struct PushRegistrarTests {
    @Test("PANT-16: AC1 with permission granted the app asks iOS for a token at start")
    func startAuthorized() async {
        let platform = FakePushPlatform(status: .authorized)
        let registrar = PushRegistrar(api: FakeApiService(), platform: platform)
        await registrar.start()
        #expect(platform.registerCalls == 1 && platform.promptCalls == 0)
    }

    @Test("PANT-16: at start nothing is asked while undecided or denied")
    func startUndecided() async {
        for status in [PushAuthorization.notDetermined, .denied] {
            let platform = FakePushPlatform(status: status)
            await PushRegistrar(api: FakeApiService(), platform: platform).start()
            #expect(platform.registerCalls == 0 && platform.promptCalls == 0)
        }
    }

    @Test("PANT-16: AC1 the token reaches POST /devices as lowercase hex for ios")
    func token() async {
        let api = FakeApiService()
        let registrar = PushRegistrar(api: api, platform: FakePushPlatform(status: .authorized))
        #expect(await registrar.didRegister(deviceToken: Data([0x0a, 0xff, 0x01])))
        #expect(api.calls.contains(.registerDevice(platform: "ios", token: "0aff01")))
    }

    @Test("PANT-16: a failed registration reports false")
    func tokenFails() async {
        let api = FakeApiService()
        api.setRegisterDeviceResult(.failure(.network))
        let registrar = PushRegistrar(api: api, platform: FakePushPlatform(status: .authorized))
        #expect(await registrar.didRegister(deviceToken: Data([1])) == false)
    }

    @Test("PANT-16: Turn on notifications asks once, then registers")
    func enable() async {
        let platform = FakePushPlatform(status: .notDetermined)
        let registrar = PushRegistrar(api: FakeApiService(), platform: platform)
        #expect(await registrar.enable() == .authorized)
        #expect(platform.promptCalls == 1 && platform.registerCalls == 1)
    }

    @Test("PANT-16: Turn on notifications that is declined does not register")
    func enableDeclined() async {
        let platform = FakePushPlatform(status: .notDetermined, answer: .denied)
        #expect(await PushRegistrar(api: FakeApiService(), platform: platform).enable() == .denied)
        #expect(platform.registerCalls == 0)
    }
}

@MainActor
@Suite("PANT-16 open from a notice", .serialized)
struct PantryRequestOpenTests {
    @Test("PANT-16: AC2 requestOpen opens the item's sheet, also when asked before the first read")
    func requestOpen() async throws {
        let id = UUID()
        let h = try await LocationsHarness(seed: { db, _ in try await db.upsert(table: "pantry_item", row: pantryRow(id, name: "Milk")) })
        h.items.requestOpen(id)
        if case .edit(let row)? = h.items.sheet { #expect(row.id == id) } else { Issue.record("sheet did not open") }
        h.items.closeSheet()
        h.items.requestOpen(UUID())
        #expect(h.items.sheet == nil)
    }
}

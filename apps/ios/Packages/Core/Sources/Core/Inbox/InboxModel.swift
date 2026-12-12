import Foundation
import Observation
import Sync

/// DESIGN B10. Reads the household's notices from the local database, so it works offline. Mark read writes locally and
/// queues the `read_at` upsert in one transaction, then kicks sync.
@Observable
@MainActor
public final class InboxModel {
    public private(set) var rows: [NoticeRecord] = []
    /// `false` until the first read, so the empty state does not flash.
    public private(set) var loaded = false
    /// Set when a write could not be stored locally.
    public private(set) var writeFailed = false
    /// Whether notifications are still undecided, which shows "Turn on notifications".
    public private(set) var permission: PushAuthorization = .authorized
    /// The household's Pantry flag: with it off an eat-soon row only marks itself read.
    public var pantryOn: Bool
    /// The household's Maintenance flag: with it off a task-due row only marks itself read.
    public var maintenanceOn: Bool

    @ObservationIgnored private let householdId: UUID
    @ObservationIgnored private let database: HouseholdDatabase
    @ObservationIgnored private let kick: @Sendable () async -> Void
    @ObservationIgnored private let now: @MainActor () -> Date
    @ObservationIgnored private let pushStatus: @Sendable () async -> PushAuthorization
    @ObservationIgnored private let enablePush: @Sendable () async -> PushAuthorization

    public init(
        householdId: UUID, pantryOn: Bool, maintenanceOn: Bool = false, database: HouseholdDatabase,
        kick: @escaping @Sendable () async -> Void, now: @escaping @MainActor () -> Date = { Date() },
        pushStatus: @escaping @Sendable () async -> PushAuthorization = { .authorized },
        enablePush: @escaping @Sendable () async -> PushAuthorization = { .authorized }
    ) {
        self.householdId = householdId
        self.pantryOn = pantryOn
        self.maintenanceOn = maintenanceOn
        self.database = database
        self.kick = kick
        self.now = now
        self.pushStatus = pushStatus
        self.enablePush = enablePush
    }

    public var unread: Int { Inbox.unreadCount(rows) }

    /// Follows the local notices until cancelled or the household's database closes.
    public func start() async {
        permission = await pushStatus()
        for await found in await database.observeNotices(householdId: householdId) {
            rows = found
            loaded = true
        }
        // A stream that ended at once (database not open): nothing cached to show.
        loaded = true
    }

    /// "Mark all read" (AC3).
    public func markAllRead() async {
        await mark(rows.filter(\.isUnread).map(\.id))
    }

    /// A tap: marks the row read and returns where it leads (nil when it only marks itself).
    public func open(_ notice: NoticeRecord) async -> Inbox.Target? {
        if notice.isUnread { await mark([notice.id]) }
        return Inbox.target(for: notice, pantryOn: pantryOn, maintenanceOn: maintenanceOn)
    }

    public func turnOnNotifications() async {
        permission = await enablePush()
    }

    private func mark(_ ids: [UUID]) async {
        guard !ids.isEmpty else { return }
        do {
            let marked = try await database.markNoticesRead(householdId: householdId, ids: ids, now: now())
            writeFailed = false
            if marked > 0 { await kick() }
        } catch {
            writeFailed = true
        }
    }
}

/// The unread count behind the TopBar bell. Follows the open household's notices; 0 until it knows.
@Observable
@MainActor
public final class InboxBadge {
    public private(set) var unread = 0

    public init() {}

    public func follow(householdId: UUID, database: HouseholdDatabase) async {
        unread = 0
        for await rows in await database.observeNotices(householdId: householdId) {
            unread = Inbox.unreadCount(rows)
        }
    }
}

import Foundation
import GRDB

/// A row of the in-app inbox (PANT-16, DESIGN B10).
public struct NoticeRecord: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var type: String
    public var title: String
    public var body: String
    /// The pantry item an eat-soon notice names (`data.pantry_item_id`).
    public var pantryItemId: UUID?
    public var createdAt: Date
    public var readAt: Date?
    /// The maintenance task a task-due notice names (`data.task_id`, MAINT-08).
    public var taskId: UUID?
    /// The asset a warranty notice names (`data.asset_id`, MAINT-11).
    public var assetId: UUID?

    public init(
        id: UUID, type: String, title: String, body: String, pantryItemId: UUID? = nil, createdAt: Date, readAt: Date? = nil,
        taskId: UUID? = nil, assetId: UUID? = nil
    ) {
        self.taskId = taskId
        self.assetId = assetId
        self.id = id
        self.type = type
        self.title = title
        self.body = body
        self.pantryItemId = pantryItemId
        self.createdAt = createdAt
        self.readAt = readAt
    }

    public var isUnread: Bool { readAt == nil }
}

extension HouseholdDatabase {
    /// The household's notices, newest first, re-emitted on every change. Finishes at once when the household is not open.
    public func observeNotices(householdId: UUID) -> AsyncStream<[NoticeRecord]> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> [NoticeRecord] in
            try Row.fetchAll(
                db,
                sql: """
                    SELECT id, type, title, body, data, created_at, read_at FROM notification
                    WHERE household_id = ? ORDER BY created_at DESC, id
                    """,
                arguments: [key]
            ).compactMap { row -> NoticeRecord? in
                let createdText: String? = row["created_at"]
                guard let id = UUID(uuidString: row["id"]), let created = createdText.flatMap({ Self.date($0) }) else { return nil }
                let type: String = row["type"]
                let title: String = row["title"]
                let body: String = row["body"]
                let readText: String? = row["read_at"]
                let data: String? = row["data"]
                return NoticeRecord(
                    id: id, type: type, title: title, body: body, pantryItemId: Self.pantryItemId(inData: data), createdAt: created,
                    readAt: readText.flatMap { Self.date($0) }, taskId: Self.taskId(inData: data), assetId: Self.assetId(inData: data)
                )
            }
        }
        return AsyncStream { continuation in
            let task = Task {
                do {
                    for try await rows in observation.values(in: pool) { continuation.yield(rows) }
                } catch {
                    // A closed pool ends the observation; the screen keeps its last value.
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    static func pantryItemId(inData data: String?) -> UUID? { uuid(forKey: "pantry_item_id", inData: data) }

    static func taskId(inData data: String?) -> UUID? { uuid(forKey: "task_id", inData: data) }

    static func assetId(inData data: String?) -> UUID? { uuid(forKey: "asset_id", inData: data) }

    private static func uuid(forKey key: String, inData data: String?) -> UUID? {
        guard
            let data, let bytes = data.data(using: .utf8),
            let object = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any],
            let id = object[key] as? String
        else { return nil }
        return UUID(uuidString: id)
    }

    /// Sets `read_at` on every listed notice that is still unread and queues one `{ read_at }` upsert for each, in one
    /// transaction (the web `markRead`). Returns how many were marked; the caller kicks sync when it is above 0.
    @discardableResult
    public func markNoticesRead(householdId: UUID, ids: [UUID], now: Date = Date()) throws -> Int {
        let pool = try requirePool()
        guard handle?.householdId == householdId else { throw HouseholdDatabaseError.notOpen }
        let stamp = Self.text(now)
        return try pool.write { db in
            var marked = 0
            for id in ids {
                let rowId = id.uuidString.lowercased()
                guard
                    let row = try Row.fetchOne(db, sql: "SELECT read_at FROM notification WHERE id = ?", arguments: [rowId]),
                    (row["read_at"] as String?) == nil
                else { continue }
                try Self.update(db, table: "notification", rowId: rowId, values: ["read_at": .string(stamp)])
                try Self.queue(db, table: "notification", op: "upsert", rowId: rowId, data: ["read_at": .string(stamp)], now: now)
                marked += 1
            }
            return marked
        }
    }
}

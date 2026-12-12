import Foundation
import GRDB

/// A live `contractor` row (MAINT-09).
public struct ContractorRow: Sendable, Equatable, Identifiable {
    public var id: UUID
    public var name: String
    public var trade: String?
    public var phone: String?
    public var email: String?
    public var notes: String?

    public init(id: UUID, name: String, trade: String? = nil, phone: String? = nil, email: String? = nil, notes: String? = nil) {
        self.id = id
        self.name = name
        self.trade = trade
        self.phone = phone
        self.email = email
        self.notes = notes
    }
}

extension HouseholdDatabase {
    /// The household's live contractors, by name, re-emitted whenever one changes. Finishes at once when the household is
    /// not open.
    public func observeContractors(householdId: UUID) -> AsyncStream<[ContractorRow]> {
        guard let pool, handle?.householdId == householdId else { return AsyncStream { $0.finish() } }
        let key = householdId.uuidString.lowercased()
        let observation = ValueObservation.tracking { db -> [ContractorRow] in
            try Row.fetchAll(
                db,
                sql: """
                SELECT id, name, trade, phone, email, notes FROM contractor
                WHERE household_id = ? AND deleted_at IS NULL ORDER BY name COLLATE NOCASE, id
                """,
                arguments: [key]
            ).compactMap { row -> ContractorRow? in
                guard let id = (row["id"] as String?).flatMap({ UUID(uuidString: $0) }), let name = row["name"] as String? else { return nil }
                return ContractorRow(
                    id: id, name: name, trade: row["trade"] as String?, phone: row["phone"] as String?,
                    email: row["email"] as String?, notes: row["notes"] as String?
                )
            }
        }
        return AsyncStream { continuation in
            let task = Task {
                do {
                    for try await value in observation.values(in: pool) { continuation.yield(value) }
                } catch {
                    // A closed pool ends the observation; the screen keeps its last value.
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }
}

import Foundation

/// Who is who for the assignee picker and the task screens. The module cannot reach Core's members cache, so the app
/// target hands the names over (like `PantryPeople`). Web twin: `web/src/maintenance/Assignee.ts`.
public struct MaintenancePeople: Sendable, Equatable {
    public struct Person: Sendable, Equatable, Identifiable {
        public var id: UUID
        public var name: String

        public init(id: UUID, name: String) {
            self.id = id
            self.name = name
        }
    }

    /// The signed-in member, shown as "Me".
    public var meId: UUID?
    /// The household's members in the order the picker lists them.
    public var members: [Person]

    public init(meId: UUID? = nil, members: [Person] = []) {
        self.meId = meId
        self.members = members
    }
}

/// The member a task is assigned to, as the screens show it.
public struct Assignee: Sendable, Equatable {
    public var userId: UUID
    public var name: String
    public var initials: String
    public var isMe: Bool

    /// "Me" for the signed-in member, else the name.
    public var label: String { isMe ? "Me" : name }
}

/// One choice in the assignee picker; `id` nil is "Nobody".
public struct AssigneeOption: Equatable, Identifiable, Sendable {
    public var id: UUID?
    public var label: String
}

extension Tasks {
    /// "Anna Kovacs" → "AK"; a single name gives one letter; nothing gives "?". Same as Core's `MembersModel.initials`.
    public static func initials(_ name: String) -> String {
        let words = name.split(whereSeparator: \.isWhitespace)
        guard let first = words.first?.first else { return "?" }
        let last = words.count > 1 ? words.last?.first.map(String.init) ?? "" : ""
        return (String(first) + last).uppercased()
    }

    private static func shownName(_ name: String) -> String {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? "Member" : trimmed
    }

    /// The member a task is assigned to, or nil when it is for everyone. A member this device cannot name is "Member".
    public static func assignee(of assignedTo: UUID?, people: MaintenancePeople) -> Assignee? {
        guard let id = assignedTo else { return nil }
        let named = people.members.first { $0.id == id }.map { shownName($0.name) }
        return Assignee(
            userId: id, name: named ?? "Member", initials: named.map(initials) ?? "?", isMe: id == people.meId
        )
    }

    /// DESIGN E3: who the reminder goes to. An assigned task reminds only that member (MAINT-08-db).
    public static func reminderNote(_ assignee: Assignee?) -> String {
        guard let assignee else { return "The reminder goes to everyone in the household." }
        return "The reminder goes only to \(assignee.isMe ? "you" : assignee.name)."
    }

    /// The picker's choices: Nobody, Me, then the other members. The task's current assignee stays a choice even when
    /// the cache cannot name them, so saving never clears it by accident.
    public static func assigneeOptions(people: MaintenancePeople, current: UUID?) -> [AssigneeOption] {
        var options = [AssigneeOption(id: nil, label: "Nobody")]
        if let me = people.meId { options.append(AssigneeOption(id: me, label: "Me")) }
        for person in people.members where person.id != people.meId {
            options.append(AssigneeOption(id: person.id, label: shownName(person.name)))
        }
        if let current, !options.contains(where: { $0.id == current }) {
            options.append(AssigneeOption(id: current, label: "Member"))
        }
        return options
    }
}

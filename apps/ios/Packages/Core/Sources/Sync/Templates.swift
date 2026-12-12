import Foundation

/// One item of a checklist template (MAINT-12). Becomes one task when the template is applied.
public struct ChecklistTemplateItemRow: Sendable, Equatable, Identifiable, Decodable {
    public var id: UUID
    public var title: String
    /// The task's recurrence, as the server stores it; shown as is in the preview.
    public var rrule: String?

    public init(id: UUID, title: String, rrule: String? = nil) {
        self.id = id
        self.title = title
        self.rrule = rrule
    }
}

/// A `checklist_template` row with its live items (MAINT-12). `householdId` is nil for a global template. Templates are
/// not in the sync allow-list, so they are read online (`ApiService.fetchTemplates`) and never reach the local database.
public struct ChecklistTemplateRow: Sendable, Equatable, Identifiable, Decodable {
    public var id: UUID
    public var householdId: UUID?
    public var name: String
    public var season: String?
    public var items: [ChecklistTemplateItemRow]

    public var isGlobal: Bool { householdId == nil }

    public init(id: UUID, householdId: UUID? = nil, name: String, season: String? = nil, items: [ChecklistTemplateItemRow] = []) {
        self.id = id
        self.householdId = householdId
        self.name = name
        self.season = season
        self.items = items
    }

    enum CodingKeys: String, CodingKey {
        case id, name, season
        case householdId = "household_id"
        case items = "checklist_template_item"
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(UUID.self, forKey: .id)
        householdId = try container.decodeIfPresent(UUID.self, forKey: .householdId)
        name = try container.decode(String.self, forKey: .name)
        season = try container.decodeIfPresent(String.self, forKey: .season)
        items = try container.decodeIfPresent([ChecklistTemplateItemRow].self, forKey: .items) ?? []
    }
}

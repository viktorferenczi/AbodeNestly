import Sync

/// SHOP-16 rules, shared by the row badge and the check-off prompt. They read only the local row, so they work offline.
/// Web twin: `web/src/shopping/PantryBadge.ts`.
enum PantryBadge {
    static let text = "from pantry"

    /// AC1/AC4: the badge of a pantry-sourced item, only while the pantry module is on.
    static func badge(for item: ListItemRecord, pantryOn: Bool) -> String? {
        pantryOn && item.source == "pantry" ? text : nil
    }

    /// AC2/AC4: checking off such an item asks "Restock pantry?".
    static func offersRestock(_ item: ListItemRecord, pantryOn: Bool) -> Bool {
        badge(for: item, pantryOn: pantryOn) != nil
    }
}

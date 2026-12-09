import XCTest

/// E2E-SHOP-3, the re-sort part (TESTING §8, SHOP-06-ios) against the real API: a store with learned positions for
/// Eggs and Milk; the list for that store shows Eggs above Milk although Milk was added first. Local only (CI skips UI
/// tests). Needs `supabase start`, `pnpm --filter @abodenestly/api dev` on :3000 and
/// `TEST_RUNNER_SUPABASE_SERVICE_ROLE_KEY`.
@MainActor
final class AisleOrderUITests: XCTestCase {
    private var serviceRoleKey = ""
    private var user: E2E.TestUser?
    private let householdId = UUID().uuidString.lowercased()
    private let listId = UUID().uuidString.lowercased()
    private let storeId = UUID().uuidString.lowercased()

    override func setUp() async throws {
        continueAfterFailure = false
        serviceRoleKey = try E2E.serviceRoleKey()
        user = try await E2E.createUser(key: serviceRoleKey)
    }

    override func tearDown() async throws {
        guard let user else { return }
        _ = try? await URLSession.shared.data(
            for: E2E.adminRequest(key: serviceRoleKey, path: "rest/v1/household?id=eq.\(householdId)", method: "DELETE")
        )
        await E2E.deleteUser(key: serviceRoleKey, id: user.id)
    }

    private func insert(_ table: String, _ row: [String: Any]) async throws {
        var request = E2E.adminRequest(key: serviceRoleKey, path: "rest/v1/\(table)", method: "POST")
        request.httpBody = try JSONSerialization.data(withJSONObject: row)
        let (_, response) = try await URLSession.shared.data(for: request)
        XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 201, "insert into \(table)")
    }

    func testSHOP06_listFollowsLearnedOrder() async throws {
        let user = try XCTUnwrap(user)
        try await insert("household", ["id": householdId, "name": "Aisle Home", "created_by": user.id])
        try await insert("member", ["household_id": householdId, "user_id": user.id, "role": "owner"])
        try await insert("store", ["id": storeId, "household_id": householdId, "name": "Test Market"])
        try await insert("shopping_list", ["id": listId, "household_id": householdId, "name": "Groceries", "store_id": storeId])
        try await insert("list_item", [
            "household_id": householdId, "list_id": listId, "name": "Milk", "created_at": "2026-11-01T10:00:00Z",
        ])
        try await insert("list_item", [
            "household_id": householdId, "list_id": listId, "name": "Eggs", "created_at": "2026-11-01T10:01:00Z",
        ])
        try await insert("store_item_order", ["household_id": householdId, "store_id": storeId, "name_key": "eggs", "mean_position": 0, "samples": 5])
        try await insert("store_item_order", ["household_id": householdId, "store_id": storeId, "name_key": "milk", "mean_position": 1, "samples": 5])

        let app = XCUIApplication()
        try await E2E.signIn(app, as: user)
        XCTAssertTrue(app.staticTexts["tab.shopping.content"].waitForExistence(timeout: 20), app.debugDescription)
        app.staticTexts["Groceries"].tap()
        let eggs = app.staticTexts["Eggs"], milk = app.staticTexts["Milk"]
        XCTAssertTrue(eggs.waitForExistence(timeout: 20), app.debugDescription)
        XCTAssertTrue(milk.waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertLessThan(eggs.frame.minY, milk.frame.minY, "Eggs sits before Milk in the store's order")
    }
}

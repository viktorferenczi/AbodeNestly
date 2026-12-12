import XCTest

/// E2E-PANT-2, the gate (TESTING §8, X2-ios) against the real API: with the pantry module off, checking off a pantry-sourced
/// line asks nothing and writes no pantry movement.
/// Local only (CI skips UI tests). Needs `supabase start`, `pnpm --filter @abodenestly/api dev` on :3000 and
/// `TEST_RUNNER_SUPABASE_SERVICE_ROLE_KEY`.
@MainActor
final class RestockGateUITests: XCTestCase {
    private var serviceRoleKey = ""
    private var user: E2E.TestUser?
    private let householdId = UUID().uuidString.lowercased()
    private let listId = UUID().uuidString.lowercased()
    private let pantryId = UUID().uuidString.lowercased()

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

    func testX2_pantryOff_noRestockPrompt() async throws {
        let user = try XCTUnwrap(user)
        try await insert("household", ["id": householdId, "name": "Gate Home", "created_by": user.id, "module_pantry": false])
        try await insert("member", ["household_id": householdId, "user_id": user.id, "role": "owner"])
        try await insert("shopping_list", ["id": listId, "household_id": householdId, "name": "Groceries"])
        try await insert("pantry_item", ["id": pantryId, "household_id": householdId, "name": "Eggs"])
        try await insert("list_item", [
            "household_id": householdId, "list_id": listId, "name": "Eggs", "quantity": 2, "source": "pantry", "pantry_item_id": pantryId,
        ])

        let app = XCUIApplication()
        try await E2E.signIn(app, as: user)
        XCTAssertTrue(app.staticTexts["tab.shopping.content"].waitForExistence(timeout: 20), app.debugDescription)
        app.staticTexts["Groceries"].tap()
        XCTAssertTrue(app.staticTexts["Eggs"].waitForExistence(timeout: 20), app.debugDescription)
        app.buttons["list.row.Eggs.check"].tap()
        XCTAssertFalse(app.staticTexts["Restock pantry?"].waitForExistence(timeout: 3), app.debugDescription)
        XCTAssertFalse(app.staticTexts["list.row.Eggs.pantry"].exists)
    }
}

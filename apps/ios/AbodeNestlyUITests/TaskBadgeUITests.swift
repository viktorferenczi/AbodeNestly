import XCTest

/// E2E-MAINT-2, the badge part (TESTING §8, SHOP-17-ios) against the real API: a list with a line sent from the task
/// Boiler service and a manual line; the maintenance row shows "for: Boiler service" and the manual row has no badge.
/// Local only (CI skips UI tests). Needs `supabase start`, `pnpm --filter @abodenestly/api dev` on :3000 and
/// `TEST_RUNNER_SUPABASE_SERVICE_ROLE_KEY`.
@MainActor
final class TaskBadgeUITests: XCTestCase {
    private var serviceRoleKey = ""
    private var user: E2E.TestUser?
    private let householdId = UUID().uuidString.lowercased()
    private let listId = UUID().uuidString.lowercased()
    private let taskId = UUID().uuidString.lowercased()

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

    func testSHOP17_taskBadgeOnMaintenanceRow() async throws {
        let user = try XCTUnwrap(user)
        try await insert("household", ["id": householdId, "name": "Badge Home", "created_by": user.id, "module_maintenance": true])
        try await insert("member", ["household_id": householdId, "user_id": user.id, "role": "owner"])
        try await insert("maint_task", ["id": taskId, "household_id": householdId, "title": "Boiler service"])
        try await insert("shopping_list", ["id": listId, "household_id": householdId, "name": "Groceries"])
        try await insert("list_item", [
            "household_id": householdId, "list_id": listId, "name": "Filter", "source": "maintenance", "maint_task_id": taskId,
        ])
        try await insert("list_item", ["household_id": householdId, "list_id": listId, "name": "Bread", "source": "manual"])

        let app = XCUIApplication()
        try await E2E.signIn(app, as: user)
        XCTAssertTrue(app.staticTexts["tab.shopping.content"].waitForExistence(timeout: 20), app.debugDescription)
        app.staticTexts["Groceries"].tap()
        XCTAssertTrue(app.staticTexts["for: Boiler service"].waitForExistence(timeout: 20), app.debugDescription)
        XCTAssertTrue(app.staticTexts["Bread"].exists)
        XCTAssertFalse(app.staticTexts["list.row.Bread.task"].exists)
    }
}

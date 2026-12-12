import Foundation
import Observation

/// Whether the system lets this app show notifications (PANT-16).
public enum PushAuthorization: Sendable, Equatable {
    case notDetermined, denied, authorized
}

/// The seam over `UNUserNotificationCenter` and `UIApplication`, so tests pass a fake (TESTING §2). The app target supplies
/// the real one.
public protocol PushPlatform: Sendable {
    func authorization() async -> PushAuthorization
    /// Shows the system prompt once; answers the status after the person's choice.
    func requestAuthorization() async -> PushAuthorization
    /// Asks iOS for a device token; it arrives in the app delegate and goes to `PushRegistrar.didRegister`.
    @MainActor func registerForRemoteNotifications()
}

/// PANT-16 AC1: with permission granted, the app asks iOS for a token when it starts and sends it to `POST /devices`.
/// Twins: web `registerPush`, Android `PushRegistrar`.
public actor PushRegistrar {
    private let api: any ApiService
    private let platform: any PushPlatform

    public init(api: any ApiService, platform: any PushPlatform) {
        self.api = api
        self.platform = platform
    }

    /// At start (signed in): when the person already allowed notifications, asks iOS for the token.
    public func start() async {
        guard await platform.authorization() == .authorized else { return }
        await register()
    }

    /// "Turn on notifications": asks once while undecided, then registers when it was allowed.
    @discardableResult
    public func enable() async -> PushAuthorization {
        var status = await platform.authorization()
        if status == .notDetermined { status = await platform.requestAuthorization() }
        if status == .authorized { await register() }
        return status
    }

    public func status() async -> PushAuthorization { await platform.authorization() }

    /// The delegate got a token: the lowercase hex of its bytes, as APNs expects it in the device URL.
    @discardableResult
    public func didRegister(deviceToken: Data) async -> Bool {
        let token = deviceToken.map { String(format: "%02x", $0) }.joined()
        if case .success = await api.registerDevice(platform: "ios", token: token) { return true }
        return false
    }

    private func register() async {
        let platform = platform
        await MainActor.run { platform.registerForRemoteNotifications() }
    }
}

/// Where a tapped notice sends the app (PANT-16 AC2). The push delegate and the inbox write it; the root view reads it,
/// switches to the Pantry tab and the pantry screen opens the item.
@Observable
@MainActor
public final class PushRouter {
    /// The pantry item to open; the screen that handles it clears it with `consumePantryItem`.
    public private(set) var pantryItem: UUID?

    public init() {}

    public func openPantryItem(_ id: UUID) { pantryItem = id }

    public func consumePantryItem() -> UUID? {
        defer { pantryItem = nil }
        return pantryItem
    }

    /// The maintenance task to open (MAINT-08 AC1); the Maintenance tab clears it with `consumeTask`.
    public private(set) var task: UUID?

    public func openTask(_ id: UUID) { task = id }

    public func consumeTask() -> UUID? {
        defer { task = nil }
        return task
    }

    /// The asset to open from a warranty notice (MAINT-11 AC1); the Maintenance tab clears it with `consumeAsset`.
    public private(set) var asset: UUID?

    public func openAsset(_ id: UUID) { asset = id }

    public func consumeAsset() -> UUID? {
        defer { asset = nil }
        return asset
    }

    /// What a delivered warranty push names: the `asset_id` and `type` keys of its payload (`api/_lib/push/types.ts`).
    public nonisolated static func asset(inPayload userInfo: [AnyHashable: Any]) -> UUID? {
        guard userInfo["type"] as? String == "warranty", let id = userInfo["asset_id"] as? String else { return nil }
        return UUID(uuidString: id)
    }

    /// What a delivered task-due push names: the `task_id` and `type` keys of its payload (`api/_lib/push/types.ts`).
    public nonisolated static func task(inPayload userInfo: [AnyHashable: Any]) -> UUID? {
        guard userInfo["type"] as? String == "task_due", let id = userInfo["task_id"] as? String else { return nil }
        return UUID(uuidString: id)
    }

    /// What a delivered eat-soon push names: the `pantry_item_id` and `type` keys of its payload (`api/_lib/push/apns.ts`).
    public nonisolated static func pantryItem(inPayload userInfo: [AnyHashable: Any]) -> UUID? {
        guard userInfo["type"] as? String == "eat_soon", let id = userInfo["pantry_item_id"] as? String else { return nil }
        return UUID(uuidString: id)
    }
}

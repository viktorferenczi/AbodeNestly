import Core
import Foundation
import UIKit
import UserNotifications

/// The real `PushPlatform` (PANT-16): the system notification prompt and the APNs registration call.
struct SystemPushPlatform: PushPlatform {
    func authorization() async -> PushAuthorization {
        switch await UNUserNotificationCenter.current().notificationSettings().authorizationStatus {
        case .notDetermined: .notDetermined
        case .denied: .denied
        // Provisional and ephemeral deliver quietly, which is still allowed.
        default: .authorized
        }
    }

    func requestAuthorization() async -> PushAuthorization {
        _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])
        return await authorization()
    }

    @MainActor
    func registerForRemoteNotifications() {
        UIApplication.shared.registerForRemoteNotifications()
    }
}

/// Receives the APNs token and a tapped notification (PANT-16). A tap on an eat-soon push opens the pantry item it names.
final class PushAppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        Task { @MainActor in
            await AppEnvironment.shared.push.didRegister(deviceToken: deviceToken)
        }
    }

    // A foreground push is shown too: the person asked for the reminder.
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter, willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .sound]
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        let userInfo = response.notification.request.content.userInfo
        if let item = PushRouter.pantryItem(inPayload: userInfo) {
            await MainActor.run { AppEnvironment.shared.pushRouter.openPantryItem(item) }
        } else if let task = PushRouter.task(inPayload: userInfo) {
            await MainActor.run { AppEnvironment.shared.pushRouter.openTask(task) }
        } else if let asset = PushRouter.asset(inPayload: userInfo) {
            await MainActor.run { AppEnvironment.shared.pushRouter.openAsset(asset) }
        }
    }
}

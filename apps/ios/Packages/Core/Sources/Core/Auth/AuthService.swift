import Contract
import Foundation

/// The slice of a session the app reads. Keeps Supabase types out of views, models and tests.
public struct AuthSession: Sendable, Equatable {
    public let userId: UUID
    public let email: String?

    public init(userId: UUID, email: String?) {
        self.userId = userId
        self.email = email
    }
}

public enum AuthError: Error, Sendable, Equatable {
    case invalidEmail
    case rateLimited
    case network
    /// A 5xx or timeout from the server: the request may succeed later, so queued work stays queued.
    case server
    /// The person dismissed the Apple sheet or the Google web view. Not shown as an error.
    case cancelled
    case unknown
}

/// The calls this app makes to auth and profile storage; mirrors web `AuthClient`.
/// Named `AuthService` so it never clashes with supabase-swift's `AuthClient`.
public protocol AuthService: Sendable {
    /// The stored session, even if its access token has expired (an existing session stays usable offline).
    func currentSession() async -> AuthSession?
    func sessionChanges() -> AsyncStream<AuthSession?>
    func sendMagicLink(email: String, redirectTo: URL) async throws(AuthError)
    func signInWithApple(idToken: String, nonce: String) async throws(AuthError)
    func signInWithGoogle(redirectTo: URL) async throws(AuthError)
    /// Completes a magic-link sign-in from the app's custom-scheme callback URL.
    func handle(url: URL) async
    func signOut() async
    /// The JWT for API calls. `refresh: true` forces a token refresh (after a 401); `nil` when there is no session.
    func accessToken(refresh: Bool) async -> String?
    /// `.success(nil)`: the server trigger has not created the row yet.
    func fetchProfile(userId: UUID) async -> Result<Profile?, AuthError>
    func fetchMemberships(userId: UUID) async -> Result<[Membership], AuthError>
    /// Updates the user's own profile row. Zero matched rows is a failure (`.unknown`), so a queued edit is never dropped silently.
    func updateProfile(userId: UUID, edit: ProfileEdit) async -> Result<Void, AuthError>
    /// Uploads JPEG bytes to `households/<path>` (`profiles/<uid>/<uuid>.jpg`).
    func uploadAvatar(path: String, data: Data) async -> Result<Void, AuthError>
    /// A one-hour signed URL for a Storage avatar path; `nil` when it cannot be signed (offline, missing object).
    func avatarURL(path: String) async -> URL?
    /// CORE-11: a one-hour signed read URL for an attachment in the same bucket; `nil` when it cannot be signed.
    func attachmentURL(path: String) async -> URL?
    /// PANT-10: soft-deletes an attachment (a direct write: `attachment` is pull-only in sync). Zero matched rows is a failure.
    func deleteAttachment(id: UUID, deletedAt: Date) async -> Result<Void, AuthError>
    /// PANT-13: stores one unit conversion (a direct write: `unit_conversion` has no `id`, so `/sync` cannot carry it).
    /// An existing pair gets the new factor.
    func upsertUnitConversion(householdId: UUID, fromUnit: String, toUnit: String, factor: Double) async -> Result<Void, AuthError>
    /// SHOP-06: sets one item's learned aisle position in a store (a direct write: `store_item_order` has no `id`, so `/sync`
    /// cannot carry it). An existing item gets the new position.
    func upsertStoreItemOrder(householdId: UUID, storeId: UUID, nameKey: String, meanPosition: Double, samples: Int) async -> Result<Void, AuthError>
    /// SHOP-06: forgets everything learned for a store.
    func deleteStoreItemOrders(storeId: UUID) async -> Result<Void, AuthError>
}


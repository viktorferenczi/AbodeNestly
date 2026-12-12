import Contract
import Foundation
import Sync

/// Why an API call failed, as the Welcome screen needs to tell the person (mirrors web `ApiFailure`).
public enum ApiFailure: Error, Sendable, Equatable {
    case validation
    /// Accept-invite only: the code is wrong, used up or expired.
    case invalidCode
    case network
    case unknown
    /// Remove/leave: the caller is the only owner left (409 `last_owner`).
    case lastOwner
    case forbidden
    case notFound
    /// Attachment sign only: the entity's module is off (403 `module_disabled`).
    case moduleDisabled
}

/// `POST /attachments/sign` response: the attachment row exists; the bytes go to `uploadURL` (CORE-11).
public struct SignedUpload: Sendable, Equatable {
    public var attachmentId: UUID
    public var uploadURL: URL
    public var storagePath: String

    public init(attachmentId: UUID, uploadURL: URL, storagePath: String) {
        self.attachmentId = attachmentId
        self.uploadURL = uploadURL
        self.storagePath = storagePath
    }
}

/// The `profile` columns the Members screen shows; like web's `Pick<Profile, …>`. The read selects only these,
/// so the generated `Profile` (which also needs `created_at` / `updated_at`) cannot decode it.
public struct MemberProfile: Sendable, Codable, Hashable {
    public var id: UUID
    public var displayName: String
    public var avatarPath: String?

    public init(id: UUID, displayName: String, avatarPath: String? = nil) {
        self.id = id
        self.displayName = displayName
        self.avatarPath = avatarPath
    }

    enum CodingKeys: String, CodingKey {
        case id
        case displayName = "display_name"
        case avatarPath = "avatar_path"
    }
}

/// An active member with the profile shown beside them (`nil` when RLS hides it).
public struct MemberRow: Sendable, Codable, Hashable, Identifiable {
    public var member: Member
    public var profile: MemberProfile?
    public var id: UUID { member.userId }

    public init(member: Member, profile: MemberProfile?) {
        self.member = member
        self.profile = profile
    }
}

/// The viewer's household and role in it. Decodes a PostgREST `member` row (`role`, embedded `household`) and
/// doubles as the offline snapshot shape.
public struct HouseholdWithRole: Sendable, Codable, Equatable {
    public var household: Household
    public var role: Member.Role

    public init(household: Household, role: Member.Role) {
        self.household = household
        self.role = role
    }
}

/// The API calls the app makes; mirrors web `ApiClient`. Tests use `FakeApiService`.
public protocol ApiService: Sendable {
    /// `POST /households` (201). The server seeds the Groceries list and Fridge/Freezer/Pantry locations.
    func createHousehold(name: String) async -> Result<Household, ApiFailure>
    /// `POST /invites/{code}/accept` (CORE-03). Success carries the joined household's id.
    func acceptInvite(code: String) async -> Result<UUID, ApiFailure>
    /// `POST /households/{id}/invites` with `{}` (201): the DB defaults apply (member, 7 days, 10 uses).
    func createInvite(householdId: UUID) async -> Result<Invite, ApiFailure>
    /// Newest usable invite (not retired, not expired, uses left) or `nil`. Read under RLS, no API route.
    func fetchLiveInvite(householdId: UUID) async -> Result<Invite?, ApiFailure>
    /// Sets `deleted_at`; the only change a client may make to an invite (SPEC §14).
    func retireInvite(id: UUID) async -> Result<Void, ApiFailure>
    /// Active members of the household with their profiles. Read under RLS, no API route.
    func fetchMembers(householdId: UUID) async -> Result<[MemberRow], ApiFailure>
    /// `DELETE /households/{id}/members/{user_id}`: remove someone, or leave when `userId` is the caller.
    func removeMember(householdId: UUID, userId: UUID) async -> Result<Void, ApiFailure>
    /// Promotes a member to owner: a direct `member.role` update under RLS (SPEC §7, network-only core settings).
    func makeOwner(householdId: UUID, userId: UUID) async -> Result<Void, ApiFailure>
    /// The viewer's active membership with its (not deleted) household, or `nil` when there is none. Read under RLS.
    func fetchHousehold(householdId: UUID, userId: UUID) async -> Result<HouseholdWithRole?, ApiFailure>
    /// Every household the viewer is an active member of, with their role in each. Same read as `fetchHousehold`
    /// without the household filter (CORE-07).
    func fetchMyHouseholds(userId: UUID) async -> Result<[HouseholdWithRole], ApiFailure>
    /// `PATCH /households/{id}/modules` (owner only). Pass only the flags to change. 403 → `.forbidden`, 400 → `.validation`.
    func updateModules(householdId: UUID, shopping: Bool?, pantry: Bool?, maintenance: Bool?) async -> Result<Household, ApiFailure>
    /// Name and/or currency: a direct `household` update under RLS (SPEC §7); a non-owner gets `.forbidden`.
    func updateHousehold(householdId: UUID, name: String?, currency: String?) async -> Result<Household, ApiFailure>
    /// `POST /attachments/sign` (CORE-11): creates the attachment row and returns where to PUT the bytes.
    /// 403 `module_disabled` → `.moduleDisabled`, other 403 → `.forbidden`, 400 → `.validation`.
    func signAttachment(
        householdId: UUID, entity: String, entityId: UUID, filename: String, mime: String, size: Int
    ) async -> Result<SignedUpload, ApiFailure>
    /// PUTs the bytes to a signed `uploadURL` (no bearer: the URL carries the token). `.network` when it cannot be reached.
    func upload(to url: URL, data: Data, mime: String) async -> Result<Void, ApiFailure>
    /// `GET /products/{barcode}` (SHOP-10). 404 and 400 → `.notFound`; no network or 502 → `.offline`; any other
    /// failure → `.failed` (mirrors web `toProductFailure`).
    func product(barcode: String) async -> ProductLookupResult
    /// `POST /lists/{id}/share` (SHOP-13): creates or rotates the read-only link and returns the URL the API gives, which is
    /// its own JSON route (`ShareLinkResponse.url`; that schema is not in the generated Swift models, so the string is
    /// returned as is). 403 → `.forbidden`, 404 → `.notFound`, 400 → `.validation`, `module_disabled` → `.moduleDisabled`.
    func shareList(listId: UUID) async -> Result<String, ApiFailure>
    /// `DELETE /lists/{id}/share` (204): the current link stops working. Same failure mapping as `shareList`.
    func stopSharing(listId: UUID) async -> Result<Void, ApiFailure>
    /// `POST /devices` (PANT-16): stores this install's push token for the signed-in user (204). `platform` is `ios`.
    func registerDevice(platform: String, token: String) async -> Result<Void, ApiFailure>
    /// The checklist templates the household can use: global ones and its own, each with its live items, by name. A read
    /// under RLS (`checklist_template` is not in `/sync`), so it needs a network (MAINT-12).
    func fetchTemplates(householdId: UUID) async -> Result<[ChecklistTemplateRow], ApiFailure>
    /// `POST /templates/{id}/apply` (MAINT-12): creates one task per item and returns how many. `houseId` puts them on a
    /// house; with none the household gets them. 404 → `.notFound`, 400 → `.validation`, 403 `module_disabled` → `.moduleDisabled`.
    func applyTemplate(id: UUID, houseId: UUID?, householdId: UUID) async -> Result<Int, ApiFailure>
}

import Contract
import Foundation
import os
import Shared
import Testing
@testable import Core
@testable import Maintenance
@testable import Sync

let checklistSpringId = UUID()
let checklistOwnId = UUID()

func globalChecklist(_ id: UUID = checklistSpringId, name: String = "Spring", season: String? = "spring", items: [String] = ["Clean gutters", "Service boiler"]) -> ChecklistTemplateRow {
    ChecklistTemplateRow(id: id, householdId: nil, name: name, season: season, items: items.map { ChecklistTemplateItemRow(id: UUID(), title: $0) })
}

func householdChecklist(_ household: UUID, name: String = "Our autumn", items: [String] = ["Bleed radiators"]) -> ChecklistTemplateRow {
    ChecklistTemplateRow(id: checklistOwnId, householdId: household, name: name, season: "autumn", items: items.map { ChecklistTemplateItemRow(id: UUID(), title: $0) })
}

@MainActor
final class ChecklistsHarness {
    let household = UUID()
    let db: HouseholdDatabase
    let api = FakeApiService()
    let model: ChecklistsModel
    private let kicks = KickCounter()
    private var follower: Task<Void, Never>?

    init(seed: (HouseholdDatabase, UUID) async throws -> Void = { _, _ in }) async throws {
        let db = try await openSyncDatabase(household)
        self.db = db
        try await seed(db, household)
        let api = api
        let kicks = kicks
        model = ChecklistsModel(
            householdId: household, database: db,
            fetchTemplates: { await api.fetchTemplates(householdId: $0).mapError(checklistsFailure) },
            applyTemplate: { await api.applyTemplate(id: $0, houseId: $1, householdId: $2).mapError(checklistsFailure) },
            kick: { await kicks.add() }
        )
        let model = model
        follower = Task { await model.followHouses() }
    }

    var kickCount: Int { get async { await kicks.count } }

    func settle(until condition: @MainActor () -> Bool) async {
        for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    deinit { follower?.cancel() }
}

func checklistsFailure(_ failure: ApiFailure) -> ChecklistsFailure {
    switch failure {
    case .network: .offline
    case .notFound: .notFound
    case .moduleDisabled: .moduleDisabled
    default: .other
    }
}

@Suite("MAINT-12 checklist logic")
struct ChecklistsLogicTests {
    @Test("MAINT-12: AC4 offline, a global template cannot be previewed and nothing can be applied")
    func offline() {
        let global = globalChecklist()
        let own = householdChecklist(UUID())
        #expect(Checklists.canPreview(global, isOnline: true))
        #expect(!Checklists.canPreview(global, isOnline: false))
        #expect(Checklists.canPreview(own, isOnline: false))
        #expect(Checklists.canApply(isOnline: true, applying: false))
        #expect(!Checklists.canApply(isOnline: false, applying: false))
        #expect(!Checklists.canApply(isOnline: true, applying: true))
    }

    @Test("MAINT-12: the state is global-only until the household has a template of its own")
    func state() {
        #expect(Checklists.state([globalChecklist()]) == .globalOnly)
        #expect(Checklists.state([]) == .globalOnly)
        #expect(Checklists.state([globalChecklist(), householdChecklist(UUID())]) == .withCustom)
        #expect(Checklists.global([globalChecklist(), householdChecklist(UUID())]).count == 1)
        #expect(Checklists.household([globalChecklist(), householdChecklist(UUID())]).count == 1)
    }

    @Test("MAINT-12: the toast counts the tasks and the season gets a capital")
    func words() {
        #expect(Checklists.toast(created: 1) == "Added 1 task")
        #expect(Checklists.toast(created: 3) == "Added 3 tasks")
        #expect(Checklists.seasonLabel("spring") == "Spring")
        #expect(Checklists.seasonLabel(nil) == nil)
        #expect(Checklists.seasonLabel(" ") == nil)
    }

    @Test("MAINT-12: the target is the chosen house, else the first, else none")
    func target() {
        let a = HouseRow(id: UUID(), name: "A")
        let b = HouseRow(id: UUID(), name: "B")
        #expect(Checklists.target(selected: b.id, houses: [a, b]) == b.id)
        #expect(Checklists.target(selected: UUID(), houses: [a, b]) == a.id)
        #expect(Checklists.target(selected: nil, houses: [a, b]) == a.id)
        #expect(Checklists.target(selected: nil, houses: []) == nil)
    }
}

@MainActor
@Suite("MAINT-12 checklists model", .serialized)
struct ChecklistsModelTests {
    @Test("MAINT-12: load keeps the templates, with their items, in memory")
    func load() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist(), householdChecklist(h.household)]))
        await h.model.load()
        #expect(h.model.loaded)
        #expect(h.model.templates.count == 2)
        #expect(h.model.template(id: checklistSpringId)?.items.map(\.title) == ["Clean gutters", "Service boiler"])
        #expect(h.api.calls == [.fetchTemplates(householdId: h.household)])
    }

    @Test("MAINT-12: a failed read with nothing cached is a failed load; a later failure keeps the cache")
    func loadFailure() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.failure(.network))
        await h.model.load()
        #expect(h.model.loaded)
        #expect(h.model.loadFailed)
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        #expect(!h.model.loadFailed)
        h.api.setTemplatesResult(.failure(.network))
        await h.model.load()
        #expect(!h.model.loadFailed)
        #expect(h.model.templates.count == 1)
    }

    @Test("MAINT-12: AC3 apply sends the template and the house, says how many tasks and kicks sync once")
    func apply() async throws {
        let houseId = UUID()
        let h = try await ChecklistsHarness(seed: { db, _ in try await db.upsert(table: "house", row: houseRow(houseId, name: "Home")) })
        await h.settle { h.model.houses.count == 1 }
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        h.api.setApplyTemplateResult(.success(2))
        let template = try #require(h.model.template(id: checklistSpringId))
        #expect(await h.model.apply(template))
        #expect(h.api.calls.last == .applyTemplate(id: checklistSpringId, houseId: houseId, householdId: h.household))
        #expect(h.model.toast == "Added 2 tasks")
        #expect(h.model.failure == nil)
        #expect(h.model.applying == nil)
        #expect(await h.kickCount == 1)
        h.model.dismissToast()
        #expect(h.model.toast == nil)
    }

    @Test("MAINT-12: with no house the household gets the tasks")
    func applyWithoutHouse() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        h.api.setApplyTemplateResult(.success(2))
        let template = try #require(h.model.template(id: checklistSpringId))
        #expect(await h.model.apply(template))
        #expect(h.api.calls.last == .applyTemplate(id: checklistSpringId, houseId: nil, householdId: h.household))
    }

    @Test("MAINT-12: a failed apply says why, shows no toast and does not kick sync")
    func applyFails() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        h.api.setApplyTemplateResult(.failure(.network))
        let template = try #require(h.model.template(id: checklistSpringId))
        #expect(await h.model.apply(template) == false)
        #expect(h.model.failure == .offline)
        #expect(h.model.toast == nil)
        #expect(await h.kickCount == 0)
        h.api.setApplyTemplateResult(.failure(.moduleDisabled))
        _ = await h.model.apply(template)
        #expect(h.model.failure == .moduleDisabled)
    }

    @Test("MAINT-12: a second tap while an apply runs does nothing")
    func applyOnce() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        h.api.setApplyTemplateResult(.success(2))
        h.api.hold()
        let template = try #require(h.model.template(id: checklistSpringId))
        let first = Task { await h.model.apply(template) }
        await h.settle { h.model.applying == checklistSpringId }
        #expect(h.model.applying == checklistSpringId)
        #expect(await h.model.apply(template) == false)
        h.api.release()
        #expect(await first.value)
        #expect(h.api.calls.filter { if case .applyTemplate = $0 { true } else { false } }.count == 1)
    }
}

@Suite("MAINT-12 http api service", .serialized)
struct ChecklistsHttpTests {
    private let config = AppConfig(
        apiBaseURL: URL(string: "http://api.test")!, supabaseURL: URL(string: "http://supabase.test")!,
        supabaseAnonKey: "anon", authURLScheme: "abodenestly-dev",
        webBaseURL: URL(string: "http://localhost:5173")!
    )

    private func makeService() -> HttpApiService {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [SettingsStubURLProtocol.self]
        return HttpApiService(config: config, auth: FakeAuthService(), urlSession: URLSession(configuration: configuration))
    }

    @Test("MAINT-12: fetchTemplates reads global and household rows with their items")
    func fetch() async throws {
        let household = UUID()
        let mine = UUID()
        let seen = OSAllocatedUnfairLock<URLRequest?>(initialState: nil)
        SettingsStubURLProtocol.handler.withLock {
            $0 = { request in
                seen.withLock { $0 = request }
                let json = """
                [{"id":"\(checklistSpringId)","household_id":null,"name":"Spring","season":"spring",
                  "checklist_template_item":[{"id":"\(UUID())","title":"Clean gutters","rrule":null},{"id":"\(UUID())","title":"Service boiler","rrule":"FREQ=YEARLY"}]},
                 {"id":"\(mine)","household_id":"\(household)","name":"Ours","season":null,"checklist_template_item":[]}]
                """
                return (200, Data(json.utf8))
            }
        }
        let rows = try await makeService().fetchTemplates(householdId: household).get()
        #expect(rows.map(\.name) == ["Spring", "Ours"])
        #expect(rows[0].isGlobal)
        #expect(!rows[1].isGlobal)
        #expect(rows[0].items.map(\.title) == ["Clean gutters", "Service boiler"])
        #expect(rows[0].items[1].rrule == "FREQ=YEARLY")
        let request = try #require(seen.withLock { $0 })
        #expect(request.httpMethod == "GET")
        #expect(request.url?.path == "/rest/v1/checklist_template")
        let query = request.url?.query ?? ""
        #expect(query.contains("household_id.is.null"))
        #expect(query.contains("household_id.eq.\(household.uuidString.lowercased())"))
    }

    @Test("MAINT-12: applyTemplate POSTs the house and household and counts the tasks")
    func apply() async throws {
        let house = UUID()
        let household = UUID()
        let seen = OSAllocatedUnfairLock<URLRequest?>(initialState: nil)
        SettingsStubURLProtocol.handler.withLock {
            $0 = { request in
                seen.withLock { $0 = request }
                return (200, Data(#"[{"id":"a"},{"id":"b"}]"#.utf8))
            }
        }
        let created = try await makeService().applyTemplate(id: checklistSpringId, houseId: house, householdId: household).get()
        #expect(created == 2)
        let request = try #require(seen.withLock { $0 })
        #expect(request.httpMethod == "POST")
        #expect(request.url?.path == "/templates/\(checklistSpringId.uuidString.lowercased())/apply")
        let body = try #require(request.httpBody ?? request.httpBodyStream.map { Data(reading: $0) })
        let fields = try #require(try JSONSerialization.jsonObject(with: body) as? [String: String])
        #expect(fields == ["house_id": house.uuidString.lowercased(), "household_id": household.uuidString.lowercased()])
    }

    @Test("MAINT-12: apply failures map 404, 400 and module_disabled")
    func applyFailures() {
        #expect(HttpApiService.applyFailure(status: 404, code: "not_found") == .notFound)
        #expect(HttpApiService.applyFailure(status: 400, code: "validation") == .validation)
        #expect(HttpApiService.applyFailure(status: 403, code: "module_disabled") == .moduleDisabled)
        #expect(HttpApiService.applyFailure(status: 500, code: nil) == .unknown)
    }
}

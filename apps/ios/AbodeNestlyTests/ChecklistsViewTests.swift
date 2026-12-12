import SwiftUI
import Testing
import ViewInspector
@testable import Core
@testable import Maintenance
@testable import Sync

@MainActor
private func has(_ view: some View, _ id: String) -> Bool {
    (try? view.inspect().find(viewWithAccessibilityIdentifier: id)) != nil
}

@MainActor
@Suite("MAINT-12 checklists view", .serialized)
struct ChecklistsViewTests {
    @Test("MAINT-12: AC1 with only global templates the screen is global-only and says there are none of its own")
    func globalOnly() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist(), globalChecklist(UUID(), name: "Autumn", season: "autumn")]))
        await h.model.load()
        let view = ChecklistsView(model: h.model, isOnline: true, onOpen: { _ in })
        #expect(has(view, "checklists.global-only"))
        #expect(!has(view, "checklists.with-custom"))
        #expect(has(view, "checklists.household.empty"))
        _ = try view.inspect().find(text: "Spring")
        _ = try view.inspect().find(text: "Autumn")
        _ = try view.inspect().find(text: "Spring · 2 tasks")
    }

    @Test("MAINT-12: with a household template of its own the screen is with-custom and lists it")
    func withCustom() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist(), householdChecklist(h.household)]))
        await h.model.load()
        let view = ChecklistsView(model: h.model, isOnline: true, onOpen: { _ in })
        #expect(has(view, "checklists.with-custom"))
        #expect(!has(view, "checklists.global-only"))
        #expect(!has(view, "checklists.household.empty"))
        _ = try view.inspect().find(text: "Our autumn")
    }

    @Test("MAINT-12: a tap on a row opens that checklist")
    func open() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        var opened: UUID?
        let view = ChecklistsView(model: h.model, isOnline: true, onOpen: { opened = $0 })
        try view.inspect().find(viewWithAccessibilityIdentifier: "checklists.row").button().tap()
        #expect(opened == checklistSpringId)
    }

    @Test("MAINT-12: a read that failed with nothing cached offers to try again; an empty list says so")
    func failedAndEmpty() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.failure(.network))
        await h.model.load()
        #expect(has(ChecklistsView(model: h.model, isOnline: false, onOpen: { _ in }), "checklists.error"))
        h.api.setTemplatesResult(.success([]))
        await h.model.load()
        let view = ChecklistsView(model: h.model, isOnline: true, onOpen: { _ in })
        #expect(has(view, "checklists.empty"))
        #expect(!has(view, "checklists.error"))
    }

    @Test("MAINT-12: offline the screen says applying needs the internet")
    func offlineBanner() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        #expect(!has(ChecklistsView(model: h.model, isOnline: true, onOpen: { _ in }), "offline-banner"))
        #expect(has(ChecklistsView(model: h.model, isOnline: false, onOpen: { _ in }), "offline-banner"))
    }
}

@MainActor
@Suite("MAINT-12 checklist detail view", .serialized)
struct ChecklistDetailViewTests {
    @Test("MAINT-12: AC2 the preview lists the items of the template")
    func preview() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        let view = ChecklistDetailView(model: h.model, templateId: checklistSpringId, isOnline: true)
        _ = try view.inspect().find(text: "Clean gutters")
        _ = try view.inspect().find(text: "Service boiler")
        #expect(!has(view, "checklists.preview.unavailable"))
        #expect(!has(view, "checklists.toast"))
    }

    @Test("MAINT-12: AC3 Apply to house creates the tasks and a toast says so")
    func apply() async throws {
        let houseId = UUID()
        let h = try await ChecklistsHarness(seed: { db, _ in try await db.upsert(table: "house", row: houseRow(houseId, name: "Home")) })
        await h.settle { h.model.houses.count == 1 }
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        h.api.setApplyTemplateResult(.success(2))
        let view = ChecklistDetailView(model: h.model, templateId: checklistSpringId, isOnline: true)
        let button = try view.inspect().find(viewWithAccessibilityIdentifier: "checklists.apply").button()
        _ = try button.labelView().find(text: "Apply to house")
        try button.tap()
        await h.settle { h.model.toast != nil }
        #expect(h.api.calls.last == .applyTemplate(id: checklistSpringId, houseId: houseId, householdId: h.household))
        _ = try view.inspect().find(text: "Added 2 tasks")
        #expect(has(view, "checklists.toast"))
    }

    @Test("MAINT-12: while it applies the button says so and is off")
    func applying() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        h.api.setApplyTemplateResult(.success(2))
        h.api.hold()
        let view = ChecklistDetailView(model: h.model, templateId: checklistSpringId, isOnline: true)
        try view.inspect().find(viewWithAccessibilityIdentifier: "checklists.apply").button().tap()
        await h.settle { h.model.applying != nil }
        let button = try view.inspect().find(viewWithAccessibilityIdentifier: "checklists.apply").button()
        #expect(button.isDisabled())
        _ = try button.labelView().find(text: "Applying…")
        h.api.release()
        await h.settle { h.model.applying == nil }
    }

    @Test("MAINT-12: with several houses a picker chooses which one gets the tasks")
    func housePicker() async throws {
        let h = try await ChecklistsHarness(seed: { db, _ in
            try await db.upsert(table: "house", row: houseRow(name: "Home", created: "2026-01-01T00:00:00.000Z"))
            try await db.upsert(table: "house", row: houseRow(name: "Cabin", created: "2026-02-01T00:00:00.000Z"))
        })
        await h.settle { h.model.houses.count == 2 }
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        #expect(has(ChecklistDetailView(model: h.model, templateId: checklistSpringId, isOnline: true), "checklists.house"))
    }

    @Test("MAINT-12: a failed apply shows why and no toast")
    func failure() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        h.api.setApplyTemplateResult(.failure(.network))
        let view = ChecklistDetailView(model: h.model, templateId: checklistSpringId, isOnline: true)
        try view.inspect().find(viewWithAccessibilityIdentifier: "checklists.apply").button().tap()
        await h.settle { h.model.failure != nil }
        #expect(has(view, "checklists.failure"))
        #expect(!has(view, "checklists.toast"))
    }

    @Test("MAINT-12: AC4 offline a global template has no preview and Apply is off")
    func offlineGlobal() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([globalChecklist()]))
        await h.model.load()
        let view = ChecklistDetailView(model: h.model, templateId: checklistSpringId, isOnline: false)
        #expect(has(view, "checklists.preview.unavailable"))
        #expect(!has(view, "checklists.item"))
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "checklists.apply").button().isDisabled())
    }

    @Test("MAINT-12: offline a household template still previews, but Apply is off")
    func offlineHousehold() async throws {
        let h = try await ChecklistsHarness()
        h.api.setTemplatesResult(.success([householdChecklist(h.household)]))
        await h.model.load()
        let view = ChecklistDetailView(model: h.model, templateId: checklistOwnId, isOnline: false)
        _ = try view.inspect().find(text: "Bleed radiators")
        #expect(!has(view, "checklists.preview.unavailable"))
        #expect(try view.inspect().find(viewWithAccessibilityIdentifier: "checklists.apply").button().isDisabled())
    }
}

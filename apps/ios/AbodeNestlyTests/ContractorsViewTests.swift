import SwiftUI
import Testing
import ViewInspector
@testable import Maintenance
@testable import Sync

@MainActor
private func has(_ view: some View, _ id: String) -> Bool {
    (try? view.inspect().find(viewWithAccessibilityIdentifier: id)) != nil
}

@MainActor
@Suite("MAINT-09 contractors view", .serialized)
struct ContractorsViewTests {
    @Test("MAINT-09: an empty list is the same screen with no rows")
    func empty() async throws {
        let h = try await ContractorHarness()
        let view = ContractorsView(model: h.model, isOnline: true, open: { _ in })
        #expect(has(view, "contractors.empty"))
        #expect(!has(view, "contractors.row"))
    }

    @Test("MAINT-09: AC1 the row shows the name and the trade")
    func row() async throws {
        let h = try await ContractorHarness(seed: { db, _ in
            try await db.upsert(table: "contractor", row: contractorRow(name: "Joe", trade: "Plumber", notes: "Fast"))
        })
        await h.settle { h.model.contractors.count == 1 }
        let view = ContractorsView(model: h.model, isOnline: true, open: { _ in })
        _ = try view.inspect().find(text: "Joe")
        _ = try view.inspect().find(text: "Plumber")
        _ = try view.inspect().find(text: "Fast")
        #expect(!has(view, "contractors.row.phone"))
        #expect(!has(view, "contractors.row.email"))
    }

    @Test("MAINT-09: AC2 tapping the phone opens the dialer with that number")
    func dial() async throws {
        let h = try await ContractorHarness(seed: { db, _ in
            try await db.upsert(table: "contractor", row: contractorRow(name: "Joe", phone: "+36 1 234 5678"))
        })
        await h.settle { h.model.contractors.count == 1 }
        var opened: URL?
        let view = ContractorsView(model: h.model, isOnline: true, open: { opened = $0 })
        try view.inspect().find(viewWithAccessibilityIdentifier: "contractors.row.phone").button().tap()
        #expect(opened?.absoluteString == "tel:+3612345678")
    }

    @Test("MAINT-09: AC3 tapping the email opens the mail composer")
    func mail() async throws {
        let h = try await ContractorHarness(seed: { db, _ in
            try await db.upsert(table: "contractor", row: contractorRow(name: "Joe", email: "joe@example.com"))
        })
        await h.settle { h.model.contractors.count == 1 }
        var opened: URL?
        let view = ContractorsView(model: h.model, isOnline: true, open: { opened = $0 })
        try view.inspect().find(viewWithAccessibilityIdentifier: "contractors.row.email").button().tap()
        #expect(opened?.absoluteString == "mailto:joe@example.com")
    }

    @Test("MAINT-09: offline the screen still works and says changes will sync")
    func offline() async throws {
        let h = try await ContractorHarness()
        #expect(!has(ContractorsView(model: h.model, isOnline: true, open: { _ in }), "offline-banner"))
        #expect(has(ContractorsView(model: h.model, isOnline: false, open: { _ in }), "offline-banner"))
    }

    @Test("MAINT-09: the form saves what was typed and keeps Save off until there is a name; a bad email says so")
    func form() async throws {
        let saved = SavedContractor()
        let form = ContractorFormView(draft: ContractorFormView.Draft()) { await saved.set($0); return true }
        #expect(try form.inspect().find(viewWithAccessibilityIdentifier: "contractor.form.save").button().isDisabled())
        for (id, text) in [
            ("contractor.form.name", "Joe"), ("contractor.form.trade", "Plumber"), ("contractor.form.phone", "555 0100"),
            ("contractor.form.email", "joe@example.com"), ("contractor.form.notes", "Fast"),
        ] {
            try form.inspect().find(viewWithAccessibilityIdentifier: id).textField().setInput(text)
        }
        try form.inspect().find(viewWithAccessibilityIdentifier: "contractor.form.save").button().tap()
        for _ in 0..<400 where await saved.form == nil { await Task.yield() }
        #expect(await saved.form == ContractorForm(name: "Joe", trade: "Plumber", phone: "555 0100", email: "joe@example.com", notes: "Fast"))
        let bad = ContractorFormView(draft: ContractorFormView.Draft(form: ContractorForm(name: "Joe", email: "nope"))) { _ in true }
        _ = try bad.inspect().find(text: "Use an email like name@example.com")
        #expect(try bad.inspect().find(viewWithAccessibilityIdentifier: "contractor.form.save").button().isDisabled())
    }
}

private actor SavedContractor {
    var form: ContractorForm?
    func set(_ value: ContractorForm) { form = value }
}

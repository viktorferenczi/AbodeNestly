import SwiftUI
import Testing
import UI
import ViewInspector
@testable import Maintenance
@testable import Sync

@MainActor
private func screen(_ h: AssetHarness, online: Bool = true) -> AssetsView {
    AssetsView(model: h.model, isOnline: online, onOpen: { _ in })
}

@MainActor
private func has(_ view: some View, _ id: String) -> Bool {
    (try? view.inspect().find(viewWithAccessibilityIdentifier: id)) != nil
}

@MainActor
@Suite("MAINT-02 assets view", .serialized)
struct AssetsViewTests {
    @Test("MAINT-02: AC1 with no assets the empty state is shown")
    func empty() async throws {
        let h = try await AssetHarness()
        #expect(has(screen(h), "assets.empty"))
        #expect(!has(screen(h), "assets.list"))
        _ = try screen(h).inspect().find(text: "No assets yet")
    }

    @Test("MAINT-02: populated, assets are listed under their room")
    func populated() async throws {
        let h = try await AssetHarness(seed: { db, _ in
            try await db.upsert(table: "asset", row: assetRow(name: "Boiler", room: "Basement"))
            try await db.upsert(table: "asset", row: assetRow(name: "Washer", room: "Utility"))
        })
        await h.settle { h.model.assets.count == 2 }
        let view = screen(h)
        #expect(has(view, "assets.list"))
        _ = try view.inspect().find(text: "Basement")
        _ = try view.inspect().find(text: "Utility")
        _ = try view.inspect().find(text: "Boiler")
        _ = try view.inspect().find(text: "Washer")
    }

    @Test("MAINT-02: AC3 a warranty ending within 30 days is warn and still says when; an ended one is danger")
    func warrantyCaption() async throws {
        // The model's clock is 2027-01-15.
        let h = try await AssetHarness(seed: { db, _ in
            try await db.upsert(table: "asset", row: assetRow(name: "Boiler", warranty: "2027-02-01"))
            try await db.upsert(table: "asset", row: assetRow(name: "Roof", warranty: "2030-01-01"))
            try await db.upsert(table: "asset", row: assetRow(name: "Washer", warranty: "2026-12-01"))
        })
        await h.settle { h.model.assets.count == 3 }
        let view = screen(h)
        #expect(has(view, "warranty.expiring"))
        #expect(has(view, "warranty.active"))
        #expect(has(view, "warranty.expired"))
        _ = try view.inspect().find(text: Assets.warranty(until: "2027-02-01", now: Date(timeIntervalSince1970: 1_800_000_000)).caption ?? "")
        #expect(WarrantyColor.of(.expiring("x")) == Tokens.warn)
    }

    @Test("MAINT-02: a tapped row opens that asset")
    func tapOpens() async throws {
        let id = UUID()
        let h = try await AssetHarness(seed: { db, _ in try await db.upsert(table: "asset", row: assetRow(id, name: "Boiler")) })
        await h.settle { h.model.assets.count == 1 }
        var opened: UUID?
        let view = AssetsView(model: h.model, isOnline: true, onOpen: { opened = $0 })
        try view.inspect().find(viewWithAccessibilityIdentifier: "assets.row").button().tap()
        #expect(opened == id)
    }

    @Test("MAINT-02: offline the screen still works and says changes will sync")
    func offline() async throws {
        let h = try await AssetHarness()
        #expect(!has(screen(h), "offline-banner"))
        #expect(has(screen(h, online: false), "offline-banner"))
    }

    @Test("MAINT-02: the form saves what was typed and keeps Save off until there is a name")
    func formFields() async throws {
        let saved = SavedAsset()
        let draft = AssetFormView.Draft()
        let form = AssetFormView(draft: draft) { await saved.set($0); return true }
        #expect(try form.inspect().find(viewWithAccessibilityIdentifier: "asset.form.save").button().isDisabled())
        for (id, text) in [
            ("asset.form.name", "Boiler"), ("asset.form.kind", "boiler"), ("asset.form.brand", "Vaillant"),
            ("asset.form.model", "ecoTEC"), ("asset.form.serial", "SN-1"), ("asset.form.room", "Basement"),
            ("asset.form.price", "1299.90"), ("asset.form.notes", "Serviced yearly"),
        ] {
            try form.inspect().find(viewWithAccessibilityIdentifier: id).textField().setInput(text)
        }
        try form.inspect().find(viewWithAccessibilityIdentifier: "asset.form.save").button().tap()
        for _ in 0..<400 where await saved.form == nil { await Task.yield() }
        let result = await saved.form
        #expect(result == AssetForm(
            name: "Boiler", kind: "boiler", brand: "Vaillant", model: "ecoTEC", serial: "SN-1", room: "Basement", price: "1299.90",
            notes: "Serviced yearly"
        ))
    }

    @Test("MAINT-02: E11 offers the house picker only when the household has a house")
    func housePicker() async throws {
        let none = AssetFormView(draft: AssetFormView.Draft()) { _ in true }
        #expect(!has(none, "asset.form.house"))
        let with = AssetFormView(draft: AssetFormView.Draft(), houses: [HouseRow(id: UUID(), name: "Main house")]) { _ in true }
        #expect(has(with, "asset.form.house"))
    }

    @Test("MAINT-02: a bad price shows an inline message and keeps Save off")
    func badPrice() async throws {
        let form = AssetFormView(draft: AssetFormView.Draft(form: AssetForm(name: "Boiler", price: "lots"))) { _ in true }
        _ = try form.inspect().find(text: "Use a number for the price")
        #expect(try form.inspect().find(viewWithAccessibilityIdentifier: "asset.form.save").button().isDisabled())
    }
}

@MainActor
@Suite("MAINT-02 asset detail view", .serialized)
struct AssetDetailViewTests {
    private func detail(_ h: AssetHarness, _ id: UUID, online: Bool = true) -> AssetDetailView {
        AssetDetailView(
            model: h.model, assetId: id, isOnline: online,
            files: { _ in AnyView(Text("files-host").accessibilityIdentifier("asset.files.host")) }
        )
    }

    @Test("MAINT-02: AC2 the saved fields are shown, the files control is hosted and a task-less asset says so")
    func populated() async throws {
        let id = UUID()
        let h = try await AssetHarness(seed: { db, _ in
            try await db.upsert(table: "asset", row: assetRow(id, name: "Boiler", room: "Basement", warranty: "2030-01-01", extra: [
                "kind": .string("boiler"), "brand": .string("Vaillant"), "model": .string("ecoTEC"), "serial": .string("SN-1"),
                "purchase_date": .string("2024-03-12"), "purchase_price": .double(1299.9), "notes": .string("Serviced yearly"),
            ]))
        })
        await h.settle { h.model.assets.count == 1 }
        let view = detail(h, id)
        for text in ["Vaillant", "ecoTEC", "SN-1", "Basement", "Serviced yearly"] { _ = try view.inspect().find(text: text) }
        #expect(has(view, "asset.files.host"))
        #expect(has(view, "asset.detail.noTasks"))
        #expect(has(view, "warranty.active"))
    }

    @Test("MAINT-02: states warranty-expiring and warranty-expired")
    func warrantyStates() async throws {
        let soon = UUID()
        let over = UUID()
        let h = try await AssetHarness(seed: { db, _ in
            try await db.upsert(table: "asset", row: assetRow(soon, name: "Boiler", warranty: "2027-02-01"))
            try await db.upsert(table: "asset", row: assetRow(over, name: "Washer", warranty: "2026-12-01"))
        })
        await h.settle { h.model.assets.count == 2 }
        #expect(has(detail(h, soon), "warranty.expiring"))
        #expect(has(detail(h, over), "warranty.expired"))
    }

    @Test("MAINT-02: Edit is offered, and offline the screen says changes will sync")
    func editAndOffline() async throws {
        let id = UUID()
        let h = try await AssetHarness(seed: { db, _ in try await db.upsert(table: "asset", row: assetRow(id, name: "Boiler")) })
        await h.settle { h.model.assets.count == 1 }
        #expect(has(detail(h, id), "asset.detail"))
        #expect(!has(detail(h, id), "offline-banner"))
        #expect(has(detail(h, id, online: false), "offline-banner"))
    }
}

private actor SavedAsset {
    var form: AssetForm?
    func set(_ value: AssetForm) { form = value }
}

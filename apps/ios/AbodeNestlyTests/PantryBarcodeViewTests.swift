import SwiftUI
import Testing
import ViewInspector
@testable import Pantry
@testable import Sync

/// DESIGN C7 on D1 (PANT-09): the Scan barcode button and the scanner it opens.
@MainActor
@Suite("PANT-09 scanner on the pantry overview", .serialized)
struct PantryBarcodeViewTests {
    private let code = "3017620422003"

    @Test("PANT-09: the overview shows a Scan barcode button only when a scanner is given")
    func scanButton() async throws {
        let h = try await PantryBarcodeHarness()
        let without = try PantryOverviewContent(model: h.pantry.items, isOnline: true, selected: nil, onSelect: { _ in }, onOpenSettings: {}).inspect()
        #expect((try? without.find(viewWithAccessibilityIdentifier: "pantry.scan")) == nil)
        let items = h.pantry.items
        let device = h.device
        let with = try PantryOverviewContent(
            model: items, isOnline: true, selected: nil, onSelect: { _ in }, onOpenSettings: {},
            makeScanner: { selected in
                items.makeScanner(selected: selected, device: device, lookup: { _ in .notFound }, isOnline: { true })
            }
        ).inspect()
        _ = try with.find(viewWithAccessibilityIdentifier: "pantry.scan").button()
    }

    @Test("PANT-09: AC1 scanning shows the guide box; found shows the name and Add stores a pantry item")
    func foundThroughTheView() async throws {
        let h = try await PantryBarcodeHarness(results: [.found(barcodeProduct(code))])
        await h.model.startCamera()
        var view = try BarcodeScannerView(model: h.model, onClose: {}).inspect()
        _ = try view.find(viewWithAccessibilityIdentifier: "barcode.preview")
        _ = try view.find(viewWithAccessibilityIdentifier: "barcode.guide")
        await h.model.handle(code)
        view = try BarcodeScannerView(model: h.model, onClose: {}).inspect()
        #expect(try view.find(viewWithAccessibilityIdentifier: "barcode.found.name").text().string() == "Nutella")
        try view.find(viewWithAccessibilityIdentifier: "barcode.add").button().tap()
        await h.pantry.settle { h.pantry.items.stored.count == 1 }
        #expect(h.pantry.items.stored.map(\.name) == ["Nutella"])
    }

    @Test("PANT-09: AC2 not-found shows the name field, and the typed name is added")
    func notFoundThroughTheView() async throws {
        let h = try await PantryBarcodeHarness(results: [.notFound])
        await h.model.handle("12345678")
        _ = try BarcodeScannerView(model: h.model, onClose: {}).inspect().find(viewWithAccessibilityIdentifier: "barcode.name.field")
        h.model.name = "Oat bar"
        // Inspect again: the Add button is disabled in a snapshot taken while the name was empty.
        try BarcodeScannerView(model: h.model, onClose: {}).inspect().find(viewWithAccessibilityIdentifier: "barcode.add").button().tap()
        await h.pantry.settle { h.pantry.items.stored.count == 1 }
        #expect(h.pantry.items.stored.map(\.name) == ["Oat bar"])
    }

    @Test("PANT-09: AC4 permission denied shows the no-camera layout with the manual field")
    func permissionDeniedThroughTheView() async throws {
        let h = try await PantryBarcodeHarness(device: FakeScannerDevice(authorization: .denied))
        await h.model.startCamera()
        let view = try BarcodeScannerView(model: h.model, onClose: {}).inspect()
        _ = try view.find(viewWithAccessibilityIdentifier: "barcode.nocamera.title")
        _ = try view.find(viewWithAccessibilityIdentifier: "barcode.manual.field")
    }

    @Test("PANT-09: AC3 offline shows the queued message")
    func offlineThroughTheView() async throws {
        let h = try await PantryBarcodeHarness(online: false)
        await h.model.handle(code)
        let view = try BarcodeScannerView(model: h.model, onClose: {}).inspect()
        #expect(h.model.state == .queued(code))
        _ = try view.find(viewWithAccessibilityIdentifier: "barcode.queued")
    }
}

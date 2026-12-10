import Foundation
import SwiftUI
import Testing
import ViewInspector
@testable import Core

private func household(shopping: Bool = true, pantry: Bool = true, maintenance: Bool = true) -> LandingHousehold {
    LandingHousehold(id: UUID(), moduleShopping: shopping, modulePantry: pantry, moduleMaintenance: maintenance)
}

private func title(_ tab: AppTab) -> String { tab.rawValue.capitalized }
private func icon(_ tab: AppTab) -> String { "circle" }

/// Which tabs the bar shows for a household, read from the identifiers the bar puts on each tab's content.
@MainActor
private func shown(_ household: LandingHousehold?) throws -> [AppTab] {
    let view = ModuleTabs(household: household, selection: .constant(.home), title: title, icon: icon) { tab in
        Text(tab.rawValue)
    }
    let inspected = try view.inspect()
    return AppTab.allCases.filter { (try? inspected.find(viewWithAccessibilityIdentifier: "tab.\($0.rawValue)")) != nil }
}

@MainActor
@Suite("X7 tab bar states (DESIGN A6)")
struct TabsViewTests {
    @Test("X7: several modules on show their tabs in design order, then Home")
    func several() throws {
        #expect(try shown(household(pantry: false)) == [.shopping, .maintenance, .home])
        #expect(try shown(household()) == [.shopping, .pantry, .maintenance, .home])
    }

    @Test("X7: one module on shows it and Home")
    func one() throws {
        #expect(try shown(household(shopping: false, maintenance: false)) == [.pantry, .home])
    }

    @Test("X7: AC3: all three modules off show only Home, and so does no household")
    func allOff() throws {
        #expect(try shown(household(shopping: false, pantry: false, maintenance: false)) == [.home])
        #expect(try shown(nil) == [.home])
    }

    @Test("X7: AC4: the tab returns when the flag flips on, with no restart")
    func flagFlips() throws {
        let id = UUID()
        let off = LandingHousehold(id: id, moduleShopping: true, modulePantry: false, moduleMaintenance: false)
        let on = LandingHousehold(id: id, moduleShopping: true, modulePantry: true, moduleMaintenance: false)
        #expect(try shown(off) == [.shopping, .home])
        #expect(try shown(on) == [.shopping, .pantry, .home])
    }
}

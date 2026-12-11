import Foundation
import Testing
@testable import Core

private func household(shopping: Bool = true, pantry: Bool = true, maintenance: Bool = true) -> LandingHousehold {
    LandingHousehold(id: UUID(), moduleShopping: shopping, modulePantry: pantry, moduleMaintenance: maintenance)
}

@Suite("X7 tab shell follows the module flags")
struct TabsTests {
    @Test("X7: AC1: a module that is off has no tab, and a request for it lands on Home")
    func pantryOff() {
        let home = household(pantry: false)
        #expect(Landing.visibleTabs(home) == [.shopping, .maintenance, .home])
        #expect(Landing.resolve(.pantry, in: home) == .home)
        #expect(Landing.resolve(.shopping, in: home) == .shopping)
    }

    @Test("X7: AC2: the single enabled module is the start tab")
    func onlyShopping() {
        let home = household(pantry: false, maintenance: false)
        #expect(Landing.visibleTabs(home) == [.shopping, .home])
        #expect(Landing.startTab(home) == .shopping)
    }

    @Test("X7: AC3: with all three modules off the only tab is Home")
    func allOff() {
        let home = household(shopping: false, pantry: false, maintenance: false)
        #expect(Landing.visibleTabs(home) == [.home])
        #expect(Landing.startTab(home) == .home)
        for tab in AppTab.allCases { #expect(Landing.resolve(tab, in: home) == .home) }
    }

    @Test("X7: AC4: the tab returns as soon as the flag is on again, with no restart")
    func flagFlips() {
        let id = UUID()
        let off = LandingHousehold(id: id, moduleShopping: true, modulePantry: false, moduleMaintenance: false)
        let on = LandingHousehold(id: id, moduleShopping: true, modulePantry: true, moduleMaintenance: false)
        #expect(Landing.visibleTabs(off) == [.shopping, .home])
        #expect(Landing.visibleTabs(on) == [.shopping, .pantry, .home])
        #expect(Landing.resolve(.pantry, in: on) == .pantry)
    }

    @Test("X7: with every module on all four tabs show in design order, and no household shows Home alone")
    func allOnAndNone() {
        #expect(Landing.visibleTabs(household()) == [.shopping, .pantry, .maintenance, .home])
        #expect(Landing.visibleTabs(nil) == [.home])
        #expect(Landing.resolve(.shopping, in: nil) == .home)
    }
}

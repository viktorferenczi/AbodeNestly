import SwiftUI

/// The bottom tab bar of the app (DESIGN A6, X7): a module tab only while its flag is on, Home always. Each tab's content
/// is tagged `tab.<module>` so tests can tell which tabs a household shows. The caller owns the selection and the content.
public struct ModuleTabs<Content: View>: View {
    private let household: LandingHousehold?
    private let selection: Binding<AppTab>
    private let title: (AppTab) -> String
    private let icon: (AppTab) -> String
    private let content: (AppTab) -> Content

    public init(
        household: LandingHousehold?, selection: Binding<AppTab>, title: @escaping (AppTab) -> String,
        icon: @escaping (AppTab) -> String, @ViewBuilder content: @escaping (AppTab) -> Content
    ) {
        self.household = household
        self.selection = selection
        self.title = title
        self.icon = icon
        self.content = content
    }

    public var body: some View {
        TabView(selection: selection) {
            ForEach(Landing.visibleTabs(household), id: \.self) { tab in
                content(tab)
                    .accessibilityIdentifier("tab.\(tab.rawValue)")
                    .tabItem { Label(title(tab), systemImage: icon(tab)) }
                    .tag(tab)
            }
        }
    }
}

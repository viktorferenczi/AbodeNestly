import Contract
import Core
import Foundation
import Maintenance
import Pantry
import Shopping
import SwiftUI
import Sync
import UI

struct RootView: View {
    @Environment(\.appEnvironment) private var environment

    var body: some View {
        if let environment {
            RootContent(environment: environment)
        }
    }
}

private struct RootContent: View {
    let environment: AppEnvironment
    @State private var session: SessionModel
    @State private var signIn: SignInModel

    init(environment: AppEnvironment) {
        self.environment = environment
        let network = environment.network
        _session = State(initialValue: SessionModel(
            auth: environment.auth,
            lastHousehold: environment.lastHousehold,
            database: environment.database,
            api: environment.api,
            isOnline: { network.isOnline }
        ))
        _signIn = State(initialValue: SignInModel(
            auth: environment.auth,
            redirectTo: environment.config.authCallbackURL
        ))
    }

    var body: some View {
        Group {
            switch session.status {
            case .loading:
                Tokens.bg.ignoresSafeArea()
            case .signedOut:
                SignInView(model: signIn, isOnline: environment.network.isOnline)
            case .signedIn:
                SignedInView(session: session, environment: environment)
            }
        }
        .task {
            #if DEBUG
            // UI tests start from a known signed-out state; the launch argument is absent on relaunch (AC6).
            if CommandLine.arguments.contains("-reset-session") { await environment.auth.signOut() }
            #endif
            await session.start()
        }
    }
}

/// What the Realtime subscription depends on; a change restarts it.
private struct RealtimeKey: Equatable {
    let householdId: UUID?
    let modules: HomeModules?
    let awake: Bool
}

/// Writes that wait inside an undo window and must be committed before the open household changes: once the switch
/// opens the next household's database, a late write would run against the wrong one. The screen registers on appear.
@MainActor
final class PendingFlushes {
    var pantry: (@MainActor () async -> Void)?

    func run() async { await pantry?() }
}

private struct SignedInView: View {
    let session: SessionModel
    let environment: AppEnvironment
    @State private var flushes = PendingFlushes()
    @State private var welcome: WelcomeModel
    /// Lives as long as the signed-in session, not the Profile screen, so queued edits drain on reconnect
    /// and on foreground wherever the person is (interim stand-in for SHOP-08's `SyncEngine.kick()`).
    @State private var profile: ProfileModel
    /// What the TopBar chip and the sync sheet (DESIGN B12) show; lives with the signed-in session.
    @State private var syncStatus: SyncStatusModel
    @State private var showSync = false
    /// The unread count of the bell (PANT-16).
    @State private var badge = InboxBadge()
    @State private var showSwitcher = false
    /// "Create or join another" was tapped: present Welcome once the switcher sheet is gone (one sheet at a time).
    @State private var wantsWelcome = false
    @State private var showWelcome = false
    @Environment(\.scenePhase) private var scenePhase

    init(session: SessionModel, environment: AppEnvironment) {
        self.session = session
        self.environment = environment
        let network = environment.network
        _syncStatus = State(initialValue: SyncStatusModel(
            engine: environment.sync, database: environment.database, network: network
        ))
        _profile = State(initialValue: ProfileModel(
            // Only built while signed in; the nil-UUID fallback never matches a row.
            userId: session.userId ?? UUID(uuidString: "00000000-0000-0000-0000-000000000000")!,
            email: session.email, session: session, auth: environment.auth,
            isOnline: { network.isOnline }
        ))
        _welcome = State(initialValue: WelcomeModel(api: environment.api) { [session] outcome in
            switch outcome {
            case .created(let household):
                if let userId = session.userId {
                    HouseholdsCache().upsert(HouseholdWithRole(household: household, role: .owner), userId: userId)
                }
                session.enter(LandingHousehold(
                    id: household.id, moduleShopping: household.moduleShopping,
                    modulePantry: household.modulePantry, moduleMaintenance: household.moduleMaintenance
                ))
            case .joined(let householdId):
                session.enterJoined(householdId: householdId)
            }
        })
    }

    var body: some View {
        VStack(spacing: 0) {
            TopBar(
                title: session.householdName ?? "AbodeNestly", trailing: session.profile?.displayName,
                // No household yet (Welcome, loading): nothing to switch from.
                onTitleTap: showsSwitcher ? { showSwitcher = true } : nil,
                // The chip is hidden when idle; it sits in the global bar because the sheet also shows core writes.
                status: syncStatus.chip, onStatusTap: { showSync = true },
                // Search reads the open household's local database, so it needs one (not Welcome or the load error).
                actions: showsSwitcher && searchModules != nil ? [
                    TopBarAction(
                        systemImage: "magnifyingglass", label: "Search", identifier: "topbar.search",
                        action: { session.searchRequested = true }
                    ),
                    // DESIGN B10: the inbox bell, filled while something is unread; reads the same local database as Search.
                    TopBarAction(
                        systemImage: badge.unread > 0 ? "bell.badge" : "bell", label: Inbox.bellLabel(unread: badge.unread),
                        identifier: "topbar.inbox", action: { session.inboxRequested = true }
                    ),
                ] : []
            )
            content
        }
        .background(Tokens.bg)
        .sheet(isPresented: $showSwitcher, onDismiss: {
            if wantsWelcome {
                wantsWelcome = false
                showWelcome = true
            }
        }) {
            if let userId = session.userId {
                SwitcherSheet(
                    userId: userId, session: session, environment: environment, flushes: flushes,
                    onDismiss: { showSwitcher = false },
                    onCreateOrJoin: {
                        wantsWelcome = true
                        showSwitcher = false
                    }
                )
            }
        }
        .sheet(isPresented: $showSync) {
            SyncSheetView(model: syncStatus, onClose: { showSync = false })
                .presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $showWelcome) {
            NavigationStack {
                WelcomeView(
                    model: welcome, displayName: session.profile?.displayName,
                    isOnline: environment.network.isOnline,
                    onSignOut: { Task { await session.signOut() } }
                )
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { showWelcome = false }.accessibilityIdentifier("switcher.welcome.cancel")
                    }
                }
            }
        }
        // Created or joined: the household changed under the sheet.
        .onChange(of: session.household?.id) { _, _ in showWelcome = false }
        .task { await profile.start() }
        // The same triggers as the profile drain (foreground, reconnect), plus entering or switching a household.
        .onChange(of: environment.network.isOnline) { _, online in
            profile.connectivityChanged(online)
            if online { kickSync() }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                profile.kickDrain()
                kickSync()
            } else if phase == .background {
                environment.backgroundSync.scheduleNext()
            }
        }
        .onChange(of: session.currentHouseholdId, initial: true) { _, _ in kickSync() }
        .task(id: session.currentHouseholdId) { await syncStatus.run(householdId: session.currentHouseholdId) }
        .task(id: session.currentHouseholdId) {
            guard let householdId = session.currentHouseholdId else { return }
            await badge.follow(householdId: householdId, database: environment.database)
        }
        // PANT-16 AC1: signed in with notifications already allowed, ask iOS for the device token; it reaches the app delegate.
        .task { await environment.push.start() }
        // SHOP-09: Realtime changes kick the sync engine. Restarts (and so unsubscribes first) when the household or its
        // modules change, and is dropped while the app is in the background.
        .task(id: RealtimeKey(householdId: session.currentHouseholdId, modules: searchModules, awake: scenePhase != .background)) {
            guard scenePhase != .background, let householdId = session.currentHouseholdId, let modules = searchModules else { return }
            await HouseholdRealtime.run(realtime: environment.realtime, householdId: householdId, modules: modules, sync: environment.sync)
        }
        // SPEC §6.4: every 5 minutes while the app is in the foreground. The task restarts with the scene phase.
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(300))
                if Task.isCancelled { break }
                kickSync()
            }
        }
    }

    private func kickSync() {
        let sync = environment.sync
        let env = environment
        // SHOP-10, PANT-09: queued barcode lookups are drained on household open, on reconnect and after each sync run.
        // Only the tables of modules that are on: a write for a module that is off would be rejected (X7).
        let tables = Set<String>([
            session.household?.moduleShopping == true ? "list_item" : nil,
            session.household?.modulePantry == true ? "pantry_item" : nil,
        ].compactMap { $0 })
        let household = tables.isEmpty ? nil : session.currentHouseholdId
        Task {
            await sync.kick()
            if let household { await drainBarcodeLookups(environment: env, householdId: household, tables: tables) }
        }
    }

    /// Flags search filters by, from the cache when the household is unknown (offline `.home`); `nil` hides the magnifier.
    private var searchModules: HomeModules? {
        guard let userId = session.userId else { return nil }
        return Search.modules(
            householdId: session.currentHouseholdId ?? environment.lastHousehold.read(), household: session.household,
            cached: HouseholdsCache().read(userId: userId)
        )
    }

    private var showsSwitcher: Bool {
        if case .welcome? = session.destination { return false }
        return session.destination != nil && !session.loadFailed
    }

    @ViewBuilder
    private var content: some View {
        if session.loadFailed {
            VStack(spacing: 16) {
                Text("Couldn't load your households.")
                    .foregroundStyle(Tokens.text)
                Button("Try again") { session.retry() }
                    .buttonStyle(.borderedProminent)
                    .tint(Tokens.accent)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("households.error")
        } else {
            switch session.destination {
            case nil:
                Color.clear
            case .welcome:
                WelcomeView(
                    model: welcome, displayName: session.profile?.displayName,
                    isOnline: environment.network.isOnline,
                    onSignOut: { Task { await session.signOut() } }
                )
            case .household(let id, _):
                // A new id rebuilds the tabs so nothing pushed (Settings, Members) keeps the old household's model.
                MainTabs(
                    session: session, profile: profile, household: session.household, environment: environment, flushes: flushes
                )
                    .id(id)
            case .home:
                MainTabs(session: session, profile: profile, household: nil, environment: environment, flushes: flushes)
            }
        }
    }
}

/// Bottom tabs filtered by the household's module flags (DESIGN A6). Content arrives with the module stories.
private struct MainTabs: View {
    let session: SessionModel
    let profile: ProfileModel
    let household: LandingHousehold?
    let environment: AppEnvironment
    let flushes: PendingFlushes
    @State private var homePath: [HomeRoute] = []

    fileprivate enum HomeRoute: Hashable { case settings, members, profile, search, recentlyDeleted, inbox }

    init(
        session: SessionModel, profile: ProfileModel, household: LandingHousehold?, environment: AppEnvironment,
        flushes: PendingFlushes
    ) {
        self.session = session
        self.profile = profile
        self.household = household
        self.environment = environment
        self.flushes = flushes
    }

    /// The selection lives on the session so it survives a household switch (CORE-07 AC2).
    /// A selection on a tab that is not shown (a module switched off, or set through `onOpenModule`) reads as Home.
    private var selection: Binding<AppTab> {
        Binding(get: { Landing.resolve(session.selectedTab, in: household) }, set: { session.selectedTab = $0 })
    }

    private var tabs: [AppTab] { Landing.visibleTabs(household) }

    var body: some View {
        ModuleTabs(household: household, selection: selection, title: title, icon: icon) { tab in
            tabContent(tab)
        }
        .tint(Tokens.accent)
        // A module switched off while its tab is selected: fall back to Home (Settings lives there, so defensive only).
        // `initial` covers a selection already on a hidden tab at launch, and the second watch a selection set to one later.
        .onChange(of: tabs, initial: true) { _, _ in
            session.selectedTab = Landing.resolve(session.selectedTab, in: household)
        }
        .onChange(of: session.selectedTab) { _, selected in
            let shown = Landing.resolve(selected, in: household)
            if shown != selected { session.selectedTab = shown }
        }
        // Long-press in the switcher: Home → Settings (B5). `initial` covers tabs rebuilt by the household change.
        .onChange(of: session.settingsRequested, initial: true) { _, requested in
            guard requested else { return }
            session.settingsRequested = false
            session.selectedTab = .home
            homePath = [.settings]
        }
        // The TopBar bell (PANT-16), from any tab.
        .onChange(of: session.inboxRequested, initial: true) { _, requested in
            guard requested else { return }
            session.inboxRequested = false
            session.selectedTab = .home
            homePath = [.inbox]
        }
        // A tapped eat-soon push (PANT-16 AC2): the Pantry tab opens the item; with pantry off there is nothing to open.
        .onChange(of: environment.pushRouter.pantryItem, initial: true) { _, item in
            guard item != nil else { return }
            if tabs.contains(.pantry) {
                homePath = []
                session.selectedTab = .pantry
            } else {
                _ = environment.pushRouter.consumePantryItem()
            }
        }
        // A tapped task-due push or inbox row (MAINT-08 AC1): the Maintenance tab opens the task; with maintenance off there is
        // nothing to open.
        .onChange(of: environment.pushRouter.task, initial: true) { _, task in
            guard task != nil else { return }
            if tabs.contains(.maintenance) {
                homePath = []
                session.selectedTab = .maintenance
            } else {
                _ = environment.pushRouter.consumeTask()
            }
        }
        // A tapped warranty push or inbox row (MAINT-11 AC1): the Maintenance tab opens the asset.
        .onChange(of: environment.pushRouter.asset, initial: true) { _, asset in
            guard asset != nil else { return }
            if tabs.contains(.maintenance) {
                homePath = []
                session.selectedTab = .maintenance
            } else {
                _ = environment.pushRouter.consumeAsset()
            }
        }
        // The TopBar magnifier (CORE-09), from any tab.
        .onChange(of: session.searchRequested, initial: true) { _, requested in
            guard requested else { return }
            session.searchRequested = false
            session.selectedTab = .home
            homePath = [.search]
        }
    }

    @ViewBuilder
    private func tabContent(_ tab: AppTab) -> some View {
        if tab == .home {
            // The household may be unknown offline at launch; fall back to the last one used.
            let householdId = household?.id ?? environment.lastHousehold.read()
            NavigationStack(path: $homePath) {
                if let householdId {
                    HomeScreen(
                        householdId: householdId, household: household, environment: environment,
                        onOpenModule: { session.selectedTab = $0 },
                        onOpenRoute: { homePath.append($0) }
                    )
                    .navigationDestination(for: HomeRoute.self) { route in
                        switch route {
                        case .settings:
                            HouseholdSettingsScreen(householdId: householdId, session: session, environment: environment)
                        case .members:
                            MembersScreen(householdId: householdId, session: session, environment: environment)
                        case .profile:
                            ProfileView(
                                model: profile, isOnline: environment.network.isOnline,
                                notifications: {
                                    // Without a signed-in user (not reachable from here) there is nothing to write for.
                                    if let userId = session.userId {
                                        NotificationPrefsScreen(
                                            householdId: householdId, userId: userId, environment: environment,
                                            modules: Search.modules(
                                                householdId: householdId, household: household,
                                                cached: HouseholdsCache().read(userId: userId)
                                            )
                                        )
                                    }
                                }
                            )
                        case .recentlyDeleted:
                            RecentlyDeletedScreen(
                                householdId: householdId, environment: environment,
                                modules: Search.modules(
                                    householdId: householdId, household: household,
                                    cached: session.userId.map { HouseholdsCache().read(userId: $0) } ?? []
                                )
                            )
                        case .inbox:
                            InboxScreen(
                                householdId: householdId, environment: environment, pantryOn: household?.modulePantry == true,
                                maintenanceOn: household?.moduleMaintenance == true,
                                onOpen: { target in
                                    switch target {
                                    case .pantryItem(let id): environment.pushRouter.openPantryItem(id)
                                    case .task(let id): environment.pushRouter.openTask(id)
                                    case .asset(let id): environment.pushRouter.openAsset(id)
                                    }
                                }
                            )
                        case .search:
                            SearchScreen(
                                householdId: householdId, environment: environment,
                                modules: Search.modules(
                                    householdId: householdId, household: household,
                                    cached: session.userId.map { HouseholdsCache().read(userId: $0) } ?? []
                                ),
                                // The entity screens come with the module stories: switch to the module's tab.
                                onOpen: { target in
                                    homePath = []
                                    session.selectedTab = target.module.tab
                                }
                            )
                        }
                    }
                } else {
                    // No household known yet (offline before any was read): nothing to show a feed for.
                    Text(title(tab))
                        .foregroundStyle(Tokens.text)
                        .accessibilityIdentifier("tab.home.content")
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(Tokens.bg)
                }
            }
        } else if tab == .shopping, let householdId = household?.id ?? session.currentHouseholdId {
            ShoppingScreen(
                householdId: householdId, userId: session.userId, environment: environment, pantryOn: household?.modulePantry == true
            )
        } else if tab == .pantry, let householdId = household?.id ?? session.currentHouseholdId {
            PantryScreen(
                householdId: householdId, userId: session.userId, shoppingOn: household?.moduleShopping == true,
                environment: environment, flushes: flushes
            )
        } else if tab == .maintenance, let householdId = household?.id ?? session.currentHouseholdId {
            MaintenanceScreen(householdId: householdId, userId: session.userId, environment: environment)
        } else {
            Text(title(tab))
                .foregroundStyle(Tokens.text)
                .accessibilityIdentifier("tab.\(tab.rawValue).content")
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func title(_ tab: AppTab) -> String {
        switch tab {
        case .shopping: "Shopping"
        case .pantry: "Pantry"
        case .maintenance: "Maintenance"
        case .home: "Home"
        }
    }

    private func icon(_ tab: AppTab) -> String {
        switch tab {
        case .shopping: "cart"
        case .pantry: "refrigerator"
        case .maintenance: "wrench.and.screwdriver"
        case .home: "house"
        }
    }
}

/// The Shopping tab: the lists overview (SHOP-01) on its own stack. Owns the `ListsModel`, so a re-render of the tabs
/// never resets it; the tabs are rebuilt (`.id`) for a different household.
private struct ShoppingScreen: View {
    @State private var model: ListsModel
    @State private var path: [ShoppingRoute] = []
    @State private var stores: StoresModel
    let householdId: UUID
    let userId: UUID?
    let environment: AppEnvironment
    /// SHOP-16: the pantry module is on, for the "from pantry" badge and the restock prompt.
    let pantryOn: Bool

    struct ListRoute: Hashable {
        let id: UUID
        let name: String
    }

    enum ShoppingRoute: Hashable {
        case list(ListRoute)
        case stores
        case store(ListRoute)
    }

    init(householdId: UUID, userId: UUID?, environment: AppEnvironment, pantryOn: Bool) {
        self.householdId = householdId
        self.userId = userId
        self.environment = environment
        self.pantryOn = pantryOn
        let sync = environment.sync
        _model = State(initialValue: ListsModel(
            householdId: householdId, database: environment.database, kick: { await sync.kick() }
        ))
        _stores = State(initialValue: StoresModel(
            householdId: householdId, database: environment.database, kick: { await sync.kick() }
        ))
    }

    var body: some View {
        NavigationStack(path: $path) {
            ListsView(
                model: model, isOnline: environment.network.isOnline, onOpenStores: { path.append(.stores) },
                onOpen: { row in path.append(.list(ListRoute(id: row.id, name: row.name))) }
            )
            #if DEBUG
            // E2E reads the text by identifier; it takes no room, so the heading stays the top of the screen.
            .overlay(alignment: .topLeading) {
                LocalListsDebugView(householdId: householdId, database: environment.database)
                    .frame(width: 1, height: 1)
                    .clipped()
            }
            #endif
            .navigationDestination(for: ShoppingRoute.self) { route in
                switch route {
                case .list(let route):
                    ListDetailScreen(
                        route: route, householdId: householdId, userId: userId, environment: environment, pantryOn: pantryOn,
                        onManageStores: { path.append(.stores) }
                    )
                case .stores:
                    StoresView(
                        model: stores, isOnline: environment.network.isOnline,
                        onOpen: { row in path.append(.store(ListRoute(id: row.id, name: row.name))) }
                    )
                case .store(let route):
                    StoreDetailScreen(route: route, householdId: householdId, environment: environment)
                }
            }
        }
    }
}

/// C5 for one store (SHOP-06). Owns its model so a re-render of the stack never resets it. A change is a direct write:
/// `store_item_order` has no `id`, so `/sync` cannot carry it (SPEC §7).
private struct StoreDetailScreen: View {
    @State private var model: StoreDetailModel
    let route: ShoppingScreen.ListRoute
    let environment: AppEnvironment

    init(route: ShoppingScreen.ListRoute, householdId: UUID, environment: AppEnvironment) {
        self.route = route
        self.environment = environment
        let auth = environment.auth
        let storeId = route.id
        _model = State(initialValue: StoreDetailModel(
            householdId: householdId, storeId: storeId, database: environment.database,
            place: { nameKey, position, samples in
                if case .success = await auth.upsertStoreItemOrder(
                    householdId: householdId, storeId: storeId, nameKey: nameKey, meanPosition: position, samples: samples
                ) { return true }
                return false
            },
            forget: {
                if case .success = await auth.deleteStoreItemOrders(storeId: storeId) { return true }
                return false
            }
        ))
    }

    var body: some View {
        StoreDetailView(model: model, name: route.name, isOnline: environment.network.isOnline)
    }
}

/// The Pantry tab: the location segment and the items (PANT-01, PANT-02, D1) with Pantry settings (D4) pushed on its
/// own stack. One `PantrySettingsModel` serves both screens, so a rename shows on the segment at once, and the items
/// model follows its locations rather than opening a second observation.
private struct PantryScreen: View {
    @State private var model: PantrySettingsModel
    @State private var items: PantryItemsModel
    @State private var usage: PantryUsageModel
    @State private var recipes: RecipesModel
    @State private var path: [PantryRoute] = []
    @Environment(\.scenePhase) private var scenePhase
    /// The shopping module is on: the item sheet shows the auto-add switch (PANT-04).
    let shoppingOn: Bool
    let environment: AppEnvironment
    let flushes: PendingFlushes
    let householdId: UUID
    let userId: UUID?

    enum PantryRoute: Hashable {
        case settings
        case eatSoon
        case usage
        case recipes
        case recipe(UUID)
    }

    init(householdId: UUID, userId: UUID?, shoppingOn: Bool, environment: AppEnvironment, flushes: PendingFlushes) {
        self.flushes = flushes
        self.shoppingOn = shoppingOn
        self.environment = environment
        self.householdId = householdId
        self.userId = userId
        let sync = environment.sync
        let auth = environment.auth
        let settings = PantrySettingsModel(
            householdId: householdId, database: environment.database, kick: { await sync.kick() },
            // PANT-13: a conversion is a direct write (the table has no id, so /sync cannot carry it).
            writeConversion: { from, to, factor in
                if case .success = await auth.upsertUnitConversion(householdId: householdId, fromUnit: from, toUnit: to, factor: factor) {
                    return true
                }
                return false
            }
        )
        _model = State(initialValue: settings)
        _usage = State(initialValue: PantryUsageModel(householdId: householdId, database: environment.database))
        _recipes = State(initialValue: RecipesModel(
            householdId: householdId, database: environment.database, userId: userId, shoppingOn: shoppingOn,
            kick: { await sync.kick() }
        ))
        _items = State(initialValue: PantryItemsModel(
            householdId: householdId, database: environment.database, locations: settings,
            // A sync run that ended also resolves the lookups queued while offline (PANT-09).
            kick: {
                await sync.kick()
                await drainBarcodeLookups(environment: environment, householdId: householdId, tables: ["pantry_item"])
            },
            // D2 History names who made a movement from the last members list read (PANT-07); "You" is the signed-in user.
            people: {
                var names: [UUID: String] = [:]
                for row in MembersCache().read(householdId: householdId) ?? [] { names[row.id] = MembersModel.displayName(row) }
                return PantryPeople(meId: userId, names: names)
            }
        ))
    }

    var body: some View {
        NavigationStack(path: $path) {
            PantryOverviewView(
                model: items, isOnline: environment.network.isOnline, shoppingOn: shoppingOn,
                onOpenSettings: { path.append(.settings) }, onOpenEatSoon: { path.append(.eatSoon) },
                makeScanner: { [items, environment] selected in
                    let api = environment.api
                    let network = environment.network
                    return items.makeScanner(
                        selected: selected, device: AVScannerDevice(), lookup: { await api.product(barcode: $0) },
                        isOnline: { network.isOnline }
                    )
                },
                photo: { [environment, householdId, userId] item in
                    AnyView(PantryPhotoHost(
                        item: item, householdId: householdId, userId: userId, environment: environment
                    ))
                },
                onOpenUsage: { path.append(.usage) }, onOpenRecipes: { path.append(.recipes) }
            )
            .navigationDestination(for: PantryRoute.self) { route in
                switch route {
                case .settings:
                    PantrySettingsView(model: model, isOnline: environment.network.isOnline)
                case .eatSoon:
                    EatSoonView(model: items, isOnline: environment.network.isOnline)
                case .usage:
                    UsageView(model: usage, isOnline: environment.network.isOnline)
                case .recipes:
                    RecipesView(model: recipes, isOnline: environment.network.isOnline, onOpen: { path.append(.recipe($0)) })
                case .recipe(let id):
                    RecipeDetailView(
                        model: recipes, recipeId: id, isOnline: environment.network.isOnline,
                        onClose: { path.removeAll { $0 == .recipe(id) } }
                    )
                }
            }
        }
        // A delete still inside its undo window is written when the person leaves the tab or the app, not dropped.
        // A household switch awaits `flushes` first; this stays as the fallback for every other way out.
        .onChange(of: shoppingOn, initial: true) { _, on in recipes.shoppingOn = on }
        // PANT-16 AC2: a tapped push or inbox row names a pantry item; its D2 sheet opens once the items are read.
        .onChange(of: environment.pushRouter.pantryItem, initial: true) { _, item in
            guard item != nil, let id = environment.pushRouter.consumePantryItem() else { return }
            items.requestOpen(id)
        }
        .onAppear { [items] in flushes.pantry = { await items.flush() } }
        .onDisappear { Task { await items.flush() } }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background { Task { await items.flush() } }
        }
    }
}

/// The Maintenance tab: a list of its screens, so far the house profile (MAINT-01), tasks (MAINT-03), assets (MAINT-02), contractors (MAINT-09) and checklists (MAINT-12). Owns its
/// models, so a re-render of the stack never resets what was typed.
private struct MaintenanceScreen: View {
    @State private var house: HouseModel
    @State private var assets: AssetsModel
    @State private var tasks: TasksModel
    @State private var contractors: ContractorsModel
    @State private var checklists: ChecklistsModel
    @State private var path: [MaintenanceRoute] = []
    let householdId: UUID
    let userId: UUID?
    let environment: AppEnvironment

    enum MaintenanceRoute: Hashable {
        case house
        case assets
        case asset(UUID)
        case tasks
        case task(UUID)
        case contractors
        case checklists
        case checklist(UUID)
    }

    init(householdId: UUID, userId: UUID?, environment: AppEnvironment) {
        self.householdId = householdId
        self.userId = userId
        self.environment = environment
        let sync = environment.sync
        _house = State(initialValue: HouseModel(
            householdId: householdId, database: environment.database, kick: { await sync.kick() }
        ))
        _assets = State(initialValue: AssetsModel(
            householdId: householdId, database: environment.database, kick: { await sync.kick() }
        ))
        _tasks = State(initialValue: TasksModel(
            householdId: householdId, database: environment.database, kick: { await sync.kick() }
        ))
        _contractors = State(initialValue: ContractorsModel(
            householdId: householdId, database: environment.database, kick: { await sync.kick() }
        ))
        // MAINT-12: templates are not in /sync, so they are read and applied through the API.
        let api = environment.api
        _checklists = State(initialValue: ChecklistsModel(
            householdId: householdId, database: environment.database,
            fetchTemplates: { householdId in
                await api.fetchTemplates(householdId: householdId).mapError { ChecklistsFailure($0) }
            },
            applyTemplate: { id, houseId, householdId in
                await api.applyTemplate(id: id, houseId: houseId, householdId: householdId).mapError { ChecklistsFailure($0) }
            },
            kick: { await sync.kick() }
        ))
    }

    var body: some View {
        NavigationStack(path: $path) {
            List {
                destination("House", icon: "house", route: .house, id: "maintenance.house")
                destination("Tasks", icon: "checklist", route: .tasks, id: "maintenance.tasks")
                destination("Assets", icon: "shippingbox", route: .assets, id: "maintenance.assets")
                destination("Contractors", icon: "person.2", route: .contractors, id: "maintenance.contractors")
                destination("Checklists", icon: "list.bullet.clipboard", route: .checklists, id: "maintenance.checklists")
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(Tokens.bg)
            .navigationTitle("Maintenance")
            .navigationBarTitleDisplayMode(.inline)
            .accessibilityIdentifier("tab.maintenance.content")
            // MAINT-08 AC1: a tapped task-due push or inbox row lands on that task, under the task list.
            .onChange(of: environment.pushRouter.task, initial: true) { _, task in
                guard task != nil, let id = environment.pushRouter.consumeTask() else { return }
                path = [.tasks, .task(id)]
            }
            // MAINT-11 AC1: a tapped warranty push or inbox row lands on that asset, under the asset list.
            .onChange(of: environment.pushRouter.asset, initial: true) { _, asset in
                guard asset != nil, let id = environment.pushRouter.consumeAsset() else { return }
                path = [.assets, .asset(id)]
            }
            .navigationDestination(for: MaintenanceRoute.self) { route in
                switch route {
                case .house:
                    HouseView(model: house, isOnline: environment.network.isOnline)
                case .assets:
                    AssetsView(model: assets, isOnline: environment.network.isOnline, onOpen: { path.append(.asset($0)) })
                case .tasks:
                    TasksView(model: tasks, isOnline: environment.network.isOnline, onOpen: { path.append(.task($0)) })
                case .contractors:
                    ContractorsView(
                        model: contractors, isOnline: environment.network.isOnline,
                        open: { url in UIApplication.shared.open(url) }
                    )
                case .checklists:
                    ChecklistsView(model: checklists, isOnline: environment.network.isOnline, onOpen: { path.append(.checklist($0)) })
                case .checklist(let id):
                    ChecklistDetailView(model: checklists, templateId: id, isOnline: environment.network.isOnline)
                case .task(let id):
                    TaskDetailView(model: tasks, taskId: id, isOnline: environment.network.isOnline)
                case .asset(let id):
                    AssetDetailView(
                        model: assets, assetId: id, isOnline: environment.network.isOnline,
                        files: { [environment, householdId, userId] row in
                            AnyView(AssetFilesHost(asset: row, householdId: householdId, userId: userId, environment: environment))
                        }
                    )
                }
            }
        }
    }

    private func destination(_ title: String, icon: String, route: MaintenanceRoute, id: String) -> some View {
        Button { path.append(route) } label: {
            HStack {
                Label(title, systemImage: icon)
                    .foregroundStyle(Tokens.text)
                Spacer()
                Image(systemName: "chevron.right").font(.footnote).foregroundStyle(Tokens.text2)
            }
            .frame(minHeight: Tokens.minTouchTarget)
        }
        .accessibilityIdentifier(id)
    }
}

/// The files area of the asset detail (MAINT-02): the CORE-11 control for this asset, photos and PDFs. Owns its model so
/// a re-render of the screen never resets an upload in progress.
private struct AssetFilesHost: View {
    @State private var model: AttachmentPicker
    let environment: AppEnvironment

    init(asset: AssetRow, householdId: UUID, userId: UUID?, environment: AppEnvironment) {
        self.environment = environment
        let network = environment.network
        _model = State(initialValue: AttachmentPicker(
            householdId: householdId, entity: .asset, entityId: asset.id, userId: userId, photoOnly: false,
            database: environment.database, api: environment.api, auth: environment.auth,
            isOnline: { network.isOnline }
        ))
    }

    var body: some View {
        AttachmentPickerView(model: model, removable: false, isOnline: environment.network.isOnline)
    }
}

/// The photo area of the pantry item sheet (PANT-10): the CORE-11 control for this item, photo only, with Remove.
/// Owns its model so a re-render of the sheet never resets an upload in progress.
private struct PantryPhotoHost: View {
    @State private var model: AttachmentPicker
    let environment: AppEnvironment

    init(item: PantryItemRow, householdId: UUID, userId: UUID?, environment: AppEnvironment) {
        self.environment = environment
        let network = environment.network
        _model = State(initialValue: AttachmentPicker(
            householdId: householdId, entity: .pantryItem, entityId: item.id, userId: userId, photoOnly: true,
            database: environment.database, api: environment.api, auth: environment.auth,
            isOnline: { network.isOnline }
        ))
    }

    var body: some View {
        AttachmentPickerView(model: model, removable: true, isOnline: environment.network.isOnline)
    }
}

/// A list's detail (SHOP-02). Owns its `ListDetailModel`, so a re-render of the stack never resets what was typed.
private struct ListDetailScreen: View {
    @State private var model: ListDetailModel
    let title: String
    let environment: AppEnvironment
    let pantryOn: Bool
    let onManageStores: () -> Void

    init(
        route: ShoppingScreen.ListRoute, householdId: UUID, userId: UUID?, environment: AppEnvironment, pantryOn: Bool,
        onManageStores: @escaping () -> Void
    ) {
        self.onManageStores = onManageStores
        self.pantryOn = pantryOn
        title = route.name
        self.environment = environment
        let sync = environment.sync
        _model = State(initialValue: ListDetailModel(
            householdId: householdId, listId: route.id, userId: userId, database: environment.database,
            // A sync run that ended also resolves the lookups queued while offline (SHOP-10).
            kick: {
                await sync.kick()
                await drainBarcodeLookups(environment: environment, householdId: householdId, tables: ["list_item"])
            }
        ))
    }

    var body: some View {
        let api = environment.api
        let network = environment.network
        let webBase: URL = environment.config.webBaseURL
        ListDetailView(
            model: model, title: title, isOnline: environment.network.isOnline, onManageStores: onManageStores,
            makeScanner: { [model] in
                model.makeScanner(
                    device: AVScannerDevice(), lookup: { await api.product(barcode: $0) }, isOnline: { network.isOnline }
                )
            },
            makeShare: { [model] in
                model.makeShare(
                    webBase: webBase, share: { await shareResult(api, listId: $0) }, stop: { await stopResult(api, listId: $0) },
                    isOnline: { network.isOnline }
                )
            },
            makeVoice: { [model] in
                model.makeVoice(recognizer: AppleSpeechRecognizer(), isOnline: { network.isOnline })
            }
        )
        // The module flag can change while the screen is open (it is read live from the household).
        .onChange(of: pantryOn, initial: true) { _, on in model.pantryOn = on }
    }
}

/// SHOP-13: the API calls of the share sheet, with `ApiFailure` reduced to what the sheet tells apart.
private func shareResult(_ api: any ApiService, listId: UUID) async -> Result<String, ShareFailure> {
    switch await api.shareList(listId: listId) {
    case .success(let url): return .success(url)
    case .failure(let failure): return .failure(failure == .network ? .network : .failed)
    }
}

private func stopResult(_ api: any ApiService, listId: UUID) async -> Result<Void, ShareFailure> {
    switch await api.stopSharing(listId: listId) {
    case .success: return .success(())
    case .failure(let failure): return .failure(failure == .network ? .network : .failed)
    }
}

/// Resolves the barcode lookups queued while offline for the open household (SHOP-10). A rename it makes is pushed by
/// the kick it asks for, which does not drain again.
private func drainBarcodeLookups(environment: AppEnvironment, householdId: UUID, tables: Set<String>) async {
    let api = environment.api
    let network = environment.network
    let sync = environment.sync
    try? await BarcodeLookupDrainer.shared.drain(BarcodeLookupDrainer.Request(
        database: environment.database, householdId: householdId, lookup: { await api.product(barcode: $0) },
        isOnline: { network.isOnline }, tables: tables, onRenamed: { await sync.kick() }
    ))
}

/// Owns the `HomeModel` for the Home tab, so a re-render of the tabs never resets it. The tabs are rebuilt (`.id`)
/// for a different household, which starts a fresh model on that household's database.
private struct HomeScreen: View {
    @State private var model: HomeModel
    /// Settings can flip a module while Home is up; the model follows.
    let household: LandingHousehold?
    let onOpenModule: (AppTab) -> Void
    let onOpenRoute: (MainTabs.HomeRoute) -> Void

    init(
        householdId: UUID, household: LandingHousehold?, environment: AppEnvironment,
        onOpenModule: @escaping (AppTab) -> Void, onOpenRoute: @escaping (MainTabs.HomeRoute) -> Void
    ) {
        self.household = household
        self.onOpenModule = onOpenModule
        self.onOpenRoute = onOpenRoute
        let sync = environment.sync
        _model = State(initialValue: HomeModel(
            householdId: householdId, modules: household.map(HomeModules.init),
            database: environment.database, kick: { await sync.kick() }
        ))
    }

    var body: some View {
        HomeView(
            model: model, onOpenModule: onOpenModule,
            onInvite: { onOpenRoute(.members) }, onOpenMembers: { onOpenRoute(.members) },
            onOpenSettings: { onOpenRoute(.settings) },
            onOpenRecentlyDeleted: { onOpenRoute(.recentlyDeleted) }, onOpenProfile: { onOpenRoute(.profile) }
        )
        .onChange(of: household) { _, household in model.modules = household.map(HomeModules.init) }
        // The household file is open by now (the session opens it before publishing the destination), unlike
        // the first kick on `SignedInView`, which can run before `open` and has nothing to pull into.
        .task { await model.refresh() }
    }
}

/// Owns the `SearchModel` for the pushed screen, so a re-render of the tabs never resets it.
private struct SearchScreen: View {
    @State private var model: SearchModel
    /// Settings can flip a module while Search is up; the model follows.
    let modules: HomeModules?
    let onOpen: (SearchTarget) -> Void

    init(householdId: UUID, environment: AppEnvironment, modules: HomeModules?, onOpen: @escaping (SearchTarget) -> Void) {
        self.modules = modules
        self.onOpen = onOpen
        _model = State(initialValue: SearchModel(
            householdId: householdId, modules: modules,
            database: environment.database, store: RecentSearchStore(householdId: householdId)
        ))
    }

    var body: some View {
        SearchView(model: model, onOpen: onOpen)
            .onChange(of: modules) { _, modules in model.modules = modules }
            .navigationTitle("Search")
            .navigationBarTitleDisplayMode(.inline)
    }
}

/// Owns the `RecentlyDeletedModel` for the pushed screen, so a re-render of the tabs never resets it.
private struct RecentlyDeletedScreen: View {
    @State private var model: RecentlyDeletedModel
    /// Settings can flip a module while this is up; the model follows.
    let modules: HomeModules?

    init(householdId: UUID, environment: AppEnvironment, modules: HomeModules?) {
        self.modules = modules
        let sync = environment.sync
        _model = State(initialValue: RecentlyDeletedModel(
            householdId: householdId, modules: modules, database: environment.database, kick: { await sync.kick() }
        ))
    }

    var body: some View {
        RecentlyDeletedView(model: model)
            .onChange(of: modules) { _, modules in model.modules = modules }
            .navigationTitle("Recently deleted")
            .navigationBarTitleDisplayMode(.inline)
    }
}

/// Owns the `InboxModel` for the pushed screen, so a re-render of the tabs never resets it.
private struct InboxScreen: View {
    @State private var model: InboxModel
    let pantryOn: Bool
    let maintenanceOn: Bool
    let onOpen: (Inbox.Target) -> Void

    init(householdId: UUID, environment: AppEnvironment, pantryOn: Bool, maintenanceOn: Bool, onOpen: @escaping (Inbox.Target) -> Void) {
        self.pantryOn = pantryOn
        self.maintenanceOn = maintenanceOn
        self.onOpen = onOpen
        let sync = environment.sync
        let push = environment.push
        _model = State(initialValue: InboxModel(
            householdId: householdId, pantryOn: pantryOn, maintenanceOn: maintenanceOn, database: environment.database,
            kick: { await sync.kick() },
            pushStatus: { await push.status() }, enablePush: { await push.enable() }
        ))
    }

    var body: some View {
        InboxView(model: model, onOpen: onOpen)
            .onChange(of: pantryOn) { _, on in model.pantryOn = on }
            .onChange(of: maintenanceOn) { _, on in model.maintenanceOn = on }
            .navigationTitle("Notifications")
            .navigationBarTitleDisplayMode(.inline)
    }
}

/// Owns the `NotificationPrefsModel` for the pushed screen, so a re-render of the tabs never resets it.
private struct NotificationPrefsScreen: View {
    @State private var model: NotificationPrefsModel
    /// Settings can flip a module while this is up; the model follows.
    let modules: HomeModules?

    init(householdId: UUID, userId: UUID, environment: AppEnvironment, modules: HomeModules?) {
        self.modules = modules
        let sync = environment.sync
        _model = State(initialValue: NotificationPrefsModel(
            householdId: householdId, userId: userId, modules: modules, database: environment.database,
            kick: { await sync.kick() }
        ))
    }

    var body: some View {
        NotificationPrefsView(model: model, openURL: { UIApplication.shared.open($0) })
            .onChange(of: modules) { _, modules in model.modules = modules }
            .navigationTitle("Notifications")
            .navigationBarTitleDisplayMode(.inline)
    }
}

/// Owns the `MembersModel` for the pushed screen, so a re-render of the tabs never resets it.
private struct MembersScreen: View {
    let environment: AppEnvironment
    @State private var model: MembersModel

    init(householdId: UUID, session: SessionModel, environment: AppEnvironment) {
        self.environment = environment
        let network = environment.network
        _model = State(initialValue: MembersModel(
            householdId: householdId,
            // Members is only reachable signed in; the nil-UUID fallback never matches a row.
            meId: session.userId ?? UUID(uuidString: "00000000-0000-0000-0000-000000000000")!,
            api: environment.api,
            cache: MembersCache(),
            isOnline: { network.isOnline },
            onLeft: { [session] in session.leftHousehold() }
        ))
    }

    var body: some View {
        MembersView(
            model: model, api: environment.api, isOnline: environment.network.isOnline,
            webBaseURL: environment.config.webBaseURL
        )
    }
}

/// Owns the `HouseholdSettingsModel` for the pushed screen, so a re-render of the tabs never resets it.
private struct HouseholdSettingsScreen: View {
    let environment: AppEnvironment
    @State private var model: HouseholdSettingsModel

    init(householdId: UUID, session: SessionModel, environment: AppEnvironment) {
        self.environment = environment
        let network = environment.network
        _model = State(initialValue: HouseholdSettingsModel(
            householdId: householdId,
            // Settings is only reachable signed in; the nil-UUID fallback never matches a row.
            userId: session.userId ?? UUID(uuidString: "00000000-0000-0000-0000-000000000000")!,
            api: environment.api,
            cache: HouseholdCache(),
            isOnline: { network.isOnline },
            onHouseholdChanged: { [session] in session.updateHousehold($0) },
            onLeft: { [session] in session.leftHousehold() }
        ))
    }

    var body: some View {
        HouseholdSettingsView(model: model, isOnline: environment.network.isOnline)
    }
}

/// Owns the `SwitcherModel` for one presentation of the B3 sheet.
private struct SwitcherSheet: View {
    @State private var model: SwitcherModel
    let onDismiss: () -> Void
    let onCreateOrJoin: () -> Void

    init(
        userId: UUID, session: SessionModel, environment: AppEnvironment, flushes: PendingFlushes,
        onDismiss: @escaping () -> Void, onCreateOrJoin: @escaping () -> Void
    ) {
        self.onDismiss = onDismiss
        self.onCreateOrJoin = onCreateOrJoin
        let network = environment.network
        let currentId = session.currentHouseholdId
        _model = State(initialValue: SwitcherModel(
            userId: userId, currentId: currentId,
            current: currentId.flatMap { HouseholdCache().read(userId: userId, householdId: $0) },
            api: environment.api, cache: HouseholdsCache(), database: environment.database,
            isOnline: { network.isOnline },
            perform: { [session, flushes] id, openSettings in
                // Commit deletes still inside their undo window to this household before the next one opens.
                await flushes.run()
                try await session.switchTo(id, openSettings: openSettings)
            }
        ))
    }

    var body: some View {
        SwitcherView(model: model, onDismiss: onDismiss, onCreateOrJoin: onCreateOrJoin)
    }
}

#if DEBUG
/// E2E only: the local `shopping_list` rows of the open household, so isolation between households is visible.
private struct LocalListsDebugView: View {
    let householdId: UUID
    let database: HouseholdDatabase
    @State private var names: [String] = []

    var body: some View {
        Text(names.joined(separator: ", "))
            .foregroundStyle(Tokens.text2)
            .accessibilityIdentifier("shopping.local-lists")
            .task(id: householdId) {
                // The switch opens the database before the destination changes, but a launch may still be opening it.
                for _ in 0..<20 {
                    if let lists = try? await database.lists(), await database.current == householdId {
                        names = lists.map(\.name)
                        return
                    }
                    try? await Task.sleep(for: .milliseconds(100))
                }
            }
    }
}
#endif

extension ChecklistsFailure {
    /// How the Checklists screen words an `ApiService` failure.
    init(_ failure: ApiFailure) {
        switch failure {
        case .network: self = .offline
        case .notFound: self = .notFound
        case .moduleDisabled: self = .moduleDisabled
        default: self = .other
        }
    }
}

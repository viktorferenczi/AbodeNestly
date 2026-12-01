# AbodeNestly — Design Plan

Platform-neutral plans for every screen. Each client renders them with native idioms (SwiftUI, Material 3, web components in `ui/`) but keeps the same information, states and interactions, so stories, component tests and e2e journeys can reference one plan.

---

## Part A — Design system

### A1. Principles
1. **One-handed, in-store, in a hurry.** Primary actions are reachable with a thumb; text input is the last resort.
2. **Calm.** Few colours, generous spacing, no decoration that does not carry meaning.
3. **Never block.** No modal confirm dialogs for destructive actions; use undo. No spinners over content; show cached data with a status indicator.
4. **Same words everywhere.** Terminology table below is binding.

### A2. Terminology
| Term | Meaning | Don't say |
|---|---|---|
| Household | The shared account | Family, home, group |
| Member | A person in a household | User (in UI) |
| List | A shopping list | Cart, basket |
| Item | A line on a list or in the pantry | Product, entry |
| Check off | Mark a list item as bought | Complete, tick |
| Location | Fridge/freezer/pantry/custom | Storage, place |
| Eat soon | Items expiring within 7 days | Expiring |
| Low | Pantry item at/below threshold | Out of stock |
| Asset | A thing in the house that needs upkeep | Equipment, device |
| Task | A one-off or recurring maintenance job | Chore, reminder |
| Log entry | A record that a task was done | History item |

### A3. Colour tokens (light / dark)
| Token | Light | Dark | Use |
|---|---|---|---|
| `bg` | #FAF8F5 | #121110 | App background |
| `surface` | #FFFFFF | #1C1A18 | Cards, sheets |
| `surface-2` | #F1EDE7 | #262320 | Inset areas, chips |
| `text` | #1C1A18 | #F2EFEA | Primary text |
| `text-2` | #6B655E | #A8A197 | Secondary text |
| `line` | #E4DFD7 | #2E2B27 | Dividers |
| `accent` | #2F6B5A | #6FB79F | Primary actions, links (hearth green) |
| `accent-bg` | #E3F0EB | #1E3A32 | Selected, badges |
| `warn` | #B8741A | #E0A449 | Eat soon, low stock |
| `danger` | #B3402F | #E06A58 | Overdue, destructive |
| `shopping` | #2F6B5A | #6FB79F | Module colour |
| `pantry` | #B8741A | #E0A449 | Module colour |
| `maintenance` | #3F5E8C | #86A7D6 | Module colour |

Module colour is used only on the tab icon, screen title accent and badges, so a disabled module leaves no colour behind.

### A4. Typography
System fonts (SF Pro / Roboto / system-ui). Scale: Title 28/34 semibold, Heading 20/26 semibold, Body 17/22, Secondary 15/20, Caption 13/18. Dynamic Type / font scaling respected up to 200 %.

### A5. Spacing and shape
4-pt grid. Screen padding 16. Card radius 12, chip radius 999, sheet radius 20 top. Minimum touch target 48 × 48.

### A6. Shared components
| Component | Spec |
|---|---|
| `TopBar` | Title, optional back, up to 2 actions, `SyncStatusChip` on list screens |
| `SyncStatusChip` | `idle` hidden · `syncing` spinner 14 px + "Syncing" · `offline` cloud-off + "Offline" · `pending N` cloud-up + "N to sync". Tap opens Sync sheet |
| `Tabs` | Bottom tabs: Shopping, Pantry, Maintenance, Home (core). Hidden for disabled modules; if only one module is on, that tab is the start screen |
| `ListRow` | Leading control (checkbox/icon), title, subtitle (secondary), trailing (badge/qty/chevron). Swipe left: delete (with undo). Swipe right: contextual (check, +1, done). Android: `:ui` `ListRow` holds title, subtitle, trailing, tap and long-press; the swipe wraps it in the screen |
| `Badge` | Small chip: "from pantry", "for: Boiler service", "Low", "Eat soon", "Overdue" |
| `Sheet` | Bottom sheet for add/edit; drag to dismiss; primary button pinned at bottom |
| `QuickAddBar` | Sticky input at bottom of a list: text field + mic + barcode + add. Autocomplete above it. Android: `:ui` `QuickAddBar` (field, Add, stacked suggestions; the barcode button since SHOP-10-android and the mic button since SHOP-14-android, each shown only when its hook is given) |
| `Stepper` | − value + with long-press repeat; used for quantities. Web: the value is an editable decimal field (0.5 kg works); iOS: `QuantityStepper`, same field on the decimal pad; Android: `QuantityStepper` in `:ui`, same field on the decimal keyboard, taps only (no long-press repeat); + on empty gives 1, − from 1 or below clears |
| `EmptyState` | Illustration-free: one sentence of purpose, one primary button (Android: `:ui` `EmptyState`) |
| `UndoToast` | 5 s, "Deleted Milk · Undo"; stacks newest on top |
| `OfflineBanner` | Only on screens that need network (core settings): "You're offline. Connect to change household settings." |
| `SearchField` | Debounced 150 ms, local only |
| `DatePicker` | Date-only for `expires_at`, `done_at`, `next_due` |
| `MoneyField` | Locale currency, decimal input, never spinner |
| `RRulePicker` | Presets: Weekly, Monthly, Every 3 months, Twice a year, Yearly, Custom (interval + unit). Shows "Next: 12 Mar 2027" |

_Web deviation (CORE-05-web): the tab bar also has an always-visible Profile tab after Home (B7 is the only in-shell route to sign-out), so with every module off the tabs are Home and Profile._

_Web deviation (CORE-03-web): `Sheet` dismisses via Close, Esc and backdrop tap only; drag-to-dismiss is not built yet. It traps focus and makes the page behind inert._

### A7. Screen plan format
Each screen below has: **Route**, **Purpose**, **Layout** (top → bottom), **States** (each must have a component test), **Interactions** (each must have a component test; primary one has e2e), **Offline**, **Module gating**.

---

## Part B — Core screens

### B1. Sign in
- Route: `/signin` · Purpose: get a session.
- Layout: wordmark · "Sign in to AbodeNestly" · email field + "Send magic link" · divider "or" · Sign in with Apple · Sign in with Google · legal line.
- States: `idle` · `sending` (button spinner) · `link-sent` (replaces form: "Check your email", resend after 30 s) · `error` (inline message under field) · `offline` (buttons disabled, banner).
- Interactions: submit email → `link-sent`; tap Apple/Google → provider flow → B2 or last household; deep link from magic link → session.
- Offline: not usable. · Gating: none.

### B2. Welcome (no household yet)
- Route: `/welcome` · Purpose: create or join.
- Layout: greeting with display name · card "Create a household" (name field + button) · card "Join with a code" (code field + button) · sign-out link.
- States: `idle` · `creating` · `joining` · `error-invalid-code` · `offline` (banner, buttons disabled).
- Interactions: create → B4 of new household with defaults seeded; join → B4.
- Offline: not usable. · Gating: none.

### B3. Household switcher
- Route: sheet from any TopBar title tap · Purpose: switch households (CORE-07).
- Layout: list of households (name, role, pending-sync count) · current one checked · "Create or join another" row.
- States: `one-household` (sheet still opens, shows create/join) · `many` · `switching` (progress while DB opens).
- Interactions: tap → closes DB, opens target DB, lands on same tab; long-press → B5.
- Offline: works (local DBs). · Gating: none.

### B4. Home tab
- Route: `/home` · Purpose: overview and entry to core settings.
- Layout: TopBar "Test Home ▾" · "Today" card: counts (eat soon, low, due tasks) each tapping into its module view; cards hidden for disabled modules · Activity feed (last 20 rows of the last 30 days, CORE-08) · footer links: Members, Settings, Recently deleted.
- States: `empty-activity` · `populated` · `all-modules-off` (shows only settings prompt).
- Interactions: tap count → module view; pull to refresh → `kick()`.
- Offline: works. · Gating: cards per module.

### B5. Household settings
- Route: `/household` · Purpose: name, modules, danger zone (CORE-05).
- Layout: name field (owner) · "Modules" section with three switches + one-line description each · currency picker · "Leave household" (any role; the last owner is refused by the DB) / "Delete household" (owner, requires typing name).
- States: `owner` · `member` (read-only fields) · `offline` (banner, switches disabled) · `saving`.
- Interactions: toggle module → PATCH → tabs update immediately; leave → confirm sheet → B2 or switcher.
- Deferred: "Delete household" (owner) waits until SPEC defines an endpoint and what "deleted" hides.
- Offline: read-only. · Gating: none. iOS: a `UserDefaults` snapshot (`abodenestly.household.<user_id>.<household_id>`) until iOS sync exists. Android: the offline snapshot is a DataStore entry keyed by user and household (`abodenestly.household.<user_id>.<household_id>`); Delete is still deferred; until X7/NavHost the entry point is a Settings button on Home.

### B6. Members & invites
- Route: `/household/members` · Purpose: CORE-03, CORE-04.
- Layout: member rows (avatar, name, role, "you") with overflow menu (owner: make owner, remove) · "Invite" button → sheet: code (large, copyable), share link button, expiry, uses left, "New code".
- States: `owner` · `member` (no actions) · `invite-sheet` · `offline`.
- Interactions: remove → undo toast 5 s then DELETE; make owner → immediate (online only); leave → undo toast 5 s then DELETE; last owner leave blocked with message; share → system share sheet.
- Offline: read-only. · Gating: none. Web: until web sync exists, the offline list is a localStorage snapshot of the last fetch (`abodenestly:members:<household_id>`). iOS: a `UserDefaults` snapshot (`abodenestly.members.<household_id>`) until iOS sync exists.
- Android (CORE-04): the overflow is a `DropdownMenu` labelled "More actions for <name>"; the 5 s undo toast is a Snackbar-styled surface (live region) timed by the view model; the offline list is a DataStore snapshot; avatars show initials only.

### B7. Profile
- Route: `/profile` · Purpose: CORE-06.
- Layout: avatar (tap to change) · display name field · email (read-only) · notification preferences link (B9) · sign out.
- States: `idle` · `uploading-avatar` · `offline` (avatar upload queued, name edit allowed).
- Offline: name edit via outbox. · Gating: none.
- _Web (CORE-06-web): until web sync exists, the outbox is a localStorage queue drained by a direct SDK update when online, and a queued avatar is held in memory only (lost if the tab reloads while offline)._
- _iOS (CORE-06-ios): reached from the Home tab's "Profile" link. Until iOS sync exists (SHOP-08), the outbox is a `UserDefaults` queue (`abodenestly.outbox.profile.<uid>`) drained by a direct update when online, and a picked photo (downscaled to ≤ 512 px JPEG) is kept on disk under `Application Support/pending-avatar/<uid>.jpg`, so it survives a relaunch. The email comes from the auth session, not the profile row._

### B8. Search
- Route: `/search` (TopBar magnifier) · Purpose: CORE-09.
- Layout: SearchField autofocus · results grouped by module (section headers with module colour) · each row navigates to the entity.
- States: `empty-query` (recent searches) · `no-results` · `results`.
- Offline: works. · Gating: sections per module.
- _Android (CORE-09-android): the magnifier is a TopBar action on the Home tab (content description "Search"), and Search is a flag over the shell like Members/Settings (system Back closes it). No entity screens exist yet, so a result row only switches to its module's tab (`SearchEvent.Open(SearchTarget{module, table, id, listId?})`); the typed target is what the entity screens will consume. Recent searches (last 8 per household, newest first, case-insensitive dedupe, recorded when a result is opened or a search with results is submitted) live in DataStore under `abodenestly.search.<household_id>`. The local tables for list_item, pantry_item, recipe, asset, maint_task, store, location and contractor are minimal (id, household_id, name/title, deleted_at, plus list_id on list_item) until the module stories widen them; the Room version is 3. The DAOs return the household's live rows and `Search.group` does the (locale-insensitive) name match._
- _iOS (CORE-09-ios): a result row only switches to its module's tab (`SearchTarget {module, table, id, listId?}`, the typed target the entity screens will consume). Recent searches (last 8 per household, newest first, case-insensitive dedupe, recorded when a result is tapped or Return is pressed with results) live in `UserDefaults` under `abodenestly.search.<householdId>`. The magnifier (accessibility label "Search") is a TopBar action that pushes Search onto the Home tab; it is hidden when no module flags are known for the household, i.e. offline with no cached household. Search reads minimal local `list_item`, `pantry_item`, `recipe`, `asset`, `maint_task` (`title`), `store`, `location`, `contractor` tables (migration v3), which the module stories widen._

_Deviation (CORE-09): the module list stories do not exist yet, so a result row opens a placeholder at its DESIGN path on web (`/shopping/:listId?item=:id`, `/shopping/stores/:id`, `/pantry?item=:id`, `/pantry/settings`, `/pantry/recipes/:id`, `/maintenance/assets/:id`, `/maintenance/tasks/:id`, `/maintenance/contractors`) and switches to the module's tab on iOS and Android. Recent searches (last 8 per household, newest first) are stored on the device: `abodenestly:search:<householdId>` (web localStorage), `abodenestly.search.<householdId>` (iOS UserDefaults, Android DataStore). The magnifier is a TopBar action on every web tab screen once the household is ready (beside the profile name) and on Home on iOS and Android._

### B9. Notification preferences
- Route: `/profile/notifications` · Purpose: CORE-12.
- Layout: switches per type (Eat soon, Low stock, Task due, Warranty, Activity) per household · "System notification settings" link.
- States: `idle` · `permission-denied` (banner explaining system settings).
- Offline: via outbox. · Gating: rows hidden for disabled modules.
- Platform notes: **All:** one switch per type for the current household (`enabled` defaults to true: no row means on, rows are never deleted). Rows of a disabled module are hidden (Eat soon, Low stock need pantry; Task due, Warranty need maintenance); Activity always shows. A toggle is one local transaction (upsert the local `notification_pref` row + queue an outbox upsert) followed by `sync.kick()`. The outbox `row_id` is a UUID v5 (RFC 4122 URL namespace `6ba7b811-9dad-11d1-80b4-00c04fd430c8`, name `abodenestly:notification_pref:<user_id>:<household_id>:<type>`, all lowercase) because the table has no `id`; the same value on every platform, pinned by a golden-value test on each. `data` is `{user_id, household_id, type, enabled}`; SHOP-08-api keys the row off `data`. `notification_pref` is not in SPEC's `SyncTable` yet, so nothing drains this outbox row until SHOP-08-api accepts the table (assumption stated in the CORE-12 PR). Local tables: Dexie v5 `[user_id+household_id+type]`, GRDB `v5`, Room v5. **Web:** reached from the Profile link; the Shell TopBar owns the page title, so the screen shows an h2. Browsers have no deep link to their notification settings (platform deviation), so "System notification settings" is a button: while the permission is `default` it calls `Notification.requestPermission()`, otherwise it shows help text on where to change it in the browser's site settings; a browser without the Notification API gets a short "not supported" line and no banner. The banner is a `role="status"` paragraph when `Notification.permission === 'denied'`. **iOS:** pushed from Profile; the link opens `UIApplication.openNotificationSettingsURLString`; the permission is read from `UNUserNotificationCenter` on appear and whenever the scene becomes active. **Android:** reached from Profile (a flag over it with its own Back button, like Recently deleted); the permission is `NotificationManagerCompat.areNotificationsEnabled()`, re-read on resume; the link fires `Settings.ACTION_APP_NOTIFICATION_SETTINGS`.

### B10. Notification inbox
- Route: `/inbox` (bell in Home TopBar) · Purpose: in-app list of notifications.
- Layout: rows (icon by type, title, body, time), unread bold · "Mark all read".
- States: `empty` · `populated`.
- Offline: works. · Gating: none.

### B11. Recently deleted
- Route: `/deleted` · Purpose: CORE-10.
- Layout: segmented by module · rows with "Restore" and days left.
- States: `empty` · `populated`.
- Offline: restore via outbox (`upsert` with `deleted_at: null`). · Gating: segments per module.
- Platform notes: **All:** the module tables are those of CORE-09 search (`shopping_list` is out until SHOP-01). Days left = 30 − whole days since `deleted_at`; rows at 0 or below are hidden client-side because the purge sends no tombstone. Restore sends a partial `data` of `{"deleted_at": null}` so a newer rename is not overwritten. Entry: "Recently deleted" link after Settings in the B4 footer. **Web:** the Shell's TopBar owns the page title, so the screen shows an h2 heading; the outbox row keeps the SPEC §6.2 envelope in its `payload`. **iOS:** reached from the Home footer link "Recently deleted" (after Settings), pushed on the Home stack; segments are a `Picker(.segmented)`; Restore is one local transaction (row + outbox) followed by `sync.kick()`. **Android:** the screen has its own "Recently deleted" heading and the app's Back button (no TopBar owns the title); segments are a Material 3 `SingleChoiceSegmentedButtonRow`; a selected segment with no rows shows a one-line note. The outbox row is written directly by `DatabaseRegistry.restore` with `data` `{"deleted_at":null}` (no outbox writer exists before SHOP-08).

### B12. Sync sheet
- Route: from SyncStatusChip · Purpose: transparency and recovery.
- Layout: status line · "Pending changes: N" · "Failed changes: M" with list (table, action, reason) and "Retry" / "Discard" · "Sync now".
- States: `idle` · `pending` · `failed`.
- Offline: works.
- Web: the chip sits in the shell's top bar on every screen (not only list screens) and the sheet lives in `web/src/sync/`, because it also shows core writes. Failed changes: Retry puts the change back in the queue; Discard removes it and the local row it created, then pulls the server's version.
- iOS: the chip sits in the global `TopBar` before the icon actions (it does not count toward their two) on every signed-in screen, and the sheet (`Core/Sync`) is a medium/large detent sheet, because it also shows core writes. Status line: "Up to date" · "Syncing…" · "Offline — changes will sync when you're back online". Failed rows read `<table> · save|delete|adjust · Couldn't save: <reason>`; Retry and Discard behave as on web, and there is no separate banner for failed changes.
- Android: same rules as iOS. The chip sits in the global `TopBar` before the action icons on every signed-in screen (a 48 dp target, cloud icons drawn in `:ui`), and the sheet (`:core`, `core/sync/`) is a Material 3 modal bottom sheet, because it also shows core writes. Status line and failed-row wording as on iOS; there is no separate banner for failed changes (the skill's earlier "dismissible banner" line was dropped). Background sync is a 15-minute `WorkManager` job plus one extra pass when the app leaves the foreground with writes queued.

---

## Part C — Shopping screens

### C1. Lists overview
- Route: `/shopping` · Purpose: SHOP-01, SHOP-11.
- Layout: TopBar "Shopping" + SyncStatusChip + "+" · sections: Lists (rows: name, store chip, "3 of 12", pantry badge count), Templates, Archived (collapsed) · FAB "New list".
- States: `empty` (EmptyState "Make your first list") · `populated` · `offline`.
- Interactions: tap → C2; swipe left archive (undo); "+" → sheet: name, store picker, "Template" switch.
- Offline: full. · Gating: tab hidden when off.
- Web (SHOP-01-web): the Shell bar owns the h1, so the screen shows an h2 "Shopping" with the "+" beside it. The sheet has a Template switch since SHOP-11-web, and rows have no pantry badge until SHOP-16. Archived rows offer Restore, and swipe left there deletes with the same 5 s undo; every swipe also exists as a button.
- Web (SHOP-11-web): the new-list sheet has a "Template" switch (`role="switch"`, off by default) that writes `is_template`; the list then shows under Templates, not Lists, and opens C2 like any list. A template's C2 shows a "Template" caption under the name, and its "⋯" List actions menu is always visible, with "Add all to list" first ("Clear checked" stays conditional). "Add all to list" opens an "Add all to…" sheet of the household's active non-template lists, oldest first, or "Make a list first" when there is none. Picking one copies every live template item (checked or not) as a fresh unchecked item in a single local transaction, with a plain "Added N items to <list>" message (no Undo); there is no dedupe against items already on the target. An empty template writes nothing and says "Nothing to add: this template is empty".
- iOS (SHOP-01-ios): the global `TopBar` keeps the household name, so the screen has its own "Shopping" heading with the "+" beside it, and a "New list" button at the bottom of a populated overview. Swipe left archives with a 5 s `UndoToast` (the write waits for the window; leaving the screen or sending the app to the background writes what is waiting; a write that cannot be stored shows "Could not save the change. Try again." under the heading). Archived is a collapsed disclosure group; its rows offer Restore and swipe-left Delete (same 5 s undo), and every swipe also exists as a VoiceOver action. Offline shows a note under the heading; nothing else changes. The new-list sheet has name, store (the picker only when the household has stores) and, since SHOP-11-ios, a Template switch. After saving, the list opens its detail (C2). Lists and stores are read straight from the local database (`HouseholdDatabase.observeShoppingLists`).
- iOS (SHOP-11-ios): same rules as Web (SHOP-11-web). The new-list sheet's "Template" `Toggle` is off by default and writes `is_template`; the list then shows under Templates and opens C2 with a "Template" caption under the navigation bar. A template's "List actions" menu is always there, with "Share" (SHOP-13-ios) and then "Add all to list" ("Clear checked" stays conditional; a normal list never offers Add all). It opens an "Add all to…" sheet of the active non-template lists, oldest first, or "Make a list first". Picking one copies every live item (checked or not) as a fresh unchecked item in one `HouseholdDatabase.upsertAll` transaction (one outbox upsert per item, none for the template, each `created_at` one millisecond after the previous so the template's order holds locally), kicks sync once, and shows "Added N items to <list>" as a plain status line that clears after 5 s (no Undo). An empty template writes nothing and says "Nothing to add: this template is empty"; a failed copy keeps the sheet open with "Could not add the items. Try again.".
- Android (SHOP-01-android): same rules as iOS. The global `TopBar` stays above, so the screen has its own "Shopping" heading with the "+" beside it, and an extended FAB "New list" on a populated overview. Swipe left (`SwipeToDismissBox`) archives with a 5 s `UndoToast` (the write waits for the window; leaving the screen or `ON_STOP` writes what is waiting; a write that cannot be stored shows "Could not save the change. Try again." under the heading). Archived is collapsed; its rows offer Restore (button, or swipe right) and swipe-left Delete (same 5 s undo). Every swipe is also a TalkBack custom action and an entry in the row's long-press menu. Offline shows an `OfflineBanner` under the heading and nothing else changes. The new-list sheet (`ModalBottomSheet`) has name, focused on open, and store (the picker only when the household has stores), and, since SHOP-11-android, a Template switch; Save is off while the name is blank. After saving, the list opens its detail (C2). There is no NavHost yet, so opening a list is a saved flag inside `ShoppingTab` with a back handler until the tab shell (X7). Lists, counts and stores are read from the local database (`DatabaseRegistry.observeListOverview`).
- Android (SHOP-11-android): same rules as Web (SHOP-11-web) and iOS (SHOP-11-ios). The new-list sheet's "Template" `Switch` (the whole row toggles, tag `newlist.template`) is off by default and writes `is_template`; the list then shows under Templates and opens C2 with a "Template" caption under the name. A template's "List actions" overflow is always there, with "Add all to list" first ("Clear checked" stays conditional; a normal list never offers Add all); the menu's contents come from the pure `Templates.actions(isTemplate, hasChecked)`. It opens an "Add all to…" `ModalBottomSheet` of the active non-template lists, oldest first, or "Make a list first". Picking one copies every live item (checked or not) as a fresh unchecked item in one `DatabaseRegistry.upsertAll` transaction (one outbox upsert per item, none for the template, each `created_at` one millisecond after the previous so the template's order holds locally), kicks sync once, and shows "Added N items to <list>" as a plain status line that clears after 5 s (no Undo). An empty template writes nothing and says "Nothing to add: this template is empty"; a failed copy keeps the sheet open with "Could not add the items. Try again.". The status line is a polite TalkBack live region, and the sheet's error is an assertive one.

### C2. List detail  ← the most used screen
- Route: `/shopping/:listId` · Purpose: SHOP-02…09, 12, 16, 17.
- Layout: TopBar list name (tap → rename), store chip (tap → store picker), overflow (Share, Clear checked, Template actions, Archive) · unchecked items sorted per SHOP-06/07, each `ListRow`: checkbox, name, qty+unit, note, badges (from pantry / for: task), last price · divider "Checked (n)" collapsible · checked items dimmed · `QuickAddBar` sticky at bottom.
- States: `empty` (QuickAddBar focused, hint "Try: 2 l milk") · `populated` · `all-checked` (celebration line + "Clear checked") · `offline` · `pending-sync` · `reordering` (drag handles visible).
- Interactions: tap checkbox → check with undo toast; tap row → C3; long-press → drag reorder (sets `manual_position`, teaches order); check a pantry-sourced item → inline prompt "Restock pantry? [Yes] [No]" (X2, only if pantry on); swipe left → delete with undo; add via text / mic (C6) / barcode (C7); pull to refresh.
- Offline: full. · Gating: pantry prompt and badges only if pantry on; task badge only if maintenance on.
- Web (SHOP-02-web): the Shell bar owns the h1, so the screen shows an h2 with the list name, a back link "Shopping" and the store chip (no rename or swipe-delete until their stories). Items show name, qty+unit and note (SHOP-03-web), oldest first; tapping a row opens C3; checked items sit in a collapsed "Checked (n)", newest first. The `QuickAddBar` has a "Scan barcode" button since SHOP-10-web (opens C7) and a "Voice add" mic button since SHOP-14-web (opens C6), and suggestions come from the household's own list items (live, or checked at some point). The empty hint is "Try: 2 l milk" (it was "Add your first item" until SHOP-14-web). An unknown or deleted list shows "This list is gone".
- iOS (SHOP-02-ios): the global `TopBar` stays above, so the list name is the inline navigation title, with the store chip under it (a button since SHOP-05-ios). Items show name, qty+unit and note (SHOP-03-ios), oldest first, and tap opens C3; there is no swipe-delete yet. Items checked on another device sit in a collapsed "Checked (n)" group whose rows open C3 too. The `QuickAddBar` is pinned above the keyboard with suggestions stacked above the field (at most five, from the household's own list items); it has a "Scan barcode" button since SHOP-10-ios (opens C7) and a "Voice add" mic button (`mic`, beside it) since SHOP-14-ios (opens C6). The bar has a Details button (C3 `new`). Tapping a suggestion adds it; Return and Add add exactly the typed text, never an auto-picked suggestion. The field keeps focus after each add. The empty hint is "Try: 2 l milk" (it was "Add your first item" until SHOP-14-ios). A write that cannot be stored shows "Could not save the change. Try again." under the title. An unknown or deleted list shows "This list is gone".
- Assistant (SHOP-15-ios): no screen; the list row it creates is C2's. "Add to Shopping List" is an App Intent in the app target (`openAppWhenRun` off, so Siri runs it in the background in the app's process). Phrases: "Add to my shopping list in AbodeNestly", "Add to AbodeNestly shopping list", "Add an item in AbodeNestly"; Siri then asks "What do you want to add?" (a phrase cannot carry a free-text item), and the Shortcuts app can fill Item with the whole sentence. The text goes through `VoiceAdd.parse`, so "2 litres of milk" keeps its quantity and unit. Target: the last opened household's list named "Groceries" (any case), else its oldest active non-template list. The write is the Quick add write (`QuickAdd.write`: local row and outbox entry in one transaction), then sync is kicked; offline it simply waits. Replies: "Added Milk to Groceries."; "I didn't catch an item. Nothing was added."; "Shopping is turned off for this household. Nothing was added." (the local household row says `module_shopping` is false; a row not pulled yet is trusted and the server answers `module_disabled`); "Open AbodeNestly and sign in first." (no session or no household); "There's no shopping list to add to."; "Couldn't add that. Try again in the app.". Choosing another household or list is not offered.
- Assistant (SHOP-15-android): no screen; the list row it creates is C2's. A Google Assistant App Action: `res/xml/shortcuts.xml` declares `actions.intent.CREATE_ITEM_LIST`, whose intent targets `AssistantAddActivity` (a translucent, exported, `noHistory` activity that is never shown and never opens the main UI). Unlike Siri, the Assistant passes the item in the same sentence ("Hey Google, add milk to my shopping list in AbodeNestly"): `itemList.itemListElement.name` arrives as extra `item`; `itemList.name` (extra `list`) is ignored. Same rules as the iOS line above: `VoiceAdd.parse`, the last opened household, "Groceries" (any case) else the oldest active non-template list, the Quick add write (`QuickAdd.row` and `addItem`: local row and outbox entry in one transaction), then sync is kicked; the same replies, shown as a Toast because a launch-intent App Action has no spoken reply channel. No session or no last household gives the sign-in reply. Choosing another household or list is not offered.
- Android (SHOP-02-android, SHOP-03-android): same rules as iOS. The global `TopBar` stays above, so the screen has a Back button, the list name as its title and the store chip under it (a button since SHOP-05-android). Items show name, qty+unit and note (SHOP-03-android), oldest first, and tapping a row opens C3 (read as one TalkBack node, "Milk, 2 l, lactose free"); there is no swipe-delete yet. Checked items sit in a collapsed "Checked (n)" group, newest first, dimmed and announced as "Checked" to TalkBack; their rows open C3 too. The `QuickAddBar` has a Details button (C3 `new`). A deleted item hides at once under a 5 s `UndoToast` stack above the bar. The `QuickAddBar` appears once the first local read has shown the list (never for a missing list) and is pinned at the bottom above the keyboard (`imePadding`) with suggestions stacked above the field (at most five, from the household's own list items); it has a "Scan barcode" button since SHOP-10-android (opens C7; content description "Scan barcode", drawn as a small vector because material-icons-extended is not a dependency) and a "Voice add" mic button since SHOP-14-android (see C6). Tapping a suggestion adds it; Done on the keyboard and the Add button add exactly the typed text, never an auto-picked suggestion. The field keeps focus after each add. The empty hint is "Try: 2 l milk" (it was "Add your first item" until SHOP-14-android), and the empty state opens with the bar focused. Offline shows an `OfflineBanner` and adding still works. A write that cannot be stored shows "Could not save the change. Try again." under the title and keeps the text. An unknown or deleted list shows "This list is gone". Archived lists open and accept adds. Read from the local database (`DatabaseRegistry.observeListDetail`).
- Web (SHOP-04-web): each row has a checkbox. Checking writes after the 5-second undo window (nothing is written if Undo is tapped); until then the item stays in place, ticked and struck through, with a "Checked Milk · Undo" toast, and then moves to "Checked (n)". Unchecking (tap a ticked box in the group) writes at once with no toast. A "⋯" button (List actions) next to the list name holds "Share" (SHOP-13-web, opens C8), "Add all to list" on a template and "Clear checked" when something is checked; Archive lands later. It is always shown. `all-checked` shows "All done" and a "Clear checked" button. Clear checked soft-deletes the checked items after a 5-second undo ("Cleared 2 items · Undo").
- iOS (SHOP-04-ios): same rules as web. The checkbox sits beside each row (the row body still opens C3); the check-off is written when the 5-second window ends, and also when the person leaves the screen or backgrounds the app. The toolbar menu "List actions" (⋯) holds "Clear checked". Since SHOP-13-ios the menu is always shown and "Share" is its first item, on templates too (it opens C8). Checking gives a success haptic. Unchecking a ticked box in "Checked (n)" writes at once.
- Android (SHOP-04-android): same rules as web and iOS. A checkbox sits beside each row (the row body still opens C3; TalkBack gets a "Check off" action on the row and the box reads "Check off Milk" / "Uncheck Milk"); the check-off is written when the 5-second window ends, and also when the person leaves the screen or stops the app, not on rotation. Until then the row shows ticked and struck through in place, with a "Checked Milk" toast in the same stack as the delete toast. A "List actions" (⋯) button next to the list name appears when something is checked and holds "Clear checked". Unchecking a ticked box in "Checked (n)" writes at once. There is no swipe-delete.
- Android (SHOP-13-android): since SHOP-13-android the "List actions" (⋯) menu is shown whenever the app can share and "Share" is its first item (before "Add all to list" and "Clear checked"), on templates too; it opens C8. "Share" is offered only once the list row has loaded, and not on "This list is gone"; the entries come from `Templates.actions(isTemplate, hasChecked, canShare)`.
- Web (SHOP-12-web): each row shows the last price under the name as "€1.20 · Test Market" (household currency). With a list store it is the newest price at that store; with none, the newest price at any store; with no price, no caption. A deleted store's name is left out. Written prices appear at once, offline too.
- iOS (SHOP-12-ios): same rules as web. The caption sits under the name inside the row's single VoiceOver element ("Milk, 2 l, €1.20 · Test Market"), in the currency of the local household row (EUR until it has been pulled) and the device's number format. It is read from the local `item_price` table, so a price saved offline shows at once.
- Android (SHOP-12-android): same rules as web and iOS. The caption sits under the name (after the note) inside the row's single TalkBack node ("Milk, 2 l, €1.20 · Test Market"), in the currency of the local household row (EUR until it has been pulled) and the device's number format. It is read from the local `item_price` table (Room v7), so a price saved offline shows at once. A price is a `BigDecimal` end to end: stored as TEXT in its canonical plain digits ("1.1" for "1.10") and sent as a JSON number with those digits, never a `Double`.
- Web (SHOP-05-web): the store chip is always a button: the store name, or a muted "Add store" when the list has none (or its store was deleted). It opens a picker with "No store", the household's stores, an inline "New store" field (creates and selects in one step) and a "Manage stores" link; Save writes only `store_id`, and only if the choice changed.
- iOS (SHOP-05-ios): same rules as web. The chip is a button (label "Store: Test Market", or "Add store" when empty so Voice Control matches the visible words; 44 pt hit area) that opens the picker as a sheet; "Manage stores" closes it and pushes Stores on the Shopping stack. A store just created in the picker stays selected before the observation catches up; a store deleted elsewhere while the sheet is open drops out and the selection falls back to the list's value.
- Android (SHOP-05-android): same rules as web. The chip is a button (content description "Store: Test Market" or "Store: none", visible text "Add store" when empty; 48 dp target) that opens the picker as a `ModalBottomSheet` with radio rows; "Manage stores" closes it and opens Stores above the list (Back returns to the list). Save writes `store_id` only when the choice changed. A store just created in the picker stays selected before the observation catches up; a store deleted elsewhere while the sheet is open drops out and the selection falls back to the list's value.
- Web (SHOP-09-web): a check-off or any other change by another member appears after a Realtime-triggered pull, with no reload; the event payload is ignored (SPEC §6.4). When Realtime is down nothing is shown, and the open, visible, online and 5-minute pulls keep the list current. The subscription covers every published household table (SPEC §6.4), and with Shopping off it leaves out the shopping tables only.
- iOS (SHOP-09-ios): the same as web. A check-off or any other change by another member appears after a Realtime-triggered pull, with no reload; the event payload is ignored (SPEC §6.4). When Realtime is down nothing is shown, and the foreground, reconnect and 5-minute pulls keep the list current. The subscription covers every published household table, and with Shopping off it leaves out the shopping tables only. It is dropped while the app is in the background and rejoined (with one catch-up pull) on return.
- Android (SHOP-09-android): the same as web and iOS. A check-off or any other change by another member appears after a Realtime-triggered pull, with no reload; the event payload is ignored (SPEC §6.4). When Realtime is down nothing is shown, and the foreground, reconnect and 5-minute pulls keep the list current. The subscription covers every published household table, and with Shopping off it leaves out the shopping tables only. It is dropped while the app is in the background and rejoined (with one catch-up pull) on return.

### C3. Item detail / edit
- Route: sheet · Purpose: SHOP-03, SHOP-12.
- Layout: name (autocomplete) · Stepper qty + unit picker · note · price field with store name · "Last bought: 3 Nov, €1.20 at Test Market" · delete.
- States: `new` · `edit` · `pantry-sourced` (shows link to pantry item) · `task-sourced` (shows link to task).
- Offline: full.
- Web (SHOP-03-web): name, Stepper quantity, unit and note (price and "Last bought" since SHOP-12-web, below), no name autocomplete in the sheet (the QuickAddBar owns it), no pantry or task states (SHOP-16/17). `new` opens from a "Details" button on the QuickAddBar, prefilled with the typed text; `edit` from tapping a row (checked rows too). Unit is free text with suggestions (pcs, g, kg, ml, l, pack, bottle, can, plus units already used in the household). Blank quantity, unit and note are stored as null; a quantity must be above 0 with at most 3 decimals (comma accepted). Saving writes only the changed columns. Delete has no confirmation, only the 5-second undo toast.
- Web (SHOP-12-web): when the list has a live store, the sheet (`new` and `edit`) has a decimal field "Price at <store name>" (comma accepted, 0 or more, at most 2 decimals; otherwise "Enter a price like 1.20" inline and Save is off). It is always empty on open. Saving with a value records one new `item_price` (store, `name_key`, price, `seen_at` now) in the same local transaction as any item change; an empty field writes none, and a price-only save still closes the sheet. A list with no store, or a deleted one, does not offer the field. Checking off never asks for a price. Below the fields, "Last bought: 3 Nov, €1.20 at Test Market" shows the newest price (same lookup as the C2 caption; `new` once a name is typed), money formatted with the household currency (CORE-05).
- iOS (SHOP-12-ios): same rules as web. The field is a decimal-pad text field labelled "Price at Test Market" in its own "Price" section; "Enter a price like 1.20" shows under it and Save is off while the text is not a price. "Last bought: 3 Nov, €1.20 at Test Market" is a footnote under the fields, with the date in the device's short day-and-month style. A failed write keeps the sheet open with the input as typed.
- Android (SHOP-12-android): same rules as web and iOS. The field is an outlined decimal-keyboard text field labelled "Price at Test Market" after the note, with "Enter a price like 1.20" under it (an assertive live region) and Save off while the text is not a price. "Last bought: 3 Nov, €1.20 at Test Market" follows it, then the save-failure text and Delete. A failed write keeps the sheet open with the input as typed.
- iOS (SHOP-03-ios): same fields and rules as web. A sheet with medium and large detents, Cancel and Save in the toolbar (swiping it down is Cancel, nothing is written), the quantity as `QuantityStepper` (decimal pad), unit as free text with suggestion chips under it that narrow as you type, note of 2–4 lines. `new` opens from the Details button on the QuickAddBar, prefilled with the typed text; `edit` from tapping any row, checked ones too. Delete hides the row at once and shows the 5-second undo toast; the delete is written only after the window (or when the screen is left), so Undo writes nothing. A write that fails keeps the sheet open with the input kept.
- Android (SHOP-03-android): same fields and rules as web and iOS. A `ModalBottomSheet` (swiping it down, the scrim or Back is Cancel, nothing is written) with Cancel and Save buttons (Save is off while the name is blank or the quantity is invalid, with "Enter a number above 0" inline), the quantity as `QuantityStepper` (decimal keyboard, no long-press repeat on Android), unit as free text with suggestion chips under it that narrow as you type, a note of 2–4 lines, and in `edit` a "Delete item" button. `new` opens from the Details button on the QuickAddBar, prefilled with the typed text, and clears the bar when saved; `edit` from tapping any row, checked ones too. Delete hides the row at once and shows the 5-second undo toast; the delete is written when the window ends, or on `ON_STOP` and when the screen is left (not on a configuration change), so Undo writes nothing. A write that fails keeps the sheet open with the input and shows "Could not save the change. Try again."; if the edited row disappears (deleted on another device) the sheet closes.

### C4. Stores
- Route: `/shopping/stores` · Purpose: SHOP-05.
- Layout: rows (name, "learned 42 items") · "+".
- States: `empty` · `populated`.
- Interactions: tap → C5; swipe delete with undo.
- Offline: full.
- Web (SHOP-05-web): the Shell bar owns the h1, so the screen shows a back link "Shopping" and an h2 "Stores" with the "+" beside it. Reached from a "Stores" link next to "+" on Shopping and from "Manage stores" in the store picker. Rows show the name and "learned N items" only when N > 0. A row tap does nothing until SHOP-06-web adds C5. Swipe left or the Delete button soft-deletes after the 5 s undo; lists keep their `store_id`, and Recently deleted restores the store. Duplicate names (case-insensitive) and empty names are blocked inline.
- iOS (SHOP-05-ios): same rules as web. Pushed on the Shopping stack from a storefront button next to "+" on Shopping and from "Manage stores"; "Stores" is the inline navigation title with a "+" in the bar. Row tap does nothing until SHOP-06-ios. Swipe-left Delete with a 5 s undo, also written on leaving the screen or backgrounding the app.
- Android (SHOP-05-android): same rules as web. The global `TopBar` stays above, so the screen has a Back button and a "Stores" heading with the "+" beside it. Opened from a "Stores" text button beside "+" on Shopping (the store icon is not in the dependencies) and from "Manage stores"; Back returns to Shopping or to the open list. Row tap does nothing until SHOP-06-android. Swipe-left, the Delete button and the TalkBack action "Delete" soft-delete after a 5 s `UndoToast`; the delete is written when the window ends or on leaving the screen or the app, not on rotation. The "New store" sheet is a `ModalBottomSheet`.

### C5. Store detail (aisle order)
- Route: `/shopping/stores/:id` · Purpose: make SHOP-06 visible and editable.
- Layout: explanation line · items ordered by `mean_position` with drag handles · "Reset learning".
- States: `no-data` · `populated`.
- Interactions: drag → sets `mean_position` directly with `samples` reset to 5; reset → delete rows.
- Offline: full.

### C6. Voice add
- Route: sheet from mic · Purpose: SHOP-14.
- Layout: waveform/listening indicator · live transcript · parsed preview chips (qty, unit, name) · "Add" / "Try again".
- States: `listening` · `parsed` · `permission-denied` · `unsupported`.
- Offline: on-device recognition where available; otherwise `unsupported` with hint.
- Web (SHOP-14-web): a sheet titled "Voice add" opened by the always-shown mic button ("Voice add") beside "Scan barcode" on the list's `QuickAddBar`. It uses `SpeechRecognition` / `webkitSpeechRecognition` behind a `VoiceRecognizer` adapter (`lang` = `navigator.language`, `interimResults`, not continuous, one alternative); no dependency. It never adds on its own: the person taps Add.
  - Parser `parseSpoken(text, locale?)` (pure; iOS and Android copy it): trim, lower-case, collapse spaces. Quantity is a leading number: digits with `.` or `,` as the decimal mark, the words one to twelve, "a" / "an" = 1, "half" / "a half" = 0.5 (a following "a" or "an" is dropped: "half a kilo"). Forms like "one and a half" are not handled and stay in the name. The unit is the word right after the quantity, mapped to a C3 preset: litre(s) / liter(s) / l to `l`, millilitre(s) / ml to `ml`, kilo(s) / kilogram(s) / kg to `kg`, gram(s) / g to `g`, piece(s) / pcs to `pcs`, pack(s) / packet(s) to `pack`, bottle(s) to `bottle`, can(s) / tin(s) to `can`. The canonical value is stored and shown ("2 litres milk" is quantity 2, unit `l`, name Milk). A following "of" is dropped. The name is the rest with its first letter capitalised; no name is a failure. No number means no quantity and no unit ("milk", "can opener"); a number without a unit word has no unit ("3 apples").
  - `listening`: pulsing indicator (still under `prefers-reduced-motion`), "Listening…", the live transcript in a polite live region, Cancel. `parsed`: the final transcript, read-only chips for the quantity, the unit (only those present) and the name, then Add (primary) and Try again; Add writes through the outbox as a Quick add does, closes the sheet and kicks sync. A transcript without a name shows "Didn't catch an item. Try again." with Try again only. Try again clears the transcript and chips and listens again. Editing happens in C3 afterwards.
  - `permission-denied` (the recognizer reports `not-allowed` or `service-not-allowed`, or the Permissions API already says `denied` on open): "Microphone access is off. Allow it in your browser settings, or type the item instead." with "Type instead", which closes the sheet and focuses the Quick add field. `unsupported` (no API, or offline in a browser that cannot recognise on the device; Chromium's `processLocally` is requested when offline): "Voice input isn't available here. Type the item instead." with the same button. `no-speech`, `audio-capture`, `network` and any other error show "Didn't catch that." with Try again. Closing the sheet or leaving stops the recognizer.
- iOS (SHOP-14-ios): same rules as web (the parser `VoiceAdd.parse(_:locale:)` is a word-for-word port, the locale cases the name, and a comma or a point is the decimal mark, swapped by hand). A medium-detent sheet titled "Voice add", opened by the "Voice add" mic button (`mic`) beside "Scan barcode" on the list's `QuickAddBar`; it never adds on its own. It uses the Speech framework (`SFSpeechRecognizer`, `SFSpeechAudioBufferRecognitionRequest` fed by `AVAudioEngine`; partial results, no punctuation, locale = the device's) behind a `SpeechRecognizer` protocol, so tests and previews use a fake and never start the audio engine; no new dependency. Two permissions, asked when the sheet opens: speech recognition (`NSSpeechRecognitionUsageDescription`) and the microphone (`NSMicrophoneUsageDescription`), both "Voice add listens for the item you say."; either one denied or restricted shows `permission-denied` ("Microphone or speech access is off. Allow it in Settings, or type the item instead.") with "Open Settings" (the app's page in Settings) and "Type instead". Offline, recognition runs on the device (`requiresOnDeviceRecognition`); where the device cannot, or the recognizer is unavailable, the sheet shows `unsupported` ("Voice input isn't available here. Type the item instead."). `listening` has a pulsing mic (still under Reduce Motion), "Listening…", the live transcript (read out as polite VoiceOver announcements) and Cancel; `parsed` chips are read-only and each its own VoiceOver element ("Quantity 2", "Unit l", "Name Milk"). Add writes a `list_item` row through the outbox with the quantity and unit (`ListDetailModel.addSpoken`), closes the sheet and kicks sync; a failed write shows "Could not save the change. Try again." (announced, and again on a repeat failure). Add is guarded against a double tap, and Try again is off while an Add is saving. "Type instead" closes the sheet and, once it has gone, focuses the Quick add field. Recognizer errors map as on web: refused access to `permission-denied`, no recognizer or no audio input to `unsupported`, anything else (no speech heard) to "Didn't catch that.". Closing the sheet stops the recognizer and releases the audio session.
- Android (SHOP-14-android): same rules as web and iOS (the parser `VoiceAdd.parse(text, locale)` is a word-for-word port: the locale cases the name, a blank locale is the default, and a comma or a point is the decimal mark, swapped by hand). A `ModalBottomSheet` titled "Voice add" (a heading), opened by the "Voice add" mic button (tag `quickadd.voice`, drawn as a small vector because material-icons-extended is not a dependency) beside "Scan barcode" on the list's `QuickAddBar`; it never adds on its own. It uses `android.speech.SpeechRecognizer` behind a `SpeechRecognizerDevice` interface, so tests use a fake and never start the real recognizer; no new dependency (`EXTRA_LANGUAGE_MODEL_FREE_FORM`, partial results, one result, the device's language). The `RECORD_AUDIO` permission is asked through the system dialog when the sheet opens, and the manifest has a `<queries>` entry for `android.speech.RecognitionService` (without it Android 11+ package visibility hides the recognizer and it reports none); `<uses-feature android:name="android.hardware.microphone" android:required="false"/>` keeps devices without one installable. Denied, including "don't ask again", shows `permission-denied` ("Microphone access is off. Allow it in Settings, or type the item instead.") with "Open settings" (the app's settings page) and "Type instead". Offline, API 31+ uses the on-device recognizer (`createOnDeviceSpeechRecognizer`, when `isOnDeviceRecognitionAvailable`) and shows `unsupported` ("Voice input isn't available here. Type the item instead.") when the device has none; below API 31 there is no way to ask, so `EXTRA_PREFER_OFFLINE` is set and the recognition service decides (a failure is "Didn't catch that."). `listening` has a pulsing mic (still when animations are off, `ANIMATOR_DURATION_SCALE` 0), "Listening…", the live transcript (a polite live region) and Cancel; `parsed` shows read-only chips in a `FlowRow` (they wrap for a long name or a large font scale), each its own TalkBack node ("Quantity 2", "Unit l", "Name Milk", tags `voice.chip.quantity`, `.unit`, `.name`). Add writes a `list_item` row through the outbox with the quantity and unit (`ListDetailViewModel.addSpoken`), closes the sheet and kicks sync; a failed write shows "Could not save the change. Try again." as an assertive live region (and again on a repeat failure, because the flag is cleared when an Add starts). Add is guarded against a double tap, and Try again is off while an Add is saving. "Type instead" closes the sheet and, once it has gone, focuses the Quick add field. Recognizer errors map as on web through a pure function: `ERROR_INSUFFICIENT_PERMISSIONS` to `permission-denied`, `ERROR_LANGUAGE_NOT_SUPPORTED` / `ERROR_LANGUAGE_UNAVAILABLE` (API 31+) to `unsupported`, anything else, including no match and no speech, to "Didn't catch that."; an error after partial results still ends listening. Closing the sheet or leaving the screen stops the recognizer (`cancel` then `destroy`).

### C7. Barcode scanner (shared with pantry)
- Route: full-screen modal · Purpose: SHOP-10, PANT-09.
- Layout: camera preview with guide box · torch toggle · "Enter code manually" · result card (product name, brand, image) with "Add".
- States: `scanning` · `found` · `not-found` (name field to add manually, cached locally) · `permission-denied` · `offline` (scans still read; lookup queued, item added with barcode as name until resolved).
- Offline: partial as described.
- Web (SHOP-10-web): a full-screen dialog opened by the "Scan barcode" button on the list's `QuickAddBar`. It reads with the browser's `BarcodeDetector` (EAN-13, EAN-8, UPC-A, UPC-E, about every 200 ms) from the rear camera; no library is added. Where `BarcodeDetector` or the camera API is missing (Firefox, desktop Safari) it opens the `unsupported` variant of the permission-denied layout: "Scanning isn't available in this browser", with the manual code field focused. The Torch toggle (`aria-pressed`) shows only when the camera reports a torch. "Enter code manually" takes 8 to 14 digits ("Enter 8 to 14 digits" otherwise). `found` shows the image (only when there is one), name and brand; Add puts the product name and its barcode on the list and closes. `not-found` ("We don't know this product", also for an invalid code) focuses a name field, prefilled if this device named the code before; Add puts that name on the list with no barcode (the `list_item.barcode` foreign key needs a product row) and remembers it on this device (last 200). `offline` (no network, or the lookup failed with a network error or 502) adds the item at once with the code as its name and shows "Added <code>. We'll look it up when you're back online"; the lookup is queued on this device and, once it finds a product, renames the item and sets its barcode unless the person renamed it first. `permission-denied` shows "Camera access is off" with how to allow it, and manual entry.
- iOS (SHOP-10-ios): same rules as web; the wording says device and Settings where web says browser. A full-screen cover opened by the "Scan barcode" button (`barcode.viewfinder`) on the list's `QuickAddBar`. It reads with AVFoundation (`AVCaptureSession` + `AVCaptureMetadataOutput`: EAN-13, EAN-8, UPC-E; no new dependency; VisionKit is not used because it needs an A12 chip and does not run in the simulator). UPC-A arrives as EAN-13 with a leading 0, which is dropped so the 12-digit code matches what web and the API store. The camera, torch and permission sit behind a `ScannerDevice` protocol, so tests and previews use a fake. Camera permission is asked when the scanner opens (`NSCameraUsageDescription`: "AbodeNestly uses the camera to scan product barcodes."). Denied or restricted shows `permission-denied` ("Camera access is off", allow it in Settings); a device with no camera, including the simulator, shows `unsupported` ("Scanning isn't available on this device"); a busy or failed camera shows "Can't use the camera". "Enter code manually" (8 to 14 digits) is on offer in every state without a result card, and takes focus where there is no camera. The Torch button shows only when the camera has a torch. A failed lookup (401, 500) shows "Couldn't look that up. Try again." with Retry and a name field, and writes nothing. The name cache (last 200, newest last) and the queued lookups are saved per device in `UserDefaults`; the queue drains on household open, on reconnect and after a sync run, and resolves like web's.
- Android (SHOP-10-android): same rules as web and iOS. A full-screen `Dialog` opened by the "Scan barcode" button on the list's `QuickAddBar` (`:shopping` depends on `:core` for the lookup). It reads with CameraX (`Preview` + `ImageAnalysis`, keep only the latest frame) feeding ML Kit `BarcodeScanning` (EAN-13, EAN-8, UPC-A, UPC-E; the bundled model, no Play services needed); both libraries are allowed by the kotlin-android skill. A 13-digit camera read with a leading 0 is dropped to the 12-digit UPC-A form, for camera reads only. The camera, its permission, its preview and its torch sit behind a `ScannerDevice` interface, so tests use a fake. The `CAMERA` permission is asked when the scanner opens (`<uses-feature android:name="android.hardware.camera" android:required="false"/>`, so devices without a camera can still install it). Denied, including "don't ask again", shows `permission-denied` ("Camera access is off", with an "Open settings" button to the app's settings page); a device with no camera (`FEATURE_CAMERA_ANY`) or no back camera shows `unsupported` ("Scanning isn't available on this device"); a busy or failing camera shows "Can't use the camera". "Enter code manually" (8 to 14 digits) is a button while scanning and a field with focus in every state without a camera. The Torch button shows only when the camera has a flash unit. The result card's picture is fetched with OkHttp and shown only for an https URL and only once loaded (no image library). A failed lookup (401, 500) shows "Couldn't look that up. Try again." with Retry and a name field, and writes nothing. The name cache (last 200, newest last) and the queued lookups are saved per device in `SharedPreferences` (`abodenestly.barcode`); the queue drains on household open, on reconnect and after each sync run, only while Shopping is on, and resolves like web's.

### C8. Share list
- Route: sheet from overflow · Purpose: SHOP-13.
- Layout: switch "Share with a link" · link (copyable) · "Anyone with the link can view unchecked items" · "Stop sharing".
- States: `off` · `on` · `offline` (disabled, needs API).
- Web (SHOP-13-web): opened from "Share" in the C2 List actions menu (templates too). The switch is `role="switch"` "Share with a link"; it is on when the local `share_token` is set or a POST in the sheet succeeded. Turning it on POSTs and shows a read-only link field, "Copy link" (status "Link copied" for 3 s; without a clipboard the text is selected), "Anyone with the link can view unchecked items" and "Stop sharing" with the hint "The current link will stop working"; then a sync is kicked. Failures keep or return the old state with "Could not turn on sharing. Try again." / "Could not stop sharing. Try again.". Offline, the switch and Stop sharing are disabled with "Sharing needs a connection"; a known link stays visible and copyable. The link is `<web origin>/shared/<token>`: the API's returned URL is its JSON route, so only its token is used.
- iOS (SHOP-13-ios): same rules as web. A medium/large sheet opened from "Share" in the List actions menu. The switch is a `Toggle` "Share with a link", on when the local `share_token` is set or a POST in the sheet succeeded; the link is a read-only, selectable `Text` with "Copy link" (`UIPasteboard`, VoiceOver announces "Link copied", the line shows for 3 s). iOS adds a "Share…" button (`ShareLink`) that hands the link to the system share sheet. "Stop sharing" is destructive-styled and has no confirmation. After a success the server's token (or none) is written straight onto the local `shopping_list` row (`HouseholdDatabase.setShareToken`, no outbox entry because `share_token` is server-owned) and sync is kicked once, and the token is written again after the kick so a pull already in flight cannot leave the old value. "Share" is offered only once the list row has loaded, and not on "This list is gone". Offline state comes from the same connectivity monitor as the offline banner.
- Android (SHOP-13-android): same rules as web and iOS. A `ModalBottomSheet` opened from "Share" in the List actions menu. The switch is a `Switch` row "Share with a link" (the whole row toggles, tag `share.switch`), on when the local `share_token` is set or a POST in the sheet succeeded; the link is a read-only, selectable `Text` (`share.link`) with "Copy link" (`LocalClipboardManager`, a polite live region says "Link copied" for 3 s). Android adds a "Share…" button that hands the link to the system chooser (`Intent.ACTION_SEND` through `Intent.createChooser`). "Stop sharing" is an error-coloured `TextButton` with no confirmation, followed by "The current link will stop working"; errors ("Could not turn on sharing. Try again." / "Could not stop sharing. Try again.") are an assertive live region, and a POST whose URL has no token counts as a failure. The API calls are `ApiService.shareList` / `stopSharing`. After a success the server's token (or none) is written straight onto the local `shopping_list` row (`DatabaseRegistry.setShareToken`, no outbox entry because `share_token` is server-owned) and sync is kicked once, and the token is written again after the kick so a pull already in flight cannot leave the old value. Offline state comes from the same connectivity flow as the offline banner. The link is `<WEB_BASE_URL>/shared/<token>`.

### C9. Public shared list (web only)
- Route: `/shared/:token` · Purpose: SHOP-13 viewer.
- Layout: list name · household name omitted · unchecked items with qty · footer "Made with AbodeNestly".
- States: `loading` · `populated` · `empty` · `expired`.
- Offline: none.
- Web (SHOP-13-web): route `/shared/:token`, outside the auth gate and the shell, no local database. `loading` "Loading…"; `populated` h1 with the list name and plain rows "Milk · 2"; `empty` "Nothing left to buy"; `expired` (404 or a malformed token, which makes no request) "This link has expired" / "Ask whoever shared it for a new link". Any other failure: "Could not load the list. Check your connection." with Retry. No controls, `noindex`, footer "Made with AbodeNestly".

---

## Part D — Pantry screens

### D1. Pantry overview
- Route: `/pantry` · Purpose: PANT-01, 02, 03, 06.
- Layout: TopBar "Pantry" + SyncStatusChip + "+" · summary chips: "Eat soon (3)" → D3, "Low (2)" → filtered view · location segmented control (All, Fridge, Freezer, Pantry, …) · SearchField · items grouped by category, `ListRow`: name, qty+unit with inline Stepper on swipe right, expiry caption coloured (warn ≤7 d, danger past), badges Low / Eat soon · `QuickAddBar`.
- States: `empty` (EmptyState "Add what's in your fridge") · `populated` · `filtered-empty` · `offline` · `pending-sync`.
- Interactions: tap → D2; swipe right reveals Stepper (−/+ writes delta `used`/`added`); swipe left delete (`discarded` movement + soft delete) with undo; quick add parses "2 kg chicken breast" and prompts for location and expiry (prefilled from category shelf days).
- Offline: full. · Gating: tab hidden when off.
- Web (PANT-01-web): the Shell bar owns the h1, so the screen shows an h2 "Pantry", a "Settings" link to D4 and the location segmented control (`role="radiogroup"`: All, then the locations, defaults first in kind order, then custom ones by name). The selection is held in the URL (`?location=<id>`), so a reload keeps it; an unknown id falls back to All. Until PANT-02 adds items the body is the `empty` state "Add what's in your fridge". Items will show their location by id lookup, so a rename appears everywhere.
- iOS (PANT-01-ios): same rules as web. The Pantry tab root has the inline title "Pantry" and a gear button ("Pantry settings") that pushes D4. The location segment is a horizontally scrolling row of capsule buttons (All, then the locations; the selected one carries the selected trait) rather than a segmented `Picker`, which truncates names past about four places. The selection is held in `@SceneStorage("pantry.location")`, so it survives a relaunch; an unknown id falls back to All. Offline shows a note under the title.
- Web (PANT-02-web): a "+" ("Add item") beside Settings opens D2 as `new`, starting in the selected location (the first default under All). Rows are grouped by location in segment order with an h3 per group under All (groups with no items are left out; items whose place is gone or unset trail under "No location"), sorted by name, and show "qty unit" and the expiry caption in words ("Expires 3 Dec", "Expires 3 Dec · soon" for 7 days or fewer, "Expired 1 Dec"), coloured warn or danger as well. `filtered-empty` is "Nothing in <place> yet" when items exist elsewhere; `empty` stays for a household with none. Tap opens D2; swipe left or the Delete button hides the row with the 5 s undo toast, then soft-deletes it. Since PANT-03-web the delete also queues the `discarded` movement (see below).
- Web (PANT-03-web): swiping a row right, or its always-shown "Adjust" button ("Adjust quantity of <name>", `aria-expanded`), opens an inline stepper in that row: "−" ("Use one <name>"), the quantity with its unit (`aria-live="polite"`) and "+" ("Add one <name>"), each at least 44 px. One row is open at a time; Escape, a second swipe right or another row opening closes it. Minus queues a `used` delta of -1 (at most what is left, so 0.5 goes to 0) and is disabled at 0; plus queues `added` +1; each tap is its own movement and the local quantity changes at once, offline too. A quantity below 0 from the server shows as 0. Deleting a row queues the `discarded` movement of what is left (none at 0) and then the soft delete, in one local transaction, so the movement pushes first; Undo still writes nothing.
- Web (PANT-04-web): below Expires, a "Low stock threshold" Stepper (label and field name "Low stock threshold"; empty means no threshold, and the helper line reads "Leave empty to never add it automatically"; a decimal comma works and 0 is allowed; + from 0 gives 1, − from 1 gives 0, and − from 0 clears the field) and the "Add to shopping list automatically" switch. The switch renders only when shopping is on; with shopping off it is hidden and the stored `auto_add` is left untouched, while the threshold stays editable. With an empty threshold the switch stays enabled and a caption reads "Set a threshold to use this". A threshold that is not a number from 0 shows "Enter a number, or leave it empty" inline and disables Save. `low` is judged on the stored row when the sheet opened (`quantity <= low_threshold`, never with no threshold), not on the unsaved form, and adds a banner at the top: "Below threshold — on the Groceries list" when shopping is on and the item's `auto_add` is on, otherwise "Below threshold", so it never claims a list line that cannot exist. The list insert itself is X1. Save patches only the changed columns, as for PANT-02.
- iOS (PANT-04-ios): same rules and copy as web. Below Note a "Low stock" `Section` holds the threshold `QuantityStepper` (field and buttons named "Low stock threshold", "Decrease low stock threshold", "Increase low stock threshold"; a decimal keypad, a comma accepted, 0 allowed) with the helper line, or "Enter a number, or leave it empty" with Save off, and the "Add to shopping list automatically" `Toggle`. The `Toggle` renders only when the shopping module is on; with an empty threshold its caption "Set a threshold to use this" is also its accessibility hint. The `low` banner is a line at the top of the form beside the Expired line, with the same wording as web.
- iOS (PANT-02-ios): same rules as web. A "+" ("Add item") sits beside the gear and opens D2 as `new` in the selected place (the first default under All). The body is a grouped `List`: under All a `Section` per place in segment order (a place with no items is left out; items whose place is gone or unset trail under "No location"), under a place just its rows; names sort ignoring case. A row shows the name, the expiry caption in words (same wording as web; warn colour for "soon", danger for "Expired") and "qty unit" trailing. Tap opens D2 for editing; a trailing swipe or the VoiceOver action "Delete" hides the row and shows the shared 5 s `UndoToast`, then soft-deletes it. A delete still waiting is written when the tab or the app is left. `filtered-empty` reads "Nothing in <place> yet"; `empty` stays for a household with none. The item model follows the settings model's locations, so one observation serves D1, D2 and D4. Deleting also queues the `discarded` movement first (PANT-03-ios), as on web.
- iOS (PANT-03-ios): same rules and copy as web. A leading swipe (no full swipe) shows "Adjust" (pantry tint), which opens the inline stepper in that row and closes another row's; a second tap closes it. The stepper replaces the trailing quantity with a borderless "−" ("Use one <name>"), the quantity with its unit and a borderless "+" ("Add one <name>"), each at least 44 pt, so a tap on them never opens D2. VoiceOver has the action "Adjust quantity" on every row, next to "Delete", and the open row is adjustable (increment adds one, decrement uses one). The trailing swipe Delete is unchanged. Minus reads the quantity and queues its `used` delta in one local write, so two taps at 1 queue one movement; it is disabled at 0 or less and a quantity below 0 shows as 0. Every queued delta and the local quantity are rounded to 3 decimals. Delete reads what is left and queues `discarded` then the delete in one write.
- Android (PANT-01-android): same rules as web and iOS. The Pantry tab root has the heading "Pantry" and a settings button ("Pantry settings") that opens D4; Back returns to D1. The location segment is a horizontally scrolling row of `FilterChip`s (All, then the locations), each at least 48 dp with a selected state TalkBack announces, rather than a fixed segmented control, which truncates. The selection is saved with the instance state (`rememberSaveable`), so it survives process death; an unknown id falls back to All. Offline shows the shared banner under the heading.
- Android (PANT-02-android): same rules as web and iOS. A "+" ("Add item") sits beside the settings button and opens D2 as `new` in the selected place (the first location in D1 order under All). The body is a `LazyColumn`: under All a heading per place in chip order (a place with no items is left out; items whose place is gone or unset trail under "No location"), under one place just its rows; names sort ignoring case. A row shows the name, the expiry caption in words (same wording as web and iOS; warn colour for "soon", danger for "Expired") and "qty unit" trailing; a tap opens D2 for editing. The delete is in the sheet (there is no swipe yet): it hides the row and shows the shared 5 s `UndoToast`, then soft-deletes it; a delete still waiting is written when the overview is left or the app stops. `filtered-empty` reads "Nothing in <place> yet"; `empty` ("Add what's in your fridge", with an "Add item" button) stays for a household with none. The location counts on D4 come from the same observation. Since PANT-03-android the delete also queues the `discarded` movement first, and a swipe right adjusts the quantity (below).
- Android (PANT-03-android): same rules and copy as web and iOS. Swiping a row right (`SwipeToDismissBox`, start-to-end only, with an "Adjust" background) opens the inline stepper in that row and closes another row's; it never dismisses the row, it springs back, and a second swipe closes the stepper. There is no swipe left: the delete stays in D2. The stepper replaces the trailing quantity with "−" ("Use one <name>"), the quantity with its unit (a polite live region) and "+" ("Add one <name>"), each at least 48 dp and beside the row's own click target, so a tap on them never opens D2. TalkBack has the custom action "Adjust quantity" on every row. Minus reads the quantity and queues its `used` delta in one Room transaction, so two taps at 1 queue one movement; it is disabled at 0 or less and a quantity below 0 shows as 0. Every queued delta and the local quantity are rounded to 3 decimals, and `delta()` now also moves the local quantity. Delete reads what is left and queues `discarded` then the delete in one transaction.
- Android (PANT-04-android): same rules and copy as web and iOS. Below Note a "Low stock" section holds the threshold `QuantityStepper` (field and buttons named "Low stock threshold", "Decrease low stock threshold", "Increase low stock threshold"; a decimal keypad, a comma accepted, 0 allowed) with the helper line, or "Enter a number, or leave it empty" with Save off, and the "Add to shopping list automatically" switch (one toggleable row, `Role.Switch`, at least 48 dp). The switch renders only when the household's Shopping module is on (`AppRoot` passes `shoppingOn` through `PantryTab`); with an empty threshold its caption "Set a threshold to use this" sits inside the same row, so TalkBack reads it on the switch. The `low` banner is a line at the top of the sheet beside the Expired line, with the same wording as web.

### D2. Pantry item detail / edit
- Route: sheet · Purpose: PANT-02, 04, 07, 10.
- Layout: photo (tap to add) · name · Stepper qty + unit · location picker · category picker · added date · expiry DatePicker with "Suggest" (category shelf days) · "Low stock threshold" Stepper + "Add to shopping list automatically" switch (hidden if shopping off) · barcode · note · "History" section (movements: date, delta, reason, who) · "Usage: ~1.5 / week" · delete.
- States: `new` · `edit` · `low` (banner "Below threshold — on the Groceries list" when shopping on) · `expired`.
- Offline: full; photo upload queued.
- Web (PANT-02-web): fields are name (required, "Enter a name" inline, Save disabled while blank), quantity, unit (free text), location (select, with "No location"), added (default today), expires and note. Quantity is read-only text ("1", plus the unit) until PANT-03's stepper; there is no raw quantity field, and `quantity` is never written to the outbox. No category picker, "Suggest" or photo until PANT-08 and PANT-10. `expired` adds an "Expired" line at the top when the expiry is before today. Delete (edit only) closes the sheet and starts the undo toast. Saving only the changed columns, and an unchanged save writes nothing. A failed write is shown inside the sheet.
- iOS (PANT-02-ios): same rules as web. A `Form` sheet titled "New item" or "Edit item" with Cancel and Save in the bar. Fields: Name (Return saves; "Enter a name" inline, Save disabled while blank), Quantity as plain text with the unit ("1", "2 kg"), Unit, Location (a `Picker` in D1 order, then "No location"), Added (`DatePicker`, date only), Expires (a toggle that reveals a `DatePicker`, so no expiry is the default) and Note. `expired` puts an "Expired" line at the top. Delete (edit only) is a destructive row at the bottom: it closes the sheet and starts the undo toast. The edit sheet works on the row as it was when it opened, so a pull cannot make the save revert another column, and it closes when a pull soft-deletes its item. Save writes only the changed columns; an unchanged save writes nothing. A failed write shows only inside the sheet.
- Android (PANT-02-android): same rules as web and iOS, in a `ModalBottomSheet` titled "New item" or "Edit item" with Cancel and Save at the bottom. Fields: Name (the keyboard's Done saves; "Enter a name" inline, Save disabled while blank), Quantity as plain text with the unit ("1", "2 kg"), Unit, Location (radio rows in D1 order, then "No location"), Added and Expires (each a button that opens Material's date picker; Expires has a Clear, so no expiry is the default) and Note. `expired` puts an "Expired" line at the top. Delete (edit only) is a destructive text button at the bottom: it closes the sheet and starts the undo toast. The edit sheet works on the row as it was when it opened and closes when a pull soft-deletes its item; Save writes only the changed columns, and an unchanged save writes nothing. A failed write shows only inside the sheet. `quantity` is never queued: the outbox strips it for `pantry_item`.
- Web (PANT-07-web): an h3 "History" section at the end of the edit sheet (not in `new`). It reads the local `pantry_movement` store (pulled from the server, so it works offline) merged with this item's delta changes still queued in the outbox or failed, which show a muted "Waiting to sync"; a pulled movement with the same id replaces its queued twin. Rows are newest first (ties by `sync_seq`, queued ones as newest), soft-deleted movements left out. Each row shows the date and time ("29 Nov, 14:05"), the signed delta with the item's unit ("+2 pcs", "−0.5 kg", a real minus sign, 3 decimals at most), the reason as a word (Added, Used, Restocked, Discarded, Adjusted) and who: "You" for my own and for queued ones, the member's name from the cached members list, otherwise "Member". The newest 20 show, and "Show older" adds 20 more. With no movements the section reads "No history yet".
- iOS (PANT-07-ios): same rules and copy as web, as a `Section("History")` after the Low stock section of the edit sheet's form and before Delete (not in `new`). It reads the local `pantry_movement` table (GRDB migration v9, local only, pull-only; a pulled page resets the cursor) merged with this item's queued or failed deltas by `PantryItems.historyRows`. Each row is one VoiceOver element read as a sentence ("Used, −1 pcs, You, 29 Nov, 14:05"). "Who" comes from the members cache the app hands in; without it, "Member".
- Android (PANT-07-android): same rules and copy as web and iOS. A "History" heading (`heading()`) and its rows sit after the Low stock section of the edit sheet, before Cancel, Save and Delete (not in `new`). It reads the local `pantry_movement` table (Room v9, local only, pull-only; a pulled page resets the cursor) merged with this item's queued or failed deltas by `PantryHistory.rows`. Each row shows the date ("29 Nov, 14:05"), the delta in bold, the reason and who, and is one merged TalkBack element read as a sentence ("Used, −1 pcs, You, 29 Nov, 14:05"); a queued row adds "Waiting to sync". "Show older" is a 48 dp text button. "Who" comes from the members cache that `PantryTab` reads; without it, "Member".

### D3. Eat soon
- Route: `/pantry/eat-soon` · Purpose: PANT-05.
- Layout: rows sorted by expiry, grouped Today / Tomorrow / This week · each with "Used" and "Discard" quick actions.
- States: `empty` ("Nothing expiring this week") · `populated`.
- Offline: full.
- Web (PANT-05-web): opened from the "Eat soon" link beside Settings on D1; the Shell bar owns the h1, so the screen shows a back link "Pantry" and an h2 "Eat soon", with an h3 per group. Lists live items with an expiry on or before today + 7 days (local calendar dates), by expiry then name ignoring case. Today holds items expiring today and those already expired (caption "Expired 1 Dec", danger colour), Tomorrow is today + 1, This week is today + 2 to today + 7; day 8 and items with no expiry are not listed, and empty groups are left out. A row shows the name, the expiry caption in words, "qty unit", and the buttons "Used <name>" and "Discard <name>" (each at least 44 px); a tap on the row opens the D2 sheet. Both buttons finish the item as the D1 delete does: they hide the row and show the shared 5 s `UndoToast` ("Used Milk" / "Discarded Milk"), then queue a `used` or `discarded` movement of -q (none at q <= 0) followed by the soft delete; Undo writes nothing, and a toast still waiting is written when the screen or page is left. `empty` is the `EmptyState` "Nothing expiring this week". Reads only Dexie, so it renders offline. The Home "Eat soon" count and the 3-day push come later (B4, PANT-16).
- Web (PANT-06-web): a "Search pantry" `SearchField` (`type="search"`, clear button "Clear search", at least 44 px) sits under the location segment and is hidden when the household has no items. It filters by item name as a case- and accent-insensitive substring of the trimmed text (`filterItems`, `pantry/PantryFilter.ts`), debounced 150 ms, local only, so it works offline. It combines with the segment and is mirrored as `?q=` next to `?location=` (`replace`), so a reload keeps it. Under All, groups with no match are left out. Escape or the clear button empties the field at once. `filtered-empty` is the `EmptyState` "No items match "<q>"" with "Try another name or place."; with no query, an empty place keeps "Nothing in <place> yet". An open stepper row stays open unless the filter hides that row. Items stay grouped by location: grouping by category arrives with PANT-08.
- iOS (PANT-06-ios): same rules and copy as web. The search field is the native `.searchable` (drawer always shown, prompt "Search pantry", built-in clear and Cancel), applied only while the household has items. `PantryItemsModel.searchText` is what the field shows and `query` the trimmed text after a 150 ms debounce; emptying the field applies at once. `PantryItems.filter` matches the name ignoring case and accents. The text is kept in `@SceneStorage("pantry.query")` beside the location. D3 (Eat soon) is not filtered. Grouping by category arrives with PANT-08.
- Android (PANT-06-android): same rules and copy as web and iOS. An `OutlinedTextField` ("Search pantry", leading `Icons.Filled.Search`, a "Clear search" button while it has text, at least 48 dp, single line) sits under the location chips and is shown only while the household has items; the keyboard's Search action puts the keyboard away. `PantryViewModel.searchText` is what the field shows and `PantryUiState.query` the trimmed text after a 150 ms debounce (`setSearch`); emptying the field applies at once. `PantryItems.filter` matches the name ignoring case and accents and runs before the rows are grouped, so it combines with the chips; under All, groups with no match are left out. An open stepper closes only when the search hides its row. The text is kept with `rememberSaveable` in `PantryTab` beside the location, and the view model holds it while the process lives. D3 (Eat soon) is not filtered. Grouping by category arrives with PANT-08.
- iOS (PANT-05-ios): same rules and copy as web. Pushed on the Pantry stack from an "Eat soon" toolbar button on D1 (SF Symbol `clock.badge.exclamationmark`, beside the gear), with the inline title "Eat soon" and a `Section` per group. A row shows the name, the expiry caption in words (warn colour for "soon", danger for "Expired") and "qty unit", with two borderless buttons "Used" and "Discard" (accessibility labels "Used <name>" and "Discard <name>", each at least 44 pt) and the VoiceOver actions "Used" and "Discard". Both go through the D1 delete's model (shared 5 s `UndoToast`, written when the window ends or the screen or app is left). A row is not tappable: D2's sheet belongs to D1. `empty` is a centred "Nothing expiring this week". Offline shows the same banner as D1.
- Android (PANT-05-android): same rules and copy as web and iOS. Opened from a text button "Eat soon" beside Add and Settings on D1 (the core icon set has no fitting icon), as a saved flag with a back handler on the Pantry tab, with a "Back" button, the heading "Eat soon" and a heading per group. A row shows the name, the expiry caption in words (warn colour for "soon", danger for "Expired") and "qty unit", with two `TextButton`s "Used" and "Discard" (content descriptions "Used <name>" and "Discard <name>", each at least 48 dp) and the TalkBack custom actions "Used" and "Discard". Both go through the D1 delete's view model (`finish(item, reason)`: shared 5 s `UndoToast` "Used Milk" / "Discarded Milk", written when the window ends or the screen or app is left). A row is not tappable: D2's sheet belongs to D1. `empty` is a centred "Nothing expiring this week". Offline shows the same banner as D1.

### D4. Locations & categories
- Route: `/pantry/settings` · Purpose: PANT-01, PANT-08, PANT-13.
- Layout: Locations list (name, kind icon, item count) with "+" · Categories list (name, shelf days) with "+" · Unit conversions list (1 kg = 1000 g) with "+".
- States: `defaults-only` · `custom`.
- Offline: full.
- Web (PANT-01-web): the Shell bar owns the h1, so the screen shows a back link "Pantry", an h2 "Pantry settings" and an h3 "Locations" with a "+" ("Add location"). Rows show the name, a kind chip (text, not an icon; omitted when it would repeat the name) and "N items" only when N > 0; defaults first in kind order, then custom ones by name. `defaults-only` adds the caption "Add a place like the garage shelf or the wine fridge."; `custom` has none. A row tap opens the sheet to rename (name only, only `name` is queued); "+" opens it with a Kind select (default Other). Save is disabled while the name is empty or a case-insensitive duplicate, with "Enter a name" / "You already have a location called X" inline. There is no delete: items reference locations (PANT-02).
- iOS (PANT-01-ios): same rules as web. Pushed on the Pantry stack from the gear on D1; "Pantry settings" is the inline navigation title, with a "Locations" section and a "+" ("Add location") in the bar. Rows show the name, an SF Symbol for the kind (`refrigerator`, `snowflake`, `cabinet`, `shippingbox` for other; the symbol is labelled with the kind for VoiceOver, so there is no text chip) and "N items" only when N > 0. The `defaults-only` caption is the section footer. The sheet's Kind is a `Picker`; Return on an empty name shows "Enter a name". One model serves D1 and D4, so a rename shows on the segment at once.
- Android (PANT-01-android): same rules as web and iOS. Opened from D1's settings button and closed with Back; the global top bar stays above it. "Pantry settings" is the heading, with a "Locations" section and a "+" ("Add location"). Rows show the name, a small vector icon for the kind (fridge, snowflake, cabinet, box for other) and "N items" only when N > 0; the icon is hidden from TalkBack when the name already says the kind, so it is never read twice. The `defaults-only` caption sits under the list. The sheet is a `ModalBottomSheet`; its Kind is a row of radio buttons (a new location only, default Other). Save is disabled while the name is invalid; the keyboard's action on an empty name shows "Enter a name"; a failed write shows only inside the sheet. Saving an unchanged name writes nothing and does not kick sync. One view model serves D1 and D4, so one observation runs while settings is open over the overview. Offline shows the shared banner under the heading.

### D5. Usage stats
- Route: `/pantry/usage` · Purpose: PANT-11.
- Layout: rows: name, per-week figure, last restocked, sparkline of last 8 weeks (simple bars, no chart library).
- States: `insufficient-data` (<2 weeks) · `populated`.
- Offline: computed locally from movements.

### D6. Recipes
- Route: `/pantry/recipes` · Purpose: PANT-12.
- Layout: segmented "All / Can make" · rows: name, "7 of 9 in stock" progress · "+".
- States: `empty` · `populated` · `can-make-empty`.
- Interactions: tap → D7.
- Offline: full.

### D7. Recipe detail
- Route: `/pantry/recipes/:id` · Purpose: PANT-12 + SHOP-11.
- Layout: name · ingredients with in-stock check marks and missing ones highlighted · instructions · "Add missing to list" (if shopping on) · edit.
- States: `all-in-stock` · `missing-some` · `edit`.
- Gating: "Add missing" only if shopping on.

---

## Part E — Maintenance screens

### E1. Maintenance dashboard
- Route: `/maintenance` · Purpose: MAINT-07.
- Layout: TopBar "Maintenance" + SyncStatusChip + "+" · "Overdue (2)" danger section · "Due this month" · "Upcoming" · quick links: Assets, Log, Contractors, Reports · house selector if more than one house.
- States: `empty` (EmptyState "Add your first asset or task") · `nothing-due` · `populated` · `offline`.
- Interactions: tap task → E3; swipe right "Done" → E4 sheet.
- Offline: full. · Gating: tab hidden when off.

### E2. Tasks list
- Route: `/maintenance/tasks` · Purpose: MAINT-03, 04, 15.
- Layout: filter chips (All, Mine, Overdue, Recurring, One-off, Season) · rows: title, asset chip, next due, assignee avatar · "+".
- States: `empty` · `populated` · `filtered-empty`.
- Offline: full.

### E3. Task detail
- Route: `/maintenance/tasks/:id` · Purpose: MAINT-03, 05, 16.
- Layout: title · asset link · schedule line ("Every 3 months · next 12 Mar") · assignee · description · "Consumables" list with "Send to shopping list" (if shopping on) · "Mark done" primary · history of log entries · edit.
- States: `recurring` · `one-off` · `overdue` (danger header) · `no-consumables`.
- Interactions: Mark done → E4; Send to list → API → toast "3 items added to Groceries".
- Offline: full except Send to list (needs API; button shows offline hint). · Gating: consumables section only if shopping on.

### E4. Mark done sheet
- Route: sheet · Purpose: MAINT-05.
- Layout: done date (default today) · who (default me) · contractor picker (+ new) · cost MoneyField · notes · photos · "Save" → shows "Next due: 12 Jun 2027".
- States: `new` · `saving` · `offline-queued` (next due computed locally with the same rrule logic, confirmed by server).
- Offline: full (log entry + task update via outbox).

### E5. Task edit
- Route: sheet · Purpose: MAINT-03, 04, 15.
- Layout: title · asset picker · RRulePicker (or "One-off" with date) · assignee picker · season picker · description · consumables editor (name, qty, unit rows) · delete.
- States: `new` · `edit`.
- Offline: full.

### E6. Log
- Route: `/maintenance/log` · Purpose: MAINT-06, 13.
- Layout: filter by asset/year · rows: date, title, asset, cost, who · "Export PDF" in TopBar.
- States: `empty` · `populated` · `exporting`.
- Offline: list works; export needs API.

### E7. Log entry detail
- Route: `/maintenance/log/:id` · Purpose: MAINT-06.
- Layout: task/asset links · date, who, contractor, cost · notes · photo grid · edit / delete.
- Offline: full.

### E8. Assets
- Route: `/maintenance/assets` · Purpose: MAINT-02.
- Layout: group by room · rows: name, kind icon, warranty caption (warn within 30 d) · "+" · "Scan QR".
- States: `empty` · `populated`.
- Offline: full.

### E9. Asset detail
- Route: `/maintenance/assets/:id` · Purpose: MAINT-02, 10, 11, 14.
- Layout: photo header · name, kind, brand, model, serial (copyable) · room · purchase date/price · warranty until with badge · attachments (manuals) · tasks for this asset · log entries with total cost this year · "QR label" → E10 · edit.
- States: `populated` · `warranty-expiring` · `warranty-expired` · `no-tasks`.
- Offline: full; attachment upload queued.

### E10. QR label
- Route: sheet · Purpose: MAINT-14.
- Layout: QR code large · asset name · "Print" / "Save image".
- Offline: generated locally.

### E11. Asset edit
- Route: sheet · Fields as E9 plus house picker.

### E12. House profile
- Route: `/maintenance/house` · Purpose: MAINT-01.
- Layout: name, address, build year, notes · list of houses if several · "+".
- Offline: full.

### E13. Contractors
- Route: `/maintenance/contractors` · Purpose: MAINT-09.
- Layout: rows: name, trade, phone (tap to call), email (tap to mail) · "+".
- Offline: full.

### E14. Checklist templates
- Route: `/maintenance/templates` · Purpose: MAINT-12.
- Layout: Global section (Spring, Autumn, …) · Household section · tap → items preview with "Apply to house" → creates tasks → toast.
- States: `global-only` · `with-custom` · `applying`.
- Offline: apply needs API; preview works.

### E15. Cost report
- Route: `/maintenance/reports` · Purpose: MAINT-10.
- Layout: year picker · total · by asset (bars, inline) · by month (bars) · "Export PDF".
- States: `no-data` · `populated`.
- Offline: computed locally from log; PDF needs API.

---

## Part F — Navigation map

```
Tabs: [Shopping C1] [Pantry D1] [Maintenance E1] [Home B4]
B4 → B3 (switcher) B5 B6 B7 B8 B10 B11
C1 → C2 → C3, C6, C7, C8 ; C1 → C4 → C5
D1 → D2, D3, D4, D5, D6 → D7 ; D1 → C7
E1 → E2 → E3 → E4, E5 ; E1 → E6 → E7 ; E1 → E8 → E9 → E10, E11 ; E1 → E12, E13, E14, E15
Any TopBar → B12 (sync)
Public (web): C9
```

## Part G — Accessibility checklist (every screen)
- All controls labelled; checkbox state announced; badges have text, not colour only.
- Focus order follows layout; sheets trap focus; escape/back closes.
- Contrast ≥ 4.5:1 for text, ≥ 3:1 for icons.
- Supports font scaling to 200 % without clipping; lists reflow.
- Reduced motion: no animated transitions beyond fades.

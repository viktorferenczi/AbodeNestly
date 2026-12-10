---
name: kotlin-android
description: How to build AbodeNestly's Android app under apps/android/ — Kotlin 2, Jetpack Compose, minSdk 26, Room per-household local database, the outbox sync loop, WorkManager background sync, Supabase Kotlin for Auth/Realtime, FCM push, CameraX/ML Kit barcode scanning, Assistant shortcuts and module-gated navigation. Use this for any task touching apps/android/, a Composable, a Kotlin model, Room, the Android sync or Gradle setup, even if the user only says "the Android app" or "the pantry screen on Android".
---

# Kotlin Android skill

Read `docs/SPEC.md` §3, §4, §6, §9 before starting. Models are **generated** from `docs/openapi.yaml` into `:contract`; never hand-write a model that exists there.

## Allowed dependencies
AndroidX: `compose-*`, `navigation-compose`, `room`, `work-runtime-ktx`, `camera-*`, `lifecycle-*`, `datastore-preferences`. `kotlinx-serialization-json`, `kotlinx-coroutines`, `okhttp`, `supabase-kt` (Auth + Realtime only), `firebase-messaging`, `com.google.mlkit:barcode-scanning`. Build: KSP, Gradle version catalog. Nothing else without PR justification. No Retrofit, Hilt/Dagger/Koin, Moshi/Gson, Coil, Timber, RxJava, Accompanist.

## Modules and layout
```
apps/android/
  app/                       Application, MainActivity, tabs, DI container (manual)
  contract/                  generated models + ApiClient (OkHttp + kotlinx.serialization)
  core/                      auth, households, members, invites, settings, activity, search
  sync/                      HouseholdDatabase (Room), Outbox, SyncEngine, RealtimeListener, SyncWorker
  shopping/                  ← module
  pantry/                    ← module
  maintenance/               ← module
  ui/                        shared composables, theme, tokens
  shared/                    Uuid, Dates, Money, NameKey, QuantityParser
```
Rule: `:shopping`, `:pantry`, `:maintenance` depend on `:core`, `:sync`, `:ui`, `:shared`, `:contract` only. Code that two modules both need goes into a shared library that is not a feature module, like `:scanner` (the C7 barcode scanner used by Shopping and Pantry); feature modules may depend on it. A Gradle check task (`checkModuleGraph`) fails the build if a module depends on another module.
A module screen is exposed to `AppRoot` as one `<Module>Tab` composable (`ShoppingTab(householdId, database, sync, isOnline)`), which owns its sub-navigation (a saved flag and a `BackHandler`) until the NavHost lands with the tab shell (X7). Module libraries use the same `dev`/`prod` flavors as `:core` and `:sync`.

## Architecture
- Compose + `ViewModel` + `StateFlow`. Unidirectional: `UiState` data class, `onEvent(UiEvent)` function. No Hilt; one hand-written `AppGraph` object created in `Application` and passed to view models via a `ViewModelProvider.Factory`.
- Coroutines everywhere; `Dispatchers.IO` for DB/network, structured concurrency, no `GlobalScope`.
- Navigation: `navigation-compose` with typed routes (`@Serializable` route classes), one nested graph per module, tabs filtered by module flags.

## Local database (Room)
- One Room database per household: `HouseholdDatabase` built with name `household-<household_id>.db`. A `DatabaseRegistry` opens/closes on household switch.
- Entities mirror server tables (same names/columns via `@ColumnInfo`), plus `OutboxEntity` and `MetaEntity`.
- Migrations with `Migration(from, to)` objects, append-only, mirroring server migrations. `exportSchema = true`, schemas committed.
- `attachment_outbox` (CORE-11) is a second, separate queue for picked files (bytes saved under `filesDir/attachments/<household_id>/`, path in the row). `/sync` and `outbox` carry rows, not bytes, so SHOP-08 must not drain it.
- **Attachment control hosted by a module** (PANT-10): `:pantry` already depends on `:core`, so the sheet gets a `photo` slot and `PantryItemPhoto` hosts `AttachmentPickerSection(photoOnly = true, removable = true)` over `PantryViewModel.photoPicker`. `AttachmentPicker(photoOnly = true)` refuses non-images; a pick for an entity that still has a row in the sync `outbox` is queued until `observeEntitySync` sees it gone (the sign endpoint answers 403 before then). `attachment` is pull-only in sync, so Remove is a direct `ApiService.deleteAttachment` PATCH of `deleted_at`, then `DatabaseRegistry.markAttachmentDeleted`.
- DAOs return `Flow<List<T>>` for screens. Composables never trigger network to render.

## Writes: always through the outbox
```kotlin
database.upsert(householdId, "list_item", row)      // local row + outbox row in ONE Room transaction
database.patch(householdId, "list_item", id, fields) // partial change; localOnly = true for columns the server lacks
database.remove(householdId, "list_item", id)        // soft delete (deleted_at) + queued delete
database.delta(householdId, pantryItemId, -1.0, "used")
syncEngine.kick()
```
- The write API lives in `sync/Outbox.kt` (extensions of `DatabaseRegistry`). It validates the table against the SPEC §6.2 set (names go into SQL), strips server-owned keys (`id`, `household_id`, `created_at`, `updated_at`, `sync_seq`, `name_key`, `share_token`) from `data`, and throws `DatabaseNotOpenException` for another household. Callers kick.
- Pantry quantity: optimistic local update + `delta` mutation, never a direct write.
- Pantry quantity movements (PANT-03): `delta()` moves the local `quantity` and queues the delta (both rounded to 3 decimals) through the shared `applyDelta`. `consumePantryItem` reads the quantity and queues `used` in ONE `runInTransaction` (two taps at 1 write one row); `deletePantryItem` queues `discarded` of what is left, then the `delete`, in one transaction. Never read the quantity in one transaction and write in another.
- Eat soon (PANT-05): `finishPantryItem(householdId, id, reason, now)` (`used` or `discarded`) is `deletePantryItem` generalised; `PantryViewModel.finish(item, FinishReason)` serves D1's delete and D3's Used and Discard through the one undo timer, and `PantryItems.eatSoonGroups(items, today)` is the pure grouping (Today includes expired, Tomorrow, This week up to day 7).
- Pantry search (PANT-06): `PantryItems.filter(items, query)` is the pure name match (NFD fold, strip marks, `Locale.ROOT` lowercase, substring of the trimmed text); `PantryViewModel.setSearch` debounces 150 ms through its own `searchDelayer` into `PantryUiState.query` (a blank text applies at once), and `PantryOverviewContent` filters before `PantryItems.rows`. `PantryUiState.items` stays unfiltered, so D3 reads it whole. The text is saved by `PantryTab` with `rememberSaveable`.
- Usage history (PANT-07, DESIGN D2): Room v9 adds the pull-only `pantry_movement` table (`MIGRATION_8_9`; never in `PUSHABLE_TABLES`; the cursor resets like v6) and `schemas/…/9.json`, which was written by hand (its `identityHash` is a stand-in until a build re-exports it). `DatabaseRegistry.pantryHistory(householdId, itemId)` combines the item's pulled rows with its queued or failed `delta` outbox rows; `PantryHistory.rows` is the pure merge (a pulled id replaces the queued one, newest first as instants), and the edit sheet shows it 20 rows at a time. Names come from `MembersCache`, read by `PantryTab`.
- Usage (PANT-11, DESIGN D5): `Usage.model(items, movements, now)` in `:pantry` is the pure device twin of `api/_lib/usage.ts` (`used` with a negative delta, last 56 days, averaged over 1 to 8 weeks, merged by `NameKey`, `insufficient-data` under 14 days of movements). `DatabaseRegistry.pantryUsageMovements` reads every pulled movement plus the queued and failed `delta` rows (a pulled id replaces its queued twin); `UsageScreen` is opened from the Pantry header as a saved flag, draws the eight bars as boxes (no chart library) and never calls `GET /pantry/usage`.
- Categories (PANT-08): Room v10 adds the pulled and pushed `category` table (`MIGRATION_9_10`, cursor reset, `schemas/…/10.json` written by hand like 9.json; `category` is in `PUSHABLE_TABLES`). `DatabaseRegistry.categoryRows` includes soft-deleted rows, flagged, so D2 can name a deleted category; `createCategory`, `updateCategory` (changed columns only) and `deleteCategory` are the writes, and `pantry_item.category_id` rides the item save. `Categories` in `:pantry` is the pure logic (same rules as web and iOS) and `PantryUiState.loaded` waits for locations, categories and items.
- Unit conversions (PANT-13): Room v11 adds `unit_conversion` (`MIGRATION_10_11`, cursor reset, `schemas/…/11.json` written by hand, so its `identityHash` is a stand-in that Room replaces on the next build). It has no `id`, so it is pull-only and **not** in `PUSHABLE_TABLES`. A save is a direct PostgREST upsert (`ApiService.upsertUnitConversion`, `on_conflict=household_id,from_unit,to_unit`) that `PantryViewModel.saveConversion` runs through the `api` the app passes to `PantryTab`; on success `DatabaseRegistry.putUnitConversion` writes the local row. Offline the sheet says so and Save is off. `Units` in `:pantry` is the pure logic (same rules as web and iOS); `UnitSheetContent` is the form; `PantryItemSheetContent` shows the converted figures under Quantity. There is no delete (a hard delete never reaches other devices' pulls).
- Recipes (PANT-12, DESIGN D6 and D7): Room v12 widens `recipe` and adds `recipe_ingredient` (`MIGRATION_11_12`, cursor reset, `schemas/…/12.json` written by hand like 9.json, so its `identityHash` is a stand-in); both are in `PUSHABLE_TABLES`. `PantryRecipes.lines/summaries` in `:pantry` are pure and mirror the web `matchRecipe` (name-key match, same-unit sums, other units through `Units.convertedFigures`, shortfall, repeated lines, `round3`); `DatabaseRegistry.recipeRows`, `recipeIngredientRows` and `recipeTargetList` feed `RecipesViewModel`, and `saveRecipe` (the recipe queued before its ingredients, ingredients staggered 1 ms in `created_at` so they read back in order), `deleteRecipe` and `addRecipeItems` (manual `list_item`s to the oldest live, non-archived, non-template list) in `sync/Recipes.kt` are the writes. `RecipesScreen`, `RecipeDetailScreen` and `RecipeSheet` are opened from the Pantry header's "Recipes" button as saved flags in `PantryTab`; Add missing follows the `shoppingOn` flag.
- Only `store`, `shopping_list`, `list_item`, `location`, `category`, `item_price`, `pantry_item`, `recipe` and `recipe_ingredient` are pushed today (`PUSHABLE_TABLES`); other queued rows (e.g. `notification_pref`) stay queued and are not counted by the chip.
- Columns a table never sends (`NEVER_SENT`, next to `SERVER_OWNED_KEYS`): `pantry_item.quantity`, which only a movement or delta changes. The local row may carry its default of 1; `sendableFields` strips it from every upsert and patch.
- Core settings (create household, invites, modules, members) call the API directly; show "needs connection" when offline.

## Sync engine
- `LiveSyncEngine` (`sync/LiveSyncEngine.kt`, twin of iOS `LiveSyncEngine`): `kick()` coalesces (a kick mid-pass makes exactly one more pass); push the outbox in `seq` order (500 per request), then pull until `has_more == false`; a page is applied by `DatabaseRegistry.applyPull` in one transaction together with the cursor in `meta`. Rows with a queued or failed change of their own are skipped until their push lands.
- The wire types (`SyncMutation`, `SyncPushBody`, `SyncPushResult`, `SyncPullPage`) are hand-written in `sync/SyncWire.kt`: the generated `:contract` has no usable types for them. `SyncTransport` is the seam to HTTP (`HttpApiService` implements it).
- Triggers: `ProcessLifecycleOwner` START, `ConnectivityManager.NetworkCallback` available, household open, a 5-minute ticker while foregrounded (all in `AppGraph`); Realtime (SHOP-09): `HouseholdRealtimeEffect` in the signed-in shell subscribes through `RealtimeSubscribing` (`sync/Realtime.kt`; live: `SupabaseRealtimeService` in `:core`) to the published household tables of the modules that are on, while foregrounded, and an event only calls `sync.kick()` (the payload is never read). Add a table to `RealtimeTables` in the change that publishes it.
- Background: `SyncWorker` (`CoroutineWorker`, finds the engine through `SyncEngineProvider` on the `Application`), `SyncScheduler`: a 15-minute `PeriodicWorkRequest` with `NetworkType.CONNECTED`, plus a one-time request when the app goes to the background with pushable writes queued (not expedited: before Android 12 that needs a foreground notification).
- Rejected mutations move to `outbox_failed` (keeping the old `seq`). The sheet (`core/sync/SyncSheet.kt`) lists them with Retry (back in the queue at the old place, same mutation id) and Discard (drops the entry and the local row if nothing else targets it, resets the cursor to 0). `rls_denied` gets one automatic retry after a session refresh. No separate banner.
- A migration that adds a pulled table must reset `meta.cursor` to `'0'` (see `MIGRATION_5_6`).

## Networking
`ApiClient` in `:contract`: OkHttp, `kotlinx.serialization` with `ignoreUnknownKeys = true`, bearer token from Supabase session, one retry after token refresh on 401. Base URL from `BuildConfig.API_BASE_URL`, set per product flavor (`dev`, `prod`) from `env/dev.properties` / `env/prod.properties`; never hard-coded. Timeouts 15 s.

## Auth
`supabase-kt` Auth: magic link, Google and Apple all use the supabase-kt web OAuth flow (system browser → `<scheme>://auth/callback`, no Credential Manager), matching iOS; App Links replace the custom scheme once a domain exists. Session persisted by the SDK.

## Platform features
- **Barcode** (SHOP-10, PANT-09): CameraX `ImageAnalysis` + ML Kit `BarcodeScanning` (EAN-13/8, UPC-A). Lookup `GET /products/{barcode}`; cache in local `product` table.
- **Voice add** (SHOP-14): `SpeechRecognizer`; parse with `shared/QuantityParser` (same cases as iOS).
- **Assistant** (SHOP-15): App Actions `shortcuts.xml` with `actions.intent.CREATE_ITEM_LIST` → the dedicated translucent `AssistantAddActivity` (not `MainActivity`; extra `item`), which runs `AssistantShortcut.add` in `:shopping` (writes via outbox), shows the reply as a Toast and finishes.
- **Push** (PANT-16, MAINT-08): `FirebaseMessagingService`; register token with `POST /devices` on refresh. Notification channels per `NotificationType`. Tap opens the entity route.
  - Inbox and token (PANT-16, DESIGN B10): Room v13 adds the pulled `notification` table (`MIGRATION_12_13`, cursor reset, `schemas/…/13.json` written by hand); it joins `PUSHABLE_TABLES` for `read_at` only, written by `DatabaseRegistry.markNoticesRead` (one transaction, one `{read_at}` patch per unread row) and read by `noticeRows`. `:core` holds the inbox (`core/inbox/`: pure `Inbox`, `InboxViewModel`, `InboxScreen`) and `core/push/` (`PushRegistrar` → `ApiService.registerDevice`, `PushRouter`); `:app` holds `PushMessagingService`, `FirebaseSetup` (Firebase started from the `FCM_*` BuildConfig keys, no google-services plugin; empty keys turn push off) and the `notices` channel. A tapped eat-soon notice goes through `PushRouter` to `PantryTab(openItemId, onItemOpened)`. `RealtimeTables.core` includes `notification`.
- **QR** (MAINT-14): generate with a small in-house QR encoder in `:shared` (no ZXing) or ML Kit scan + `Bitmap` from the API-provided PNG; deep link `abodenestly://asset/<qr_code>`.
- **PDF export** (MAINT-13): download via API to cache dir, share with `FileProvider`.

## UI conventions
Every screen is built from its plan in `docs/DESIGN.md` (layout, states, interactions, tokens in Part A). Implement all listed states; deviations go into the PR and `docs/DESIGN.md` together.
- Material 3, dynamic color on Android 12+, dark theme via system.
- Destructive actions use a 5 s undo `Snackbar`, not confirm dialogs.
- Sync status chip (`syncing / offline / N to sync`, hidden when idle) in the global `TopBar` on every signed-in screen; it opens the sync sheet.
- Money with `BigDecimal` + `NumberFormat.getCurrencyInstance`; dates with `java.time`. Never `Double` for money.
- TalkBack content descriptions on all controls; minimum 48 dp touch targets.

## Module gating
`Household.modules` drives tabs, nav graphs and cross-module controls. A disabled module's Gradle module is still compiled but unreachable.

## Testing
Component tests use `createComposeRule`: one case per State and Interaction in the screen's `docs/DESIGN.md` plan (see `docs/TESTING.md` §7). E2E journeys are Compose UI tests under `androidTest/` on Gradle managed devices and follow `docs/TESTING.md` §8.

- Unit: JUnit 5 + `kotlinx-coroutines-test`; Room in-memory with Robolectric for DAO/outbox tests.
- Required for shopping/pantry stories: perform the action with a fake `ApiClient` that throws `IOException`, assert outbox row, then switch to a recording fake and assert push body.
- Pure logic (aisle sort, quantity parser, eat-soon, due dates) table-driven.
- Compose UI tests only for sign-in and household switch.

## Checklist before PR
- [ ] `checkModuleGraph` passes
- [ ] Writes via outbox; no direct network for data
- [ ] Works with module flag off
- [ ] Offline test for shopping/pantry
- [ ] Models from `:contract`
- [ ] No new dependency, or justified
- [ ] Feature ID in branch/commit/PR

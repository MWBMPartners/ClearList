# Widgets, Live Activities, Watch and Wear: design

WD-01, 19 December 2026. Branch `local/widgets-design`, cut from `main` at `caab4695`. This is a design only: nothing here is built yet. The owner approved the plan in `SCOPE.md`, and build agents implement this document literally.

**Sources read.**
- Every file in `ios/ClearlistWidget/` and `ios/ClearlistWatch Watch App/`.
- `ios/Clearlist/UtilitiesStyle.swift`, `ViewsComponentsStyleKit.swift`, `UtilitiesAppGroup.swift`, `AppIntentsToggleItemIntent.swift`, `ModelsShoppingActivity.swift`, `ServicesCompanionInbox.swift`, `ServicesExtensionItemMutation.swift`, `ServicesWatchConnectivityService.swift`, `ServicesShoppingActivityService.swift`, `ServicesListAlerts.swift`, `ModelsGroups.swift`, `UtilitiesInboxKeychain.swift`, `UtilitiesKeychain.swift`, `ContentView.swift` (§ widget snapshots, deep links), and the Xcode target membership exceptions.
- Android: `android/widget/`, `android/wear/`, `android/core/wear/`, `android/core/designsystem/` and `android/core/data/WidgetLists.kt`.
- `android/docs/API_CONTRACT.md` §3.4 and §3.12, `docs/groups/DESIGN.md` §2.2, §2.6 and D40, `docs/gdpr/PUSH_E2E.md`, `docs/STYLE_COVERAGE.md`, and `supabase/functions/list-notify/handler.ts`.

---

## 0. Reading guide

- **Decisions** are numbered **W1…W44** (§2). Scope lines are **S1…S92** (`SCOPE.md`). Tasks are **P1-…**, **P2-…** and **P3-…** (§12).
- **Phases.** The brief has four parts and asks for three phases.
  - **Phase 1** is styles (S1–S12).
  - **Phase 2** is widgets, the Lock Screen, Controls, Quick Settings tiles and privacy (S13–S35).
  - **Phase 3** is Live Activities and the server (S36–S46), and the Watch and Wear OS (S47–S61).

  The Watch and Wear work is in phase 3 because it reuses phase 3's style plumbing for Live Activities, and its data needs phase 2's snapshot.
- **Platform words.**
  - "The app" means the phone app on either platform.
  - "The extension" means iOS's `ClearlistWidgetExtension`, which renders widgets, Live Activities and Controls.
  - "The watch widgets" means the new watchOS widget extension, `ClearlistWatchWidgets`.
- **Copy marked OWNER REVIEW** is a proposal. Build it as written, and the owner may change it later, as in `docs/groups/DESIGN.md`.
- **Pixel sizes** are pt on iOS and dp/sp on Android, with the same numbers unless a row says otherwise.

---

## 1. Summary

1. **One set of style tokens, shared.**
   - **iOS.** `UtilitiesStyle.swift` splits in two. The tokens move to a new file, `UtilitiesStyleTokens.swift`, which compiles into the app, the extension, the Watch app and the watch widgets. The app-only parts stay where they are: `StyleStore`, the app icon, UIKit chrome and the view modifiers.
   - **Android.** Glance draws from `ClearlistColors` and `ListColors` through a new `WidgetPalette`.
   - **The chosen style** reaches each surface through a device-level mirror:
     - iOS: the App Group key `clearlist.widgetStyle`;
     - Watch: the WatchConnectivity key `style`;
     - Wear: the data item key `style`.
   - **Each widget** offers Match App (the default) or a fixed style. Android also offers Material You.
2. **One snapshot, many widgets.**
   - **What the app writes.** It writes a richer per-list snapshot (v2, additive) that carries what the person may do under the List Rules, plus three small new keys: groups, the inbox count and notices.
   - **What the extensions derive.** The Today, Group, Chores and Inbox views come from pure, shared, Foundation-only functions (`UtilitiesWidgetModels.swift`), with test vectors that both platforms run.
   - **Rule logic.** The extension never works out roles or rules itself.
3. **Actions stay where the credentials are.**
   - **Ticks** keep today's App Group path.
   - **Approvals** run in the app process through an intent that conforms to `LiveActivityIntent`, so the extension never holds a session.
   - **"+", Controls and Quick Settings tiles** open the app through new deep links.
4. **Live Activities get counts-only remote updates.**
   - **Trigger.** When a member ticks on a shared list, their app calls `list-notify` with the new kind `progress`.
   - **iPhones.** The server sends each other member's shopping Live Activity an APNs `liveactivity` push whose content-state is `{checkedCount, totalItems}`.
   - **Android.** Devices with a push key get a sealed FCM data message of the new category `live`.
   - **Storage.** Tokens live in `clearlist_live_activities`, which cascades from the push device row, and expire after 12 hours.
5. **Watch.**
   - **Payload.** WatchConnectivity carries snapshot v2, the style and the next trip plans.
   - **Outbox.** One durable outbox carries ticks, adds and reviews.
   - **Complications.** A new watchOS widget extension draws them.
   - **Interaction.** Double-tap is the "tick the top item" control on each screen.
   - **Family Setup.** A Family Setup Watch runs standalone: it signs in with Apple, keeps its own session and joins a list with a one-time join code.
6. **Wear OS matches.** The data layer gains the same payload and outbox; tiles and complications are added; and the launcher icon follows the phone's style through activity-aliases.

---

## 2. Decisions

### 2.1 Style module (S1–S12, S62)

**W1. iOS shares the tokens by splitting `UtilitiesStyle.swift`, not by copying them into a slim `WidgetStyle`.**
- **Moves** verbatim into the new file `ios/Clearlist/UtilitiesStyleTokens.swift` (imports `SwiftUI` and `Foundation` only):
  - `FontFamily` and `ListColors`;
  - the `Theme` struct with its stored tokens, `onListColor`, `usesSystemTabBar`, `theme(for:)`, `adjusted(_:)`, `size(of:)`, `listColors(_:)` and `listBaseColor(_:)`;
  - `extension Theme { static let native … compact }`;
  - `LookupCache`, moved out of `UtilitiesCurrency.swift`.
- **The Foundation-only core moves** into a second new file, `ios/Clearlist/UtilitiesStyleCore.swift`, which imports `Foundation` only:
  - `AppStyle`, from `UtilitiesStyle.swift` (it is a plain `String` enum);
  - `RGB`, from `UtilitiesStyle.swift`;
  - `AccentContrast`, from `ModelsShoppingActivity.swift`. Today that file compiles only `#if canImport(ActivityKit) && os(iOS)`, so the Watch and macOS can't use it.
  - the new `WidgetColorMaths` (W6).
- **Stays** in `UtilitiesStyle.swift` (app only): `StyleStore`, `AppFonts`, `Theme.current`, the `Font.app…` helpers, `appFont`, the styled modifiers, `Color.textOnFill(in:)` and the UIKit chrome.
- **Target membership.** Both new files are added to the membership exceptions of `ClearlistWidgetExtension`, `ClearlistWatch Watch App` and the new `ClearlistWatchWidgets`. The extension already compiles `ModelsShoppingActivity.swift`, which no longer defines `AccentContrast`, so nothing is defined twice.
- **Reasons:**
  1. **One source of truth.** A copy of the tokens drifts. Android's widget module already depends on the one copy in `:core:designsystem`.
  2. **`UtilitiesStyle.swift` can't join an extension as it is.**
     - `StyleStore.applyAppIcon` and `Theme.applyChrome` call `UIApplication.shared`, which isn't available in application extensions.
     - `StyleStore` reads `UserDefaults.standard`, which in an extension is the extension's own store, not the app's.
  3. **The split moves code without changing it.** No value changes, so no app golden moves.

**W2. The chosen style reaches other processes through a device-level mirror, not the account snapshot.**
- **The App Group key** `clearlist.widgetStyle` holds the `AppStyle` raw value as a plain string. It is **unscoped**: a style is a device setting, not account data.
  - It survives sign-out and account switches.
  - `removeAccountData` and `deactivateAccountScope` leave it alone.
  - It is in no export.
- **Writing it.** `StyleStore.style`'s `didSet` writes it through `AppGroupService.writeWidgetStyle(_:)`, and so does app launch (`ClearlistApp.init`).
- **After a change:**
  - `WidgetCenter.shared.reloadAllTimelines()`;
  - every running Live Activity is updated with its current state, so it redraws;
  - the Watch gets a new application context.
- **Reading it.** `AppGroupService.readWidgetStyleRaw() -> String?` returns the raw value. `WidgetStyleResolver.appStyle(raw:)` (W4) turns it into an `AppStyle`, and anything unknown is `.native`. The strings stay raw in `UtilitiesAppGroup.swift`, because the share and Safari extensions compile that file without the tokens.
- **Android.**
  - Widgets run in the app process and read `AppSetting.APP_STYLE` directly through `WidgetEntryPoint`.
  - `WidgetUpdates.follow` also follows `APP_STYLE`, so a style change redraws every widget.
  - The Wear data item carries `style` (W39).

**W3. Each widget chooses its look. Live Activities follow the app.**
- **iOS.** Every widget's configuration intent gains two parameters:
  - `style: WidgetStyleOption`, an `AppEnum` with the cases `matchApp` (default), `native`, `ledger`, `tint`, `soft` and `compact`. Its display names are "Match App", "Native", "Ledger", "Tint", "Soft" and "Compact".
  - `hideOnLockScreen: Bool`, default `false` (W25).
- **`TripNowNextWidget` changes configuration.** It moves from `StaticConfiguration` to `AppIntentConfiguration`, with `WidgetLookIntent` (`style` and `hideOnLockScreen` only). It keeps its kind, so widgets already placed keep working with the defaults.
- **Android.**
  - The configuration activity (`SelectListActivity`, and the new Group and Chores choosers) gains a "Style" row with Match App, Material You, Native, Ledger, Tint, Soft and Compact.
  - It also gains a "Hide on Lock Screen" switch, shown only when the host category is the lock screen (W25).
  - Both are stored in the widget's Glance state, under `clearlist.widget.style` (raw `matchApp`, `materialYou`, `native` and so on) and `clearlist.widget.hideLocked`.
  - Existing widgets have neither key, which reads as Match App.
- **Fixed surfaces.**
  - Live Activities, Android's ongoing notices and the watch complications have no per-instance choice. They follow the app style.
  - Controls and Quick Settings tiles are drawn by the system (a symbol and a title), so no style applies to them.

**W4. One rule decides how a widget draws in each rendering context.**

The pure function is `WidgetStyleResolver.look(option:appStyleRaw:context:)`, in `UtilitiesWidgetModels.swift`, mirrored in Android's `WidgetLook.kt`. It returns `(style: AppStyle, fills: Bool, typeface: TypefaceKind)`.
- **`style`.** If `option` is `matchApp`, it is the mirrored style (unknown is Native). Otherwise it is `option`. On Android, `materialYou` stays `materialYou` (W8).
- **`fills`.** It is true only in full colour with the container background shown:
  - iOS: `widgetRenderingMode == .fullColor` and `showsWidgetContainerBackground`;
  - Android: always true.
- **When `fills` is false.** This covers the tinted and clear Home Screen (rendering mode `.accented`), StandBy without a background, and accessory families. The widget then:
  - keeps its style's layout, row count and typeface;
  - drops every fill (the container, the Tint wash, Soft's off-white and the chip fills);
  - draws text in `.primary` and `.secondary`;
  - marks as `.widgetAccentable()` the ring's progress stroke, the count, the "+" glyph and the Approve glyphs.
- **Accessory families** (`.accessoryCircular`, `.accessoryRectangular`, `.accessoryInline` and `.accessoryCorner`, which iOS renders `.vibrant`):
  - use the system font;
  - use `.monospaced()` digits for Ledger and Compact counts, and `.rounded` for Native and Soft counts;
  - draw Ledger's ring as a 1.5 pt stroke with butt caps, and the others as the system `Gauge` (`.accessoryCircularCapacity`).

  These are the only style differences in those families.
- **Dark mode** needs no rule. Every token is a light/dark pair (`Color(light:dark:)` on iOS; a `ColorProvider(day, night)` on Android, W8).

**W5. Typefaces.**
- **Bundled faces on iOS.** Home Screen families (small, medium and large) and the Live Activity's Lock Screen card use the style's faces through `FontFamily`, in the extension. The 19 faces are:
  - Ledger: IBM Plex Sans Regular, Medium and SemiBold; IBM Plex Mono Regular and Medium;
  - Tint: Figtree Regular, Medium, SemiBold and Bold;
  - Soft: DM Sans Regular, Medium, SemiBold and Bold;
  - Compact: Manrope Regular, Medium, SemiBold and Bold; JetBrains Mono Regular and Medium.
- **How the extension gets them.** The 19 `.ttf` files gain target membership in `ClearlistWidgetExtension`, and `ClearlistWidget/Info.plist` lists them under `UIAppFonts`, so the system registers them at process start. That covers Live Activity rendering, which never runs a timeline provider. They add about 1.8 MB.
- **Weights.** Widgets never ask for `.light` or `.thin`.
- **The system font is used** for accessory families, the Dynamic Island, the Watch app, the watch complications and Wear. Those surfaces are monochrome, tiny or always dark, and Apple's guidance is the system font there. It keeps about 1.8 MB of fonts off the Watch.
- **Android Glance can't use bundled fonts** (RemoteViews takes only system families).
  - Every style uses `FontFamily.SansSerif`.
  - Counts use `FontFamily.Monospace` in Ledger and Compact.
  - This is a recorded platform difference (§3.6).

**W6. Two derived list-colour tokens are added. Everything else maps onto existing tokens (§3).**
- **`ListColors.widgetFill`** is Tint's wash for white text.
  - Light: `AccentContrast.readable(rgb.mixed(with: .black, 0.28).hex, on: "#FFFFFF", minimum: 6.0)`. The first argument is Tint's light base, the same value as `ListColors.baseShades(rgb, .tint).light`, written here without SwiftUI.
  - Dark: that colour mixed 30% toward `#121216` (Tint's dark canvas).
  - **Why it's needed.** No existing shade carries white text: Tint's base gives white only 2.9:1 on Amber, 3.5:1 on Teal, 4.1:1 on Orange and 4.1:1 on Emerald. At 6.0:1, the secondary text (white at 85%) still reads at 4.88:1 or more on every preset, in both modes.
- **`ListColors.pastel`** is Soft's ring and "+" fill.
  - Light: `rgb.mixed(with: .white, 0.4)`.
  - Dark: `rgb.mixed(with: .white, 0.3)` (which equals Soft's dark base).
  - It is decoration only: the count beside the ring carries the same information in `text`.
- **Where they're added.**
  - **iOS.** The hex maths is `WidgetColorMaths.widgetFill(hex:) -> (light: String, dark: String)` and `WidgetColorMaths.pastel(hex:)`, in `UtilitiesStyleCore.swift`. `ListColors` gains `widgetFill` and `pastel` as `Color(light:dark:)` built from them.
  - **Android.** The same functions and properties go in `core/designsystem/ListColors.kt`.
  - **Tests.** Unit tests pin the presets' hex values (§3.5).

**W7. The outer shape belongs to the system; inner shapes take the style's radii.**
- **The outer shape.** iOS doesn't let a widget change its outer corner. Android keeps `@android:id/background` with the system radius, for launcher consistency.
- **Inner shapes.** "Square corners" (Ledger) and "extra-round corners" (Soft) apply to everything inside: chips, panels, buttons, checkboxes and bars.
- **Nesting.** iOS panels use `ContainerRelativeShape` inset by the content margin, so they nest with the system corner.

**W8. Android: a Glance palette from the design system, and Material You on request.**
- **`WidgetPalette.of(style)`**, in the new file `widget/.../theme/WidgetLook.kt`, builds every role in §3 as a `ColorProvider(day = …, night = …)`.
  - The role colours come from `ClearlistColors.of(style, darkMode = false)` and `of(style, true)`.
  - The list colours come from `ListColors.of(hex, style, false/true)`.
- **Material You** maps the roles onto `GlanceTheme.colors`:
  - container: `widgetBackground`;
  - text: `onSurface`; secondary text: `onSurfaceVariant`;
  - ring and "+": `primary`; ring track: `secondaryContainer`;
  - chips: `surfaceVariant`; rules: `outline`.

  Below API 31, Material You falls back to Native. Its layout and density are Native's.
- **`WidgetColors.kt`** is retired. Native's container keeps its two values (`#EFEFF0` and `#1C1C1F`), which become `WidgetPalette`'s Native container.

### 2.2 Snapshot contract (S63–S65, S68–S70)

**W9. The app writes richer per-list snapshots, and the extensions derive each widget's view.**
- **Snapshot v2.** `WidgetListSnapshot` and `WidgetItemSnapshot` gain optional fields (§4.2). Old builds and the Watch ignore keys they don't know.
- **New App Group keys:**
  - `clearlist.widgetGroups`: readable groups and their lists;
  - `clearlist.widgetInbox`: the inbox count;
  - `clearlist.widgetNotices`: failure lines;
  - `clearlist.widgetStyle`, from W2.
- **Derivation.** Today, Group, Chores and Inbox content is computed when the timeline is built. The pure functions live in `ios/Clearlist/UtilitiesWidgetModels.swift` (Foundation only), from the snapshot, the Now and Next entries and the entry's date.
- **Reasons:**
  1. Today's content depends on the date ("due today" changes at midnight without the app running).
  2. One encoding feeds every widget, the Watch and Siri.
  3. Foundation-only code can be compiled and checked on macOS without a simulator (W43).
  4. The Watch and the watch widgets reuse the same functions.

**W10. The app works out what the person may do. The extension only reads it.**
- **Fields the app sets** with `ItemRules` and `SharedListSyncEngine.itemActor(for:)`:
  - `canAdd`;
  - `isAdmin`: `ItemRules.canReview`;
  - `needsApproval`: the list's `tickApproval` on a shared list;
  - per item, `tick`: `"allowed"`, `"pending"` or `"refused"`, meaning what a tap does now;
    - on an unticked item it is the `ItemRules.tick` outcome;
    - on a ticked item it is `allowed` if `canUntick`, else `refused`;
    - on a view-only list it is always `refused`.
- **A missing field means "not offered".**
  - A snapshot from a build before v2 has no `tick`, so it shows no checkbox until the app rewrites the snapshot (at its next launch).
  - `canAdd` nil hides "+", and `isAdmin` nil hides approvals.
- **Reason.** "A widget never offers what the person can't do" (S68). The admin state needs the members reply, which only the app has.
- **Personal lists** use `ItemActor.personal`: everything is allowed.

**W11. Companion writes obey the List Rules on the phone, in both apps.**
- **Today.** `ExtensionItemMutation.apply` (iOS) and `ListRepository.applyCompanionToggle` (Android) tick directly. On an approval list, the tick then shows ticked until the server's reply reverts it to pending.
- **New behaviour.** Before applying a queued toggle, both evaluate `ItemRules.tick` or `canUntick` for the current actor:
  - `refused`: the item isn't changed. The operation is still acknowledged.
  - `pending` on a tick: `item.askTick(userID:name:)`, as an in-app tick does.
  - `allowed`: as today.
- **Reason.** A snapshot can be older than a rules change, and the Watch and old widgets may send a tick that is now refused or pending.
- This is a bug in both apps today. It is recorded in `docs/IOS_RECOMMENDED_CHANGES.md` 1.54.

**W12. Pending ticks.**
- **How they look.** A pending item counts as left: it isn't ticked, as on the server (D33). It shows unticked with the `clock` symbol in place of its checkbox, has no tap target, and its accessibility value is "Waiting for approval".
- **The child's Chores ring** draws two segments: ticked items in the ring colour, and pending ones in the ring colour at 0.45 opacity. The count reads "N left", where N excludes both.
- **Admins.** Other people's pending ticks appear only in the Chores widget's "to approve" view, and only on lists where `isAdmin`.
- **Who sees the ticker's name.** `pendingBy` is written only when `isAdmin` is true or the tick is the person's own (`pendingMine`).

**W13. Group privacy.**
- **Where group fields come from.** `groupName` and `groupID` are written only when the group root is a row in the local store that is visible to the account (`isVisible(in:)`), live and not archived. A list-only member's device never stores the root (D8), so their snapshot has neither field.
- **The Group widget's picker** lists only the groups in `clearlist.widgetGroups`, which is built the same way.
- **No group name ever appears in:**
  - a Live Activity's attributes or state;
  - a Control;
  - a Quick Settings tile;
  - a push payload;
  - a complication.
- **A fixed bug.** `WidgetListSnapshot.encode(to:)` currently drops `groupName` (`UtilitiesAppGroup.swift:538-551`), so the "in {group}" subtitle never shows. v2 encodes it (`docs/IOS_RECOMMENDED_CHANGES.md` 1.53). Android already carries it.

**W14. Reloads are driven by the app, per kind. Timelines refresh every 60 minutes, not every 15.**
- **Each change reloads only the kinds it affects** (iOS `WidgetCenter.reloadTimelines(ofKind:)`):

  | Change | Kinds reloaded |
  |---|---|
  | `writeWidgetData` changed | List, Today, Group, Chores |
  | `writeGroceryListID` changed | List |
  | `writeNowNext` changed | Now and Next, Today |
  | `clearlist.widgetGroups` changed | Group |
  | `clearlist.widgetInbox` changed | Inbox |
  | `clearlist.widgetNotices` changed | Chores |
  | Style changed | all kinds |
  | An intent changed the snapshot | the kinds its key feeds |

- **Policies.**
  - Every provider's policy is `.after(now + 60 min)`.
  - Today and the List widget also add entries at their date boundaries (§4.6).
  - Today's `reloadAt` is the earliest of: the next local midnight, its last boundary, and now + 60 min.
- **Why not 15 minutes.** WidgetKit allows each widget roughly 40–70 reloads a day. The snapshot only changes when the app or an intent writes it, and both reload the timelines themselves, so a 15-minute poll spends budget to redraw identical data.
- **Android.**
  - `WidgetUpdates.follow` drives every widget class from the Room flows, `APP_STYLE`, the groups, the inbox count and the notices, with the same 500 ms settle.
  - The periodic work (`clearlist.widget.refresh`) moves from 15 to 60 minutes.
  - The one-off redraw at `WidgetContent.nextRedraw` also covers Today's midnight.

**W15. Snapshot size is unchanged.**
- The App Group snapshot keeps every item of every list, as today. The widget extension's memory limit isn't near.
- The Watch keeps its 60,000-byte trimming (`WatchPayload`). The new context keys count inside that budget (W31).

### 2.3 Actions and credentials (S17, S18, S24, S30–S33, S66, S67)

**W16. Ticks keep today's path.**
- **The path.** `Button(intent: ToggleItemIntent)` is a `LiveActivityIntent`, so it runs in the app process. It writes the App Group toggle queue, mirrors the change in the snapshot and reloads.
- **New guard.** The intent's guard also checks the item's `tick` field. It returns quietly when that field is `refused`, nil, or `pending` on an unticked item.
- **Android.** `ToggleItemAction` keeps calling `CompanionToggles.toggle`, which now applies the rules (W11).

**W17. Approvals run in the app process, and the extension holds no credential.**
- **The intent.** `ApproveTicksIntent: AppIntent, LiveActivityIntent` (new file `ios/Clearlist/AppIntentsApproveTicksIntent.swift`, a member of the app and the extension).
  - Parameters: `listID`, `itemIDs` (a comma-separated string of lowercase UUIDs, 1–50 of them) and `accountScope`.
  - Because it is a `LiveActivityIntent`, iOS runs `perform()` in the app process, launching the app in the background if needed. `ToggleItemIntent` already relies on this.
  - It calls `CompanionReview.perform`, in the new file `ios/Clearlist/ServicesCompanionReview.swift`, which uses `SupabaseManager.shared.reviewTicks(listID:items:action:)` with the app's own session from its keychain.
- **Android.** `ApproveTicksAction` (a Glance `ActionCallback`) already runs in the app process, and calls the repository's `reviewTicks` with the app's session.
- **Alternatives rejected:**
  - **Share the Supabase session through a keychain access group.**
    - Supabase rotates refresh tokens and detects reuse. If the app and the extension both refresh, one of them uses a spent token, and the app's refresh failure path signs the person out (`ServicesSupabaseManager.swift:1014`).
    - It would also put a full-account credential in a process that renders untrusted text.
  - **A scoped "widget key", like the share extension's capture key** (`UtilitiesInboxKeychain.swift`, sent as `X-ClearList-Capture`).
    - That precedent exists because the share extension must work without the app.
    - An approval key would need a new Edge function, key issue and revocation, and a server-side scope check, all for an action the app process can already perform.

  The share extension's principle carries over: never give an extension the session.
- **A fallback if iOS ever runs the intent in the extension.** The app target alone conforms `ApproveTicksIntent` to the protocol `CompanionReviewing`, which performs the review. This is the same pattern as `ToggleItemIntent`'s `LiveActivityTapReflecting`. When the conformance is missing, `perform()` knows it is running in the extension, and it:
  1. queues the review in `clearlist.reviewQueue`;
  2. updates the snapshot optimistically;
  3. posts `.companionInboxChanged`.

  The app then sends the review when it next runs (W19). No credential is needed in either case.

**W18. When an approval fails.**

`CompanionReview.perform` goes through these steps:
1. **Check the snapshot.** It must show `isAdmin` for the list under `accountScope`. If not, it writes the notice "You can't approve ticks on {list} any more." and stops.
2. **Show the approval at once.** In the snapshot, each item becomes ticked, its pending fields are cleared and its `tick` becomes `allowed`. Then it reloads the Chores, List and Today kinds.
3. **Call `clearlist_review_ticks(p_list, p_items, 'confirm')`:**
   - **Success:** `notifyList(kind: "reviewed")` as `SharedListSyncEngine.reviewTicks` does, then post `.companionInboxChanged` so a running app pulls the list.
   - **Network error or a timeout over 10 s:** it queues `ReviewQueueItem` under the App Group inbox kind `clearlist.reviewQueue` and keeps the optimistic state. The app drains the queue (W19).
   - **401, or no session:** it reverts the snapshot and writes the notice "Sign in to ClearList to approve."
   - **42501 (`not_admin`, `forbidden`):** it reverts and writes "You can't approve ticks on {list} any more."
   - **Anything else:** it reverts and writes "Couldn't approve. Open ClearList to try again."

**About notices.**
- A notice is a `WidgetNotice(kind: "chores", text:, until: now + 1 h)` under `clearlist.widgetNotices`. The Chores widget shows the newest one that hasn't expired, above its rows, in `Color.warningText` (Tint: white with `exclamationmark.triangle.fill`).
- A later success clears notices of the same kind.

All the copy above is OWNER REVIEW.

**Android.** It mirrors these steps, with the notices kept in the widget module's DataStore (`widget_notices`).

**W19. The review queue drains when the app is online.**
- **iOS.** `CompanionReview.drain(scope:)` runs in four places: on `.companionInboxChanged`, on foreground, on reconnect (the engine's reachability callback), and after sign-in. It sends each queued item in order:
  - On success, or on a definite refusal (400, 403 or 42501), it acknowledges the item. On a refusal it also writes a notice.
  - It keeps the item on a network error.
  - `clearlist_review_ticks` skips items that are no longer pending, so a repeat is harmless.
- **Android** does the same in `CompanionReviews` (new, `:core:data`).
- **The phone's Watch handler** uses the same queue and drain (W32).

**W20. "+" opens Quick Add. No text is typed in the widget.**
- **The button.** `Link(destination: clearlist://add?list=<id>)` opens the list with its add bar focused and the keyboard up. Its glyph is 26 pt and its tap area is at least 44×44 pt.
- **When it shows.** Only on medium and large List widgets where `canAdd == true`.
- **Why a link.** WidgetKit has no text entry. A Lock Screen inline or circular family can't host a second tap target.
- **Android.** The same URI, through a Glance `actionStartActivity` with the package set, which `AppLinkRouter` handles.

**W21. New deep links, the same on both platforms.**

| URL | Opens | Unknown or invisible id |
|---|---|---|
| `clearlist://list?id=<list>` (exists) | the list | Home |
| `clearlist://add?list=<list>` | the list, add bar focused. If `canAdd` is now false: the list, plus the toast `ItemRules.addRefusal` | Home |
| `clearlist://shop?list=<list>` | the list, then Shopping Mode | Home |
| `clearlist://scan` | the receipt scanner (`ReceiptScannerView` / Android's scanner) | — |
| `clearlist://inbox` | the Smart Inbox sheet (Home if the inbox is off) | — |
| `clearlist://review?list=<list>` | the list, then the Ticks to Approve sheet (admins), else the list | Home |
| `clearlist://group?id=<group>` | the group page | Home |
| `clearlist://directions?trip=<trip>&plan=<plan>` | directions to the plan's place, through `DayMap.appleMaps(to:mode:)` and `TravelOpener` (Android: its maps opener) | the trip's day |

- **iOS** adds cases to `ContentView.handleDeepLink` (`ContentView.swift:550`). **Android** adds them to `AppLinkRouter`, in `core/data/AppLinks.kt`.
- **The Live Activity links to the app for directions** (`clearlist://directions`), not to `maps.apple.com`. A Live Activity's links are meant to open the app; the app then hands over to Maps.

**W22. Controls (iOS 18) open the app through intents.**
- **Where they live.** A new file, `ClearlistWidget/ClearlistControls.swift`, is added to `ClearlistWidgetBundle`. Each control is a `ControlWidgetButton`. Its action is an intent with `openAppWhenRun = true`, in `ios/Clearlist/AppIntentsControlIntents.swift` (a member of the app and the extension).
- **How each intent routes.** `perform()` stores the route in `UserDefaults.standard`, which the app observes, as `StartShoppingIntent` already does with `clearlist.openListID`:

  | Intent | Writes |
  |---|---|
  | `OpenAddItemIntent(list:)` | `clearlist.openListID` = id and `clearlist.openListAction` = `"add"` |
  | `OpenShoppingIntent(list:)` | `clearlist.openListID` = id and `clearlist.openListAction` = `"shop"` |
  | `OpenReceiptScannerIntent` | `clearlist.openReceiptScanner` = true |

- **The three controls:**
  - **Add to List:** `AppIntentControlConfiguration` with `ControlListIntent`. Its list parameter defaults to the primary writable list, and it only offers lists where `canAdd`.
  - **Start Shopping:** `ControlListIntent`, defaulting to the primary grocery list.
  - **Scan Receipt:** `StaticControlConfiguration`.
- **Reasons.** Controls can't take text. An `openAppWhenRun` intent runs in the app, which already has a router, and needs no universal-link setup.

**W23. Android Quick Settings tiles.**
- **The tiles.** `AddItemTileService` and `StartShoppingTileService` (new, in `widget/.../tiles/`). Their labels are "Add Item" and "Start Shopping".
- **Subtitle.** The primary writable or grocery list's name, but null when `isLocked()` (privacy).
- **A tap.** It starts `clearlist://add?list=` or `clearlist://shop?list=`:
  - on API 34+, through `startActivityAndCollapse(PendingIntent)`;
  - below that, through `startActivityAndCollapse(Intent)`.

  When the device is locked, the tap goes through `unlockAndRun { … }`.
- **No list.** With no list, the tile is `STATE_UNAVAILABLE` and its subtitle is "Open ClearList".

**W24. The Lock Screen families belong to the List widget.**
- `ClearlistWidget` adds `.accessoryCircular`, `.accessoryRectangular` and `.accessoryInline`, using the same `SelectListIntent`.
- The "next trip stop" rectangular is the existing `TripNowNextWidget` family, restyled. It also gains `.accessoryInline` ("Leave in 12 min · Tower of London").
- **Android has no phone Lock Screen families.**
  - The List (small) and Today widgets declare `android:widgetCategory="home_screen|keyguard"`. That lets them sit on the lock screen of Android 15+ tablets that offer one.
  - There is no equivalent of the circular and inline families. This is a recorded platform difference.

### 2.4 Privacy (S34, S35, S26)

**W25. Hide on Lock Screen.**
- **iOS.** When `hideOnLockScreen` is true, every name the widget draws gets `.privacySensitive()`. iOS then redacts them when the device is locked, on the Lock Screen and in StandBy. The names covered are:
  - list, group, item, trip and plan names;
  - adder, assignee and ticker names;
  - the next stop's caption.

  Counts, rings, dates and glyphs stay visible.
- **Android.**
  - Only widgets hosted on the keyguard can be on a lock screen, so the switch shows only there (`OPTION_APPWIDGET_HOST_CATEGORY == WIDGET_CATEGORY_KEYGUARD`).
  - When it is on, each name is drawn as "•••" at all times, because RemoteViews can't react to the lock state.
- **Default.** Off on both, as today's widgets show names.

**W26. The Smart Inbox widget is content-free by construction.**
- `clearlist.widgetInbox` holds `{count, enabled}` and nothing else: no sender, subject, merchant or item.
- The widget's text is only the count sentence.
- This matches the inbox notifier, which sends "N items need a look" and no content.

### 2.5 Live Activities (S36–S46, S71–S74)

**W27. Remote updates carry counts only, and names come from the device.**
- **The push.** When another member ticks, the server sends the shopper's Live Activity an APNs push of type `liveactivity`. Its `content-state` is exactly `{"checkedCount": <int>, "totalItems": <int>}`.
- **The decode.** Every other `ShoppingActivityAttributes.ContentState` field is optional, so the system decodes it unchanged, with `currentAisleItems` nil.
- **What the extension then draws.** When a `.solo` activity's state has `currentAisleItems == nil` and items are left, it draws rows from the local App Group snapshot, through `LiveActivityRows.fallback(listID:snapshot:limit:)` in `UtilitiesWidgetModels.swift`. That gives the first `limit` items of the list in snapshot order that are unticked and whose `tick` isn't `refused`.
- **The basket total** isn't in a remote state, so it hides until the app's next local update.
- **Never in the push:**
  - an `alert` (an alert's text would be clear text);
  - `push-to-start` (that would send the attributes, with the list's name, through Apple);
  - the list id, a name or an amount.
- **What Apple sees.** That an activity token got two integers.
- **The same idea as the sealed push** (`docs/gdpr/PUSH_E2E.md` §1): the text is composed on the device, from data the device already has.

**W28. The trigger is the ticking member's app, through `list-notify` kind `progress`.**
- **When it calls.** 3 s after the last local tick, untick, add, remove or cross-out on a shared list where the person isn't a viewer, the app calls `list-notify` with `{"listId","kind":"progress"}`. It doesn't check whether anyone has an activity.
- **What the server does.** It decides who has activities, counts the items, rate-limits (one send per list and actor every 5 s) and sends.
- **Why not reuse `collected`.** That kind is batched for 90 s by design. Why not a database trigger: it would need `pg_net` and a webhook that no other feature uses.
- **Cost.** One Edge call per burst of edits on a shared list. An older app never calls `progress`, so its ticks update activities only when the shopper's app next runs.
- **iOS reporter.** It lives in `ListAlerts`, as `ListAlerts.listChanged(listID:)`.
  - It debounces each list for 3 s, and isn't persisted.
  - A 429 reply retries once after `min(retryAfter, 10)` s.
  - Every other reply, and any network error, is dropped.
- **Android** puts the same reporter in its `ListAlerts` port.

**W29. Tokens live in `clearlist_live_activities`, tied to the push device row.**
- **Each row:** one activity, per device and kind.
- **Its foreign key** is `device_token → clearlist_push_devices(token) ON DELETE CASCADE`, so a row disappears when:
  - the person signs out (`clearlist_unregister_push_device`);
  - the device's token dies;
  - the 20-device cap drops the device;
  - the account is deleted (`auth.users` cascades to the device, then to the activity).
- **Other ways a row goes:** it expires at 12 hours (iOS ends a Live Activity after 8 hours active plus 4 on the Lock Screen), or the app ends the activity (`clearlist_end_live_activity`).
- **The export.** The account export lists the activities without their tokens, as it does push devices.
- **Full plan:** §7.

**W30. Android gets the same through a sealed FCM message, category `live`.**
- **The ongoing notice.** Android's shopping notice (`AndroidShoppingNotices`) registers the device's FCM token for the shopping lists (`p_activity_token` NULL).
- **What the server sends.** Devices with a push key get a sealed data message (`docs/gdpr/PUSH_E2E.md` §3, new category `live`). Its plaintext is:

  ```json
  {"title":"","body":"","thread":"live","data":{"live":"shopping","listIDs":"<id>,<id>","checked":"7","total":"12"}}
  ```

- **What the app does with it.** It never shows a notification for `live`. It updates its ongoing notice's counts, and then pulls those lists.
- **Devices without a key get nothing**, never plaintext. This extends E-9.
- **What the AAD stops.** It binds the category, so a `live` envelope can't be replayed as a `list` alert.

**W31. Every Live Activity follows the style. The island stays dark.**
- **The Lock Screen card** uses §3's roles, with `activityBackgroundTint` set to the style's container colour.
- **The Dynamic Island is always black.** Its accent depends on the style:
  - Native, Tint, Soft and Compact: `AccentContrast.readable(<the dark base hex of ListColors>, on: "#000000")`;
  - Ledger: `#EDEDED`.
- **Reading the style.** The extension reads `clearlist.widgetStyle` when it renders.
- **Live Activities on the Watch.** Shopping and Trip day also declare `.supplementalActivityFamilies([.small])` with a `.small` layout (§6.4), so the Watch's Smart Stack shows them styled.

### 2.6 Watch (S47–S58, S60, S75–S78)

**W32. Data sync stays on WatchConnectivity. The context gains v2 and one outbox carries every action.**
- **Application context.** It gains three keys:
  - `v: 2`;
  - `style`: the `AppStyle` raw value;
  - `nowNext`: an encoded `[NowNextEntry]` with at most 4 entries.

  `lists` carries snapshot v2. `nowNext` is encoded first, and `WatchPayload`'s 60,000-byte budget shrinks by its size.
- **Watch to phone messages** (`type`). Each carries `operationID` and `accountScope`. Toggles also carry `sourceID` and `sourceSequence`, as today:
  - `toggle` (exists);
  - `add`: `{listID, text}`;
  - `review`: `{listID, itemIDs, action: "confirm"|"reject"}`;
  - `requestSync` (exists).
- **The phone's answers.** For a toggle and an add, the phone acknowledges with `queueAccepted` or `queueRejected`, as today. For a review, it answers after `CompanionReview.perform` returns. An offline review counts as accepted, because it is queued.
- **The watch's outbox.** The watch's `AppGroupInbox` holds three kinds:
  - `clearlist.toggleQueue` (exists);
  - `clearlist.watchAddQueue`;
  - `clearlist.watchReviewQueue`.

  `flushOutbox()` replaces `flushPendingToggles()`, with the same in-flight rules and `transferUserInfo` fallback. Operations sent while the phone is unreachable wait in the durable queue. This is the offline tick queue (S57).
- **Complications get their own transfer.** When `session.isComplicationEnabled` and the primary list's left count or the next plan changed, the phone sends the context through `transferCurrentComplicationUserInfo` with `"type":"context"`, which wakes the watch app. It does this at most once every 20 minutes, and only while `remainingComplicationUserInfoTransfers > 5`. Otherwise it uses `updateApplicationContext`.

**W33. Approvals from the Watch go through the phone, or directly in standalone mode.**
- **A paired watch** sends `review`. The phone app is launched in the background, runs `CompanionReview.perform` and answers.
- **A standalone watch** (W36) calls `clearlist_review_ticks` with its own session.
- **No paired watch holds a session.** Reason: one credential per device is the rule since PUSH_E2E (E-2), and a paired watch is always one hop from the phone.

**W34. Complications are a new watchOS widget extension, `ClearlistWatchWidgets`.**
- **Membership.** It is embedded in the Watch app, with these files: `UtilitiesAppGroup.swift`, `UtilitiesExtensions.swift`, `UtilitiesStyleCore.swift`, `UtilitiesStyleTokens.swift`, `UtilitiesWidgetModels.swift` and `ModelsItemRules.swift`.
- **Data.** It has the entitlement `group.com.mwbm.Clearlist` (the watch's own container) and reads the snapshot the Watch app writes there.
- **Writes and reloads.** After each context, the Watch app writes `writeNowNext` and `writeWidgetStyle`, then calls `WidgetCenter.shared.reloadAllTimelines()` when either changed.
- **Widgets:** §8.3.
- **Configuration.** `WatchSelectListIntent` implements `recommendations()`, with one per list for the first 8 in Home order, because watchOS has no edit UI for complications.

**W35. Double-tap is one control per screen.**
- **Where it goes.** `.handGestureShortcut(.primaryAction)` sits on exactly one button per screen:
  - the list's "Tick next" header button;
  - Shopping's big tick button;
  - the top row's Approve in Ticks to Approve;
  - the top chore's tick in My Chores.
- **"Next" and "top" mean** the first item in snapshot order that is unticked and whose `tick` is `allowed` or `pending`.
- **When the button is hidden.** If there is no such item, it is hidden, and double-tap does nothing.
- **Availability.** watchOS 11+ (the target is 26.2).

**W36. A Family Setup Watch runs standalone.**
- **Behind a switch.** All of this is built behind the compile-time switch `CLEARLIST_WATCH_STANDALONE`, which is off until the owner answers §13.
- **The plist.** `WKRunsIndependentlyOfCompanionApp` becomes `YES` in both Watch configurations, so the app installs on a Family Setup Watch. It flips in the same change that turns the switch on.
- **A paired Watch is unchanged.** It keeps using WatchConnectivity.
- **The mode.**
  - It is `.paired` when `WCSession.default.isCompanionAppInstalled`.
  - Otherwise it is `.standalone`: Sign in with Apple on the watch (the OIDC flow of API_CONTRACT §1.1), with the session in the watch's keychain under service `com.mwbm.Clearlist.watch`, account `supabaseSession`, `AfterFirstUnlockThisDeviceOnly`.
- **The standalone client** (§8.6) reads the account's lists and items, ticks, adds, reviews and redeems join codes, with its own durable outbox.
- **Joining a list.** A child with no other device joins with a join code (W37).

**W37. Join codes: a short, one-time code for an existing invite.**
- **Making one.** An admin who is showing an invite taps "Code for a Watch". The server makes a 10-character code that is:
  - Crockford base32 (no I, L, O or U), shown as `ABCDE-FGHJK`, so 50 bits;
  - valid for 15 minutes;
  - single use;
  - stored as a SHA-256 hash.
- **Redeeming it.** The watch types the code, and the server accepts the underlying invite for the watch's account. Attempts are limited to 10 per account per hour.
- **Why.** Invites are links, and a Family Setup Watch can't open one or scan a code. A 50-bit, 15-minute, rate-limited code can't be guessed in practice (10 tries an hour against 2^50).
- **Full plan:** §7.6.

**W38. The Watch app icon stays Native.**
- **The SDK has no API for it.** In the watchOS 27.3 SDK, `UIApplication.setAlternateIconName`, `supportsAlternateIcons` and `alternateIconName` are `API_UNAVAILABLE(watchos)` (`UIKit.framework/Headers/UIApplication.h:277-283`). `WatchKit`, `SwiftUI` and `WidgetKit` have no alternate-icon API.
- **So** the Watch keeps the Native `AppIcon` (byte-identical to the phone's default).
- Task P3-W7 re-checks this against each new SDK.
- **Re-checked for P3-W7 (19 December 2026): still no API.** SDK: WatchOS27.3.sdk and WatchSimulator27.3.sdk (Xcode 27.3, build 24S306). `grep -rn lternateIcon` over each finds only `UIKit.framework/Headers/UIApplication.h:277`, `:280` and `:283` (`supportsAlternateIcons`, `setAlternateIconName:completionHandler:`, `alternateIconName`), each marked `API_UNAVAILABLE(watchos)`. A wider search (`alternate app icon`, `setAlternate`) finds nothing in WatchKit, SwiftUI or WidgetKit. So the Watch keeps `AppIcon` (Native), and no code changed.

### 2.7 Wear OS (S59, S61, S79)

**W39. The data layer gains the same payload and one outbox.**
- **The data item** `/clearlist/lists` gains three keys:
  - `v` (2);
  - `style`: the `AppStyle` raw value;
  - `nowNext`: JSON of `[NowNextEntry]`, at most 4.

  `lists` carries snapshot v2, inside `WatchPayload`'s 60,000-byte levels.
- **Messages on `/clearlist/phone`** gain `add` and `review`, as `WatchMessage` subtypes in `core/wear/WatchMessages.kt`.
- **Receipts** stay on `/clearlist/watch`.
- **`WatchOutbox`** holds a sealed `OutboxEntry` (`Toggle`, `Add`, `Review`) instead of toggles only.
- **The phone side** is `core/data/WatchCompanion.kt` plus `CompanionReviews`.

**W40. Tiles and complications.**
- **Tiles.** The existing `ClearlistTileService` is restyled and gains a "Tick" chip for the next item. The new `ChoresTileService` shows "N to approve" with Approve for an admin, or the child's ring and top chore.
- **Clicks.** A tile click carries `lastClickableId` (`tick:<list>:<item>` or `approve:<list>:<item>`). `onTileRequest` enqueues the action in `WatchOutbox` and returns the updated layout.
- **Complications.** Four `SuspendingComplicationDataSourceService`s (§9.3). They update by push, through `ComplicationDataSourceUpdateRequester.requestUpdateAll()` when `WatchGraph.tilesChanged` fires, with `UPDATE_PERIOD_SECONDS` 0.

**W41. The Wear launcher icon follows the phone's style.**
- **The manifest.** `wear/src/main/AndroidManifest.xml` moves the `MAIN`/`LAUNCHER` intent filter from `.WatchActivity` to five `activity-alias`es, `.launcher.Native` … `.launcher.Compact`, exactly as `android/app` has them.
  - Native is enabled; the rest are disabled.
  - Each uses the icon `@mipmap/ic_launcher[_style]` and the same `roundIcon`.
- **The resources.** These are copied byte for byte from `android/app/src/main/res` into `android/wear/src/main/res`:
  - `mipmap-anydpi/ic_launcher_{ledger,tint,soft,compact}.xml`;
  - every density's `ic_launcher_{style}_foreground.webp`;
  - `drawable/ic_launcher_{style}_background.xml`;
  - `drawable-nodpi/ic_launcher_{style}_monochrome.png`.
- **Applying it.** `WatchLauncherIcon.apply(context, style)` is new (`wear/.../WatchLauncherIcon.kt`, a port of `app/.../LauncherIcon.kt`).
  - It takes `AppStyle` from `:core:model` (add the dependency if missing).
  - It runs when the activity stops (`ON_STOP`) and the data item's `style` differs from the one applied. A Wear launcher may restart an app whose icon changes in front of the person.
  - It enables the new alias first, then disables the others with `DONT_KILL_APP`.
- **Tests:** §11.2.

**W42. A standalone Wear watch has the same features as the Apple Watch.**
- **Mode.** `com.google.android.wearable.standalone` becomes `true`. The mode is `.standalone` when no node has the capability `clearlist_phone_app` and the person chose "Use Without a Phone".
- **Sign-in.** Credential Manager on Wear (`GetGoogleIdOption`), giving a Google ID token for the flow in API_CONTRACT §1.7.
- **The session** lives in a file wrapped by an Android Keystore key, the way `KeystorePushKeyVault` keeps push keys. It is left out of Auto Backup.
- **The switch.** It is behind the same switch as W36: a `BuildConfig` field, `WATCH_STANDALONE`, false by default. The manifest flag flips with it.
- **The rest** follows W36 and W37.

### 2.8 Testing (S80–S84)

**W43. iOS checks.**
- **No iOS snapshot test can run without a simulator.** Every UI and unit test target in `check.sh` needs one, and the extension's SwiftUI can't be rendered on macOS from a command-line build. The macOS AppKit branch of `Color(light:dark:)`, the missing ActivityKit and the iOS-only modifiers rule that out.
- **What does run without a simulator:**
  - **The new `ios/scripts/check-widgets.sh`.** It compiles the Foundation-only files with the runner `WidgetLogicCheck.swift`, using `swiftc` on macOS, as `check-inbox.sh` does. It then runs every case in `ios/ClearlistTests/WidgetVectors.json`. The files are:
    - `UtilitiesAppGroup.swift`;
    - `ModelsItemRules.swift`;
    - `UtilitiesWidgetModels.swift`;
    - `UtilitiesStyleCore.swift`.
  - **A Debug build for `generic/platform=iOS Simulator`.** It compiles every `#Preview` and the gallery, and needs no booted simulator.
- **With a simulator:**
  - unit tests (`WidgetModelsTests` and the others in §11.1);
  - `WidgetGalleryUITests`, which captures each widget in each style.

**W44. Android checks.** Roborazzi goldens for every widget, tile and complication state in every style, light and dark where the surface has both. Glance structure tests through `runGlanceAppWidgetUnitTest`. A vectors test that reads iOS's `WidgetVectors.json` through `iosSourceInputs`, as `WidgetSourcesTest` reads the Swift sources. Full plan: §11.2.

---
## 3. Per-style visual spec (S3–S12, S90)

Every value below is an existing token (`Theme` on iOS, `ClearlistColors` / `StyleMetrics` / `ListColors` on Android) unless it is marked **new**.
- **`L.x`** means the widget's list colours, `ListColors(hex, style).x`, for example `L.base`.
- **Tokens without a prefix** are the style's `Theme` tokens.
- **Light and dark.** Every token is already a light/dark pair.

### 3.1 Roles in full colour (`fills == true`)

| Role | Native | Ledger | Tint | Soft | Compact |
|---|---|---|---|---|---|
| Container | system `.fill.tertiary` (Android `#EFEFF0` / `#1C1C1F`) | `canvas` | **`L.widgetFill`** (new, W6) | `canvas` (warm off-white `#F4F3F0` / `#18181B`) | `surface` |
| Primary text | `.primary` (Android `text`) | `text` | `#FFFFFF` | `text` | `text` |
| Secondary text | `.secondary` (Android `textSecondary`) | `textSecondary` | `#FFFFFF` at 0.85 | `textSecondary` | `textSecondary` |
| Ticked row text | `textTertiary`, struck through | `textTertiary`, struck through | `#FFFFFF` at 0.55, struck through | `textTertiary`, struck through | `textTertiary`, struck through |
| List marker | 8 pt circle in `L.base` before the name ("list colour as a dot") | none | none (the container is the colour) | none (emoji only) | 6 pt circle in `L.base` |
| Ring progress | `L.base`, round caps | `text`, butt caps | `#FFFFFF`, round caps | **`L.pastel`** (new, W6), round caps | `L.base`, round caps |
| Ring track | `L.base` at 0.18 | `separator` | `#FFFFFF` at 0.25 | `track` | `track` |
| Header rule | `separator`, 0.5 pt | `rule`, 1 pt | none | none | `separator`, 0.5 pt |
| Row separators | none | `separator`, 0.5 pt | none | none | `separator`, 0.5 pt |
| Checkbox (unticked) | circle, 1.5 pt `L.base` at 0.6 | square (radius 0), 1 pt `text` | circle, 1.5 pt `#FFFFFF` at 0.85 | circle, 2 pt `L.pastel` | circle, 1.5 pt `L.base` |
| Checkbox (ticked) | `checkmark.circle.fill` in `L.base` | filled square in `text`, with a check in `onCTA` | `checkmark.circle.fill`, white | `checkmark.circle.fill` in `L.pastel` | `checkmark.circle.fill` in `L.base` |
| Not tickable (`refused`) | a 4 pt `circle.fill` bullet in `textTertiary`, no tap target (all styles; Tint: white at 0.55) | | | | |
| Pending | `clock` in `.secondary` | `clock` in `text` | `clock` in white at 0.85 | `clock` in `textSecondary` | `clock` in `textSecondary` |
| Chip | capsule, `field` fill, `textSecondary` | rectangle (radius 0), 1 pt `separator` border, no fill, `textSecondary` | capsule, white at 0.18, white text | capsule, `surface` fill, `textSecondary` | radius `chipRadius` (8), `field` fill, `textSecondary` |
| "+" button | circle, `L.base` fill, `L.onBase` glyph | square (radius 0), 1 pt `rule` border, `text` glyph | circle, `#FFFFFF` fill, glyph in `L.widgetFill` | circle, `L.pastel` fill, `L.ink` glyph | radius 6, `accentFill` fill, `onAccentFill` glyph |
| Approve button | `checkmark.circle.fill` in `L.base` | square 1 pt `rule`, `checkmark` in `text` | white circle, check in `L.widgetFill` | `L.pastel` circle, `L.ink` check | `accentFill`, radius 6, `onAccentFill` check |
| Inner panel | none | none | none | the medium and large row area sits on a `surface` panel, radius `cardRadius` (18), `ContainerRelativeShape` | none |
| Notice line | `Color.warningText` | `Color.warningText` | white, with `exclamationmark.triangle.fill` | `Color.warningText` | `Color.warningText` |
| Footer progress bar (large) | 5 pt capsule: `L.base` on `.quaternary` | 1 pt line: `text` on `separator` | 5 pt capsule: white on white at 0.25 | 6 pt capsule: `L.pastel` on `track` | 3 pt capsule: `L.base` on `track` |

**Multi-list widgets (Today, Chores, Inbox) in Tint** use `ListColors("#5856D6", .tint).widgetFill`. That is Indigo, the app's own colour; white text reads on it at 8.87:1 in light mode. The Group widget uses its group's accent.

**When `fills == false`** (W4), every fill above is dropped:
- text is `.primary` or `.secondary`;
- the strokes are `.primary` at the same widths, with progress, counts, "+" and Approve marked `widgetAccentable`;
- the layout, row count and typeface stay the style's own.

### 3.2 Type

| Use | Native | Ledger | Tint | Soft | Compact |
|---|---|---|---|---|---|
| Names and rows | SF (system) | IBM Plex Sans, weights through `Theme.adjusted` | Figtree | DM Sans | Manrope |
| Counts (rings, "5 left", "N to approve") | SF Rounded, bold | IBM Plex Mono, Medium | Figtree, Bold | SF Rounded, bold | JetBrains Mono, Medium |
| Section labels (Today, Chores) | 11 pt semibold, capitals, tracking 0.6 | 11 pt medium, capitals, tracking 0.6 | 12 pt semibold, sentence case | 12 pt semibold, sentence case | 10 pt semibold, capitals, tracking 0.6 |

Capitals follow `capitalHeaders`. Android uses SansSerif throughout, with Monospace counts for Ledger and Compact (W5). Sizes are in §3.3.

### 3.3 Sizes and spacing per family (pt / dp; Compact in brackets where it differs)

Content margins are the system's. On iOS that is 16 pt and `contentMarginsDisabled` isn't used. Android uses 12 dp.

| Family | Layout |
|---|---|
| **Small** | **Ring:** diameter 82 [76]. Stroke: Native 7, Ledger 1.5, Tint 8, Soft 9, Compact 5. **Centre:** the count, 24 [22] (Tint 26), over the caption "left", 11 in secondary. When everything is ticked, the centre is `checkmark` 24 with "Done". **Label** under the ring, 10 below: marker, then emoji 13, then name 12 semibold, one line. Budget lists keep today's budget ring (`ringColor`, `budgetUsageRatio`). |
| **Medium** | **Header, 22 high:** marker, emoji 15, name 15 semibold [13], then a spacer, a mini ring (18, stroke 2.5; Ledger 1) with "5 left" at 12 in the count face, then "+" (26 visual, 44×44 tap). **Then** a 5 pt gap, the header rule, and 5 pt. **Rows:** 4 [5] rows. Each is 13 pt [12] text, vertical padding 2 [1]: the glyph (11; pending `clock`, refused bullet, else none, since medium rows aren't tappable), emoji 15 [13], the name in one line, a spacer, the assignee chip if any, and the quantity at 11 [10] in secondary. **Native** keeps its 3 pt accent line at 0.65 at the foot. |
| **Large** | **Header, 26 high:** marker, emoji 17, name 17 semibold [15], then a spacer, a ring (22, stroke 3; Ledger 1) with "5 left" at 13, then "+" (28 visual, 44×44 tap). **Then** the countdown line if there is one (12 semibold), the header rule, and 6 pt. **Rows:** 8 [12] rows. Each is 14 pt [13] text, vertical padding 4 [1.5]: the checkbox (15 [13]), emoji 14 [12], the name in one line, a spacer, then the chips (assignee, then adder; Compact shows only assignee) at 11 [10], then the quantity at 12 [11]. **Footer:** the progress bar from §3.1, 6 pt above. |
| **Accessory circular** | A `Gauge` from 0 to total, valued at the ticked count (a pending tick isn't ticked, W12). `.accessoryCircularCapacity`, with `currentValueLabel` the left count (W4 digits). Ledger: a custom 1.5 pt butt-capped ring instead of the gauge. `AccessoryWidgetBackground()` behind it. |
| **Accessory rectangular (List)** | Line 1: emoji and list name, `.headline`. Lines 2–4: the first three rows as "◦ name" in `.body` with `.lineLimit(1)`; pending rows use "◷ name". If no items are left: "All done". |
| **Accessory inline** | `Text("\(emoji) \(name) · \(left) left")`. With nothing left: `"\(emoji) \(name) · Done"`. |
| **Live Activity Lock Screen card** | Padding 16 horizontal, 14 vertical (today's). **Ring:** 54, stroke 5 (Ledger 1.5). Headline 17 bold, meta 14, caption 12 medium. **Background:** `activityBackgroundTint` is the style's container colour (Native keeps `Color.systemBackground`); `activitySystemActionForegroundColor` is the primary text colour. Fonts as in §3.2. |
| **Dynamic Island** | **Compact:** leading is the list emoji at 16; trailing is a ring 22 (stroke 3) around the left count (11 bold, rounded or mono digits). **Minimal:** a ring 20 (stroke 2.5) around the count (10 bold). **Expanded:** leading emoji 34; centre the list name 15 semibold over "5 left" 12; trailing the basket total "~£8.40" at 15 semibold, if any; bottom three tick rows at 12 and a 4 pt progress bar. Accent per W31. |
| **Watch, on the wrist** | **Canvas:** `#000000` in every style. **Row fill:** Native, the system default; Ledger, none, with 0.5 pt dark `separator` rules and square corners; Tint, the dark `L.widgetFill` with white text; Soft, the dark `surface`, radius 18; Compact, the dark `surface`, radius 10. **Row text:** 17 [15]. **Counts:** per W4 digits. **Accent:** as the Dynamic Island. |
| **Watch complications** | System-drawn (§8.3). Gauges are tinted `L.base` (dark) on full-colour faces, white for Ledger, and `widgetAccentable` elsewhere. |
| **Wear tiles** | **Background:** black. **Title:** emoji and name, 16. **Count:** 28 in the count face (Monospace for Ledger and Compact). **Progress arc:** `L.base` (dark), white for Ledger, `L.pastel` for Soft. **Chips:** Wear `Chip`, filled with the dark `surface` of Soft and Compact, `L.widgetFill` for Tint, and outlined for Ledger. |

### 3.4 Rendering contexts

| Context | iOS signal | What changes |
|---|---|---|
| Home Screen, light or dark | `.fullColor`, background shown | §3.1 as written |
| Tinted or clear Home Screen | `widgetRenderingMode == .accented` | `fills = false` (W4) |
| StandBy, background hidden | `showsWidgetContainerBackground == false` | `fills = false` |
| StandBy night mode, Lock Screen | `.vibrant` | the accessory rules of W4 |
| Device locked, Hide on Lock Screen on | redaction reason `.privacy` | names redacted (W25) |
| Android launcher, light or dark | `ColorProvider` day/night | §3.1 as written |
| Android Material You | `GlanceTheme.colors` | W8 mapping |

### 3.5 Token values pinned by tests

`WidgetStyleTokensTests` (iOS) and `ListColorsTest` (Android) pin these hex values, computed by the formulas in W6:

| Preset | `widgetFill` light | `widgetFill` dark | `pastel` light | `pastel` dark |
|---|---|---|---|---|
| Teal `#2DD4BF` | `#176E63` | `#16524C` | `#81E5D9` | `#6CE1D2` |
| Coral `#FF6B6B` | `#A24444` | `#773536` | `#FFA6A6` | `#FF9797` |
| Emerald `#34C759` | `#1D7032` | `#1A542A` | `#85DD9B` | `#71D88B` |
| Blue `#007AFF` | `#0058B8` | `#054387` | `#66AFFF` | `#4DA2FF` |
| Indigo `#5856D6` | `#3F3E9A` | `#323172` | `#9B9AE6` | `#8A89E2` |
| Amber `#FFCC00` | `#765E00` | `#584707` | `#FFE066` | `#FFDB4D` |
| Rose `#FF2D55` | `#B8203D` | `#861C31` | `#FF8199` | `#FF6C88` |
| Violet `#AF52DE` | `#7E3BA0` | `#5E2F77` | `#CF97EB` | `#C786E8` |
| Orange `#FF9500` | `#905300` | `#6A4007` | `#FFBF66` | `#FFB54D` |
| Slate `#636366` | `#474749` | `#37373A` | `#A1A1A3` | `#929294` |

If an implementer's formula gives a different value, the formula in W6 wins. Fix the table in the same change.

### 3.6 Recorded platform differences

| Difference | Why |
|---|---|
| Android widgets use system font families only | RemoteViews can't load app fonts |
| Android has no circular or inline Lock Screen family, and no phone lock screen | the platform has none; keyguard widgets exist only on tablet lock screens (W24) |
| Android's "Hide on Lock Screen" redacts at all times, in keyguard hosts only | RemoteViews can't react to the lock state |
| Native's container is the system fill on iOS and a fixed pair on Android | Glance has no system fill |
| Wear has no double-tap API | Wear OS exposes no hand-gesture shortcut. The top-item button is the first focusable control, so the rotary and one tap reach it. |

---

## 4. Data contract (S63–S65)

### 4.1 App Group keys (iOS; `group.com.mwbm.Clearlist`)

| Key | Scoped | Written by | Read by | Value |
|---|---|---|---|---|
| `clearlist.widgetData` (exists) | yes | `ContentView.syncListsToAppGroup`, intents, `CompanionReview` | every widget, the Watch, Siri | `[WidgetListSnapshot]` v2 (§4.2) |
| `clearlist.groceryListID` (exists) | yes | app | List, Today, Controls | primary grocery list id |
| `clearlist.tripNowNext` (exists) | yes | `NowNextService` | Now and Next, Today, Watch | `[NowNextEntry]`, plus `directionsLink` (§4.5) |
| `clearlist.widgetStyle` (**new**) | **no** | `StyleStore`, app launch, Watch app (its own container) | every widget and Live Activity, the watch widgets | `AppStyle` raw string |
| `clearlist.widgetGroups` (**new**) | yes | `ContentView.syncListsToAppGroup` | Group, `GroupEntity` | `[WidgetGroupSnapshot]` |
| `clearlist.widgetInbox` (**new**) | yes | the inbox store, when the badge count changes | Inbox | `WidgetInboxSnapshot` |
| `clearlist.widgetNotices` (**new**) | yes | `CompanionReview` | Chores | `[WidgetNotice]`, at most 5 (oldest dropped) |
| inbox kind `clearlist.reviewQueue` (**new**) | yes (`AppGroupInbox`) | `CompanionReview`, the phone's Watch handler | `CompanionReview.drain` | `ReviewQueueItem` |

- `removeAccountData` and `deactivateAccountScope` add `widgetGroups`, `widgetInbox` and `widgetNotices` to their key lists, and leave `widgetStyle` out.
- Scoped keys use the existing `Snapshot<Value>` wrapper and its byte-identical skip.

### 4.2 Snapshot v2 (additive; `UtilitiesAppGroup.swift`)

```swift
struct WidgetListSnapshot: Codable, Equatable {
    // existing: id, name, emoji, accentColorHex, isPinned, budget, estimatedSpend, eventDate, items,
    //           accountScope, isReadOnly, groupName
    var groupID: String? = nil        // lowercase; only with groupName (W13)
    var listType: String? = nil       // ListType raw value
    var isShared: Bool? = nil         // isSharedRemotely
    var canAdd: Bool? = nil           // W10; nil = not offered
    var isAdmin: Bool? = nil          // ItemRules.canReview(actor); personal lists: true
    var needsApproval: Bool? = nil    // shared && rules.tickApproval
}

struct WidgetItemSnapshot: Codable, Equatable, Identifiable {
    // existing: id, name, emoji, quantity, unit, isChecked, category, isPending
    var tick: String? = nil           // "allowed" | "pending" | "refused" (W10); nil = not offered
    var pendingMine: Bool? = nil      // encoded only when true
    var pendingBy: String? = nil      // tickPendingName; only when isAdmin or pendingMine (W12)
    var pendingAt: Date? = nil
    var addedBy: String? = nil        // shared lists, adder isn't me; display name (ServerBounds-cut)
    var assignee: String? = nil       // assignedTo, display name
    var assignedToMe: Bool? = nil     // assignedToUserID == me; encoded only when true
    var dueAt: Date? = nil            // dueDate
}
```

- **Encoding.** `encode(to:)` writes every new field with `encodeIfPresent`, and writes `groupName` too (the W13 fix). Booleans marked "only when true" are written as `true` or left out, as `isPending` already is. `canAdd`, `isAdmin`, `needsApproval` and `isShared` are written whenever they're known, `false` included.
- **Where the values come from.** `ContentView.widgetSnapshots(of:accountScope:groupNames:)` fills them. It gains two parameters:
  - `actor: (ClearList) -> ItemActor`, which is `SharedListSyncEngine.shared.itemActor(for:)`;
  - `me: String?`, which is `myUserIDForRules`.
  - `ItemRules` moves into `ModelsItemRules.swift` (§12, P2-I1).
- **Ordering.** `items` stays in `orderedItems` order, with crossed-out items left out as today. Every derivation sorts for itself.

### 4.3 New Codable types (`UtilitiesAppGroup.swift`)

```swift
nonisolated struct WidgetGroupSnapshot: Codable, Equatable {
    let id: String, name: String, emoji: String, accentColorHex: String
    let listIDs: [String]             // the group's visible lists, Home order; ids present in widgetData
}
nonisolated struct WidgetInboxSnapshot: Codable, Equatable {
    let count: Int                    // the Home badge's count (InboxSheetModel.badge input)
    let enabled: Bool                 // the account has the Smart Inbox
}
nonisolated struct WidgetNotice: Codable, Equatable {
    let kind: String                  // "chores"
    let text: String
    let until: Date
}
nonisolated struct ReviewQueueItem: Codable, Equatable {
    let listID: String, itemIDs: [String]
    let action: String                // "confirm" | "reject"
    let requestedAt: Date
}
```

`AppGroupService` gains these readers and writers, with the scoped ones going through `writeSnapshot` and `readSnapshot`:
- `writeWidgetStyle(_ raw: String) -> Bool` and `readWidgetStyleRaw() -> String?` (unscoped, `UserDefaults(suiteName:)` directly);
- `writeWidgetGroups`, `readWidgetGroups`;
- `writeWidgetInbox`, `readWidgetInbox`;
- `writeWidgetNotices`, `readWidgetNotices`;
- `enqueueReview(_:accountScope:operationID:)`, `readReviewQueue`, `clearReviewQueue`;
- `enqueue(_ item: ImportQueueItem, accountScope:, operationID:)`, for the Watch's add.

### 4.4 Derivations (`UtilitiesWidgetModels.swift`, Foundation only; Android `core/features-logic/.../WidgetModels.kt`)

Each function is pure and takes `now` and a `Calendar`.

| Function | Result |
|---|---|
| `ListWidgetModel.rows(_ s:, limit:)` | Unticked items (pending included) in snapshot order, then ticked ones, up to `limit` |
| `ListWidgetModel.left(_ s:)` | Items that aren't `isChecked` |
| `ListWidgetModel.leftText(_ n:)` | "5 left". With nothing left, "Done" (OWNER REVIEW) |
| `ListWidgetModel.chips(_ item:)` | `[assignee]` then `[adder]`. Assignee: "You" when `assignedToMe`, else the first word of `assignee` cut to 10 characters. Adder: "+ " and the first word of `addedBy`, cut to 10 |
| `TodayModel.make(lists:, nowNext:, groceryID:, now:)` | Four sections, described below the table |
| `GroupWidgetModel.make(group:, lists:)` | The rows `(listID, emoji, name, accentColorHex, left, total)` in `listIDs` order, and `totalLeft`. Missing lists are skipped |
| `ChoresModel.make(lists:, mode:, now:)` | `approvals` and `mine`, described below the table |
| `InboxWidgetModel.text(_ snapshot:)` | "Nothing needs you" / "1 item needs you" / "\(n) items need you". When `enabled` is false: "Smart Inbox is off" (OWNER REVIEW) |
| `WidgetTimelines.listDates(eventDate:, dueDates:, now:)` | `[now]`, then `EventPhase.boundaries`, then the next local midnight if any `dueAt` is today or tomorrow |
| `WidgetTimelines.todayDates(nowNext:, now:)` | `[now]`, then `NowNextPhase.boundaries(…)` (at most 16), then the next local midnight |
| `WidgetRelevance.today(_ model:, now:)` | Explained below the table |
| `LiveActivityRows.fallback(listID:, snapshot:, limit:)` | The first `limit` unticked items of the list whose `tick` isn't `refused` (W27) |
| `WidgetStyleResolver.look(option:, appStyleRaw:, context:)` | W4 |

**`TodayModel` sections:**
- **`next`:** `NowNextPhase.current(nowNext, at: now)`.
- **`due`:** unticked items with `dueAt < startOfTomorrow`, sorted by `dueAt` then list order. Overdue items are included.
- **`yours`:** unticked items with `assignedToMe == true` that aren't already in `due`, in list order.
- **`shopping`:** lists with `listType == "grocery"` and at least one item left. The `groceryID` list comes first, then snapshot order.

**`ChoresModel` parts:**
- **`approvals`:** items with `isPending == true`, `pendingMine != true`, on lists with `isAdmin == true && isShared == true`. Sorted by `pendingAt`, oldest first.
- **`mine`:** unticked items on lists with `needsApproval == true && isAdmin == false`, where `assignedToMe == true` or `assignee == nil`. Sorted with `assignedToMe` first, then `dueAt` (nil last), then list order.
- **Progress:** `done` (ticked), `waiting` (pending and mine) and `total`, over the same lists and filter, ticked items included.
- **`mode`:**
  - `automatic` gives `approvals` when it isn't empty, else `mine` when it isn't empty, else `nothingToApprove` if the person is an admin of any approval list, else `noChores`.
  - `toApprove` and `myChores` force a view.

**`WidgetRelevance.today` scores** (`TimelineEntryRelevance`):
- 100 when `next` has a `leaveBy` (or a start) within 90 minutes, lasting until that start;
- else 70 when `due` or `yours` isn't empty, lasting until midnight;
- else 40 when `shopping` isn't empty, lasting 3 hours;
- else 0.

### 4.5 Now and Next additions

- `NowNextEntry` and `TripNowNextAttributes.ContentState` gain `directionsLink: String?`. It is `clearlist://directions?trip=<id>&plan=<id>`, set when the plan has a place with coordinates.
- `NowNextService` fills it.
- Older extensions ignore the field.

### 4.6 Timelines

| Widget | Entries | Policy |
|---|---|---|
| List | `WidgetTimelines.listDates` | `.after(now + 60 min)` |
| Today | `WidgetTimelines.todayDates`; each entry carries `WidgetRelevance.today` | `.after(min(next midnight, last date, now + 60 min))` |
| Group, Chores, Inbox | `[now]` | `.after(now + 60 min)` |
| Now and Next (exists) | `NowNextTimeline.slots` | unchanged |
| Watch complications | List: `listDates`; next stop: `NowNextTimeline.slots` | as their iOS twins |

### 4.7 Android sources (no snapshot file)

Android widgets read Room through `WidgetLists`, which already builds `WidgetData`.
- **The v2 fields** are added to `WidgetListSnapshot` and `WidgetItemSnapshot` in `core/features-logic/.../Widget.kt`. `WidgetSnapshots.of(…)` fills them, given:
  - the actor per list (the `ItemRules.kt` actor from the members state, as the list screen gets it);
  - `me`.
- **New flows on `WidgetLists`:**
  - `groups: Flow<List<WidgetGroupSnapshot>>` from the group roots the account can read;
  - `inbox: Flow<WidgetInboxSnapshot>` from the inbox repository's badge count;
  - `notices` from the widget module's DataStore.
- **Derivations** call `WidgetModels.kt`, which is line for line with iOS and checked by the shared vectors.

### 4.8 Copy (OWNER REVIEW; Android `strings.xml`, copied verbatim)

| Where | Text |
|---|---|
| Counts | "5 left" / "Done"; "1 tick to approve" / "\(n) ticks to approve" (as `PendingTicksBanner`); "\(n) chores left" / "1 chore left" / "All chores done" |
| Section labels | "Next", "Due", "Yours", "Shopping", "To Approve", "My Chores" |
| Buttons | "Approve", "Approve All", "Review", "Tick Next" (Watch), "Add Item" (Watch) |
| Empty states | List: "Open ClearList to sync lists" (exists). Today: "Nothing due today". Group: "Make a group in ClearList to see it here". Chores: "Nothing to approve" / "No chores". Inbox: "Nothing needs you" |
| Notices | "Couldn't approve. Open ClearList to try again."; "You can't approve ticks on \(list) any more."; "Sign in to ClearList to approve." |
| Widget gallery names | "List", "Today", "Group", "Chores", "Smart Inbox", "Now and Next" (exists) |
| Gallery descriptions | "Your list at a glance, with ticking."; "What's due, yours and next, across lists."; "A group's lists and what's left."; "Approve ticks, or tick off your chores."; "How many items need you." |
| Controls | "Add to List", "Start Shopping", "Scan Receipt" |
| Quick Settings | "Add Item", "Start Shopping" |
| Options | "Style": "Match App", "Native", "Ledger", "Tint", "Soft", "Compact", "Material You" (Android). "Hide on Lock Screen". Chores "Show": "Automatic", "To Approve", "My Chores" |
| Watch | "Sign In with Apple"; "Join with a Code"; "Enter the code from a parent's phone."; "Code for a Watch" (phone); "This code works once, for 15 minutes." |

---
## 5. The widgets (S13–S35)

Every widget is the same on iOS and Android unless a row says otherwise.
- **iOS** kinds are string constants in `CompanionInbox`. **Android** classes are `GlanceAppWidget`s with receivers and `res/xml/*_info.xml` providers.
- **Every iOS view** takes `family: WidgetFamily` and `look: WidgetLook` as init parameters. The entry view reads them from the environment and passes them in. That lets the in-app gallery (§11.1) draw any family in any style.

### 5.1 List (improved; S13–S18, S27–S29)

| | |
|---|---|
| **Kinds** | iOS `ClearlistWidget` (exists). Android `ClearlistWidget` (exists). |
| **Configuration** | iOS: `SelectListIntent` (list), plus `style` and `hideOnLockScreen`. Android: `SelectListActivity`, plus the Style row and the keyguard-only Hide switch. |
| **Families** | iOS: small, medium, large, `accessoryCircular`, `accessoryRectangular` and `accessoryInline`. Android: small, medium and large, by the existing size breakpoints, with `widgetCategory` `home_screen\|keyguard`. |
| **Rows** | `ListWidgetModel.rows`: unticked first (S13). The count is §3.3's [Compact]. On Android the count is lowered when the measured height can't fit it (`WidgetFitTest`). |
| **Ring** | `ListWidgetModel.left`, with "5 left" in the header (medium, large) or the centre (small) (S14). |
| **Chips** | Large: assignee, then adder. Medium: assignee only. Small and accessory: none (S15). |
| **Pending** | The `clock` glyph, no tap target (S16, W12). |
| **"+"** | Medium and large, when `canAdd` (S17, W20). |
| **Ticking** | Large rows are `Button(intent: ToggleItemIntent)` when `tick` is `allowed` or `pending`. iOS only shows the pending result once the app applies the rules (W11). Android uses `ToggleItemAction`. Refused rows show a bullet (S18, W10). |
| **Tap** | Anywhere else opens `clearlist://list?id=`. |
| **Empty** | No snapshot: "Open ClearList to sync lists" (exists). No items: the ring at 0 and "Add items in ClearList". |

### 5.2 Today (new; S19–S22)

| | |
|---|---|
| **Kinds** | iOS `ClearlistTodayWidget`, file `ClearlistWidget/TodayWidget.swift`. Android `TodayWidget` and `TodayWidgetReceiver`, `widget/.../today/TodayWidget.kt`. |
| **Configuration** | `WidgetLookIntent` (style, hide). Android: a style-only chooser, `TodayConfigActivity`, reusing `SelectListScreen`'s Style row. |
| **Families** | Small, medium and large. iOS also has `accessoryRectangular` ("3 due · 2 yours", then the next stop). |
| **Small** | "Today" (section label); the count `due.count + yours.count` at 26 (count face); "3 due · 2 yours" at 12 in secondary; then, if there is one, "Next: {plan} {startText}" at 11. With nothing at all: "Nothing due today". |
| **Medium** | Two columns. **Left:** "Next" (1 row: emoji, plan name and `NowNextPhase` words, or none), then up to 3 rows from `due` + `yours`. **Right:** "Shopping", with up to 3 lists as "🛒 Groceries 5 left". |
| **Large** | Sections, each shown only when it isn't empty: "Next" (1 row), "Due" (up to 5), "Yours" (up to 3), "Shopping" (up to 3 lists). Due and Yours rows are tick buttons by the List widget's rules. Compact: Due up to 8 and Yours up to 5. |
| **Tap** | A row opens its list. Next opens its day link. A shopping row opens its list. |
| **Relevance** | `WidgetRelevance.today` on each entry (S22). |
| **Timeline** | §4.6. |

### 5.3 Group (new; S23, S35)

| | |
|---|---|
| **Kinds** | iOS `ClearlistGroupWidget`, `ClearlistWidget/GroupWidget.swift` and `SelectGroupIntent.swift` (`GroupEntity`, `GroupEntityQuery` from `readWidgetGroups()`; default the first group). Android `GroupWidget`, `widget/.../group/GroupWidget.kt`; the chooser is `SelectListScreen` in groups mode. |
| **Families** | Small, medium and large. |
| **Content** | `GroupWidgetModel`. **Header:** the group's emoji and name, and `totalLeft` as "12 left". **Rows:** marker (`L.base` of the list), emoji, name, mini ring (14), and "5 left". |
| **Row counts** | Small: the header and a ring of total progress. Medium: 4 [5] lists. Large: 8 [12] lists. |
| **Tap** | A row opens `clearlist://list?id=` (S23). The header opens `clearlist://group?id=`. |
| **Privacy** | The picker and the data come only from `clearlist.widgetGroups` (W13). With no groups: "Make a group in ClearList to see it here". |
| **Tint** | `ListColors(group accent, .tint).widgetFill`. |

### 5.4 Chores (new; S24, S25)

| | |
|---|---|
| **Kinds** | iOS `ClearlistChoresWidget`, `ClearlistWidget/ChoresWidget.swift`. Android `ChoresWidget`, `widget/.../chores/ChoresWidget.kt` and `ApproveTicksAction.kt`. |
| **Configuration** | `ChoresWidgetIntent`: `show` (`automatic`, `toApprove` or `myChores`), `style` and `hideOnLockScreen`. |
| **Families** | Small, medium and large. |
| **Parent view** (`approvals`) | **Small:** "\(n) ticks to approve" at the count size with Review; tapping it opens `clearlist://review?list=<first item's list>`. **Medium:** the label "To Approve" and 2 [3] rows. **Large:** 6 [10] rows, with "Approve All" in the header when there are 2 or more. **Each row:** emoji, item name, "by {pendingBy}", the list name at 11 in secondary, and Approve (`Button(intent: ApproveTicksIntent(listID:, itemIDs: [id], accountScope:))`). "Approve All" sends one intent per list. Tapping a row opens `clearlist://review?list=`. |
| **Child view** (`mine`) | **Small:** the two-segment ring (W12) and "\(n) chores left". **Medium:** the ring with 3 [4] rows. **Large:** the ring with 7 [11] rows. Rows are tick buttons (the result is pending) or a clock when waiting. |
| **Rules** | Approve shows only on lists with `isAdmin`. A child's tick buttons follow `tick`. |
| **Notices** | The newest live `WidgetNotice` with kind `chores`, above the rows, in one line (W18). |
| **Empty** | "Nothing to approve" or "No chores". |

### 5.5 Smart Inbox (new; S26)

| | |
|---|---|
| **Kinds** | iOS `ClearlistInboxWidget`, `ClearlistWidget/InboxWidget.swift`. Android `InboxWidget`, `widget/.../inbox/InboxWidget.kt`. |
| **Families** | iOS: small, `accessoryCircular` (the count over a `tray` symbol) and `accessoryInline` ("3 items need you"). Android: small. |
| **Content** | `InboxWidgetModel.text`, with the count at 34 in the count face and a "Review" button linking `clearlist://inbox`. Nothing else (W26). |
| **Source** | iOS: the inbox store calls `writeWidgetInbox` wherever it publishes the count `InboxBadge` shows (`ViewsInboxSheet.swift:21`). Android: the inbox repository's badge flow. |
| **Hide on Lock Screen** | It has the option for consistency. There are no names to hide. |

### 5.6 Lock Screen (S27–S29)

- **Circular:** the List widget (§5.1) and the Inbox widget.
- **Rectangular:** the List widget (the next 3 items) and `TripNowNextWidget` (the next stop, which exists and is restyled).
- **Inline:** the List widget ("Groceries · 5 left"), Now and Next and Inbox.
- **Style:** the accessory rules of W4. **Privacy:** W25.

### 5.7 Controls and Quick Settings tiles (S30–S33)

W22 and W23 cover these.
- **Control symbols:** `plus.circle` (Add to List), `cart` (Start Shopping) and `doc.text.viewfinder` (Scan Receipt).
- **Control kinds:** `com.mwbm.Clearlist.control.addToList`, `…startShopping` and `…scanReceipt`.
- **Android tile icons:** new vector drawables `ic_qs_add` and `ic_qs_cart`, 24 dp monochrome.

### 5.8 Now and Next (exists; restyled)

- **Phase 1:** §3 roles and fonts.
- **Phase 2:** Hide on Lock Screen, and the inline family.
- **Unchanged:** its timeline and phase logic.

---

## 6. Live Activities and the Dynamic Island (S36–S42)

### 6.1 Shopping (`ShoppingActivityWidget.swift`)

| Presentation | Content |
|---|---|
| **Lock Screen card** | Today's content, styled (§3.3): the ring with the next item's emoji, "Next: X", "7 of 12 items · aisle" and the total. The ring shows "5 left" under it at 12 in secondary. |
| **Compact** | Leading is `attributes.listEmoji` (S36). It no longer shows the next item's emoji. Trailing is the ring 22 around the left count. |
| **Expanded** | Leading emoji 34. Centre: `attributes.listName` and "5 left". Trailing: "~\(estimatedTotal)" when it is above 0, else nothing (S37). Bottom: `islandRows(limit: 3)` as tick buttons, then the progress bar. |
| **Minimal** | The ring 20 around the left count (S38). |
| **Remote state** (W27) | Rows come from `LiveActivityRows.fallback` when `currentAisleItems == nil`, the mode is `.solo` and items are left. Combined and receipt-scan activities show counts only. |
| **Ticking** | `LiveActivityItem` gains `canTick: Bool?` (nil reads as true, for old states). The app sets it from the item's `tick != "refused"`. A row with `canTick == false` isn't a button. |

### 6.2 Trip day (`TripNowNextLiveActivity.swift`; S39)

- **Lock Screen card, line 1:** `Text("Next: \(planName) \(startText) · ")` followed by:
  - with a `leaveBy`: `Text("leave in ") + Text(leaveBy, style: .relative)`;
  - without one: `Text("starts in ") + Text(start, style: .relative)`;
  - once the timer has run out, `NowNextBigLine`'s fallback words.
- **Line 2:** the big countdown line, as today.
- **Line 3:** the journey, with its mode symbol. This is the travel time.
- **Trailing:** a "Directions" capsule `Link(destination: directionsLink)` (W21), when there is one.
- **Expanded:** today's content. The bottom adds the Directions link.
- **Compact and minimal:** unchanged.
- **Tap:** anywhere else opens the plan's day, as today.

### 6.3 Event countdown (`EventCountdownActivityWidget.swift`; S40)

The Lock Screen card takes §3's container, text and fonts. The timer's count face is the style's (Ledger and Compact mono). The island takes W31's accent. Its content is unchanged.

### 6.4 Watch Smart Stack (supplemental)

Shopping and Trip day add `.supplementalActivityFamilies([.small])`. In `@Environment(\.activityFamily) == .small` they draw:
- **Shopping:** the ring 36 with the count, then "Next: X" at 15.
- **Trip day:** the plan name at 15, then the big line at 20.

### 6.5 Starting, updating and ending activities with push (`ServicesShoppingActivityService.swift`)

- **Starting.**
  - A solo or combined activity whose lists include at least one list with `isSharedRemotely`, started by a signed-in account with a registered push device, is requested with `pushType: .token`.
  - Every other activity keeps `pushType: nil`.
- **Registering the token.** On each value of `activity.pushTokenUpdates`, the app calls `clearlist_register_live_activity` with:
  - `p_device_token`: the APNs device token, lowercase hex, as `ListAlerts` registers it;
  - `p_kind`: `'shopping'`;
  - `p_lists`: the activity's shared list ids;
  - `p_activity_token`: hex.
- **Ending.** On `activityStateUpdates` reaching `.ended` or `.dismissed`, and in `end`, `endAll` and sign-out, the app calls `clearlist_end_live_activity(p_device_token, 'shopping')`. Failures are ignored, and the 12-hour expiry cleans up.
- **The style.** When it changes, `ShoppingActivityService.restyle()` calls `update` on each activity with its current content.

### 6.6 Android's ongoing notices (`core/platform`)

- **`AndroidShoppingNotices`:**
  - **Colour:** `setColor(ListColors.of(hex, style, dark).base)`.
  - **Title:** "\(emoji) \(name) · \(left) left". **Text:** "Next: X".
  - **On API 36+:** `Notification.ProgressStyle` with `setRequestPromotedOngoing(true)` (Live Updates), progress ticked over total, and the list colour as the segment colour.
  - **Below API 36:** `NotificationCompat` `setProgress(total, ticked, false)`.
- **Remote counts** come from the `live` FCM category (W30).
- **Registration** mirrors §6.5, with the FCM token and `p_activity_token` NULL.
- **`AndroidNowNext` and `AndroidEventCountdown`:** the style colour and the "Next: X 2:30 pm · leave in 15 min" text. A "Directions" action opens `clearlist://directions?…`.

---

## 7. Server (S43–S46, S71–S74, S88)

### 7.1 Migration `20261220100000_live_activities.sql` (not applied; production deploys need the owner)

```sql
CREATE TABLE public.clearlist_live_activities (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  device_token text NOT NULL REFERENCES public.clearlist_push_devices(token) ON DELETE CASCADE ON UPDATE CASCADE,
  activity_token text UNIQUE CHECK (activity_token ~ '^[0-9a-f]{64,200}$'),   -- APNs only; NULL for FCM rows
  kind text NOT NULL CHECK (kind = 'shopping'),
  list_ids uuid[] NOT NULL CHECK (cardinality(list_ids) BETWEEN 1 AND 20 AND array_position(list_ids, NULL) IS NULL),
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL CHECK (expires_at <= created_at + interval '12 hours'),
  UNIQUE (device_token, kind)
);
CREATE INDEX clearlist_live_activities_lists ON public.clearlist_live_activities USING gin (list_ids);
CREATE INDEX clearlist_live_activities_user ON public.clearlist_live_activities (user_id);
CREATE INDEX clearlist_live_activities_expiry ON public.clearlist_live_activities (expires_at);
```

**Access** follows `clearlist_push_devices` (`20261018120000:43-48`):
- RLS on;
- `REVOKE ALL … FROM PUBLIC, anon, authenticated`;
- `GRANT SELECT, INSERT, UPDATE, DELETE … TO service_role`;
- the restrictive `"clearlist: active account"` policy.

No client reads the table. It is reached only through the functions below. It is added to no realtime publication.

**Kind check.** `clearlist_list_notifications_kind_check` (latest in `20261219100100:86`) is recreated with `'progress'` added.

**Functions** (`SECURITY DEFINER`, `SET search_path = ''`):

1. **`clearlist_register_live_activity(p_device_token text, p_kind text, p_lists uuid[], p_activity_token text DEFAULT NULL) RETURNS void`.** Granted to `authenticated` only.
   1. `auth.uid()` must be non-null and `clearlist_account_active()` true. Otherwise: 42501 `NOT_AUTHENTICATED`.
   2. Any of the following raises 22023 `Invalid live activity`:
      - `p_kind` isn't `'shopping'`;
      - `p_lists` is null, empty, longer than 20 or holds a null.
   3. The device row must belong to the caller: `token = p_device_token` for FCM, or `lower(p_device_token)` for APNs, with `user_id = auth.uid()`. Otherwise: 22023 `Unknown push device`.
   4. On an `apns` device, `lower(p_activity_token)` must match the hex check. On an `fcm` device, `p_activity_token` must be NULL. Otherwise: 22023 `Invalid live activity`.
   5. Every list must have `clearlist_list_role(l, auth.uid()) IS NOT NULL` and `deleted_at IS NULL`. Otherwise: 42501 `forbidden`.
   6. It deletes any other row that holds the same activity token, then upserts `ON CONFLICT (device_token, kind)` with:
      - `list_ids` = the distinct ids, sorted;
      - `activity_token`;
      - `created_at = now()`;
      - `expires_at = now() + interval '12 hours'`.
   7. It deletes the caller's expired rows. Then, beyond 5 rows per user, it deletes the oldest by `created_at`.
2. **`clearlist_end_live_activity(p_device_token text, p_kind text) RETURNS void`.** Granted to `authenticated`. It deletes the caller's row for that device and kind. It is a no-op when there isn't one.
3. **`clearlist_prepare_live_update(p_list uuid, p_actor uuid) RETURNS json`.** Granted to `service_role` only.
   1. `clearlist_list_role(p_list, p_actor)` must be `owner` or `editor`, and the actor's account active. Otherwise: `{"status":"forbidden"}`.
   2. **Rate limit.** If the `clearlist_list_notifications` row (`p_list`, `p_actor`, `'progress'`) has a `sent_at` within 5 s, it returns `{"status":"wait","retry_after":n}`. Otherwise it upserts `sent_at = now()`.
   3. It runs `DELETE … WHERE expires_at < now()`.
   4. **Targets** are rows with `p_list = ANY(list_ids)` and `user_id <> p_actor` where:
      - the user still has a role on `p_list`;
      - their account is active (the same check `clearlist_prepare_list_notification` applies to its audience);

      joined to the device for `platform` and `environment`.
   5. **Counts for each target** cover the target's `list_ids` that the user can still read and that aren't deleted:
      - `total = count(*) FILTER (WHERE deleted_at IS NULL AND crossed_out_at IS NULL)`;
      - `checked = count(*) FILTER (WHERE deleted_at IS NULL AND crossed_out_at IS NULL AND is_checked)`.

      This is Shopping Mode's own definition (`ViewsShoppingModeView.swift:495`).
   6. It returns `{"status":"nothing"}` when there are no targets. Otherwise it returns:

      ```json
      {"status":"send","targets":[{"platform":"apns","environment":"production","token":"<activity token>","device":"<device token>","checked":7,"total":12},
                                  {"platform":"fcm","environment":"production","token":null,"device":"<fcm token>","lists":["<id>"],"checked":7,"total":12}]}
      ```

   No names, list names or amounts are in the reply.
4. **`clearlist_forget_live_activities(p_tokens text[]) RETURNS void`.** Granted to `service_role`. It deletes rows by `activity_token` (dead APNs activity tokens).
5. **`clearlist_account_export`** (latest body in `20261218150200`) is recreated with the same body plus one key in the account section: `'live_activities'`, a `jsonb_agg` of `to_jsonb(a) - 'device_token' - 'activity_token'`, ordered by `created_at`. Like `push_devices`, it never carries a token.

**Deletion** (S46):

| Event | Effect |
|---|---|
| Sign-out (`clearlist_unregister_push_device`) | the device row goes, and its activities with it (cascade) |
| Dead device token (`clearlist_forget_push_devices`) | cascade |
| The 20-device cap | cascade |
| Account deletion (`auth.users` deleted) | cascade, through both `user_id` and `device_token` |
| The activity ends | `clearlist_end_live_activity` |
| A dead activity token (APNs 410, or 400 `BadDeviceToken` / `ExpiredToken`) | `clearlist_forget_live_activities` |
| 12 hours pass | lazy deletion in steps 1.7 and 3.3 |
| The list is deleted | the target is skipped (step 3.5). The row expires. |

### 7.2 `list-notify`: kind `progress` (`supabase/functions/list-notify/handler.ts`)

- **Request.**
  - `Kind` and `KINDS` gain `"progress"`. It is not added to `LIST_KINDS`, because the alert path never prepares it.
  - The body is `{"listId","kind":"progress"}`. A non-empty `itemIds` is 400.
- **The store.** `NotifyStore` gains:
  - `prepareLive(listID, actorID): Promise<LivePrepared>`, which calls `clearlist_prepare_live_update`;
  - `forgetLive(tokens)`.
- **Flow.**
  1. It authenticates, and answers 503 `push_unconfigured` as today.
  2. It calls `prepareLive`. `forbidden` gives 403, `wait` gives 429 with `retryAfter`, and `nothing` gives `{"sent":0}`.
  3. **APNs targets** go through the new `sendLiveActivityPush(fetcher, config, jwt, token, environment, payload, priority)` in `_shared/push.ts`:

     ```
     POST https://<host>/3/device/<activity token>
     apns-push-type: liveactivity
     apns-topic: <config.bundleID>.push-type.liveactivity
     apns-priority: 10 if checked == total, else 5
     apns-expiration: now + 900
     {"aps":{"timestamp":<now s>,"event":"update","content-state":{"checkedCount":7,"totalItems":12},"stale-date":<now s + 14400>}}
     ```

     Nothing else goes in the body: no `alert`, no `sound`, no ids.
  4. **FCM targets** use the device keys (`lookupKeys`).
     - A device with a usable key gets `fcmMessageFor` of a `live` sealed envelope (§7.3).
     - A device without one, or after a failed lookup, gets nothing.
  5. **Dead tokens.**
     - Dead APNs activity tokens go to `forgetLive`.
     - Dead FCM device tokens go to `forget`, as today, which cascades.
  6. It answers `{"sent":N}`.
- **Logging.** It logs status codes only, never a token or a count (as today).
- **Priority.** APNs only lets priority-10 Live Activity updates through within a budget. Normal ticks use 5, and the update that finishes the list uses 10, so it shows at once.

### 7.3 Sealed push: category `live` (`supabase/functions/_shared/push-e2e.ts`)

- **The category.** `AlertContent.category` widens to `"list" | "inbox" | "live"`. The AAD stays `clearlist-push:1:<cat>:<id>`.
- **The content.** A `live` message is `{category:"live", title:"", body:"", thread:"live", data:{live:"shopping", listIDs, checked, total}}`, with every value a string.
- **Fitting and sealing.** `fitAlert` leaves empty titles alone. Padding and size are as §3.8.
- **No fallback.** `fcmMessageFor` with a `generic` or `legacy` delivery for `live` returns null, so nothing is sent. `apnsPayloadFor` is never called with `live`.

### 7.4 Rollout

1. Apply `20261220100000` and deploy `list-notify` together. The owner deploys (production DB state memory: ask first).
2. An older function, with no `progress` kind, answers 400. The apps drop a 400 silently (W28).
3. An older database, without the function, makes `prepareLive` throw, and the function answers 500. The apps drop that too.
4. No client may require `progress` to work. Live Activities without remote updates behave as today.

### 7.5 Server tests (`supabase/tests/`)

| File | Covers |
|---|---|
| `live-activities.test.mjs` (PGlite) | **Registration:** apns and fcm, every 22023 and 42501 branch, the dedupe of an activity token, the cap of 5 and the expiry. **Ending.** **Cascades:** unregister, forget device, the 20-device cap and user deletion. **Privileges:** no grant to `anon` or `authenticated` on the table, and `prepare` is service-role only. **Counts:** crossed-out excluded, deleted excluded, combined lists, a list the target lost access to excluded. **Rate limit:** `wait`. **Export:** `live_activities` has no token. |
| `list-notify-progress.test.mjs` (handler) | The 400, 403, 429 and 503 paths. **APNs:** the exact headers and body, the body's keys are exactly `aps`, and `content-state` is exactly `{checkedCount,totalItems}`. **Priority:** 10 at done, 5 otherwise. **FCM:** a sealed `live` message for a keyed device; none for an unkeyed one or after a failed key lookup. **Dead tokens** are forgotten. A scan of every outgoing body asserts that no item name, list name or list id appears, using fixtures with distinctive names. |
| `push-e2e` (existing tests) | `live` seals and opens with the reference `openAlert`, and its AAD differs from `list`'s. |
| `account-deletion.test.mjs`, `gdpr-account-export.test.mjs` | Extended for the new table. |

### 7.6 Join codes: migration `20261220100100_join_codes.sql` (for standalone watches, W37)

```sql
CREATE TABLE public.clearlist_join_codes (
  code_hash bytea PRIMARY KEY,                       -- sha256 of the normalised 10-character code
  invite_id uuid NOT NULL REFERENCES public.share_invites(id) ON DELETE CASCADE,
  created_by uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL CHECK (expires_at <= created_at + interval '15 minutes')
);
CREATE TABLE public.clearlist_join_code_attempts (
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX clearlist_join_code_attempts_user ON public.clearlist_join_code_attempts (user_id, at);
```

**Access:** as §7.1 (RLS on, no client grants).

**`accept_invite`'s refactor.** Its body (the latest definition) moves into `clearlist_accept_invite_row(p_invite uuid, p_user uuid) RETURNS json`. That function has no grants and runs every check and side effect `accept_invite` has today. `accept_invite(p_token)` keeps its signature and reply: it hashes the token, finds the invite and calls the helper. `supabase/tests/*invite*` must stay green unchanged.

1. **`clearlist_create_join_code(p_invite uuid) RETURNS json`** (`authenticated`).
   1. The caller must be the invite's creator, or an admin of the invite's root (`clearlist_tree_role`, and admins per D9).
   2. The invite must be usable (not revoked, not expired). Otherwise: 42501 `forbidden`, or 23514 `invite_unusable`.
   3. It deletes the caller's other codes for this invite.
   4. It generates 10 symbols from the Crockford alphabet `0123456789ABCDEFGHJKMNPQRSTVWXYZ`, taking one `gen_random_bytes` byte each, masked to 5 bits.
   5. It stores `sha256(code)`, with `expires_at = least(now() + 15 min, invite expiry)`.
   6. It returns `{"code":"ABCDE-FGHJK","expiresAt":"<Z>"}`.
2. **`clearlist_redeem_join_code(p_code text) RETURNS json`** (`authenticated`).
   1. **Normalise:** upper-case, strip spaces and dashes, then map `O` to `0` and `I` and `L` to `1`. It must be exactly 10 symbols from the alphabet. Otherwise: 22023 `invalid_code`.
   2. **Count the attempt.** It deletes the caller's attempts older than an hour. With 10 or more left, it raises 42501, hint `rate_limited`. Otherwise it inserts an attempt.
   3. It looks up the hash with `expires_at > now()`. Missing or expired gives `invalid_code` (the same reply either way). **As built (P3-S3):** a reply, `{"error":"This code is not valid","code":"invalid_code"}`, not a 23514 exception, because an exception rolls back step 2's attempt and the rate limit would never count a wrong guess (API_CONTRACT §3.44).
   4. It deletes the code row, then returns `clearlist_accept_invite_row(invite_id, auth.uid())`.
- **Tests** go in `join-codes.test.mjs`:
  - generation (alphabet, length, hash only);
  - the admin check;
  - expiry;
  - single use;
  - normalisation;
  - the rate limit at the 11th attempt;
  - the same membership result as `accept_invite`;
  - cascades: the invite deleted, the user deleted.

---

## 8. Watch (watchOS; S47–S58, S60, S75–S78)

### 8.1 Files

| File | Change |
|---|---|
| `WatchConnectivityManager.swift` | Context v2 (`style`, `nowNext`), the `"type":"context"` user info, `flushOutbox()`, `add(listID:text:)`, `review(listID:itemIDs:action:)`, and writes to the watch App Group plus widget reloads (W34) |
| `WatchHomeView.swift` | Sections, in order: "To Approve (n)" when approvals exist; "My Chores (n left)" when `mine` exists; the featured primary list; "Next" (the next stop); then other lists. Styled by `WatchLook`. |
| `WatchListDetailView.swift` | The "Tick Next" header button (W35); "Shop" (`cart`) and "Add Item" (`plus`, when `canAdd`) toolbar items; rows that follow `tick` (bullet, clock or button) |
| `WatchShoppingView.swift` (new) | §8.4 |
| `WatchApprovalsView.swift` (new) | The rows: emoji, item, "by {pendingBy}", the list name. Approve (`checkmark.circle.fill`) and Reject (`xmark.circle`) as 44 pt buttons. Double-tap approves the top row. |
| `WatchChoresView.swift` (new) | The two-segment ring and "\(n) chores left", then rows. Double-tap ticks the top chore. |
| `WatchAddItemView.swift` (new) | `TextFieldLink("Add Item")`, which offers dictation, Scribble and the keyboard. On submit it calls `ItemNameSplitting.names(in:)` and queues an `add` (S53). |
| `WatchLook.swift` (new) | Maps `AppStyle` to on-wrist colours (§3.3), with the row background and digit design modifiers |
| `ClearlistWatchApp.swift` | Holds `WatchMode`, and shows `WatchSignInView` when `.standalone` and signed out |
| `ClearlistWatch Watch App.entitlements` | Adds `com.apple.developer.applesignin` (Default) |
| Build settings | `INFOPLIST_KEY_WKRunsIndependentlyOfCompanionApp = YES` (both configurations) |

### 8.2 Phone side (`ServicesWatchConnectivityService.swift`)

- **`handle(_:)`** gains two cases:
  - `"add"`: `AppGroupService.enqueue(ImportQueueItem(listID:, items: names.map { ImportItem(name: $0) }, recipeSource: nil, addedAt: .now), accountScope:, operationID:)`. A repeat ID is accepted with no change. It then calls `CompanionInbox.didEnqueue()` and replies `queueAccepted`.
  - `"review"`: `await CompanionReview.perform(…)`, then replies `queueAccepted`, or `queueRejected` with the notice text.
- **`sendListsToWatch`** adds `style`, `nowNext` and `v`.
- **`sendComplicationContextIfNeeded()`** follows W32's rule. It keeps its last-sent fingerprint in `UserDefaults.standard` under `clearlist.watch.complicationFingerprint`: the primary left count and the next plan id.

### 8.3 Complications (new target `ClearlistWatchWidgets`; S47–S51)

| Widget (kind) | Families | Content |
|---|---|---|
| `ClearlistWatchList` | `accessoryCircular` | `Gauge` from 0 to total at the ticked count, with the left count as its label (S47) |
| | `accessoryCorner` | The left count at the size of `.title3` with `.widgetLabel { Gauge(…) }`, the gauge tinted `L.base` (S50) |
| | `accessoryRectangular` | The list name, then the next 3 rows (S48). Relevance: 60 while items are left and the list is the primary grocery list, else 10 |
| | `accessoryInline` | "Groceries · 5 left" |
| `ClearlistWatchNextStop` | `accessoryRectangular` | Line 1: "Next · {plan} · {start}". Line 2: the big line, with its timer. Line 3: the journey (S49). Relevance: `NowNextActivityPlanner.relevance` (100 within the hour, else 60), lasting until the start (S51) |
| | `accessoryInline` | "Leave in 12 min · {plan}", or the phase words |

- **The Smart Stack card (S51)** is the rectangular family of either widget. Its `TimelineEntryRelevance` puts the card forward.
- **Configuration.** `ClearlistWatchList` uses `WatchSelectListIntent` with `recommendations()` (W34). `ClearlistWatchNextStop` is static.
- **Files:** `ios/ClearlistWatchWidgets/` holds:
  - `ClearlistWatchWidgetsBundle.swift`;
  - `WatchListComplication.swift`;
  - `WatchNextStopComplication.swift`;
  - `WatchSelectListIntent.swift`;
  - `Info.plist`;
  - `ClearlistWatchWidgets.entitlements` (App Group);
  - `PrivacyInfo.xcprivacy` (the UserDefaults reason, as the iOS extension has).
- **Project changes.**
  - A new target, embedded in the Watch app.
  - The deployment target is watchOS 26.2.
  - The membership exceptions are as in W34.
  - `check.sh`'s `watch-build` builds it through the Watch scheme.

### 8.4 Shopping mode with haptics (S54)

- **Where it starts.** From the list's toolbar "Shop".
- **The layout:**
  - the ring 48 with "5 left" in the count face;
  - the next item's emoji at 40, its name at 20 semibold and its quantity at 13 in secondary;
  - a 64 pt circular tick button with `.handGestureShortcut(.primaryAction)`;
  - a "Skip" text button, which moves to the next item on this watch only;
  - below them, the remaining rows.
- **Haptics** (`.sensoryFeedback`):

  | Event | Feedback |
  |---|---|
  | Own tick queued | `.success` |
  | The list becomes done | `.success`, and `WatchCompletionView` |
  | A tick arrives from someone else (an item left the to-get set in a new context while this view is open) | `.selection` |
  | The phone rejects a queued tick | `.error` |

- **Pending.** An item that becomes pending moves to the end with a clock and doesn't count as left. On a child's list, every tick is pending.

### 8.5 Approvals and chores (S55, S56)

- **The data.** `ChoresModel` over the Watch's snapshot (§4.4).
- **Approve and Reject** queue a `review`, which goes through the phone (W33). The row leaves at once (optimistic). If the receipt is `queueRejected`, it comes back, with an alert showing the message.
- **A child's tick** queues a `toggle`. The phone's rules make it pending (W11), and the watch shows the clock straight away when `tick == "pending"`.

### 8.6 Standalone mode (S56, W36, W37)

| Piece | Spec |
|---|---|
| `WatchMode` | `.paired` if `WCSession.default.isCompanionAppInstalled`, else `.standalone`. Checked at launch and on `sessionReachabilityDidChange`. |
| `WatchSignInView` | `SignInWithAppleButton(.signIn)` with a SHA-256 nonce, then `POST /auth/v1/token?grant_type=id_token` (API_CONTRACT §1.1). The session goes to `WatchKeychain` (service `com.mwbm.Clearlist.watch`, account `supabaseSession`). Refresh follows §1.2 with a single in-flight refresh. **Sign Out** is in a "Settings" row at the foot of Home. |
| `WatchStandaloneClient.swift` | REST with the API_CONTRACT §0.1 headers. **Pulls** (on launch, on foreground, and every 15 minutes through `WKApplicationRefreshBackgroundTask`): the account's live lists (§5.5 list fetch, RLS-scoped), the items per list (§5.6 delta pull), the rule columns, and `clearlist_list_members` for admin status. **Builds** `[WidgetListSnapshot]` v2 with `ItemRules` (from `ModelsItemRules.swift`). **Writes:** ticks (§5.3 field PATCH with the check group), adds (§5.2 minimal insert), reviews (§3.39) and `list-notify` `pending` after a pending tick. |
| Outbox | The same three kinds in the watch's `AppGroupInbox`, flushed when the network is reachable (`NWPathMonitor`). The server's reply wins, then the list is pulled again. |
| `WatchJoinView.swift` | "Join with a Code": a `TextField` for 10 symbols, then `clearlist_redeem_join_code`. On success it pulls and opens the list. The errors are `invalid_code` "That code didn't work. Ask for a new one." and `rate_limited` "Too many tries. Wait an hour." (OWNER REVIEW). |
| Phone, iOS | In the Share sheet (`ViewsShareListSheet.swift`), after an invite is made, admins see the "Code for a Watch" button, which calls `clearlist_create_join_code` and shows the code in 34 pt mono with a 15-minute countdown. |
| Phone, Android | The same in `ShareListSheet.kt`. |

### 8.7 Icon (S60)

No change. W38 covers it: the SDK confirms there is no alternate-icon API on watchOS. The Watch keeps `AppIcon` (Native).

---

## 9. Wear OS (S59, S61, S79)

### 9.1 Data layer and outbox

| File | Change |
|---|---|
| `core/wear/WatchPayload.kt` | v2 keys `v`, `style` and `nowNext`, inside the levels |
| `core/wear/WatchMessages.kt` | `WatchMessage.Add(listId, text)` and `WatchMessage.Review(listId, itemIds, action)`, with the same JSON as iOS |
| `core/wear/WatchOutbox.kt` | `OutboxEntry` sealed: `Toggle`, `Add`, `Review`. Replay and receipts as today |
| `core/wear/WatchSession.kt`, `WatchSnapshotCache.kt` | Hold `style` and `nowNext`, and expose `chores` (`ChoresModel`) |
| `core/data/WatchCompanion.kt` | Handles `Add` (the import path through the rules) and `Review` (`CompanionReviews`) |
| `app/.../wear/DataLayerWatchLink.kt` | Puts the v2 keys |

### 9.2 Screens and tiles

- **Screens.** `WatchHomeScreen` and `WatchListDetailScreen` gain the same sections as §8.1. There are four new screens:
  - `WatchShoppingScreen`: haptics through `View.performHapticFeedback(HapticFeedbackConstants.CONFIRM)` on a tick and at done, and `REJECT` on a rejection;
  - `WatchApprovalsScreen`;
  - `WatchChoresScreen`;
  - `WatchAddItem`: `RemoteInputIntentHelper` with voice and keyboard.

  **Colours.** `WatchTheme.kt` gains `WatchColors.of(style)`, which follows §3.3's on-wrist row.
- **Tiles** (`wear/.../tile/`):
  - `ClearlistTileService` is restyled (§3.3), with a "Tick" chip for the next item;
  - `ChoresTileService` is new;
  - both handle `lastClickableId` (W40);
  - `WatchTile` gains `ChoresApprove(n, top)`, `ChoresMine(left, waiting, total, top)` and `ChoresNone`;
  - `resourcesVersion` becomes `"2"`.

### 9.3 Complications (`wear/.../complication/`)

| Service | Types | Content |
|---|---|---|
| `ListRingComplicationService` | `RANGED_VALUE`, `SHORT_TEXT` | Value is the ticked count, from 0 to total, with the text "5" (the left count). The `ColorRamp` is the style's ring colour (§3.3 Wear row), not interpolated. The `SHORT_TEXT` fallback is "5 left". |
| `NextItemsComplicationService` | `LONG_TEXT` | Title: the list emoji and name. Text: the first three names, joined with ", ". |
| `NextStopComplicationService` | `LONG_TEXT`, `SHORT_TEXT` | Long: "Leave in", then a `TimeDifferenceComplicationText` to `leaveBy`, then " · {plan}". Short: the countdown alone. |
| `CountComplicationService` | `SHORT_TEXT` | Text: the left count. Title: the list emoji. It suits corner slots. |

The services are declared in `wear/src/main/AndroidManifest.xml` with `SUPPORTED_TYPES`, `UPDATE_PERIOD_SECONDS` 0, and the `BIND_COMPLICATION_PROVIDER` permission. The list is the primary list; there is no configuration activity.

### 9.4 Launcher icon (S61)

W41 covers it. Files:
- `wear/src/main/AndroidManifest.xml` (the aliases);
- `wear/src/main/res/**` (the copied resources);
- `wear/.../WatchLauncherIcon.kt` (new);
- `wear/.../WatchActivity.kt` (applies on `ON_STOP`);
- `wear/.../WatchGraph.kt` (keeps the received style).

### 9.5 Standalone (W42)

These mirror §8.6:
- `wear/.../standalone/WearSignIn.kt`, `WearStandaloneClient.kt` and `WearJoinScreen.kt`;
- manifest `com.google.android.wearable.standalone` set to `true`.

---
## 10. Contract changes (S73, S87)

Each change below goes into `android/docs/API_CONTRACT.md` in the same commit as the server task that makes it (`CLAUDE.md`). Each one is marked **NOT APPLIED** until the owner deploys, as the groups sections are.

### 10.1 §2.9 Server-only tables

Add:
- **`clearlist_live_activities`:** one row per device and kind (`shopping`) with its lists, its APNs activity token (iPhone) or nothing (Android), and a 12-hour expiry. It cascades from `clearlist_push_devices` and `auth.users`. Clients reach it only through §3.4a.
- **`clearlist_join_codes` and `clearlist_join_code_attempts`:** §3.43–§3.44.

### 10.2 New §3.4a, Live Activity registration (after §3.4)

- **`clearlist_register_live_activity(p_device_token text, p_kind text, p_lists uuid[], p_activity_token text DEFAULT NULL) → void`.**
  - **iOS** sends `{"p_device_token":"<the APNs device token, lowercase hex, as §3.4>","p_kind":"shopping","p_lists":["<uuid>",…],"p_activity_token":"<lowercase hex of Activity.pushToken>"}` on every token update of a shopping Live Activity whose lists include a shared one. `p_lists` holds the shared lists only, 1–20 of them.
  - **Android** sends the FCM token as `p_device_token` and leaves out `p_activity_token`, when its ongoing shopping notice starts on a shared list.
  - **Errors:**
    - 22023 `Invalid live activity` (the kind, the lists, or a token that doesn't suit the platform);
    - 22023 `Unknown push device` (register the device first, §3.4);
    - 42501 `forbidden` (no role on a list).
  - **Clients** ignore every failure: the activity still runs, without remote updates.
- **`clearlist_end_live_activity(p_device_token text, p_kind text) → void`.**
  - Called when the activity or notice ends, and before sign-out.
  - It is idempotent.

### 10.3 §3.12 `list-notify`, new kind `progress`

- **Request:** `{"listId":"<uuid>","kind":"progress"}`. `itemIds` must be absent or empty.
- **Replies:** as the other kinds (200 `{"sent":N}`, 400, 401, 403, 429 `retryAfter`, 503).
- **The gap:** one send per (list, actor) every **5 s**.
- **When clients call it:** 3 s after the last local tick, untick, add, remove or cross-out on a shared list where they aren't a viewer.
  - It isn't persisted.
  - A 429 retries once after `min(retryAfter, 10)` s.
  - Everything else is dropped silently.
- **What the server sends** to every other member who has a live activity on that list (§3.4a):
  - **APNs:** `apns-push-type: liveactivity` to `<bundle>.push-type.liveactivity`, with the body `{"aps":{"timestamp":<s>,"event":"update","content-state":{"checkedCount":<n>,"totalItems":<n>},"stale-date":<s>}}`.
    - Priority is 10 when every item is ticked, else 5.
    - There is no alert.
  - **FCM:** a sealed data message, category `live` (§3.12's end-to-end rules, PUSH_E2E §3.9), only to devices with a push key. Its plaintext `data` is `{"live":"shopping","listIDs":"<id>,<id>","checked":"<n>","total":"<n>"}`.
- **The counts:** live items that aren't crossed out, across the activity's lists, and those of them ticked. A pending tick isn't ticked.
- **Never in a payload:** names or ids in clear.
- **What the client does:**
  - **iOS:** the Live Activity redraws counts from the push, and names from its local snapshot.
  - **Android:** it updates its ongoing notice, and then pulls those lists. It never shows a notification for `live`.

### 10.4 New §3.43, `clearlist_create_join_code(p_invite uuid) → json`, and §3.44, `clearlist_redeem_join_code(p_code text) → json`

- **Create:** `{"code":"ABCDE-FGHJK","expiresAt":"<Z>"}`. Errors: 42501 `forbidden`, 23514 `invite_unusable`.
- **Redeem:** the reply of §3.1 `accept_invite`. Errors:
  - 22023 `invalid_code` (malformed);
  - `invalid_code` (unknown or expired): as built, the reply `{"error":"This code is not valid","code":"invalid_code"}`, not 23514 (§7.6 step 2.3);
  - 42501, hint `rate_limited` (10 tries an hour per account).
- **Normalisation:** upper-case; drop spaces and dashes; `O` becomes `0`; `I` and `L` become `1`.

### 10.5 §12 Export

The account section gains `live_activities`: an array of `{id, user_id, kind, list_ids, created_at, expires_at}`, never a token.

### 10.6 `docs/gdpr/PUSH_E2E.md`

- §3.3's `cat` becomes `list`, `inbox` or `live`.
- A new **§3.9 "Category live (Live Activity counts)"** states:
  - the plaintext above;
  - that the client never shows a notification for it;
  - that a device without a key gets nothing;
  - that the AAD binds `live`.
- §5 step 2 accepts `live`. A `live` envelope that fails to open is dropped silently, with no generic alert.
- A new §3.10 records that APNs Live Activity pushes can't be sealed (the system decodes them, no extension runs), and are therefore counts only (W27).

### 10.7 Client-only conventions (no server change)

- **Deep links (W21)** are added to `android/docs/IOS_FEATURE_INVENTORY.md`'s links section.
- **The App Group keys (§4.1)** and the Watch and Wear payload keys (W32, W39) are recorded in this file only. They never cross the network.

---

## 11. Test plan (S80–S84, S89)

### 11.1 iOS

| Check | Where | Needs a simulator | Covers |
|---|---|---|---|
| `check-widgets.sh` (new) | macOS `swiftc` | **no** | Every case in `WidgetVectors.json` (11.3): rules to capabilities, `ListWidgetModel`, `TodayModel`, `ChoresModel`, `GroupWidgetModel`, inbox text, timelines, relevance, `WidgetStyleResolver`, `LiveActivityRows.fallback`, the v2 encode/decode round trip (including `groupName`), and the token maths of §3.5 |
| `widget-debug-build` (new step in `check.sh`) | `xcodebuild build -configuration Debug -destination 'generic/platform=iOS Simulator'` | **no** (none booted) | Every `#Preview` in the extension (each widget × family × style, and each Live Activity presentation × style) and the in-app gallery compile |
| `WidgetStyleTokensTests` | ClearlistTests | yes | §3.5 values; that the mirror is unscoped and survives `deactivateAccountScope` |
| `WidgetSnapshotV2Tests` | ClearlistTests | yes | `widgetSnapshots(of:)` fills the capabilities from real `ClearList` models for each D32 row. `groupName` and `groupID` are absent for a list-only member. `widgetGroups` holds only readable groups. |
| `WidgetModelsTests` | ClearlistTests | yes | Runs `WidgetVectors.json` again, inside the app's test host |
| `CompanionRulesTests` | ClearlistTests | yes | W11: refused, pending (`askTick`) and allowed, for widget, Watch and Live Activity toggles |
| `CompanionReviewTests` | ClearlistTests | yes | W18 and W19 against a fake `ReviewBackend`: success, offline queue and drain, 401, 42501, other errors; the notices; the optimistic snapshot and its revert |
| `LiveActivityRemoteStateTests` | ClearlistTests | yes | Decoding `{"checkedCount":7,"totalItems":12}` into `ContentState`, the fallback rows, `canTick` |
| `DeepLinkRouteTests` | ClearlistTests | yes | Every W21 URL, its parameters, and the unknown-id fallback |
| `WatchPayloadV2Tests`, `WatchOutboxTests`, `WatchChoresTests` | ClearlistWatch Watch AppTests | yes (watchOS) | The context v2 decode, `flushOutbox` for the three kinds, receipts, and `ChoresModel` on the Watch |
| `WidgetGalleryUITests` (new) | ClearlistUITests | yes | Launches `-ClearlistGallery widgets` with `-ClearlistStyle` set to each style and `-clearlist.colorScheme` set to light and dark, and attaches a screenshot of each family per widget. Added to `check.sh`'s list. |

**There is no iOS image snapshot test that runs without a simulator** (W43). The gallery and the previews only compile without one. The images come from `WidgetGalleryUITests` when a simulator is available. On this Mac that is blocked until the owner runs `sudo xcodebuild -runFirstLaunch`.

**The gallery.**
- **Mechanism.** `-ClearlistGallery widgets` (new, in `UtilitiesWidgetGallery.swift`, DEBUG only) draws every widget view at its family's point size (small 170×170, medium 364×170, large 364×382, circular 72×72, rectangular 172×76, inline 234×26), in a grid with the style picked by `-ClearlistStyle`.
- **Target membership.** The widget view files gain membership in the app target so the gallery can draw them. That is why views take `family` and `look` as parameters.

### 11.2 Android

| Test | Module | Covers |
|---|---|---|
| `WidgetVectorsTest` (new) | `:core:features-logic` | Reads `ios/ClearlistTests/WidgetVectors.json` through `iosSourceInputs`. The same cases as iOS, through `WidgetModels.kt`, `ItemRules.kt` and the `ListColors` tokens. |
| `WidgetListsV2Test` | `:core:data` | v2 fields from Room, group privacy, the groups and inbox flows |
| `CompanionToggleRulesTest` | `:core:data` | W11 (port of `CompanionRulesTests`) |
| `CompanionReviewsTest` | `:core:data` | W18 and W19 with `TestServer` (port of `CompanionReviewTests`) |
| `WidgetContentTest` (extended), `TodayWidgetTest`, `GroupWidgetTest`, `ChoresWidgetTest`, `InboxWidgetTest` | `:widget` | `runGlanceAppWidgetUnitTest`: the row count per family and style; "+" only when `canAdd`; no clickable on refused or pending rows; Approve only for admins; keyguard redaction; empty states |
| `WidgetFitTest` (extended) | `:widget` | Compact 12 rows at the large size, every widget at font scale 2, RTL |
| `QuickSettingsTilesTest` | `:widget` | Label, subtitle (null when locked), unavailable with no list, the intent sent |
| Goldens, `*ScreenshotTest` | `:widget` | §11.4 matrix, under `widget/src/test/screenshots/<widget>-styles/` |
| `AndroidShoppingNoticesTest` (extended) | `:core:platform` | The `live` update, ProgressStyle on API 36, the colours |
| `LivePushTest` | `:app` | A `live` envelope opens, updates the notice and never posts an alert. An unopenable one is dropped. |
| `WatchPayloadV2Test`, `WatchOutboxV2Test` | `:core:wear` | v2 keys, the three entry kinds, replay, receipts |
| `WatchScreensTest`, `WatchAppTest` (extended) | `:wear` | Sections, shopping haptics (a `View` spy), approvals, chores, add |
| `ClearlistTileTest` (extended), `ChoresTileTest` | `:wear` | Tile content and `lastClickableId` handling |
| `ComplicationsTest` (new) | `:wear` | Each service's `ComplicationData` per state (types, values, text, `ColorRamp`) |
| `WatchLauncherIconTest` (new) | `:wear` | **Manifest:** the five aliases exist, only Native is enabled by default, and each alias's icon resource resolves. **Apply:** `apply(LEDGER)` enables `.launcher.Ledger` and disables the other four, and a repeat is a no-op. **Sync:** a data item with `style=ledger`, then `ON_STOP`, gives the Ledger alias enabled. **Resources:** each copied file's SHA-256 equals its `android/app` source, read through a test input. |

### 11.3 Shared vectors, `ios/ClearlistTests/WidgetVectors.json`

- **Format.** One JSON file, in the style of `BookingVectors.json`, with groups:
  - `rules`: actor role, admin, the five rules and item facts, giving `canAdd`, `tick` and `isAdmin`;
  - `listModel`;
  - `today`;
  - `chores`;
  - `group`;
  - `inboxText`;
  - `timelines`;
  - `relevance`;
  - `look`;
  - `liveRows`;
  - `tokens`.
- **Time.** Each case fixes `now` (UTC `Z`) and a time zone (`Europe/London`).
- **Running them.** iOS runs them in `check-widgets.sh` and `WidgetModelsTests`. Android runs them in `WidgetVectorsTest`. A failing case is fixed in both apps in one change.

### 11.4 Golden matrix (Android Roborazzi; S80)

- **File names:** `<widget>-<state>-<style>-<mode>.png`.
  - `style` is one of `native`, `ledger`, `tint`, `soft`, `compact` and `materialyou` (widgets only).
  - `mode` is `light` or `dark`.
- **Wear surfaces are always dark.** Their names use `round` and `square` in place of the mode.

| Surface | States |
|---|---|
| List small | filled, all-done, budget, empty-list, no-data |
| List medium | filled, pending, chips, refused (viewer), countdown, no-add |
| List large | filled, pending, chips-adder-assignee, refused, ticked-tail, compact-12 (Compact only) |
| Today small, medium, large | full (next, due, yours, shopping), due-only, shopping-only, empty |
| Group small, medium, large | filled, one-list, empty |
| Chores small, medium, large | approvals, approvals-notice, mine-with-waiting, all-done, nothing-to-approve |
| Inbox small | n-items, one-item, none, off |
| Now and Next small, medium | leave-in, time-to-leave, starts-in, empty |
| Keyguard List small | hidden-names |
| Wear tile (list) | progress, done, empty |
| Wear tile (chores) | approve, mine, none |
| Wear complications | `ListRingComplicationService` progress and done, in each style (ColorRamp). The text services (next items, next stop, count): one golden per state. The watch face draws them, so their look doesn't depend on the style. |

- **How widgets are rendered:** as today (`GlanceRemoteViews` into a FrameLayout, then `captureRoboImage`).
- **Material You:** rendered under Robolectric at API 34 with its default system palette.
- **Complications:** rendered through `androidx.wear.watchface:watchface-complications-rendering`'s `ComplicationDrawable` into a 200×200 view, then `captureRoboImage`. Add the dependency as `testImplementation`.
- **Size:** about 950 new goldens. `check` verifies all of them (`roborazzi.test.verify=true`).

### 11.5 What needs a person and a device

These can't be automated here. They go on the owner checklist in `docs/widgets/OWNER_CHECKLIST.md`, which P3-D1 creates:
1. A widget's Approve, on a device: the app wakes, approves, and the widget updates. Locked and unlocked.
2. Two phones on one shared list, one with a shopping Live Activity: ticks on the other update the counts within seconds. Check with Proxyman that the APNs body is counts only.
3. A Family Setup Watch: Sign in with Apple, join with a code, tick a chore (it becomes pending), and the parent's widget and Watch see it to approve.
4. A Wear watch: change the phone's style, leave the watch app, and the launcher icon changes.
5. The Watch's double-tap on Series 9 or Ultra 2 and later.
6. A tinted and a clear Home Screen, and StandBy, in each style.

---

## 12. Work breakdown (S86)

**About the tasks:**
- Each task is one agent's work, on one platform.
- "Files" names every file to touch. A new file is marked (new).
- Every task:
  - runs its platform's command from `CLAUDE.md`;
  - updates `android/STATUS.md` when it touches Android;
  - updates its row in `docs/STYLE_COVERAGE.md` when it adds a styled surface.
- "Needs" lists the tasks it starts after.
- Model choice follows the memory rule: Sonnet for build tasks, Opus for the SQL and security tasks (P3-S1, P3-S3, P2-I7, P2-A6, P3-W5).

### Phase 1: styles (S1–S12)

| ID | Platform | Task | Files | Needs |
|---|---|---|---|---|
| **P1-I1** | iOS | **Split the tokens and add the style mirror** (W1, W2, W6): move the tokens; move `LookupCache`; move `AppStyle`, `RGB` and `AccentContrast` into `UtilitiesStyleCore.swift`; add `WidgetColorMaths` and `ListColors.widgetFill` and `pastel`; add `writeWidgetStyle` and `readWidgetStyleRaw`; `StyleStore.didSet` and launch write the mirror and reload. Add both new files' membership to the widget extension and the Watch app. | `Clearlist/UtilitiesStyle.swift`, `Clearlist/UtilitiesStyleTokens.swift` (new), `Clearlist/UtilitiesStyleCore.swift` (new), `Clearlist/ModelsShoppingActivity.swift`, `Clearlist/UtilitiesCurrency.swift`, `Clearlist/UtilitiesAppGroup.swift`, `Clearlist/ClearlistApp.swift`, `Clearlist.xcodeproj/project.pbxproj`, `ClearlistTests/WidgetStyleTokensTests.swift` (new) | — |
| **P1-I2** | iOS | **Widget look plumbing** (W3, W4, W5): the `WidgetStyleOption` AppEnum; `WidgetStyleResolver` (pure); `WidgetLook` (the §3.1 palette as SwiftUI `Color`s, fonts through `FontFamily`); the shared components (ring, checkbox, chip, "+", header, progress bar, notice line); `UIAppFonts`, and the membership of the 19 fonts. | `Clearlist/UtilitiesWidgetModels.swift` (new; `WidgetStyleResolver` only), `ClearlistWidget/WidgetLook.swift` (new), `ClearlistWidget/WidgetComponents.swift` (new), `ClearlistWidget/Info.plist`, `project.pbxproj` | P1-I1 |
| **P1-I3** | iOS | **Restyle the List and Now and Next widgets** with their current content. Add `style` and `hideOnLockScreen` to `SelectListIntent`. Move `TripNowNextWidget` to `AppIntentConfiguration` with `WidgetLookIntent`. Add per-style `#Preview`s. | `ClearlistWidget/ClearlistWidget.swift`, `ClearlistWidgetViews.swift`, `SelectListIntent.swift`, `TripNowNextWidget.swift` | P1-I2 |
| **P1-A1** | Android | **Tokens, palette and choice plumbing** (W2, W3, W8): `ListColors.widgetFill` and `pastel`; `WidgetLook.kt` (`WidgetStyleChoice` with Material You, the resolver, `WidgetPalette`); `WidgetEntryPoint` exposes `AppSettings`; `WidgetUpdates.follow` follows `APP_STYLE`; the Glance state keys. | `core/designsystem/.../ListColors.kt`, `core/designsystem/src/test/.../ListColorsTest.kt`, `widget/.../theme/WidgetLook.kt` (new), `widget/.../WidgetEntryPoint.kt`, `widget/.../WidgetUpdates.kt`, `widget/.../WidgetColors.kt` (delete once unused) | — |
| **P1-A2** | Android | **Restyle the List and Now and Next widgets.** Add the Style row (and the keyguard Hide switch) to the chooser. Goldens in 6 looks × 2 modes. | `widget/.../ClearlistWidget.kt`, `WidgetViews.kt`, `TripNowNextWidget.kt`, `SelectListScreen.kt`, `SelectListActivity.kt`, `widget/src/main/res/values/strings.xml`, `widget/src/test/.../WidgetScreenshotTest.kt`, `TripNowNextWidgetScreenshotTest.kt`, `SelectListScreenTest.kt` | P1-A1 |

### Phase 2: widgets (S13–S35)

| ID | Platform | Task | Files | Needs |
|---|---|---|---|---|
| **P2-I1** | iOS | **Snapshot v2** (W9, W10, W13; §4.2, §4.3): move `ItemRules`, `ItemActor`, `ItemFacts`, `ListRules` and `TickOutcome` into `ModelsItemRules.swift`. Add the v2 fields and their encoding (the `groupName` fix). Add the new types and keys and the `removeAccountData` lists. `widgetSnapshots(of:…)` fills the capabilities. Write `widgetGroups`. Reload per kind (W14). | `Clearlist/ModelsItemRules.swift` (new), `Clearlist/ModelsGroups.swift`, `Clearlist/UtilitiesAppGroup.swift`, `Clearlist/ContentView.swift`, `project.pbxproj` (membership: extension, Watch app), `ClearlistTests/WidgetSnapshotV2Tests.swift` (new), `docs/IOS_RECOMMENDED_CHANGES.md` (1.53 fixed) | P1-I1 |
| **P2-I2** | iOS | **Derivations, vectors and the macOS check** (§4.4, §11.3, W43) | `Clearlist/UtilitiesWidgetModels.swift`, `ClearlistTests/WidgetVectors.json` (new), `ClearlistTests/WidgetModelsTests.swift` (new), `scripts/check-widgets.sh` (new), `scripts/WidgetLogicCheck.swift` (new), `scripts/check.sh` (add `widget-logic` and `widget-debug-build`) | P2-I1 |
| **P2-I3** | iOS | **Companion writes obey the rules** (W11, W16) | `Clearlist/ServicesExtensionItemMutation.swift`, `Clearlist/ServicesCompanionInbox.swift`, `Clearlist/AppIntentsToggleItemIntent.swift`, `ClearlistTests/ExtensionItemMutationTests.swift`, `ClearlistTests/CompanionRulesTests.swift` (new), `docs/IOS_RECOMMENDED_CHANGES.md` (1.54 fixed) | P2-I1 |
| **P2-I4** | iOS | **Deep links** (W21): `add`, `shop`, `scan`, `inbox`, `review`, `group` and `directions`, plus the `UserDefaults` routes of W22 (`clearlist.openListAction`, `clearlist.openReceiptScanner`). The add bar gains a focus request, and Shopping Mode and the pending sheet open on request. | `Clearlist/ContentView.swift`, `Clearlist/ViewsHomeView.swift`, `Clearlist/ViewsListDetailView.swift`, `ClearlistTests/DeepLinkRouteTests.swift` (new) | — |
| **P2-I5** | iOS | **The improved List widget** (§5.1): rows, ring, chips, pending, "+", the accessory families, `privacySensitive` | `ClearlistWidget/ClearlistWidget.swift`, `ClearlistWidgetViews.swift`, `WidgetComponents.swift` | P1-I3, P2-I2, P2-I4 |
| **P2-I6** | iOS | **Today widget** (§5.2) | `ClearlistWidget/TodayWidget.swift` (new), `ClearlistWidgetBundle.swift` | P2-I5 |
| **P2-I7** | iOS | **Chores widget and approvals** (§5.4, W17–W19). If `ApproveTicksIntent.perform` finds the app-only conformance `CompanionReviewing` missing (it is running in the extension), it queues to `clearlist.reviewQueue`, updates the snapshot optimistically and posts `.companionInboxChanged`. Add the drain triggers. | `ClearlistWidget/ChoresWidget.swift` (new), `Clearlist/AppIntentsApproveTicksIntent.swift` (new; app and extension), `Clearlist/ServicesCompanionReview.swift` (new), `Clearlist/ContentView.swift`, `ClearlistWidgetBundle.swift`, `project.pbxproj`, `ClearlistTests/CompanionReviewTests.swift` (new) | P2-I5 |
| **P2-I8** | iOS | **Group widget** (§5.3) | `ClearlistWidget/GroupWidget.swift` (new), `ClearlistWidget/SelectGroupIntent.swift` (new), `ClearlistWidgetBundle.swift` | P2-I5 |
| **P2-I9** | iOS | **Smart Inbox widget** (§5.5): `writeWidgetInbox` from the inbox store | `ClearlistWidget/InboxWidget.swift` (new), `Clearlist/ServicesInboxStore.swift` (or wherever `InboxBadge`'s count is published), `ClearlistWidgetBundle.swift` | P2-I1, P2-I4 |
| **P2-I10** | iOS | **Controls** (W22, §5.7) | `ClearlistWidget/ClearlistControls.swift` (new), `Clearlist/AppIntentsControlIntents.swift` (new; app and extension), `ClearlistWidgetBundle.swift`, `project.pbxproj` | P2-I4 |
| **P2-I11** | iOS | **Gallery and UI test** (§11.1) | `Clearlist/UtilitiesWidgetGallery.swift` (new), `Clearlist/UtilitiesStyleGallery.swift`, `project.pbxproj` (view-file membership in the app), `ClearlistUITests/WidgetGalleryUITests.swift` (new), `scripts/check.sh` | P2-I5…P2-I10 |
| **P2-A1** | Android | **Snapshot v2, flows, derivations and vectors** (§4.7) | `core/features-logic/.../Widget.kt`, `WidgetModels.kt` (new), `core/data/.../WidgetLists.kt`, `core/features-logic/src/test/.../WidgetVectorsTest.kt` (new), `core/data/src/test/.../WidgetListsV2Test.kt` (new) | P2-I2 (vectors) |
| **P2-A2** | Android | **Companion writes obey the rules** (W11) | `core/data/.../ListRepository.kt` (`applyCompanionToggle`), `core/data/.../CompanionToggles.kt`, `CompanionToggleRulesTest.kt` (new) | P2-A1 |
| **P2-A3** | Android | **The improved List widget** (§5.1), the keyguard category and Hide | `widget/.../ClearlistWidget.kt`, `WidgetViews.kt`, `ToggleItemAction.kt`, `res/xml/clearlist_widget_info.xml`, tests and goldens | P1-A2, P2-A1, P2-A8 |
| **P2-A4** | Android | **Today widget** | `widget/.../today/TodayWidget.kt` (new), `TodayConfigActivity.kt` (new), `res/xml/today_widget_info.xml` (new), `AndroidManifest.xml`, `WidgetUpdates.kt`, tests and goldens | P2-A3 |
| **P2-A5** | Android | **Group widget** | `widget/.../group/GroupWidget.kt` (new), `SelectListScreen.kt` (groups mode), `res/xml/group_widget_info.xml` (new), manifest, tests and goldens | P2-A3 |
| **P2-A6** | Android | **Chores widget and approvals** (W17–W19) | `widget/.../chores/ChoresWidget.kt` and `ApproveTicksAction.kt` (new), `core/data/.../CompanionReviews.kt` (new), `widget/.../WidgetNotices.kt` (new, DataStore), `res/xml/chores_widget_info.xml` (new), manifest, `CompanionReviewsTest.kt`, `ChoresWidgetTest.kt`, goldens | P2-A3 |
| **P2-A7** | Android | **Smart Inbox widget** | `widget/.../inbox/InboxWidget.kt` (new), `res/xml/inbox_widget_info.xml` (new), manifest, the inbox repository's badge flow, tests and goldens | P2-A1 |
| **P2-A8** | Android | **Deep links and Quick Settings tiles** (W21, W23) | `core/data/.../AppLinks.kt` (`AppLinkRouter`), the screens that open on request, `widget/.../tiles/AddItemTileService.kt` and `StartShoppingTileService.kt` (new), `widget/src/main/res/drawable/ic_qs_add.xml` and `ic_qs_cart.xml` (new), manifest, `QuickSettingsTilesTest.kt` (new) | — |

### Phase 3: Live Activities, the server, the Watch and Wear (S36–S61)

| ID | Platform | Task | Files | Needs |
|---|---|---|---|---|
| **P3-S1** | Server | **Live activity storage** (§7.1), with its contract text (§10.1, §10.2, §10.5) | `supabase/migrations/20261220100000_live_activities.sql` (new), `supabase/tests/live-activities.test.mjs` (new), `account-deletion.test.mjs`, `gdpr-account-export.test.mjs`, `android/docs/API_CONTRACT.md` | — |
| **P3-S2** | Server | **`list-notify` `progress`, the APNs Live Activity sender and the sealed `live` category** (§7.2, §7.3), with its contract text (§10.3, §10.6) | `supabase/functions/list-notify/handler.ts`, `list-notify/index.ts`, `_shared/push.ts`, `_shared/push-e2e.ts`, `supabase/tests/list-notify-progress.test.mjs` (new), the existing push-e2e tests, `android/docs/API_CONTRACT.md`, `docs/gdpr/PUSH_E2E.md` | P3-S1 |
| **P3-S3** | Server | **Join codes** (§7.6), with §10.4 | `supabase/migrations/20261220100100_join_codes.sql` (new), `supabase/tests/join-codes.test.mjs` (new), `android/docs/API_CONTRACT.md` | — |
| **P3-I1** | iOS | **The Shopping Live Activity** (§6.1, §6.4, W27, W31): styled card, compact/expanded/minimal, remote fallback rows, `canTick`, supplemental `.small` | `ClearlistWidget/ShoppingActivityWidget.swift`, `Clearlist/ModelsShoppingActivity.swift` (`LiveActivityItem.canTick`), `Clearlist/ViewsShoppingModeView.swift` (sets `canTick`), `ClearlistTests/LiveActivityRemoteStateTests.swift` (new) | P1-I2, P2-I2 |
| **P3-I2** | iOS | **Trip day and Event countdown** (§6.2, §6.3, §4.5) | `ClearlistWidget/TripNowNextLiveActivity.swift`, `EventCountdownActivityWidget.swift`, `Clearlist/ModelsShoppingActivity.swift` (`directionsLink`), `Clearlist/UtilitiesAppGroup.swift` (`NowNextEntry.directionsLink`), `Clearlist/ServicesNowNext.swift`, `Clearlist/UtilitiesNowNext.swift` | P1-I2, P2-I4 |
| **P3-I3** | iOS | **Push tokens and the progress reporter** (§6.5, W28): `pushType: .token`, register and end, `ListAlerts.listChanged`, its call sites in the engine's local-edit hooks | `Clearlist/ServicesShoppingActivityService.swift`, `Clearlist/ServicesListAlerts.swift`, `Clearlist/ServicesSupabaseManager.swift` (RPC wrappers), `Clearlist/ServicesSharedListSyncEngine.swift` (the hooks), `ClearlistTests/ListAlertsProgressTests.swift` (new) | P3-S2 (contract), P3-I1 |
| **P3-I4** | iOS | **"Code for a Watch"** in the share sheet (§8.6) | `Clearlist/ViewsShareListSheet.swift`, `Clearlist/ServicesSupabaseManager.swift`, a test in `ClearlistTests/` | P3-S3 |
| **P3-A1** | Android | **Shopping notice, `live` pushes, registration and the progress reporter** (§6.6, W28, W30) | `core/platform/.../AndroidShoppingNotices.kt`, `app/.../push/ClearlistMessagingService.kt`, the sealed-push opener beside `core/sync/.../PushKeyRing.kt`, `core/network/.../SupabaseRpc.kt`, the Android `ListAlerts` port, `AndroidShoppingNoticesTest.kt`, `LivePushTest.kt` (new) | P3-S2, P1-A1 |
| **P3-A2** | Android | **Now and Next and Event notices**: restyle and directions | `core/platform/.../AndroidNowNext.kt`, `AndroidEventCountdown.kt`, their tests | P1-A1, P2-A8 |
| **P3-A3** | Android | **"Code for a Watch"** in the share sheet | `feature/sharing/.../ShareListSheet.kt`, `SupabaseRpc.kt`, a test and goldens | P3-S3 |
| **P3-W1** | Watch | **Payload v2 and the outbox, phone and Watch** (W32) | `ClearlistWatch Watch App/WatchConnectivityManager.swift`, `Clearlist/ServicesWatchConnectivityService.swift`, `Clearlist/UtilitiesAppGroup.swift` (watch keys), `ClearlistWatch Watch AppTests/WatchPayloadV2Tests.swift` and `WatchOutboxTests.swift` (new) | P2-I1, P2-I7 |
| **P3-W2** | Watch | **Look, Home and list detail; double-tap; add** (§8.1, W35, S52, S53, S58) | `WatchLook.swift` (new), `WatchHomeView.swift`, `WatchListDetailView.swift`, `WatchAddItemView.swift` (new), `project.pbxproj` (Watch app membership: `UtilitiesStyleCore.swift`, `UtilitiesStyleTokens.swift`, `ModelsItemRules.swift`, `UtilitiesWidgetModels.swift`) | P3-W1, P1-I1 |
| **P3-W3** | Watch | **Shopping mode, approvals and chores** (§8.4, §8.5) | `WatchShoppingView.swift`, `WatchApprovalsView.swift`, `WatchChoresView.swift` (new), `WatchChoresTests.swift` (new) | P3-W2 |
| **P3-W4** | Watch | **Complications target** (§8.3) | `ios/ClearlistWatchWidgets/*` (new), `project.pbxproj` (target, embed, membership, entitlements), `scripts/check.sh` | P3-W1, P2-I2 |
| **P3-W5** | Watch | **Standalone mode: sign-in, client and outbox** (§8.6, W36) | `ClearlistWatchApp.swift`, `WatchSignInView.swift`, `WatchKeychain.swift`, `WatchStandaloneClient.swift`, `WatchMode.swift` (new), entitlements, `project.pbxproj` (`WKRunsIndependentlyOfCompanionApp`), tests | P3-W3 |
| **P3-W6** | Watch | **Join with a Code** (§8.6) | `WatchJoinView.swift` (new), `WatchStandaloneClient.swift` | P3-W5, P3-S3 |
| **P3-W7** | Watch | **Icon** (S60, W38): re-check the current watchOS SDK for an alternate-icon API (`grep -rn lternateIcon` over `WatchOS*.sdk`). If there is still none, record the result and the SDK version in §2.6 W38. If one exists, adopt it in `ClearlistWatchApp.swift` with the five icon sets, and add a test. | `docs/widgets/DESIGN.md`, or the Watch app and its assets | — |
| **P3-O1** | Wear | **Data layer v2 and the outbox** (W39, §9.1) | `core/wear/WatchPayload.kt`, `WatchMessages.kt`, `WatchOutbox.kt`, `WatchSession.kt`, `WatchSnapshotCache.kt`, `core/data/WatchCompanion.kt`, `app/.../wear/DataLayerWatchLink.kt`, `WatchPayloadV2Test.kt`, `WatchOutboxV2Test.kt` | P2-A1, P2-A6 |
| **P3-O2** | Wear | **Screens**: look, shopping with haptics, approvals, chores, add (§9.2) | `wear/.../ui/WatchTheme.kt`, `WatchHomeScreen.kt`, `WatchListDetailScreen.kt`, `WatchShoppingScreen.kt`, `WatchApprovalsScreen.kt`, `WatchChoresScreen.kt`, `WatchAddItem.kt` (new), `WatchScreensTest.kt`, `WatchAppTest.kt`, goldens | P3-O1 |
| **P3-O3** | Wear | **Tiles and complications** (W40, §9.3) | `wear/.../tile/ClearlistTileService.kt`, `ChoresTileService.kt` (new), `core/wear/WatchTile.kt`, `wear/.../complication/*.kt` (new), `wear/src/main/AndroidManifest.xml`, `wear/build.gradle.kts`, `gradle/libs.versions.toml`, `ClearlistTileTest.kt`, `ChoresTileTest.kt`, `ComplicationsTest.kt`, goldens | P3-O1 |
| **P3-O4** | Wear | **Launcher icon follows the style** (W41, §9.4) | `wear/src/main/AndroidManifest.xml`, `wear/src/main/res/**` (copied), `wear/.../WatchLauncherIcon.kt` (new), `WatchActivity.kt`, `WatchGraph.kt`, `wear/build.gradle.kts` (`:core:model` if missing), `WatchLauncherIconTest.kt` (new) | P3-O1 |
| **P3-O5** | Wear | **Standalone mode and join** (W42) | `wear/.../standalone/*` (new), manifest, tests | P3-O2, P3-S3 |
| **P3-D1** | Docs | **Close-out**: the `docs/STYLE_COVERAGE.md` rows for every widget, Live Activity, Watch and Wear surface; `docs/widgets/OWNER_CHECKLIST.md` (§11.5); `android/STATUS.md` | the files named | all |

---

## 13. Open questions (S92)

Only one question has no safe default.

1. **Child accounts on a Family Setup Watch or a standalone Wear watch (W36, W42).**
   - A child under 13 who signs in with their own Apple or Google account becomes a ClearList account holder. Under UK GDPR Article 8 and the Age Appropriate Design Code, that needs a lawful basis and possibly parental consent, which the app's privacy text doesn't cover today.
   - **What is built meanwhile.** P3-W5, P3-W6 and P3-O5 are built in full, behind compile-time switches, which are off: iOS `CLEARLIST_WATCH_STANDALONE`, an active compilation condition; Wear `BuildConfig.WATCH_STANDALONE`.
     - While they are off, `WKRunsIndependentlyOfCompanionApp` stays `NO` and `com.google.android.wearable.standalone` stays `false`.
     - A watch with no phone shows today's "Open ClearList on your iPhone to sync" (or Wear's equivalent), and nothing else changes.
     - The join-code server functions (P3-S3) and the phones' "Code for a Watch" (P3-I4, P3-A3) are built too, and the phones' button is hidden while the switch is off.
     - **The server has its own switch, also off (P3-S3):** `clearlist_watch_settings.standalone = false`. While it is off, both join-code RPCs refuse with `0A000 join_codes_off` and store nothing (API_CONTRACT §3.43, §3.44; ROLLOUT "Live Activities and join codes").
   - **What the owner decides:** whether to switch it on, and the privacy wording that goes with it.

---

## 14. Scope line → design section

| Scope | Design |
|---|---|
| S1 widgets, Live Activities and the Watch draw the style | W1, W2, W31, §3, §8.1 (`WatchLook`) |
| S2 Match App or a fixed style | W3 |
| S3 Native | §3.1 Native column, W7 |
| S4 Ledger | §3.1 Ledger column, §3.2, W7 |
| S5 Tint | §3.1 Tint column, W6 (`widgetFill`) |
| S6 Soft | §3.1 Soft column, W6 (`pastel`), W7 |
| S7 Compact, 12 in large | §3.3 (large [12]), §5.1 |
| S8 dark mode | W4 (dark mode), §3.4 |
| S9 Lock Screen | W4 (accessory), §3.3, §5.6 |
| S10 StandBy | W4 (`fills`), §3.4 |
| S11 tinted and clear Home Screen | W4, §3.4 |
| S12 Android app style or Material You | W3, W8 |
| S13 unticked first | §4.4 `ListWidgetModel.rows`, §5.1 |
| S14 the "5 left" ring | §3.3, §4.4, §5.1 |
| S15 adder and assignee chips | §4.2 (`addedBy`, `assignee`), §4.4 `chips`, §5.1 |
| S16 the pending clock | W12, §3.1, §5.1 |
| S17 "+" to Quick Add | W20, W21 (`add`), §5.1 |
| S18 interactive ticking | W16, §5.1 |
| S19 Today: due or assigned | §4.4 `TodayModel`, §5.2 |
| S20 Today: the next trip stop | §4.4 (`next`), §5.2 |
| S21 Today: shopping lists | §4.4 (`shopping`), §5.2 |
| S22 Today: relevance | §4.4 `WidgetRelevance.today`, §5.2 |
| S23 Group | §4.3 `WidgetGroupSnapshot`, §4.4, §5.3 |
| S24 Chores, parents | §4.4 `ChoresModel`, §5.4, W17, W18 |
| S25 Chores, children | §4.4, §5.4, W12 |
| S26 Smart Inbox | W26, §4.3, §5.5 |
| S27 Lock Screen circular | §3.3, §5.6 |
| S28 Lock Screen rectangular | §3.3, §5.6, W24 |
| S29 Lock Screen inline | §3.3, §5.6 |
| S30 Control: Add to List | W22, §5.7 |
| S31 Control: Start Shopping | W22, §5.7 |
| S32 Control: Scan Receipt | W22, §5.7 |
| S33 Android Quick Settings tiles | W23, §5.7 |
| S34 Hide on Lock Screen | W25, §3.4 |
| S35 list-only members see no group name | W13, §5.3 |
| S36 Shopping compact | §6.1, §3.3 (Dynamic Island) |
| S37 Shopping expanded | §6.1 |
| S38 Shopping minimal | §6.1 |
| S39 Trip day | §6.2, §4.5, W21 (`directions`) |
| S40 Event countdown restyled | §6.3 |
| S41 Live Activities follow the style | W31, §3.3 |
| S42 counts-only remote updates | W27, §7.2, §10.3 |
| S43 push tokens and push-to-update | W27, W29, §6.5, §7.1 |
| S44 which function sends | W28, §7.2 |
| S45 token storage | W29, §7.1 |
| S46 deletion with the device or account | W29, §7.1 (deletion table) |
| S47 complication: list ring | §8.3 |
| S48 complication: next 3 items | §8.3 |
| S49 complication: next trip stop | §8.3 |
| S50 complication: corner count | §8.3 |
| S51 Smart Stack card with relevance | §8.3, §6.4 |
| S52 double-tap | W35, §8.1 |
| S53 dictate to add | §8.1 `WatchAddItemView`, W32 (`add`) |
| S54 Shopping mode with haptics | §8.4 |
| S55 parents approve or reject | §8.5, W33 |
| S56 a child's chores on a Family Setup Watch | §8.5, W36, W37, §8.6, §13 |
| S57 offline tick queue | W32 (outbox) |
| S58 Watch style-matched | §3.3 (Watch), §8.1 |
| S59 Wear tiles and complications | W39, W40, §9 |
| S60 watchOS icon stays Native, SDK confirmed | W38, §8.7, P3-W7 |
| S61 Wear icon follows the style | W41, §9.4, §11.2 `WatchLauncherIconTest`, P3-O4 |
| S62 shared style module per platform | W1, W8 |
| S63 what the app writes per kind | §4.1, §4.2, §4.3, §4.7 |
| S64 refresh triggers, timelines, budget | W14, §4.6 |
| S65 what Today, Group and Chores need | §4.4 |
| S66 extension auth session | W17 |
| S67 approval failure UX | W18, W19 |
| S68 List Rules | W10, W11, §3.1 (refused) |
| S69 pending ticks | W12 |
| S70 group privacy | W13 |
| S71 server migration | §7.1, §7.6 |
| S72 function change | §7.2, §7.3 |
| S73 contract text | §10 |
| S74 counts-only payloads | W27, §7.2, §7.3 |
| S75 Watch sync and offline queue | W32 |
| S76 complications through WidgetKit | W34, §8.3 |
| S77 `handGestureShortcut` | W35 |
| S78 approval from the watch or through the phone | W33 |
| S79 Wear parity | W39–W42, §9 |
| S80 Android goldens | W44, §11.4 |
| S81 Glance rendering tests | §11.2 |
| S82 iOS previews and gallery compile | W43, §11.1 |
| S83 iOS snapshot tests without a simulator | W43, §11.1 (none can run; stated) |
| S84 iOS unit tests | §11.1, §11.3 |
| S85 decisions with reasons | §2 |
| S86 per-phase work breakdown | §12 |
| S87 contract changes | §10 |
| S88 server migration plan | §7 |
| S89 test plan | §11 |
| S90 per-style visual spec | §3 |
| S91 SCOPE.md and this table | `SCOPE.md`, §14 |
| S92 open questions | §13 |

---

## Build notes (WI-1)

Where the real code differed from this design, or the design left a choice. Phase 1, iOS (P1-I1 to P1-I3).

- **`LookupCache` and the isolation markers.** The app builds with `SWIFT_DEFAULT_ACTOR_ISOLATION = MainActor`. `AppStyle`, `RGB` and the new `WidgetColorMaths` are marked `nonisolated` so the pure core is callable from any thread and from the extension; their code is otherwise moved verbatim. `LookupCache` moved to `UtilitiesStyleTokens.swift` as written.
- **`Theme.current` stays in `UtilitiesStyle.swift`** (as `extension Theme`), because it reads `StyleStore`. The `Theme` struct and everything else in W1's "moves" list is in the tokens file. `AppFonts` (it reads `Bundle.main`) also stays.
- **Mirror writes.** `StyleStore.mirrorToWidgets()` writes `clearlist.widgetStyle` and calls `WidgetCenter.shared.reloadAllTimelines()` only when the value changed, from `didSet` and from `ClearlistApp.init`. W2 also lists redrawing running Live Activities and a Watch application context; those belong to P3-I1/P3-W1 and are not done here. `writeWidgetStyle` takes the raw string, returns whether it changed, and is unscoped (not in `removeAccountData`).
- **`WidgetStyleChoice` and `TypefaceKind`.** The pure resolver takes a Foundation-only `WidgetStyleChoice` (same raw values as the `WidgetStyleOption` AppEnum, which lives in `WidgetLook.swift`), so `UtilitiesWidgetModels.swift` and its unit tests need no AppIntents. `Context` is `(isFullColor, showsContainerBackground, isAccessory)`. `typeface` is `.system` for accessory families, else `.bundled`.
- **`WidgetStyled`.** Each widget's entry view wraps itself in `WidgetStyled`, which builds the `WidgetLook` from the environment (`widgetRenderingMode`, `showsWidgetContainerBackground`, `widgetFamily`) and applies `containerBackground`. The widgets' `.containerBackground(.fill.tertiary)` calls were removed from `ClearlistWidget` and `TripNowNextWidget`. When fills are off, the container is the system `.fill.tertiary`, so the system draws its own tinted background.
- **Fonts.** The 19 faces are added to the extension through its membership list in the synchronized-folder exception set (`Fonts/<name>.ttf`), and `UIAppFonts` lists them by file name. The two IBM Plex Light faces stay app-only (W5 lists 19; `Theme.adjusted` never asks for light in a widget).
- **Phase 1 keeps today's content.** Both widgets show what they showed before (small: "checked of total"; medium and large: unticked rows, "N of M" in the header). Only the look changed. The ring "5 left" caption, chips, the pending glyph's leading position on large rows and the "+" are phase 2 (P2-I5). The components for them (`WidgetPlus`, `WidgetApproveGlyph`, `WidgetChip`, `WidgetNoticeLine`) exist and are used from phase 2. Rows that cannot be changed (`allowsChanges == false`) draw the refused bullet.
- **Compact row counts.** Medium shows 5 rows (4 with an event countdown), large 12 (11 with one), as §3.3 gives.
- **`hideOnLockScreen`** is an intent parameter on `SelectListIntent` and `WidgetLookConfigurationIntent` and is stored only; the `privacySensitive` behaviour is P2 (W25).
- **Now and Next** keeps its kind (`TripNowNextWidget`) and moves to `AppIntentConfiguration` with `WidgetLookConfigurationIntent` (the design's `WidgetLookIntent`). The accessory rectangular family keeps system styles.
- **Previews.** 15 timeline previews for the List widget (5 styles × small, medium, large) and 11 for Now and Next. Dark mode and tinted rendering use Xcode's preview controls; the `widgetRenderingMode` environment can't be set from a `#Preview`.
- **New copy, all OWNER REVIEW:** the option names ("Match App", "Native", "Ledger", "Tint", "Soft", "Compact"), the parameter titles "Style" and "Hide on Lock Screen", and the intent description "Choose how the widget looks." None of it is a privacy promise.

## Build notes (WA-1)

What Android Phase 1 (P1-A1, P1-A2) did where the real code differed from the design. Read this before P2-A3, which draws on the same files.

- **§3.5 table.** Four values were off by one in the last hex digit of `pastel` dark: Blue `#4DA2FF`, Amber `#FFDB4D`, Orange `#FFB54D`. The formula (W6: 30% toward white, then round half away from zero; 255 × 0.3 is exactly 76.5) wins, as the table's own rule says. The table is fixed. iOS's `WidgetStyleTokensTests` must pin the same values: Swift's `rounded()` gives the same bytes.
- **`widgetFill` and `pastel` are style-free** and live on `ListColors` as two more fields (`ListColors.of(...).widgetFill`) and as the functions `ListColors.widgetFill(hex, dark)` and `pastel(hex, dark)`. The `readable` step is `Contrast.readable(Rgb, Rgb, minimum)`, a port of `AccentContrast.readable` that rounds each 2% step to bytes, as iOS's `hex` does.
- **Shared package.** `WidgetLook.kt` holds `WidgetStyleChoice`, `WidgetStyleResolver`, `WidgetPalette`, `WidgetMetrics` and the state keys `clearlist.widget.style` and `clearlist.widget.hideLocked` (`WidgetStateKeys`). Palette roles are Glance `ColorProvider`s, so Material You can use `GlanceTheme.colors`; pieces drawn as bitmaps (ring, checkbox, dot) resolve them with `getColor(context)`. Image tints can't be translucent (SRC_ATOP darkens), so those use `flatten` over the container.
- **Material You** needs `androidx.glance:glance-material3` (added to the version catalog, same version as Glance). The resolver turns Material You into Native below API 31 but the chooser still offers it, as W3 lists it; below 31 it draws Native. Goldens run at the Robolectric default SDK (the project's target), not a pinned API 34.
- **WidgetColors.kt is deleted.** Native's container keeps `#EFEFF0` / `#1C1C1F`. The helpers that survived (`faded`, the flat blend, the budget ring's orange and red) moved to `WidgetLook.kt`.
- **Native changed on purpose.** §3.1 specifies roles the old widget didn't have or draws with other tokens, so every Native golden moved: the list-colour dot before the name, the ring and checkbox in `ListColors.base` (the list's colour darkened 22% in light mode, lightened 15% in dark) in place of the raw hex, `textSecondary` for secondary text, and the header rule from the `separator` token.
- **Content is unchanged.** P1 restyles; "N left", the mini ring and the chips come with P2-A3. The medium header keeps "2 of 8" and the large rows keep their ticking. The medium widget's accent line is drawn on Native and Material You only (§3.3).
- **Row counts.** Compact shows 5 medium and 12 large rows. `WidgetContent.medium` and `large` take a `rowLimit` (default 4 and 8). Glance draws at most ten children in a column, so rows go in columns of four (`RowsColumn`).
- **Checkbox and ring strokes** are drawn as bitmaps so §3.1's widths (1, 1.5 and 2 pt; Ledger's square) can be exact; the old `circle` symbol had one weight. Ledger's butt caps and Soft's pastel are in the ring bitmap.
- **Glance weights.** Glance has Normal, Medium and Bold only, so "semibold" stays Bold and "medium" Medium as before; counts use `FontFamily.Monospace` in Ledger and Compact.
- **Now and Next.** The big line is Ledger's ink or Tint's white; Native and Material You keep iOS's `readable(hex, on: black or white)`; Soft and Compact take readable against their own container. The widget gained a configuration activity (it had none) so the Style row can be offered: `trip_now_next_widget_info.xml` names `SelectListActivity`, `reconfigurable|configuration_optional`, and the activity shows the Style row alone when its widget is Now and Next. It closes on a pick, as that is the whole choice.
- **The Hide switch** is stored (`clearlist.widget.hideLocked`) and shown only when the host category is the keyguard, which no Android widget declares yet (P2-A3 adds the category and draws the redaction). Its Roborazzi golden exists (`select-list-keyguard-*`).
- **Copy (OWNER REVIEW).** New strings in `widget/res/values/strings.xml`: "Style", "Choose how the widget looks.", "Match App uses the style chosen in ClearList's settings.", the seven choice names and "Hide on Lock Screen". The footer states what Match App does and promises nothing else. Not yet translated, like the strings beside them.
- **Goldens.** Native keeps every original state under its original name; the other looks (Ledger, Tint, Soft, Compact, Material You) are `<state>-<style>-<mode>.png` for the List widget in `widget`, `widget-countdown`, `widget-budget`, `widget-pending` and `widget-empty`, plus `widget-twelve-compact-*`; for Now and Next in `leave-in`, `starts-in` and `empty`. The chooser has `select-list-style-<choice>-<mode>` for each of the seven choices and `select-list-keyguard-<mode>`. The rest of §11.4's states belong to Phase 2 with their content. Classes: `WidgetScreenshotTest` and `TripNowNextWidgetScreenshotTest` (Native, unchanged apart from `awaitDrawn`), `WidgetLooksScreenshotTest`, `WidgetTwelveScreenshotTest`, `NowNextLooksScreenshotTest`, `SelectListStyleScreenshotTest`.
- **Existing goldens that changed (all 34, each by the design's roles).** The 22 in `widget/` (`widget`, `-preview`, `-budget`, `-over`, `-countdown`, `-timer`, `-time`, `-viewonly`, `-done`, `-pending`, `-empty`, each light and dark): the dot, `ListColors.base` ring and checkboxes, `textSecondary`, the header rule, Native's medium accent line. The 8 in `now-next/`: secondary text and the empty state's colours. The 4 in `select-list/` (light, dark, group light, group dark): the Style section under the list.
- **Capture timing.** Under load a Roborazzi view capture could come before the paused looper had drawn a frame and record a blank page, on some runs and not others. The screenshot tests now wait for one draw (`awaitDrawn`) before they capture.

## Build notes (WI-2a)

What iOS Phase 2, part A (P2-I1 to P2-I5) did where the real code differed from the design or left a choice.

- **P2-I1.** `ListRules`, `ItemActor`, `ItemFacts`, `TickOutcome` and `ItemRules` are in `ModelsItemRules.swift` (extension and Watch members). The SwiftData halves (`ClearList.rules`, `ListItem.ruleFacts`) stay in `ModelsGroups.swift`. `ItemRules.widgetTick` (new) is the one place that turns the rules into a `tick` string; the vectors run it. `ContentView.visibleGroups` is the W13 filter (live, not archived, `isVisible(in:)`); `groupID` is written only with a resolved `groupName`. `addedBy` is written only when the adder's account id is known and isn't the person's (an unknown author stays unnamed). Reloads go through `WidgetReloads` and the `WidgetKinds` constants (`WidgetKinds.today`, `group`, `chores` and `inbox` name widgets that do not exist yet; reloading an unknown kind does nothing). `writeNowNext` now reloads Now and Next and Today.
- **W16 reading.** The design text says the toggle intent returns for "`pending` on an unticked item". That would block the very tap that asks for approval (§5.1 offers it), so the guard is: `allowed`, or `pending` on an item that is not already waiting. `ToggleItemIntent.tapIsOffered` holds it. A nil `tick` (a snapshot from before v2) offers nothing.
- **P2-I2.** `scripts/` is `ios/scripts/` (where `check.sh` lives). `WidgetVectorRunner.swift` is shared by `WidgetModelsTests` and `check-widgets.sh`, so both run the same code. `ChoresModel` exposes a `pane` (`approvals`, `mine`, `nothingToApprove`, `noChores`). A forced "To Approve" with nothing waiting is `nothingToApprove`; a forced "My Chores" with no chores is `noChores`. The Today model's `shopping` is a list of lists. Vector groups beyond the design's: `leftText` and `chips` are their own arrays, and `listModel` holds rows and `left`. `todayReloadAt` is the §4.6 policy date. Android's P2-A1 must read the same file; its `about` field says how.
- **P2-I3.** `ExtensionItemMutation.apply` takes optional `actor`, `me` and `name` (tests inject them). On a shared list a tick that is held needs the account id; without one it changes nothing.
- **P2-I4.** `DeepLinkRoute`, `ListOpenAction` and `DirectionsTarget` are in `UtilitiesDeepLinkRoute.swift` (app and extension). The request key `clearlist.openListAction` is attached to the list HomeView opens (`clearlist.listActionHandOff`), so a stale request can't act on another list; HomeView clears it with the 30 s expiry. `shop` opens Shopping Mode only on a grocery list with items left; `review` only for an admin of a shared list. `directions` walks (the link carries no mode).
- **P2-I5.** The views take `family` and `look` through `ListWidgetContent`. Medium and large rows now include ticked rows after the unticked ones (`ListWidgetModel.rows`). The rectangular family lists only unticked items. The inline family is one `Text`, so Hide on Lock Screen redacts the whole line there, count included. The small empty state puts "Add items in ClearList" inside the ring. The widget's gallery name is now "List". Previews: every style × family, and done, empty, not synced, view-only, budget and hidden states. Nothing was checked on a device or in the Xcode canvas: the previews compile, the images are for a person.
- **New copy, all OWNER REVIEW:** "5 left", "Done", "All done", "Add items in ClearList", "List", "Your list at a glance, with ticking.", "Add Item" (the "+" label). None of it is a promise.

## Build notes (WA-2a)

What Android Phase 2, part A (P2-A8, P2-A1, P2-A2, P2-A3) did where the real code differed from the design or left a choice.

- **Where the tests live.** `WidgetVectorsTest` is in `:widget`, not `:core:features-logic`: the `tokens` group needs `ListColors` (an Android library the JVM module can't see) and `look` needs the style resolver. It reads `ClearlistTests/WidgetVectors.json` through `IosSources` (the file is a `iosSourceInputs` of the module) and runs all 117 cases in 13 groups, asserting the count per group so a dropped vector fails. `look` is the one group with a recorded difference: Android has no tinted or clear rendering, StandBy or accessory families (§3.6), so a case in one of those contexts checks the style only; in full colour with a container it also checks `fills`. `CompanionToggleRulesTest` is in `:core:features-logic` (pure, a port of `CompanionRulesTests` name for name); its Room half (`CompanionToggleRulesRoomTest`) and `WidgetLinksRoomTest` are in `:core:database`, and the v2 snapshot cases (`WidgetListsV2Test`'s three) are in `WidgetToggleTest` in `:widget`: `:core:data` can't see Room, and these are the modules whose test harness already holds the real store, engine and `WidgetLists`.
- **P2-A1.** `WidgetModels.kt` holds the derivations in `:core:features-logic` with iOS's names (`ListWidgetModel`, `TodayModel`, `GroupWidgetModel`, `ChoresModel`, `InboxWidgetModel`, `WidgetTimelines`, `WidgetRelevance`, `LiveActivityRows`), plus `NowNextEntry` and `NowNextEntries` (iOS's `NowNextPhase.current` and `boundaries` on dates). A chip's first word is cut to 10 code points where iOS counts Characters. `ItemRules.widgetTick` is the one place that turns the rules into a `tick` string; `ItemRules.mine` now compares ids ignoring case (the vector "user ids compare in lower case"). `WidgetSnapshots.of` takes `actor` and `me`; without an actor it uses the person's share role (`listActor`, iOS `itemActor(isAdmin: false, userID:)`), and `WidgetLists` takes the actor from `SharedListSyncEngine.itemActor`, re-reading when the members state changes. Group names and ids reach a list only from a group root the account can read, live and not archived (`WidgetSnapshots.visibleGroups`). `WidgetLists.groups` is built; `WidgetLists.inbox` takes its source as a constructor flow and is off ("Smart Inbox is off") until the inbox repository feeds it, which is P2-A7's wiring. `notices` is P2-A6's DataStore and isn't started. The snapshot's sample (`WidgetListSnapshot.SAMPLE`) now offers everything, as iOS's `sampleData` does.
- **P2-A2.** `CompanionToggle.apply` takes the person's `ItemActor`. On a shared list a refused tick (or an untick `canUntick` refuses) returns null, so the caller acknowledges and nothing changes; a second tap on an item already waiting changes nothing; a tick that needs approval and an allowed one both tick the item locally. Android has no `askTick`: its in-app tick ticks the row and `pushItem` marks it `optimisticPending` until the server's reply settles it, so a held companion tick is sent through `pushItem` too (an allowed one still goes through `itemEdited`, after the pause, with nothing in the feed). Bug 1.54 is fixed on both platforms (`docs/IOS_RECOMMENDED_CHANGES.md`; `android/STATUS.md`).
- **P2-A8.** `DeepLink.Widget` parses the seven W21 routes; a host without its UUID parameter is no route and ids come back lowercase. `AppLinkRouter` writes `clearlist.openListAction` (`<list>|<add, shop or review>`) before `clearlist.openListID`, bound to the list from the start, so a request can't act on another list (iOS hands it off when HomeView opens the list; the outcome is the same); `HomeViewModel` drops an unopened request after 30 s with the open request. The list's screen acts once after 500 ms: `add` focuses the add bar, or shows "Only admins can add items to this list." when the rules no longer let the person add; `shop` opens Start Shopping on a grocery list with items left; `review` opens the Ticks to Approve sheet for an admin of a shared list (`ListOpenAction.outcome`, pure). `scan`, `inbox` and `group` are one-shot settings the shell consumes (`clearlist.openReceiptScanner`, `clearlist.openInbox`, `clearlist.openGroupID`); the inbox opens only when the inbox is on, and a group only when the account can read it (`WidgetLinks.isVisibleGroup`). `directions` opens Google Maps' walking navigation (`google.navigation:q=…&mode=w`, then the web page) for a plan with a place, else the trip's day through `clearlist.openTripDay`. The two tiles are `AddItemTileService` and `StartShoppingTileService` with `QuickSettingsTiles` as their pure model; the Add Item tile's list is the primary writable list where `canAdd` isn't false, and the Start Shopping tile's the app's grocery list. The tap goes through `startActivityAndCollapse` (a `PendingIntent` from API 34), after `unlockAndRun` when locked; a locked device shows no subtitle. `clearlist.openListAction` and the three new flags are cleared on an account change where they are an account's (`forgetOpenRequests`).
- **P2-A3.** Rows are `ListWidgetModel.rows`: unticked first, pending included, then ticked ones, struck through. The header (medium and large) is the mini ring (18 and 22, stroke 2.5 and 3, Ledger 1), "5 left" or "Done" and "+"; small shows the count left over "left", a check and "Done" when done, or "Add items in ClearList" in the ring for an empty list. Chips: large rows show the assignee then the adder (Compact only the assignee), medium rows the assignee. A large row is a button only where `tick` says a tap does something (`WidgetRow.tapIsOffered`, W16); a waiting row shows a clock and a refused one a 4 dp bullet, neither with a tap target. The "+" is 26 and 28 dp, drawn per style, 44 dp wide to touch but only as tall as its header (a RemoteViews child can't reach past its parent), so the header is 26 and 28 dp tall where iOS's is 22 and 26. Glance draws at most ten children in a row, so every gap in a header or row is padding, not a spacer. The provider declares `home_screen|keyguard`; Hide on Lock Screen applies only when `OPTION_APPWIDGET_HOST_CATEGORY` is the keyguard (`ClearlistWidget.isKeyguardHost`), and then the emoji, names, chips and spoken summaries are "•••" or "Hidden on the lock screen" at all times; counts, rings and glyphs stay. The gallery name is "List". Not done: the iOS accessory families have no Android equivalent (§3.6); the periodic refresh (W14, 15 to 60 minutes) and `WidgetUpdates` following the groups and inbox flows are P2-A4's with Today.
- **Goldens.** New, 80 (`widget/src/test/screenshots/widget/`, `WidgetStatesScreenshotTest`): `widget-chips`, `-noadd`, `-emptylist`, `-tickedtail` and `-hidden` in all six looks (Native without a style in the name), and `-done` and `-viewonly` in the five other looks, light and dark. Each image is the three sizes, as before, so one state covers the matrix's small, medium and large rows. Changed, 62, each because the widget really changed (the "N left" header with its ring and "+", the count left in the small ring, ticked rows after the unticked, refused bullets and no fade on view-only rows, chips where a row has someone to name): every `widget` golden with a list in Native (`widget`, `-preview`, `-budget`, `-over`, `-countdown`, `-timer`, `-time`, `-viewonly`, `-done`, `-pending`) and in the other five looks (`widget`, `-budget`, `-countdown`, `-pending`, `-twelve-compact`), light and dark. Unchanged: the twelve `widget-empty` goldens (no list yet) and every other module's.
- **New copy, all OWNER REVIEW:** "left", "Done", "Add items in ClearList", "Add Item" (the "+" label and the Quick Settings tile), "Start Shopping", "Open ClearList" (the unavailable tiles' subtitle), "Hidden on the lock screen" (what a screen reader hears with names hidden), and the gallery name "List" with "Your list at a glance, with ticking.". None of it is a promise.

## Build notes (WA-2b)

What Android Phase 2, part B (P2-A4 to P2-A7) did where the real code differed from the design or left a choice. iOS's twins (WI-2b, branch `local/widgets-p2b-ios`) were not merged into `claude/widgets` when this was built, so the copy and the layouts were matched to that branch's files; they have merged since and WR-1 re-checked the copy against `ios/ClearlistWidget/` (each string now cites its line).

- **Shared pieces.** `WidgetSections.kt` holds what the four widgets share, drawn from the look's palette so all six looks follow: the section label (Ledger in capitals), the empty line, the one-line notice (the style's warning colour, white with a triangle on Tint), a list's row with marker, mini ring and "5 left", the Approve glyph (the "+" button's shapes: filled for Native, Material You, Tint, Soft and Compact, Ledger's rule square), the pill button ("Review", "Approve All"), and `ListedItemRow` (a Due, Yours or chore item whose glyph ticks through `ToggleItemAction` where its `tick` allows, a clock while it waits, a bullet where refused). `RowGlyph` is the List widget's row glyph moved out of `LargeRow`, unchanged.
- **P2-A4 Today.** The model is `TodayModel.make`; the feed is `NowNextEntries.of`, which makes iOS's `NowNextEntry` from the Now and Next feed's plans (the 8 plans inside 36 hours the widget already holds) and `NowNextEntries.phase` gives the words ("Leave in" or "Starts in" with a ticking Chronometer, "Time to leave", "Starting now"). The medium widget's left column is the Next row then up to three Due and Yours rows without ticks; large ticks, with Due 5 [8] and Yours 3 [5]. Tint is the next plan's colour, else the first row's list. **Not done, recorded:** `WidgetRelevance.today` has no Android counterpart (Glance has no relevance score), so the model function stays for the vectors and the widget does not use it; the Lock Screen `accessoryRectangular` has none (§3.6). The provider declares `home_screen|keyguard` and Hide on Lock Screen redacts the plan, item, list and trip names, never the counts.
- **Configuration.** `SelectListActivity` is every widget's configuration, by `ConfigKind` from the provider's class: List a list, Group a group (from `WidgetLists.groups`, so only groups the account can read), Chores its "Show" row (Automatic, To Approve, My Chores), and Now and Next, Today and the Smart Inbox the Style row alone. `TodayConfigActivity` is a subclass for Today and the inbox. A style alone completes the configuration of the style-only widgets; Chores, Today and the inbox are placed with their defaults on Android 11 and earlier even if the person leaves, as they have one.
- **P2-A5 Group.** Small is a ring of the group's total progress with the count left and the group's marker, emoji and name; medium 4 [5] and large 8 [12] list rows with a 14 dp ring. A row opens `clearlist://list?id=`, the rest `clearlist://group?id=`. With no group: "Make a group in ClearList to see it here"; a group with no readable list says so. Privacy is `WidgetSnapshots.visibleGroups`'s (W13), already in P2-A1: the widget reads `WidgetLists.groups` and never a list's `groupName`.
- **P2-A6 Chores and approvals.** `CompanionReviews` (`:core:data`) is iOS's `CompanionReview` with the same order (check the lists, show the approval, send, then queue or revert) and the same failure classes. Where iOS rewrites its snapshot file, Android's widgets read Room, so the optimistic approval is `CompanionReviews.approved`, a set of item ids (in flight, and queued) that `WidgetLists` lays over what Room holds (`WidgetApprovals.show`: ticked, no longer waiting, `tick` allowed); it ends when the server answers and `SharedListSyncEngine.reviewTicks` has pulled the list, or when a refusal puts the item back. The queue is under `clearlist.sharedSync.<scope>.reviewQueue`, so deleting the account sweeps it; it is restored at launch. It drains at launch, whenever the lists change (a sync on foreground and reconnect does that) and from `ReviewDrainWorker`, which waits for the network after a failure. The notices (`WidgetNotice`, one hour, one per kind and account) are `WidgetNotices`, the widget module's DataStore `widget_notices`; a redraw is planned for when one runs out. **Approve All matches iOS (WR-1):** it shows only when every waiting tick is on one list and there are two or more (up to 50 items in the one review); with ticks on several lists each row has its own Approve (`showsApproveAll`). **Differences from iOS:** the wire test is `CompanionReviewsTest` against a fake `ReviewBackend`, not `TestServer`, because the call goes through `SharedListSyncEngine`, which is what the app's own Ticks to Approve sheet uses. The widget holds no session and no credential: `ApproveTicksAction` is a Glance action callback, which runs in the app's process, and it reaches `CompanionReviews` through the app's graph.
- **P2-A7 Smart Inbox.** `InboxWidgetFeed` is the one place that turns the inbox store into `WidgetInboxSnapshot`: the toolbar badge's count and whether the toolbar icon shows (smart filing on, or the inbox holds anything). `WidgetLists.inbox` is fed from it in `WidgetModule`, so the widget is no longer "off" by construction. Small only (a resize still draws the small content); no sender, subject, merchant or item reaches it.
- **Updates (W14).** The periodic refresh is 60 minutes (it was 15) and stays while any of our widgets is placed (`WidgetUpdates.anyPlaced`, `cancelIfNonePlaced`); `follow` redraws List, Today, Group and Chores when the lists change, Group on the groups, the inbox on its count, Chores on its notices, Today on the Now and Next feed, and every kind on a style change. One-off redraw: the earliest of the List widgets' countdowns and, with a Today widget placed, `WidgetTimelines.todayReloadAt` (the next midnight, the last boundary, an hour on). The widget picker's previews are published for all five receivers.
- **Goldens.** New, 192 under `widget/src/test/screenshots/<widget>/<widget>-<state>-<style>-<mode>.png`, `style` one of `native`, `ledger`, `tint`, `soft`, `compact`, `materialyou`, each in light and dark: `today` (`full`, `due-only`, `shopping-only`, `empty`; the three sizes in one image), `group` (`filled`, `one-list`, `empty`), `chores` (`approvals`, `approvals-notice`, `mine-with-waiting`, `all-done`, `nothing-to-approve`) and `inbox` (`n-items`, `one-item`, `none`, `off`; small only). Existing goldens that changed: none.
- **New copy, all OWNER REVIEW:** every string the four widgets add, from iOS's branch where it has them ("Today", "Next", "Due", "Yours", "Shopping", "Nothing due today", "3 due · 2 yours", "Next: {plan} {time}", "Group", "Make a group in ClearList to see it here", "No lists in this group yet", "To Approve", "My Chores", "Approve", "Approve All", "Review", "by {name}", "Nothing to approve", "No chores", "{n} ticks to approve", "{n} chores left", "All chores done", "Smart Inbox", "How many items need you.", the three failure lines) and Android's own ("Select Group" and its description, "Show" with its three options, the screen readers' "Approve {item}", "{n} of {m} done", "{n} waiting for approval", "this list"). Their `strings.xml` comments name the iOS file; Each cites its iOS line (iOS's widgets are in this tree since the merge); the few Android builds from parts (the screen readers' "Approve {item}", the Today widget's one-line "Next: {plan} {time}") are listed as Android's own in `StringResourcesTest`. None of it is a promise.
## Build notes (WI-2b)

What iOS Phase 2, part B (P2-I6 to P2-I11) did where the real code differed from the design or left a choice.

- **Kinds.** The widget kinds are `WidgetKinds.today`, `chores`, `group` and `inbox` (`TodayWidget`, `ChoresWidget`, `GroupWidget`, `InboxWidget`), as P2-I1 set them, not the `Clearlist…Widget` names §5 gives. The views are `TodayWidgetContent`, `GroupWidgetContent`, `ChoresWidgetContent` and `InboxWidgetContent`: each takes `family` and `look`, like `ListWidgetContent`, and the gallery draws through them. The shared parts (section label, empty line, a list's link row, the Now and Next words) are in `WidgetSections.swift`. Today and Inbox take `WidgetLookConfigurationIntent` (the design's `WidgetLookIntent`).
- **P2-I6 (Today).** The Tint wash is the next stop's colour, else the first row's list, else the app's indigo (§5.2 names none). Due and Yours rows in medium are links only; in large the glyph is a `ToggleItemIntent` button when `tapIsOffered` and the list `allowsChanges`, and the text is a link to the item's list. Entries carry `WidgetRelevance.today` as a `TimelineEntryRelevance`; the reload date is `WidgetTimelines.todayReloadAt`.
- **P2-I7 (Chores and approvals).**
  - `CompanionReview` (app only, `ServicesCompanionReview.swift`) follows W18 step for step. Its server is a `ReviewBackend` protocol (`SupabaseReviewBackend` in the app, a fake in `CompanionReviewTests`). After a success it calls `SharedListSyncEngine.refreshItemsAfterCompanionReview` (new), which pulls the list, tells the people who ticked (`notifyList(kind: "reviewed")`) and refreshes the activity, so the app's own store agrees before the snapshot is written again.
  - **The optimistic result survives a refresh.** `syncListsToAppGroup` would write the pending state back from SwiftData, undoing a queued approval. It now passes the snapshots through `CompanionReviewSupport.overlay(_:queue:)`, which shows every queued review. A refused or successful drain removes the entry and the next refresh shows the truth. (The design says only "keeps the optimistic state".)
  - **Failure sorting** is `CompanionReviewFailure.classify`: a `URLError` or a 10 s `Timeout` is `network`; `notAuthenticated`, a 401 or `userAuthenticationRequired` is `signedOut`; 400, 403 and a 42501 refusal (`notAdmin`, `forbidden`, `ownerOnly`) are `refused`; 408, 429 and 5xx are `network` (queued, not lost); anything else is `other` (reverted, "Couldn't approve…"). In `drain`, `other` drops the item with that notice, because waiting won't change it.
  - **Drain triggers.** `.companionInboxChanged` (the app's handler), a foreground, `isAuthenticated` turning true, and the realtime client's `onReconnected`. A static flag keeps two drains from running at once. A drain posts `.companionInboxChanged` only when it processed something.
  - **The extension fallback** is `CompanionReviewSupport.queueFromExtension`: the snapshot must show `isAdmin`, then it queues, shows the approval and calls `CompanionInbox.didEnqueue`. The intent chooses it with `self as Any as? any CompanionReviewing`, as `ToggleItemIntent` does.
  - **"Approve All" names one list.** An `AppIntent` button runs one intent, and `ApproveTicksIntent` names one list, so "Approve All" shows in the large widget only when every waiting tick is on the same list (and there are 2 or more); with ticks on several lists each row has its own Approve. The design's "one intent per list" has no widget form. Up to 50 items go in one intent.
  - **Child view.** The ring is two segments (ticked, then waiting at 40 % opacity). Rows are tick buttons when `tapIsOffered`, the clock while waiting. Approvals show "by {first word of pendingBy}" and the list's name, both `privacySensitive` with Hide on Lock Screen.
  - **Notices** are read when the timeline is built; the timeline has a second entry at the notice's expiry, so it goes without the app.
- **P2-I8 (Group).** `GroupEntity` and `GroupEntityQuery` read only `readWidgetGroups()`; the default is the first group. The small widget draws a ring of the group's total progress (ticked over all items). A row's mini ring is its own progress. The header and the widget open `clearlist://group?id=`, a row opens its list.
- **P2-I9 (Smart Inbox).** `InboxStore.publishWidgetSnapshot()` runs from `rebuild()` and when "Smart filing" changes; `enabled` is `InboxSheetModel.showsToolbarButton` (the Home button's own rule), `count` is `unresolvedCount`. Only the count and the flag are written. The type is `InboxWidgetEntry` (`InboxEntry` is the App Group inbox's generic type).
- **P2-I10 (Controls).** `ControlWidget`s with `AppIntentControlConfiguration` (Add to List, Start Shopping) and `StaticControlConfiguration` (Scan Receipt). The intents take `listID: String` (`OpenAddItemIntent`, `OpenShoppingIntent`), not the entity, and an empty id just opens the app. `ControlRoute` writes the W22 keys through `ListOpenAction.request` first, then `clearlist.openListID`. The list pickers are their own entities (`AddableListEntity`: lists where `canAdd` and the list allows changes, default the primary writable list; `GroceryListEntity`, default the primary grocery list), so Add to List never offers a list the person can't add to. A Control's label never names the list: it can show on the Lock Screen. Controls are not drawn in the gallery.
- **P2-I11 (Gallery).** `-ClearlistGallery widgets` (`UtilitiesWidgetGallery.swift`, Debug only; opened from `HomeView`'s gallery task) draws List, Today, Group, Chores (both panes) and Smart Inbox in every family they have, at §11.1's sizes, in the style `-ClearlistStyle` sets, over sample values. To draw them the app target now includes the widget view files: a new "ClearlistWidget folder in Clearlist target" exception set in `project.pbxproj` lists `ClearlistWidget.swift`, `ClearlistWidgetViews.swift`, `WidgetComponents.swift`, `WidgetLook.swift`, `SelectListIntent.swift`, `SelectGroupIntent.swift`, and the Today, Group, Chores, Inbox, Now and Next and `WidgetSections` files. `WidgetGalleryUITests` launches each style in light and dark, brings each widget's section into view and attaches a screenshot of it; it is in `check.sh`'s list. The gallery's tiles draw the container themselves (`look.container`), because `containerBackground(for: .widget)` does nothing outside a widget.
- **Not checked on a device.** None of the widgets, Controls or approvals was run on a device or in the Xcode canvas; the previews compile, and the images from the gallery are for a person.
- **New copy, all OWNER REVIEW:** Today: "Today", "Next", "Due", "Yours", "Shopping", "Nothing due today", "3 due · 2 yours". Chores: "To Approve", "My Chores", "Approve", "Approve All", "Review", "Nothing to approve", "No chores", "1 tick to approve" / "\(n) ticks to approve", "1 chore left" / "\(n) chores left" / "All chores done", "by {name}", and the notices "Couldn't approve. Open ClearList to try again.", "You can't approve ticks on {list} any more." ("this list" when the list is unknown) and "Sign in to ClearList to approve.". Group: "Make a group in ClearList to see it here", "No lists in this group yet". Smart Inbox: "Smart Inbox", "Review", and the sentence from `InboxWidgetModel.text`. Names and descriptions: "Today" / "What's due, yours and next, across lists.", "Group" / "A group's lists and what's left.", "Chores" / "Approve ticks, or tick off your chores.", "Smart Inbox" / "How many items need you.". Option names: "Show", "Automatic", "To Approve", "My Chores". Controls: "Add to List", "Start Shopping", "Scan Receipt" and their descriptions. None of it is a promise.

## Build notes (WA-3)

What Android Phase 3 (P3-A1 to P3-A3; branch `local/widgets-p3-android`) did where the real code differed from the design or left a choice. Wear (P3-W/O) is WO-3's and not here.

- **P3-A1, the notice.** `AndroidShoppingNotices` reads "🛒 Groceries · 3 left" (title) over "Next: Mango" (text) with "1 of 4 items · 🍎 Produce" in the sub-text (`ShoppingNotice.title`, `text`, `subText`; "Done" in place of "N left" once everything is collected; OWNER REVIEW). The colour is `ListColors.of(hex, style, dark).base` for the app's style (`NoticeColors`, `:core:platform` now depends on `:core:designsystem`); the ring and the Live Update segment take it too. A receipt scan's notice is unchanged. Below API 36 the big text is the three lines.
- **Registration.** `ShoppingLiveStart.sharedListIds` holds the shared lists (editable, remotely shared) of a solo or combined trip. `ShoppingActivityService` calls `ListAlerts.liveStarted` after the notice shows and `liveEnded` at Done, `endAll` and a trip with none: `clearlist_register_live_activity` with the FCM token as `p_device_token` and no activity token, and `clearlist_end_live_activity`. Both go through `SupabaseRpc`; every failure is ignored. Nothing is registered when the notice can't post or the device has no push token. The shared ids are kept in the notice's extras, so a process started for a push finds them.
- **The progress reporter** is `ListAlerts.listChanged(listId)` (kind `PROGRESS`, `{"listId","kind":"progress"}`, never an item id): 3 s after the last edit, per list, not saved, one retry on 429 after `min(retryAfter, 10)` s, every other reply and any error dropped. It waits (three 3 s steps, then drops) while the list still has queued upserts, as the server counts only landed edits. The engine calls it from `pushItem`, `itemEdited`, `itemWillBeDeleted` and `itemsWillBeCleared`, which every tick, untick, add, cross-out and removal reaches, for a shared list the person isn't a viewer of. It doesn't check whether anyone has a notice.
- **The `live` push.** `PushE2E.open` accepts category `live`; `SealedPushAlert.resolve` gives `Live(checked, total, listIds)` or `Dropped` (no key, a bad tag, a relabelled category, counts that don't parse), never a generic alert. `ClearlistMessagingService` hands a `Live` to `ShoppingActivityService.remoteCounts` (the notice on show for one of those lists says "N of M", names and rows its own; nothing when none shows) and reconciles each list. **WR-1:** the push carries counts only, as on iOS, so the rows (and "Next: X") are the device's; a row someone else ticked would stay the next item when no shopping screen runs in the process to redraw the notice. Once a list is pulled, `ShoppingActivityService.listPulled` sets the shown rows' ticks from the stored items and drops rows whose item is gone, so the next item follows the reconciled list; the counts stay the push's, and a running shopping screen's own update still wins. A `live` envelope relabelled as `list` fails its tag, so it is a generic list alert as for any list envelope that won't open. `supabase/tests/push-e2e-vectors.json` has no `live` vector, so `SealedPushTest` seals its own with the section 2 algorithm.
- **P3-A2.** Now and Next: the title is "Next: Tower of London 11:00" (`NowNextText.nextTitle`, OWNER REVIEW); the text is the leave-by line as before, and the chronometer is the "leave in" count, as a notification can't set it inside a title. `NowNextPlan.hasCoordinates` (from the plan's place) gives `NowNextEntry.directionsLink` and `NowNextPost.directionsLink`, `clearlist://directions?trip=&plan=`; a plan with one gets a "Directions" action that opens it (the router of P2-A8 does the rest). The Event notice and Now and Next take the trip's or list's colour as the app's style draws it; the Event notice's words are unchanged. No notification layout is rendered in a screenshot anywhere in the repo, so these are unit tests (`NowNextNotificationTest`, `EventCountdownNotificationTest`, `ShoppingNotificationsTest`), not goldens. A style change shows on the next post.
- **P3-A3.** "Code for a Watch" is a row after "New Invite Link", for the owner with at least one link, which calls `clearlist_create_join_code` for the newest link and shows the code in a dialog (34 pt mono, "Expires in 14:32", a new code once it runs out). It is hidden unless `BuildConfig.WATCH_STANDALONE` (`:app`, **false**) is on, and the server's `0A000 join_codes_off`, or a 404 `PGRST202`, hides it for the sheet's showing and says nothing (`WatchCodes`, `JoinCodes.isOff`, matched on the error's code). `23514 invite_unusable` says to make a new link; any other failure uses the failure alert. The code is held only in the sheet's state and never logged or stored. Goldens: `share-owner-watchcode-<style>-<mode>.png` (the row, Large detent) and `share-watchcode-counting|expired-<style>-<mode>.png` (the dialog), all five styles in both modes; the 90 existing share goldens are unchanged.
- **New copy, all OWNER REVIEW and none of it a promise:** "{emoji} {name} · {n} left" and "· Done", "Next: {plan} {time}", "Directions", "Code for a Watch", "Type this code on the watch. It works once.", "Expires in {m:ss}", "This code has expired.", "New Code", "Couldn't Make a Code", "This invite link no longer works. Make a new link, then try again." The share sheet's strings are in `feature/sharing`'s `strings.xml`; `StringResourcesTest` lists them under `NEW_WATCH_CODE_COPY`. The notices' words are in Kotlin beside the other notice words.


## Build notes (WO-3)

What the Wear OS part of Phase 3 (P3-O1 to P3-O5, branch `local/widgets-p3-wear`) did where the real code differed from the design or left a choice.

- **Dependencies.** `:core:wear` stays free of `:core:features-logic` (it would put OkHttp and zxing in the watch APK). It carries ports instead, pinned by parity tests in `:core:data`, which sees both: `WatchChores` (a port of `ChoresModel.make`; `WatchCompanionV2Test` runs the same lists through both, over the wire), `WatchRules` (a port of `canAdd`, `widgetTick`, `canReview`; `WatchRulesParityTest` runs the full truth table, 2,304 cases) and `WatchItemNames` (`ItemNameSplitting`). `WatchStyleColors` is the dark half of `ListColors`, pinned to §3.5's table in `WatchStyleColorsTest`.
- **Wire (W39).** The data item gains `v` (2), `style` and `nowNext` (`WatchNowNext`, at most 4, encoded first so the lists' budget shrinks by its size). Snapshot v2 fields use §4.2's names. Dates are written against Swift's reference date (2001-01-01), as a plain `JSONEncoder` writes a `Date`; iOS's Watch side was not built in this tree, so re-check on merge. `add` and `review` messages are `{type, listID, text | itemIDs+action, accountScope, operationID}`.
- **Adds are split on the phone, not the watch** (design says the iOS watch splits): the watch sends the text as typed, `StoreWatchAdds` splits it with `ItemNameSplitting` and adds through `ShareImports` after checking `canAdd` on the widget snapshot. A refused add and a refused review leave the outbox and come back as an alert; a refused tick stays queued, as before.
- **Reviews.** `CompanionReviews.perform` takes an `action`; a reject shows nothing optimistic. The watch overlays queued reviews on the phone's lists, so an approved row leaves at once and a refusal brings it back.
- **v2 gating.** Every new element is gated by a v2 field (`tick`, `canAdd`, `isAdmin`...), so a v1 snapshot draws exactly as before: all existing Wear goldens are unchanged. A `tick` of null still offers the tap (the list's `allowsChanges` gates it) where a widget shows nothing.
- **Looks.** Native is today's look; Ledger has no fill and 0.5 dp rules, Tint fills rows with the list's dark `widgetFill`, Soft and Compact use the dark `surface` at radius 18 and 10. Tile chips: Ledger's is black with white text (protolayout has no outline). The tiles have no progress arc (not built; the count is coloured by the ring colour).
- **Haptics.** `ViewHaptics` calls `performHapticFeedback` with `CONFIRM`, `REJECT` and `CLOCK_TICK` (for "selection"); tests use a recorder and a `View` spy.
- **Icon (W41).** Five aliases under the manifest namespace (`com.mwbm.clearlist.wear.launcher.*`); the four non-Native sets are copied byte for byte and the test compares SHA-256 against `android/app` (a test input of `:wear`). Native keeps the watch's own set.
- **Complications.** Goldens are `ComplicationDrawable` renders; a face applies the `ColorRamp` colour to the gauge, so the test does the same.
- **Standalone (W42), OFF.** `-Pclearlist.watchStandalone=true` flips `BuildConfig.WATCH_STANDALONE`, the manifest `standalone` flag and the network permission together (off: `ACCESS_NETWORK_STATE`, no `INTERNET`). Off, no standalone object is created and the empty Home is as it was. Built behind it: Google sign-in (Credential Manager), a Keystore-sealed session file, refresh, the REST client (pull, tick, add, review, `list-notify`), join codes (`join_codes_off`, `PGRST202` and the other refusals read gracefully) and `StandaloneWatchPhone`, which lets the same session and outbox run against the server. Not done: the 15-minute background refresh runs only while the app lives (no WorkManager), no delta pull, and the profile upsert is left to the phone. The server switch is also off.
- **New copy, all OWNER REVIEW:** "To Approve (n)", "My Chores (n left)", "Next", "Tick Next", "Shop", "Add Item", "Skip", "Approve", "Reject", "by {name}", "Nothing to approve", "No chores", "{n} chores left", the tile and complication labels, and the standalone strings ("Sign in with Google", "Use Without a Phone", "Join with a Code", "That code didn't work. Ask for a new one.", "Too many tries. Wait an hour.", "Joining with a code isn't available yet.", "You can't tick that item."). None is a promise.

## Build notes (WW-3)

What the Watch work of Phase 3 (P3-W1 to P3-W7; branch `local/widgets-p3-watch`) did where the real code differed from the design or left a choice.

- **Context v2 (W1).** `WatchPayload.context(...)` builds the context: `v: 2`, `style` (the App Group's raw value), `nowNext` (the next 4 plans that haven't started, encoded first, so `lists` gets `60,000 - its size`), and the old keys unchanged. A key with nothing to say is left out. An older Watch ignores the new keys. A style change (`StyleStore.mirrorToWidgets`) and a changed Now and Next feed (`NowNextService.publishToWidget`) now send a context. The Watch writes `style` and `nowNext` to its own App Group and reloads its complications only when something changed.
- **Complication transfers.** `ComplicationTransferPolicy` holds W32's rule (changed fingerprint, 20 minutes apart, more than 5 transfers left, `isComplicationEnabled`). The phone sends the context through `transferCurrentComplicationUserInfo` **in addition to** `updateApplicationContext`, not instead of it, so `receivedApplicationContext` is never stale when the app next launches. The Watch applies either path with the same code, and a repeat is harmless.
- **Phone side of `add` and `review`.** `add` re-checks the snapshot (`allowsChanges`, `canAdd != false`) before it queues an import, because an import to a list the person can't add to would otherwise land on the fallback list. It splits `text` again (at most 20 names of 200 characters) and takes the Watch's operation id, so a redelivery is a no-op (`AppGroupService.enqueue` gained `operationID`). `review` runs `CompanionReview.perform`, which gained an `action` (`confirm` or `reject`); a queued review (offline) answers `queueAccepted`, a refusal `queueRejected` with the notice.
- **Outbox.** `WatchOutbox` builds the messages for the three kinds; `flushOutbox()` replaces `flushPendingToggles()`. The Watch's own queues are `clearlist.watchAddQueue` and `clearlist.watchReviewQueue` (the phone's `reviewQueue` is a different thing). An add the phone refuses is dropped with the reason (it would be refused every time); a refused review puts its rows back; a refused toggle stays queued, as before. Adds are queued one per name.
- **Older phones.** A phone before v2 sends no `tick`, `canAdd` or `isAdmin`. The Watch then ticks as it always did (the phone applies the rules), but shows no "+" (an old phone wouldn't read `add`) and no approvals.
- **Rules.** `WatchTick.isOffered` is the widgets' `tapIsOffered`: `allowed`, or `pending` on an unticked item that isn't already waiting. "Tick next" is the first unticked item that is offered (a waiting item is skipped: tapping it does nothing). A tick the rules hold shows the clock at once (`WatchToggle.shown`), and the queued-tick overlay in each context keeps it there.
- **Shopping mode.** Waiting ticks go to the end with a clock and are not counted as left (§8.4), unlike the List widget, where a waiting tick still counts as left (W12); the Watch's other rows (Home, the complications) use W12.
- **Look.** `WatchLook` takes the style from the context. The Watch has no bundled fonts, so Ledger and Compact use the system monospaced face for digits and the rest use rounded.
- **Deployment target.** The Watch app's `WATCHOS_DEPLOYMENT_TARGET` was 9.6 and is now 26.2, as §8.3 and W35 say, so `handGestureShortcut` and `sensoryFeedback` need no availability checks.
- **Complications (W4).** Target `ClearlistWatchWidgets` (bundle id `com.mwbm.Clearlist.watchkitapp.WatchWidgets`), embedded in the Watch app. Besides W34's six `Clearlist/` files it takes `WatchLook.swift` and `WatchModels.swift` from the Watch app's folder, so the look and the relevance rule are written once. `WatchRelevance.nextStop` repeats `NowNextActivityPlanner.relevance` (which is iPhone-only). The previews cover every family in every style (List: circular, corner, rectangular, inline; Next Stop: rectangular, inline). `check.sh` gained `watch-complications-embedded` and `watch-standalone-build` (the Watch built with `CLEARLIST_WATCH_STANDALONE` on).
- **Standalone (W5, W6), built and off.** `WatchStandalone.isEnabled` is false unless `CLEARLIST_WATCH_STANDALONE` is set; while it is off the mode is `.paired`, `WKRunsIndependentlyOfCompanionApp` stays NO, and the empty state is today's "Open ClearList on your iPhone to sync". The Sign in with Apple entitlement is **not** added yet: it joins the switch-on change with the plist flag (adding it now would change the Watch app's provisioning for nothing). **Differences from §8.6:** the pull fetches a list's items whole (pages of 500) instead of a delta cursor, since a Watch's lists are short; and the lists' group names are not pulled (a standalone Watch shows none). The server's own switch (`join_codes_off`, or a 404 `PGRST202`) answers "Joining with a code isn't available yet." and nothing else happens.
- **Not run on a device.** Nothing here was run on a real Watch or paired simulators; the complications and the Watch screens were type-checked, built and unit-tested, and no picture of them was taken.
- **New copy, all OWNER REVIEW and none of it a promise:** "To Approve (n)", "My Chores (n left)", "Next", "Other Lists", "Settings", "Tick Next", "Shop", "Add Item", "n waiting to send", "Skip", "n left" / "Done", "Approve", "Reject", the chores words the widgets already use, "Sign in to see your lists on this watch.", "Join with a Code", "Code", "Join", "Sign Out", "Sign out of ClearList on this watch?", "That code didn't work. Ask for a new one.", "Too many tries. Wait an hour.", "Joining with a code isn't available yet.", "Couldn't join. Try again.", "Sign in to join a list.", the complications' "List" / "How much of a list is left.", "Next Stop" / "Your trip's next plan and when to leave.", "All done", "No plans next".

## Build notes (WI-3)

What iOS Phase 3, the phone part (P3-I1 to P3-I4), did where the real code differed from the design or left a choice.

- **Where the views live.** The Lock Screen card, the island's parts and the Watch's `.small` layout are plain views taking `(attributes, state, look)`: `ShoppingCardView`, `ShoppingIsland`, `ShoppingSmallView` (`ShoppingActivityViews.swift`), `TripCardView`, `TripSmallView` (`TripNowNextLiveActivity.swift`) and `EventCountdownCardView` (`EventCountdownActivityWidget.swift`). The `Widget` types only read the `ActivityViewContext` and call them. `ShoppingActivityViews.swift`, `TripNowNextLiveActivity.swift` and `EventCountdownActivityWidget.swift` are members of the app target (the exception set in `project.pbxproj`) so the Debug gallery draws the same views. `ShoppingActivityWidget.swift` is not, because the app already has an `enum ShoppingLiveActivity`.
- **The look.** `WidgetLook.activity(listHex:)` is the card's look (the app's style through `clearlist.widgetStyle`, full colour, bundled faces, W5). `WidgetLook.island(listHex:)` is the island's and the Watch's: the style's shapes and count face in the system font (W5 says the island and the Watch use the system font; the resolver's `isAccessory` also drops fills, so `WidgetLook.init` gained a `typeface:` override). `activityTint` is the container colour (Native keeps `Color.systemBackground`). `islandAccentHex(listHex:style:)` is W31: Ledger `#EDEDED`, else `AccentContrast.readable(<dark base from ListColors.baseShades>, on: "#000000")`; `ActivityLookTests` checks 3:1 on black for five hues in four styles. The island draws its own ring, tick glyphs and bar in explicit colours (white text, the accent), not the dynamic style colours, so it never depends on the colour scheme the system gives the island.
- **Shopping (P3-I1).** Compact leading is the list emoji; trailing and minimal are a ring (22 and 20) around the left count, a check once all are collected. Expanded: emoji 34, list name over "5 left", the basket total only when above 0, `islandRows(limit: 3)` as tick buttons, then a 4 pt bar. A row with `canTick == false` is not a button and shows a bullet (`LiveActivityItem.canTick`, nil reads as true; the app writes it from `ItemRules.widgetTick != "refused"`, through `ShoppingModeItem.liveActivityCanTick`, for solo and for the combined session's target source). Remote states: `ContentState.fillingRemoteRows(_:snapshot:limit:)` fills `currentAisleItems` from `LiveActivityRows.fallback` for a `.solo` activity with items left and no rows; combined and receipt-scan activities show counts only. The extension reads the snapshot only in that case. The basket total stays hidden because the push has none. A style change calls `ShoppingActivityService.restyle()` (from `StyleStore.mirrorToWidgets` when the value changed), which updates each running shopping activity with its own content. Trip day and Event countdown activities are not touched by `restyle()`: they take the new style at their next update, which for Trip day is the next sync.
- **Trip day and Event (P3-I2).** `directionsLink` is on `NowNextEntry` and `TripNowNextAttributes.ContentState` (default nil, so older snapshots and states decode). It is `clearlist://directions?trip=&plan=`, built by `DeepLinkRoute.directions(...).url`, set when `NowNextPlan.hasPlaceCoordinates` (true when `item.place != nil`, and a `Place` exists only with a name and both coordinates). The card's line 1 uses `Text(date, style: .relative)` after "leave in " or "starts in " and the big line's fallback words once the date has passed or the activity is stale. The Directions capsule is a `Link`; its shape follows the style (square outlined in Ledger, radius 6 in Compact, capsule elsewhere).
- **Push and the reporter (P3-I3).** `ShoppingActivityService` takes a `LiveActivityRegistering` (the account's calls, tests fake it) and the centre gained `request(... usesPush:)` and `observePush`. An activity uses `pushType: .token` when it has at least one shared list (`start(for:)` passes its own list; `startCombined(... sharedListIDs:)` passes the session's shared lists), the account is signed in and `ListAlerts.deviceToken` is set. Lists are de-duplicated and capped at 20. Registration and end calls run one after another, so an end can't overtake the next register. The end goes out when the app ends the activity, in `endAll` (which also covers sign-out through `prepareIdentityTransition`, and a launch that finds an old activity) and when `activityStateUpdates` reaches `.ended` or `.dismissed`. Every failure, `PGRST202` included, is ignored. `ListAlerts.listChanged(listID:)` waits 3 s after the last edit of a list and never sooner than 5 s after its last report, calls `list-notify` `progress` with no item ids, waits up to four more debounces while the list's own edits are uploading, retries one 429 after `min(retryAfter, 10)` s and drops every other reply. It saves nothing. The engine calls it from `pushItem` (tick, untick, add, cross-out, assignment) and `itemWillBeDeleted` (remove), for a shared list that isn't a viewer's and isn't a trip's plans.
- **Code for a Watch (P3-I4).** The button is an `applewatch` icon on each invite row (the invite section is the owner's, who is the admin the design means). It shows only with `WatchStandalone.isEnabled` (the compile-time condition `CLEARLIST_WATCH_STANDALONE`, not set) and until the server says otherwise: `JoinCodeReply.parse` reads `0A000` or hint `join_codes_off` (any HTTP status) and a 404 `PGRST202` as "off", and the sheet then hides the button and says nothing. `forbidden`, `invite_unusable`, a sign-out and other failures each have a short alert. `JoinCodeSheet` shows the code at 34 pt monospaced with `Text(timerInterval:)` to its expiry; it holds the code in view state only (never logged, never saved). With the switch off nothing of this is reachable, so a person can't try it; the parser and the sheet are unit-tested and compiled.
- **Previews and the gallery.** Per-style previews: "Card, five styles" and "Island, five styles" for Shopping, "Trip card, five styles", "Event card, five styles", plus the system's Lock Screen, compact, expanded and minimal previews for the three activities. `-ClearlistGallery widgets` has a "Live Activities" section (the Shopping card with rows and when done, the Trip card, the Event card and the island's presentations in the style `-ClearlistStyle` sets); `WidgetGalleryUITests` checks that it draws. The island's and Watch's own rendering, the remote-count path and the push registration were not run on a device.
- **Not done here.** The Watch app's own use of the `.small` activity layout is the system's (`supplementalActivityFamilies([.small])` on Shopping and Trip day); nothing in the Watch target changed. Trip day and Event activities do not restyle while running (above). The Trip card and Event card stay their own sizes rather than switching on `activityFamily` for Event (§6.4 lists Shopping and Trip day only).
- **Tests.** New: `LiveActivityRemoteStateTests` (decode, fallback rows, `canTick`, Directions, island accent), `ListAlertsProgressTests`, `ShoppingActivityPushTests`, `JoinCodeTests`. Suites that touch the App Group now carry `.appGroupExclusive` (`TestIsolation.swift`).
- **New copy, all OWNER REVIEW:** "left" ("5 left"), "Done" under the ring, "Shopping" and "Combined Shopping" in the card's first line, "Next:" on Trip day's first line with "leave in" and "starts in", "Directions", "Starts soon", "It's time!", and for Code for a Watch: "Code for a Watch", "On the Watch, choose Join with a Code and type this.", "Expires in …", "This code has expired.", "Couldn't Make a Code" with its two messages. None of it is a promise.

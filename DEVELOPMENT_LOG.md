# ClearList — Development Log

> **Last updated**: 2026-09-25 (Session 21)
> **App version**: pre-1.0 (internal / TestFlight)
> **Bundle ID**: `com.mwbm.Clearlist`
> **Deployment target**: iOS 26.2
> **Architecture**: SwiftUI + SwiftData + CloudKit + Supabase (incl. Realtime)

---

## Table of Contents
1. [What ClearList Is](#what-clearlist-is)
2. [Full Feature Inventory](#full-feature-inventory)
3. [Architecture Deep-Dive](#architecture-deep-dive)
4. [File Naming Convention](#file-naming-convention)
5. [Session-by-Session Change Log](#session-by-session-change-log)
6. [Known Patterns & Gotchas (Xcode 26 SDK)](#known-patterns--gotchas-xcode-26-sdk)
7. [API Key Security Architecture](#api-key-security-architecture)
8. [Supabase Architecture](#supabase-architecture)
9. [Roadmap & Suggested Next Features](#roadmap--suggested-next-features)

---

## What ClearList Is

ClearList is a premium, AI-powered shopping & list management app for iPhone, Apple Watch, and iPad. It sits at the intersection of *a grocery list*, *a spending tracker*, *a household planner*, and *a receipt scanner*. The key differentiator is that every interaction is enriched by past purchase data — suggesting items, predicting quantities, tracking price history, and nudging budget behaviour — all on-device with CloudKit sync and optional Claude AI features.

**Core user journey:**
1. Create a list (grocery, packing, gift, todo, meal plan, general)
2. Add items (text, voice, quick chips, bulk paste, recipe import, Siri, Share Extension)
3. Shop (shopping mode optimises routing; Watch app lets you shop hands-free)
4. Check off items → auto-tracked in PurchaseHistory
5. Scan the receipt → AI extracts items, prices, store name
6. Analytics surfaces spending trends, price changes, category breakdowns
7. Over time, the app learns: quantities, preferred stores, aisle layouts, budget patterns

---

## Full Feature Inventory

### Lists
- **List types**: grocery, todo, packing, gift, general
- **Per-list budget**: optional spend target; shown as a colour-coded progress bar on the card (green → orange → red) and a banner inside the list
- **Smart budget suggestions**: based on the average of last 5 receipts for the same list type (see `AnalyticsService.suggestedBudget`)
- **Budget carryover** (permanent lists): weekly spend is tracked; savings/overage roll into the next week
- **Pinning**: swipe-right to pin; pinned lists always appear first
- **Archiving**: soft-delete with optional reason ("Completed", "Seasonal", "On Hold", "Replaced", or custom); browse & restore via the archive sheet
- **Auto-archive nudge**: when a non-permanent list reaches 100% completion and stays there for 30+ minutes, a nudge card appears in HomeView
- **Permanent / reuse mode**: checked items are deleted 5 min after checking so the list resets for next use
- **Cooperative lists (Supabase Realtime)**: share by single-use link; live bidirectional sync of adds/edits/check-offs/deletes; owner/editor/viewer roles; presence dots; activity feed; leave/remove/stop-sharing (Session 13)
- **Split shopping**: assign items to household members; "My Items Only" mode on device

### Item Entry
- **Text add bar**: emoji auto-match, live suggestions, receipt variant chips
- **Voice input**: SFSpeechRecognizer + AVAudioEngine on-device; natural language parse ("2 litres of milk and 4 apples")
- **Bulk paste**: paste/type 2+ lines or 3+ CSV values → bulk-confirm sheet
- **OCR scan** (legacy): on-device Vision text recognition
- **Receipt scanner**: photos or files → Claude Vision AI or fallback on-device OCR → ReceiptReviewView → auto-check-off grocery list
- **Quick-add chips**: frequency-sorted pool from PurchaseHistory + SuggestionBankService
- **Shake to suggest**: shake device → personalised item suggestions sheet
- **Recipe import**: URL or paste → extract ingredients → add to list
- **Share Extension**: share text/URLs from any app → add to list
- **AppIntent / Siri Shortcuts**: 19 intents covering add, check, read, analytics, meal plans, and more
- **Deep links**: `clearlist://addItems`, `clearlist://list`

### Receipt Scanning
- **Two-tier OCR**: Claude Vision (primary, structured JSON extraction) → on-device Vision OCR (fallback)
- **Receipt Review**: edit store name, date, payment method, loyalty card, household member; edit each item (name, emoji, category, quantity, price); confidence indicators (green ✓ / orange ⚠); totals reconciliation with mismatch warning
- **Confidence indicators**: each ReceiptItem has a `confidence: Double` (0–1); items below 0.85 are flagged for manual review; shown as colour-coded icons in ReceiptReviewView
- **Auto check-off**: after saving a receipt, matching grocery-list items are checked automatically
- **Receipt history**: browse by month, search, sort; full detail view with image
- **PurchaseHistory**: every saved receipt item creates a PurchaseHistory record for future suggestions

### Analytics
- **Spending overview**: total, trip count, average per trip for any date range
- **Spend over time**: line/area chart; daily/weekly/monthly interval
- **Category breakdown**: donut/bar chart showing spend share per AisleCategory
- **Store comparison**: average and total spend per store
- **Top items**: most-purchased and highest-spend items
- **Price changes**: items with 5%+ price movement between visits
- **Monthly projection**: budget vs. projected spend with days remaining
- **Item price history**: per-item trend with min/max/average
- **Check-off frequency**: how often items are actually bought (cross-references PurchaseHistory + receipts)
- **Frequently bought together**: items that co-occur across receipts (surfaced as suggestions in ListDetailView)
- **Loyalty points**: summary and trend per card
- **Household breakdown**: spend by member
- **Nutrition analytics**: NutriScore trends, NOVA score distribution, macro breakdown, category/item nutrition leaderboard
- **Siri intents for analytics**: spending data, item price history, full export, nutrition profile

### Shopping Mode
- **Solo mode**: `ShoppingModeView` — optimised route-based view
- **Combined mode**: `CombinedShoppingModeView` — shop multiple lists in one session
- **Basket tracker**: live spend tally as you add items
- **Travel detection**: auto-detect trips from share extension → generate packing lists

### Household
- HouseholdMember model with colour assignment and `isCurrentUser` flag
- Spending breakdown per member in analytics
- Loyalty card management
- Split shopping assignment

### Watch App
- `WatchConnectivityService` syncs lists to watchOS
- `WatchHomeView`: list picker
- `WatchListDetailView`: item check-off
- `WatchCompletionView`: celebration when all items checked

### Widget
- Home screen and Lock Screen widgets
- Shows list items with check/uncheck intents
- `ShoppingActivityWidget` (Live Activity) — in progress

### Settings
- Colour scheme preference (system / light / dark)
- Default list type
- Receipt AI section: Anthropic API key (stored in Keychain) **or** proxy URL for distribution builds
- Smart suggestions toggle

---

## Architecture Deep-Dive

### Data Layer (SwiftData)

```
ClearList ──┬── [ListItem]           (cascade delete)
            ├── [Recipe]             (cascade delete)
            └── StoreLayout?

Receipt ────── [ReceiptItem]         (cascade delete)

PurchaseHistory (standalone — references item/store/list by ID or name)
HouseholdMember, LoyaltyCard, NutritionCache, DetectedTrip,
AisleMemory, LearnedStoreLayout, CustomEmojiMapping, StoreLocation,
TrackedBasket, UserCustomItem
```

**Schema declared in `ClearlistApp.swift`** — 18 models (MealPlan/MealSlot/MealIngredient removed in Session 10). CloudKit is enabled (`cloudKitDatabase: .automatic`) with a silent fallback to local-only on init failure.

**Important**: SwiftData does NOT support sorting `@Query` by `Bool` properties. Pattern: split into two `@Query` properties (pinned/unpinned), combine in a computed `var lists`.

### Service Layer

| Service | Purpose |
|---|---|
| `ClaudeReceiptService` | Anthropic API / proxy receipt parsing |
| `ReceiptScannerService` | On-device Vision OCR fallback |
| `AnalyticsService` | All spending/nutrition analytics queries |
| `EmojiMatchingService` | Emoji + category inference from item name |
| `CustomEmojiService` | User-overridden emoji per item name |
| `CategorizationService` | AisleCategory inference |
| `SharedListSyncEngine` | Cooperative lists: realtime sync, members, presence, activity |
| `RealtimeClient` | Dependency-free Supabase Realtime (Phoenix) WebSocket client |
| `CollaborationService` | LEGACY CloudKit CKShare (kept for Collaborator model) |
| `VoiceInputService` | SFSpeechRecognizer on-device STT |
| `PurchaseHistoryService` | Query + suggest from PurchaseHistory |
| `SuggestionBankService` | Curated quick-add chip pool per list type |
| `AisleMemoryService` | Learn + recall store-specific aisle orders |
| `LocationService` | Geo-fence store detection |
| `NutritionService` | Off-device nutrition lookup + cache |
| `RecipeImportService` | URL scrape → ingredient extraction |
| `ExportService` | Text/CSV/JSON list export |
| `AIExportService` | AI-optimised export for Siri intents |
| `WatchConnectivityService` | WCSession sync to Apple Watch |
| `TravelDetectionService` | Detect trips from share extension text |
| `PackingListGenerator` | Generate packing lists from DetectedTrip |
| `SplitListService` | Manage item assignments for split shopping |
| `ShoppingActivityService` | Live Activity management |
| `ReceiptProxyService` | Route receipt images through backend proxy (for distribution) |
| `SupabaseManager` | Auth, Edge Function calls, recipe import, receipt backup |

### Receipt Processing Pipeline

```
User picks image/PDF
       │
       ▼
ReceiptScannerView
       │
       ├── ClaudeReceiptService.parse(image:)
       │         │ (primary — if API key or proxy URL configured)
       │         │ Sends image to proxy → proxy calls Anthropic
       │         │ Returns structured JSON
       │         │
       │         └─[on error]─▶ ReceiptScannerService.recogniseText()
       │                                (on-device Vision OCR)
       │
       ▼
ReceiptReviewView (user edits, verifies, saves)
       │
       ▼
Receipt + [ReceiptItem] saved to SwiftData
       │
       ├── PurchaseHistory entries created per item
       ├── NutritionService background fetch
       └── Auto-check-off matching grocery list items
```

### Budget Tracking Flow

```
List has budget: Double?
       │
       ├── budgetUsageRatio = estimatedTotal / budget
       ├── budgetStatusColor: green (< 80%) → orange (80–99%) → red (≥ 100%)
       │
       └── For permanent lists:
               weeklyBudgetResetDate: Date?
               budgetCarryover: Double?
               │
               └── ContentView.resetPermanentListBudgetsIfNeeded()
                       Runs on every foreground
                       If resetDate < start of current week:
                         log carryover (saved or overspent)
                         update resetDate
```

### API Key Security (Distribution)

See [API Key Security Architecture](#api-key-security-architecture) below.

---

## File Naming Convention

All Swift source files sit flat in `Clearlist/Clearlist/` with a prefix mapping to their logical folder:

| Prefix | Folder concept |
|---|---|
| `Models*` | SwiftData models |
| `Services*` | Business logic / services |
| `Utilities*` | Helpers, constants, extensions, sample data |
| `ViewModels*` | ObservableObject view models |
| `Views*` | SwiftUI views |
| `ViewsComponents*` | Reusable UI components |
| `ViewsList*` | List-specific views |
| `AppIntents*` | Siri / Shortcuts intents |

---

## Session-by-Session Change Log

### Session 21 — Website for shared lists (2026-09-25)

A browser client at `web/` talks to the same Supabase project as the iPhone app, so a shared list can be created, joined, and shopped from either side.

- **Site** (`https://clearl1st.mwbm.io`): sign in, create lists, add / check / remove items, members, roles, activity, single-use invite links. Invite page is `/join?token=…`. Apple App Site Association is in `web/public/.well-known/` for team `Y5XK559SV9` / `com.mwbm.Clearlist`.
- **iOS**: `https://clearl1st.mwbm.io/join?token=` is accepted alongside `clearlist://joinList` (including while signed out). Associated Domains entitlement added (`applinks:clearl1st.mwbm.io`). On launch, shared lists that exist only on Supabase (created on the web) are imported into SwiftData.
- **Invite page** (`supabase/functions/join`): JSON preview (`?format=json`) with CORS, Open Graph tags, and a “Continue in the browser” button. Redeploy to take effect. Migration `014_web_invite_preview.sql` re-grants `preview_invite` to `anon` so the site can show the list name before sign-in.
- **Deploy**: `.github/workflows/deploy-website.yml` builds the site and SFTP-uploads `web/dist/` to `SFTP_LIVE_PATH` (main), `SFTP_BETA_PATH` (beta), or `SFTP_DEV_PATH` (alpha / manual). Connection uses `SFTP_HOST`, `SFTP_USER`, and `SFTP_KEY` or `SFTP_PASSWORD`, same as the other MWBM web apps. `web/public/.htaccess` keeps `/join` working on Apache.
- **Share domain**: `clearl1st.mwbm.io` is only the redirect host. Sharing a list sends `https://clearl1st.mwbm.io/join?token=…`. Sharing the app (Settings → Share ClearList) sends `https://clearl1st.mwbm.io/get`. Both try to open the app, then the App Store. The host already resolves and returns HTTP 500 until this build is uploaded to `SFTP_LIVE_PATH`.
- **Still manual**: allow `https://clearl1st.mwbm.io/**` as a Supabase auth redirect, run migration 014, deploy the `join` function, and enable Associated Domains on the App ID before the next signed build. Steps are in `web/README.md`.

### Session 20 — FIX: shared-list join "couldn't load it" 404 (regression from 009) (2026-06-13)

**Symptom:** a friend tapping a share link saw *"Could not join list: Supabase
error 404: Joined the list, but couldn't load it. Open the app again to see it."*

**Root cause (a regression I introduced in Session 13):** the deployed app build
joins by writing an accepted row to the LEGACY `shared_lists` table (the 002–008
substrate). Migration 009 rewrote `grocery_lists` / `list_items` RLS to derive
membership ONLY from the NEW `list_shares` table and dropped the original
`shared_lists`-based read/write clauses. So the join succeeded (a `shared_lists`
row was created — confirmed in live data: 1 accepted row) but RLS then hid the
list from the collaborator, and the post-join fetch came back empty → the app's
"couldn't load it" error.

Proven live: pre-fix, an accepted `shared_lists` collaborator read 0 lists / 0
items.

**Fix — migration 013 (applied live; server-side only, NO app rebuild needed):**
re-add `shared_lists`-based access ADDITIVELY via recursion-safe SECURITY DEFINER
helpers `is_shared_collaborator` / `has_shared_write`, OR-ed into the
`grocery_lists` + `list_items` read/insert/update/delete policies alongside the
existing `list_shares` clauses. One permissive policy per action (keeps the
Session 18 perf cleanup). Both the deployed client (shared_lists) and the newer
token client (list_shares) now work.

Verified live (rolled back): accepted `shared_lists` collaborator reads 1/1 and
can edit; a NOT-accepted (pending) row → 0/0; a stranger → 0/0.

**Security note:** this restores the app's original "possession of the share link
(= the list UUID) grants access" model, including a collaborator's ability to
self-insert a `shared_lists` membership. That's a bearer-link model; the newer
`list_shares` + single-use-token `accept_invite` flow is stronger. Migrating the
shipped client to the token flow is the recommended long-term hardening. The two
new helpers add the same by-design "authenticated can execute SECURITY DEFINER"
advisor notices as the existing RLS helpers.

### Session 19 — Central currency formatting + dead-code removal (2026-06-11)

A code-quality pass found by scanning for crash risks, logging, hardcoded
assumptions, and dead code.

#### Locale-aware currency (was 50 copies of locale-broken formatting)
- The app had ~50 `"£\(String(format: "%.2f", x))"` / `specifier:` interpolations
  across 10 files — each hardcoded the £ symbol and ignored the user's locale
  (decimal/grouping separators, symbol placement). Siri intents already did it
  right via `NumberFormatter` + `currencyCode`; the in-app UI didn't.
- **New `UtilitiesCurrency.swift`** — `Double.asCurrency` / `.asCurrencyWhole`
  over the modern `.formatted(.currency(code:))` style. Currency code defaults
  to GBP (UK output unchanged: "£1.50") and reads from `clearlist.currencyCode`,
  ready for a Settings picker / the synced `clearlist_profiles.currency`.
- Converted all 50 call sites via a paren-aware script that wraps each
  expression so precedence holds (e.g. `totalValue / 100` →
  `(totalValue / 100).asCurrency`, not `totalValue / 100.asCurrency`). Verified:
  0 remaining `£\(` interpolations; non-currency `%.0f` specifiers
  (calories/percentages) correctly untouched.
- **`CurrencyFormattingTests`** — GBP symbol/decimals, whole variant, negatives,
  and locale-awareness (en_GB "£1,234.50" vs de_DE "1,50 €").

#### Dead code removed
- Deleted four `// TODO: Implement` placeholder files referenced nowhere:
  `ViewModelsListViewModel.swift`, `ViewsListView.swift`, `UtilitiesConstants.swift`
  (empty `AppConstants`), `ServicesCategorizationService.swift` (superseded by
  `EmojiMatchingService.bestCategory`).

#### Reviewed, deliberately left alone
- `SharedListSyncEngine` — the apparent hot-path "double push" is intentional:
  the debounced `didSave` path re-reads fresh item state, so it correctly
  captures rapid successive edits that a single in-flight push would miss.
  Not "optimised" away.
- 31 Supabase `unused_index` INFOs — empty pre-launch DB; correct anticipatory
  indexes (see Session 18).

### Session 18 — Performance-advisor fixes (2026-06-11)

Ran `get_advisors --type performance` (the perf counterpart to Session 15's
security pass) and fixed the actionable WARNs in migration 012 (applied live):

- **Duplicate indexes** — migration 009 added `idx_list_shares_user` /
  `idx_share_invites_list`, duplicating the 002–008 substrate's `…_user_id` /
  `…_list_id`. Dropped the 009 copies.
- **Multiple permissive policies / `clearlist_profiles`** — the "owner write"
  policy was `FOR ALL`, so it doubled as a second permissive SELECT policy
  beside "profiles: read". Split it into explicit owner INSERT/UPDATE/DELETE →
  one SELECT policy. Behaviour unchanged (verified: owner edits own, can't
  mutate others', any signed-in user may read; rolled-back SQL test).
- **Multiple permissive policies / `shared_lists`** — "collaborator accept"
  (INSERT) was a strict subset of "insert"; dropped the redundant one. (Legacy
  table — the live co-op uses `list_shares`.)

Verified post-migration: 0 duplicate indexes, 1 SELECT policy on
`clearlist_profiles`, 1 INSERT policy on `shared_lists`.

Deliberately **not** acted on: the 31 `unused_index` INFOs — the DB has no
production data yet, so every index reads as unused; they're correct
anticipatory FK/RLS-join indexes and must stay. (Also still open, dashboard-only:
enable leaked-password protection, from Session 15.)

### Session 17 — Tappable invite links (iMessage) + signed-out join handoff (2026-06-11)

Fixed the one verified gap in cooperative sharing: invite links were the custom
scheme `clearlist://joinList?token=…`, which iMessage / WhatsApp / Mail render as
**non-tappable plain text** (only https is linkified). "Option A" — an https
landing page that bounces to the app — chosen over Universal Links (which would
need a custom domain + AASA).

#### New Edge Function: `join` (deployed live, `verify_jwt = false`)
- `supabase/functions/join/index.ts` — public, browser-opened landing page at
  `https://<project>.supabase.co/functions/v1/join?token=…` (an https URL → tappable
  everywhere). It calls `preview_invite` (service_role) to show the list name,
  emoji, inviter, and item count, then offers an **"Open in ClearList"** button →
  `clearlist://joinList?token=…` (the app redeems it in-app, since `accept_invite`
  needs the recipient's auth context). App Store fallback for non-installers.
- Read-only; all user strings HTML-escaped; only reveals what the token-holder is
  already entitled to. Light/dark, glassy card to match the brand.
- Verified `service_role` has EXECUTE on `preview_invite` (the runtime dependency).
  Couldn't HTTP-test from the sandbox (egress allowlist blocks supabase.co), but
  the function is ACTIVE and its one dependency is confirmed.

#### iOS
- `ShareInvite.joinURLString` now returns the **https** function URL instead of the
  raw custom scheme — so the ShareLink sheet sends a tappable link to Messages etc.
  (the in-app `onOpenURL` handler still matches `clearlist://joinList`, which the
  landing page bounces to).
- **Signed-out join handoff** (was a dead end): a token captured while signed out
  is stashed in `@AppStorage("clearlist.pendingInviteToken")` and redeemed
  automatically once authenticated.
  - `ClearlistApp` attaches `.onOpenURL` to the **AuthView** branch (cold launch via
    a link, before ContentView exists) → stashes the token; `joinToken(from:)` helper.
  - `ContentView` observes `supabase.isAuthenticated` and redeems on sign-in and on
    launch (`redeemPendingInviteIfPossible`); `handleJoinListLink` stashes + shows a
    "sign in to join" message instead of silently failing when not authenticated.

#### Follow-ups
- For zero-tap opening (no Safari interstitial), set up Universal Links later:
  needs a domain + `apple-app-site-association` + the Associated Domains entitlement.
- Swap the placeholder App Store URL in `join/index.ts` once the app is published.

### Session 16 — Tests, privacy manifests, accessibility, dead-code removal (2026-06-11)

Hardening pass: the project goes from zero meaningful tests to a real unit
suite, gains the App Store-required privacy manifests, gets VoiceOver labels
on every icon-only control, and sheds the dead CKShare/recipe-token code.

#### Unit test suite (new — Swift Testing, ~30 cases)
All in `ClearlistTests/`, each test isolated in its own in-memory
ModelContainer (`cloudKitDatabase: .none`):
- **`ModelLogicTests`** — ClearList progress/counts, estimatedTotal,
  budgetUsageRatio nil-guards (no budget / zero budget / no prices),
  budgetStatusColor thresholds (79→green, 80/99→orange, 100→red),
  sortedItems ordering, add/removeItem, isSharedViewer truth table;
  ListItem quantityText formatting and toggleChecked attribution.
- **`SplitShoppingTests`** — even split round-robin (3/2 over 5 items),
  checked-item exclusion, empty-shoppers guard, whole-category grouping,
  single-shopper short-circuit, applyAssignment/clearAssignments/progress.
- **`CombinedSessionTests`** — case-insensitive name merge with quantity
  summing, distinct-unit separation, checked exclusion, check/uncheck
  propagation to all source items (+ markAsUpdated), display name.
- **`TimestampParsingTests`** — every Postgres timestamptz shape (micro/
  millis/offset/Zulu), cross-offset instant equality, garbage rejection,
  query-safe round-trip (no '+', Z-suffixed — the PostgREST filter
  corruption guard), sub-second LWW ordering.

#### Privacy manifests (App Store requirement — were missing entirely)
- `PrivacyInfo.xcprivacy` in the main app: required-reason API declaration
  (UserDefaults / CA92.1 for the App Group suite) + honest collected-data
  disclosure (email, name, purchase history, receipt photos — all
  app-functionality, linked, no tracking).
- Minimal UserDefaults-only manifests for ClearlistWidget, ClearlistShare,
  and the Watch app (all compile UtilitiesAppGroup).

#### Accessibility
VoiceOver labels on every icon-only control: add-bar camera/barcode/mic
(state-aware), decorative emoji preview hidden, ListDetailView toolbar
(split toggle/menu, receipt scan, recipe import, activity, share — all
state-aware), HomeView gear/archive (with count)/new-list/FAB, ShareListSheet
invite ShareLink.

#### Dead code removed
- `supabase/functions/receipt-scan/` — orphaned duplicate of parse-receipt;
  never deployed live, never called by iOS.
- `SupabaseRecipeService.resolveShareToken` — unused; called an RPC
  (`resolve_recipe_share`) that exists nowhere.
- `CollaborationService` trimmed to its two live responsibilities: the
  `Collaborator` UI model and legacy CKShare invite acceptance. The CKShare
  creation flow (`shareOrFetch`, `participants`, `UICloudSharingController`)
  is gone — superseded by ShareListSheet in Session 13.

### Session 15 — Security, efficiency & polish sweep (2026-06-11)

A cross-cutting improvements pass: Supabase security-advisor remediation,
real receipt-scan confidence, an Account section in Settings, bulk sync, and
Keychain hardening.

#### Backend (applied live + repo migrations 010/011)
- Ran `get_advisors --type security` against the live project; remediated:
  - `clearlist_stamp_modified` had a role-mutable `search_path` → pinned.
  - SECURITY DEFINER functions were executable by `anon` (and via PUBLIC):
    `handle_new_user` → trigger-only now; `check_scan_rate_limit` →
    service_role-only; `accept_invite`/`preview_invite`/RLS helpers →
    authenticated-only. **011 matters**: revoking from `anon` alone is NOT
    enough — Postgres resolves EXECUTE through PUBLIC, so 011 revokes PUBLIC
    and re-grants explicitly (caught by the post-010 verification test).
  - `pg_trgm` moved out of the `public` schema → `extensions`.
  - Remaining "authenticated can execute" advisor notices on the sharing RPCs
    and RLS helpers are by design (they are the API surface).
  - ⚠️ Manual dashboard step still open: enable **leaked password protection**
    (Authentication → Settings — HaveIBeenPwned check).
- New `set_display_name(p_name)` RPC — atomically updates
  `clearlist_profiles.display_name` AND the user's `list_shares.display_name`
  rows (members can't update their own membership row directly because the
  owner-only policy guards `role`). Verified via SQL simulation.

#### Receipt confidence is now real (was dead)
- The live `parse-receipt` edge function (which had drifted to v3 with OCR-text
  support — repo copy synced) hard-coded `confidence: 0.95`; the direct
  Anthropic path hard-coded 0.97 — so the "< 0.85 ⇒ flag for review" feature
  never fired. Both prompts now ask Claude for an honest per-item confidence
  with a rubric; values are clamped server-side; `needsReview` derives from
  the real number. **Deployed live as parse-receipt v4.**
- Rate-limit error message now describes the actual rolling 24 h window.

#### iOS
- **Settings → Account section** (new): signed-in state, editable display
  name (via `setDisplayName` → RPC; refreshes the cached name used by
  presence/attribution — fixes the "Someone" fallback in shared lists),
  Sign In with Apple (AuthView sheet) and Sign Out.
- **Keychain hardening**: all secrets now stored with
  `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` — never synced to iCloud
  Keychain or restored to other devices; pre-existing items migrate on next
  write. (Accessibility is set on add/update only — it isn't searchable, so
  it must stay out of the lookup query.)
- **Bulk foreground sync**: `SupabaseSyncService.syncAll` now sends ONE bulk
  upsert per table (PostgREST array bodies, items chunked at 400) instead of
  a request per list and per item — typical foreground drops from ~dozens of
  requests to 2. Viewer-role shared lists are excluded (RLS would reject the
  whole batch); any bulk failure degrades to the previous per-list path.
- **Concurrency correctness**: ContentView no longer launches
  `Task.detached` with the main-actor `ModelContext` (SwiftData contexts are
  not thread-safe); plain `Task` keeps fetches on the main actor while
  network awaits keep the UI free.
- Cloudflare worker: CORS preflight was unreachable (OPTIONS hit the 404
  guard first) → reordered.

### Session 14 — Liquid Glass UI pass (2026-06-11)

Adopted Apple's **Liquid Glass** design system (iOS 26 SDK; deployment target is
already 26.2) across the app's floating chrome.

**Design rules followed** (from the iOS 26 guidance):
- Liquid Glass goes on *floating controls* (bars, pills, icon buttons, FABs,
  CTAs); scrolling *content* (list cards, rows) stays opaque for legibility —
  that's the intended hierarchy.
- **Never nest glass in glass** — glass samples the content behind it, not other
  glass. Existing `.regularMaterial` dock backings are kept as Materials (a valid
  base); glass elements sit on top. No `.regularMaterial` was converted to glass.
- Multiple adjacent glass shapes are grouped in a `GlassEffectContainer`.

**New:** `UtilitiesGlass.swift` — reusable wrappers over the verified API
(`glassEffect(_:in:)`, `Glass.regular.tint(_:).interactive()`,
`GlassEffectContainer`): `glassPanel`, `glassPill`, `glassCircle`, `glassCTA`.
No `#available`/`canImport` guards needed (26.2 target, pure SwiftUI).

**High-leverage shared modifiers (propagate app-wide):**
- `UtilitiesTheme.ChipStyleModifier` (`chipStyle`) → Liquid Glass capsule pills;
  selected chips carry an accent-tinted wash. Covers every quick-add chip.
- `UtilitiesTheme.AccentButtonModifier` (`accentButton`) → prominent tinted glass
  CTA. Covers the primary button in every sheet (NewList, Auth, exports, etc.).

**Targeted floating surfaces:**
- `AddItemBar` — camera / barcode / mic become interactive glass circles inside
  a `GlassEffectContainer` (mic tints red while recording).
- `SuggestionStrip`, `ReceiptVariantStrip`, Quick-Add "More" chip → glass pills.
- `ParticipantBar` (shared-list header) → tinted glass panel.
- `HomeView` floating add button (FAB) and empty-state "Create a list" CTA → glass.

Toolbars, navigation/tab bars, and sheets adopt Liquid Glass automatically when
built against the iOS 26 SDK, so those needed no code changes.

**Follow-ups (need on-device visual tuning):** optionally drop the
`.regularMaterial` dock backings for true edge-to-edge glass once testable; add
`tabBarMinimizeBehavior` / scroll-edge effects; consider glass on the analytics
summary header. Left out deliberately to avoid unverifiable layout regressions.

### Session 13 — Cooperative Lists: Real-Time Shared Shopping (2026-06-11)

Shared lists are now fully functional, end-to-end, on **Supabase Realtime**.
Share a list by link; everyone on it sees adds, edits, check-offs, and deletes
**live**, with presence dots, an activity feed, and owner/editor/viewer roles.
The CloudKit CKShare path (Phase 1 shell) is retired — `CollaborationService`
remains only for the `Collaborator` UI model and legacy invite acceptance.

#### How it works
```
Device A (owner)                Supabase                Device B (member)
 SwiftData ──local edit──▶ grocery_lists/list_items ◀──local edit── SwiftData
     ▲                        (RLS + Realtime)                          ▲
     └──── realtime channel ◀── postgres_changes ──▶ realtime channel ──┘
 CloudKit still privately syncs each user's own devices. Supabase is the
 shared source of truth only for lists with isSharedRemotely == true.
```
- **Outbound**: hot-path hooks (add/toggle/delete) push instantly + log
  activity; a `ModelContext.didSave` observer catches every other mutation
  (sheets, voice, widget queues, shopping mode) with a 400 ms debounce.
  Deletes are **soft** (`deleted_at`) so other members receive tombstones.
- **Inbound**: one realtime channel per open shared list streams
  `list_items` / `grocery_lists` / `list_activity` / `list_shares` changes.
  Echoes are dropped via `last_modified_by == me`; "did I just sync this?"
  is tracked with a per-item content hash.
- **Catch-up**: delta pull (`updated_at > lastSync`, tombstones included) on
  subscribe, reconnect, and every foreground. Failed pushes land in
  UserDefaults-persisted queues and replay automatically.
- **Conflicts**: last-writer-wins per row (server `updated_at`); local rows
  with an in-flight push are never clobbered by pulls.

#### Backend (live on `awflqeelefizohkgcopn` + repo migration 009)
The live DB already had a collaboration substrate (migrations 002–008, applied
2026-03/04 but **never exercised** — repo and DB had drifted). Audit found and
**fixed four blockers** in `009_cooperative_lists_hardening.sql`:
1. `share_invites` SELECT policy leaked every invite token to any signed-in
   user → now owner-only; join goes through `accept_invite()`.
2. `list_shares` INSERT let anyone grant themselves any role on any list →
   now only owner-bootstrap; collaborator rows are created exclusively by the
   SECURITY DEFINER RPC.
3. Self-referential policies (list_shares querying list_shares) → infinite
   RLS recursion. Rewritten around `is_list_owner` / `is_list_member` /
   `has_list_role` SECURITY DEFINER helpers.
4. `accept_invite()` queried `clearlist_profiles.user_id` (column doesn't
   exist; PK is `id`) → crashed on every call. Repaired + made idempotent
   (re-tapping a used link succeeds for existing members) + richer payload.

Also added: `clearlist_stamp_modified()` trigger (stamps `last_modified_by`,
bumps `version`, **preserves `user_id` on updates** so idempotent client
upserts can't steal rows), `preview_invite()` RPC, `handle_new_user` now
captures sign-up email, realtime publication for the four tables,
`REPLICA IDENTITY FULL` on `list_shares` (members see their own revocation),
and hot-path indexes. **Verified by a simulated two-user SQL test** (policies,
triggers, RPCs, role gates, revocation — all assertions passed).

#### New iOS files
- **`ServicesRealtimeClient.swift`** — dependency-free Supabase Realtime
  (Phoenix channel) client on `URLSessionWebSocketTask`: postgres_changes,
  presence track/diff, heartbeat, exponential-backoff reconnect, per-channel
  `access_token` refresh. Keeps the no-SDK convention.
- **`ServicesSharedListSyncEngine.swift`** — the cooperative engine
  (@MainActor singleton): subscribe/reconcile per list, inbound apply with
  echo suppression, outbound hooks + didSave net + offline queues,
  share/join/leave/stop-sharing, member roles, presence, activity feed.
- **`ViewsShareListSheet.swift`** — share & manage UI: sign-in gate (reuses
  AuthView in a sheet), first-share flow with role picker, invite links
  (ShareLink / revoke / 7-day single-use), member list with live presence
  dots + role menus + remove, recent activity, Stop Sharing / Leave List.

#### Changed iOS files
- **`ModelsList.swift`** — `isSharedRemotely`, `shareRole`, `shareOwnerId`
  (+ `isSharedViewer` computed). CloudKit-safe defaults.
- **`ServicesSupabaseManager.swift`** — sharing API (invites, members,
  activity, delta fetch, soft delete, throwing upserts) + **Phase 0 fixes**:
  `accent_color` → `accent_color_hex` (every list upsert had been silently
  400-ing!), profile upsert keyed by `id` (+ email), `backupReceipt` now
  sends required `user_id`, and token refresh is coalesced (the task-group
  sync previously raced refresh-token rotation).
- **`ViewsListDetailView.swift`** — share button opens ShareListSheet;
  ParticipantBar/avatars driven by live membership; activity feed wired to
  the engine; collaborator-change row glow wired (`recentlyChangedItemIDs`);
  subscribe on appear / unsubscribe on disappear; add/toggle/delete hooks;
  viewer-role read-only gating (hidden add bar + guarded mutations).
- **`ContentView.swift`** — engine configure + foreground reconcile;
  `clearlist://joinList?token=…` deep link (join → navigate via existing
  `openListID` mechanism); permanent-list auto-clear records remote deletes.
- **`ViewsShoppingModeView.swift`** — check/uncheck push live (with
  `checked_by` attribution); permanent-list finish records remote deletes;
  viewer gating.
- **`ViewsItemEditSheet/ItemDetailSheet.swift`** — deletes notify the engine
  *before* orphaning the item; field edits ride the didSave net.
- **`ViewsComponentsCollaborationUI.swift`** — ActivityEntry gains
  deleted/joined/left kinds.
- **`ViewsComponentsListCard.swift`** — shared badge covers Supabase shares.

#### Teardown semantics
- **Member leaves** → their local copy is deleted (like iOS Reminders).
- **Owner removes a member / stops sharing** → removed members keep a
  detached **private copy**; revocation arrives via realtime `list_shares`
  DELETE or is detected on next pull (RLS hides the rows).

#### Notes / follow-ups
- Migrations 002–008 exist only in the live DB (created via dashboard after
  the last commit); 001 + 009 are in the repo. Worth exporting 002–008 into
  the repo for parity someday.
- Presence display name comes from `clearlist_profiles.display_name`
  (captured at Apple sign-in). Falls back to "Someone" — a profile-name
  editor in Settings would polish this.
- Free-tier Realtime allows 200 concurrent connections; the engine keeps at
  most one socket and subscribes only while a shared list is open.

### Session 12 — Git/GitHub + Barcode Scanner + Basket Subtotal + Price Alerts (2026-03-26)

#### Git & GitHub
- Initialised git repo at project root (removed nested `.git` inside `Clearlist/`)
- Created private GitHub repo: `https://github.com/xm987/ClearList`
- `.gitignore` covers Xcode artefacts, DerivedData, `*.p8`, `.env`, Pods, node_modules, `.ipa`
- Initial commit: 195 files, all Sessions 1–11 history

#### Barcode Scanner
- **`ServicesBarcodeScannerService.swift`** — `BarcodeScannerService.lookup(barcode:)`:
  - Queries Open Food Facts API (`world.openfoodfacts.org/api/v2/product/{barcode}.json`) — free, no API key
  - Maps OFF taxonomy tags to `AisleCategory` with a 10-level priority chain
  - Falls back to `EmojiMatchingService` for emoji + category when tags are sparse
  - `BarcodeProductResult` struct: name, emoji, category, brand, caloriesPer100g, nutriScore
- **`ViewsBarcodeScannerSheet.swift`** — full-screen `AVCaptureSession` camera:
  - `BarcodeCameraView: UIViewRepresentable` — detects EAN-13, EAN-8, UPC-E, Code-128
  - `ScannerOverlay` — corner-bracket viewfinder with dim mask outside target zone
  - Error auto-clears after 2.5 s for retry; de-duplicates same barcode read
- **`ViewsListDetailView`** — wired up:
  - `showBarcodeScanner` state + `onBarcodeTap` in `AddItemBar`
  - `barcode.viewfinder` button added to the add bar (between camera and mic)
  - `.fullScreenCover` → `BarcodeScannerSheet` → calls `addItem(name:emoji:category:)`

#### Shopping Mode Basket Subtotal
- **`ViewsShoppingModeView`** — `basketSubtotal` computed property sums `estimatedPrice` of all checked items
- Live total shown in the bottom bar above "Done Shopping"; hidden when no item has a price
- Animated with `.contentTransition(.numericText())` for smooth number transitions
- Shows "of £X budget" suffix when the list has a budget set

#### Price Alerts in ReceiptReviewView
- **`AnalyticsService.recentMedianPrice(for:in:)`** — new static method:
  - Scans last 6 months of `ReceiptItem` records for the matching `normalizedName`
  - Returns median unit price; returns nil if fewer than 2 data points
- **`ViewsReceiptReviewView`** — `priceDeltas: [UUID: Double]` state:
  - Loaded asynchronously in `.task {}` — zero blocking on appear
  - Items that moved ≥ 5% vs median show a coloured capsule badge next to their price
  - Red ↑ for price increases, green ↓ for decreases
  - No effect when the user has no receipt history

#### Near-term Roadmap (updated)
- [x] ~~Barcode scanning~~
- [x] ~~Shopping Mode: running subtotal~~
- [x] ~~Price alerts~~

### Session 11 — Real Supabase Project + Apple Auth + List Sync (2026-03-26)

#### New Supabase Project
- **Migrated to a dedicated ClearList Supabase project**: `awflqeelefizohkgcopn` (eu-west-1).
- Updated `SupabaseManager.Config.supabaseURL` and `SupabaseManager.Config.anonKey` with real credentials.
- Old placeholder project (`puuyawhfjpttffyqfbrb`, eu-west-2) retired.
- Edge Function URL updated: `https://awflqeelefizohkgcopn.supabase.co/functions/v1/parse-receipt`

#### Sign in with Apple
- **`ViewsAuthView.swift`** — new screen shown when no Supabase session exists:
  - `SignInWithAppleButton` (SwiftUI AuthenticationServices, multiplatform)
  - Secure nonce flow: `randomNonceString()` → `sha256(nonce)` sent to Apple → raw nonce sent to Supabase
  - Apple identity token (`ASAuthorizationAppleIDCredential.identityToken`) exchanged at Supabase `/auth/v1/token?grant_type=id_token`
  - Full name forwarded to `clearlist_profiles` upsert on first sign-in (Apple only provides it once)
  - "Continue without signing in" skip option — sets `clearlist.skippedAuth` AppStorage flag; receipt AI and sync won't work but local lists do
  - Error handling with user-visible message; hides error on Apple cancel (`.canceled` code)

- **`SupabaseManager.signInWithApple(identityToken:rawNonce:fullName:)`** — new method:
  - POSTs to `/auth/v1/token?grant_type=id_token` with provider + id_token + raw nonce
  - Decodes standard `AuthResponse` → persists `SupabaseSession` to Keychain
  - Calls `createOrUpdateProfile(userId:displayName:email:token:)` inline

- **`SupabaseManager.createOrUpdateProfile(userId:displayName:email:token:)`** — private helper:
  - POSTs to `/rest/v1/clearlist_profiles` with upsert `Prefer` header
  - Profile row is auto-created by the DB trigger on `auth.users` insert; this call enriches it with the Apple display name

- **`ClearlistApp`** updated:
  - `@ObservedObject private var supabase = SupabaseManager.shared` — reactive to session changes
  - `@AppStorage("clearlist.skippedAuth")` skip flag
  - `WindowGroup` body: `if supabase.isAuthenticated || hasSkippedAuth { ContentView() } else { AuthView() }`
  - `ContentView` passed `.environmentObject(supabase)` so views can access auth state

#### List Sync (Write-Through + Pull on Launch)
- **`SupabaseManager.syncList(...)`** — upserts a list row to `grocery_lists`. Non-fatal.
- **`SupabaseManager.syncListItem(...)`** — upserts an item row to `list_items`. Non-fatal.
- **`SupabaseManager.deleteList(id:)`** — soft-deletes (sets `is_archived = true`). Preserves analytics.
- **`SupabaseManager.deleteListItem(id:)`** — hard-deletes item from `list_items`.
- **`SupabaseSyncService.syncAll(context:)`** — bulk upserts all non-archived lists + items concurrently using `withTaskGroup`.
- **`SupabaseSyncService.syncList(_:)`** — convenience for single-list write-through sync.
- **`ContentView`** calls `SupabaseSyncService.syncAll` as a detached background task on:
  1. App launch (`.task {}`)
  2. Every foreground resume (`.onChange(of: scenePhase)`)
- Sync is **no-op when not authenticated** — never blocks or errors for unauthenticated users.

#### Receipt Scanning — Edge Function
- `ClaudeReceiptService` routing unchanged (Supabase → Cloudflare → direct).
- Updated `SupabaseManager.parseReceipt(imageBase64:mimeType:)` now correctly targets the new project's edge function URL automatically (uses `Config.edgeFunctionURL`).

#### Recipe Deep Link — Wired Up
- `ContentView.handleRecipeLink(_:)` now handles `clearlist://recipe?code=XXXXXX`:
  - Fetches recipe + ingredients from Supabase
  - Adds ingredients as `ListItem`s to the user's first active grocery list
  - Records the import via `SupabaseManager.recordRecipeImport(recipeId:listId:)`
  - Navigates to the list after import

#### ServicesSupabaseService.swift — Rewritten
- **Previous version** had duplicate type definitions (`SupabaseError`, `SupabaseSession`, `SupabaseConfig`, `SupabaseHTTP`, `KeychainHelper`) that conflicted with `ServicesSupabaseManager.swift` and would cause compile errors.
- **New version** is a clean supplement: only `SupabaseSyncService` and `SupabaseRecipeService`, both delegating to `SupabaseManager.shared`. No auth, no competing types.
- Fixed `KeychainHelper` references (non-existent type) → removed entirely.

#### Xcode Setup Required for Apple Sign-In
1. Signing & Capabilities → add **Sign in with Apple** capability to the main Clearlist target.
2. Supabase Dashboard → Authentication → Providers → Apple → enable and add your Apple Services ID + team ID + private key.
3. No additional entitlements file changes needed — the capability handles it.



### Session 1 — Foundation (2026-02-24)
- Created app from scratch: SwiftUI + SwiftData
- `ClearList`, `ListItem`, `StoreLayout`, `PurchaseHistory` models
- `HomeView`, `ListDetailView`, `NewListSheet`, `ItemEditSheet`
- `EmojiMatchingService`, `CategorizationService`
- CloudKit setup (`.automatic`)
- `SampleData` + previews

### Session 2 — Smart Features
- Voice input (`VoiceInputService`, SFSpeechRecognizer)
- Quick-add chips from `PurchaseHistoryService`
- `SuggestionBankService` per list type
- Bulk paste detection → confirm sheet
- Undo-on-delete toast
- Emoji picker sheet

### Session 3 — Receipt Scanning
- `ReceiptScannerService` (on-device Vision OCR)
- `Receipt`, `ReceiptItem` SwiftData models
- `ReceiptScannerView`, `ReceiptReviewView`
- `ReceiptsHistoryView`, `ReceiptDetailView`
- Auto-check-off grocery list from receipt
- `PurchaseHistory` recording on receipt save

### Session 4 — Analytics
- `AnalyticsService` (static, all receipt-based)
- `AnalyticsView` with Swift Charts (line, area, sector, bar)
- Spending overview, category breakdown, store comparison, top items, price changes
- Monthly budget projection

### Session 5 — Claude AI Receipt
- `ClaudeReceiptService` using Anthropic vision API (`claude-sonnet-4-6`)
- Keychain storage for API key (migrated from UserDefaults)
- Settings UI for Anthropic API key
- Graceful fallback to on-device OCR on Claude error
- Confidence indicators in `ReceiptReviewView`

### Session 6 — Budget Tracking
- `budget: Double?` + `archiveReason: String?` added to `ClearList`
- `budgetUsageRatio`, `budgetStatusColor` computed properties
- Budget banner in `ListDetailView`
- Budget progress bar on `ListCard`

### Session 7 — Advanced Features
- Receipt variant strip in `ListDetailView` (pulls product variants from receipt history)
- Global search in `HomeView` (list-level + item-level matches)
- Archive system: soft-delete with reason, `ArchivedListsView`
- CloudKit collaboration: Phase 1 (CKShare + UICloudSharingController)
- `AppGroup` sync for Share Extension, AppIntent, Widget, Watch
- Watch app (WatchKit + WatchConnectivity)

### Session 8 — Ecosystem & AI Intents
- 19 AppIntents for Siri Shortcuts
- Widget (home screen, lock screen, Live Activity)
- Share Extension (ClearlistShare target)
- Meal plan view + `MealPlan`, `MealSlot`, `MealIngredient` models
- Nutrition analytics (NutriScore, NOVA, macros)
- Household member tracking + loyalty cards
- Travel detection + packing list generator
- Shake-to-suggest feature
- Aisle memory learning (`AisleMemoryService`)

### Session 10 — Meal Planner Removal + Supabase Integration (2026-03-26)

#### Meal Planner Removed
- Removed `case mealPlan` from `ListType` enum (`ModelsEnums.swift`) and all exhaustive switch arms across `UtilitiesTheme.swift`, `ServicesSuggestionBankService.swift`, `ViewsSettingsView.swift`, and `AppIntentsCreateListIntent.swift`
- Removed `MealPlan.self`, `MealSlot.self`, `MealIngredient.self` from the preview container schema in `UtilitiesSampleData.swift` (the models had been referenced but never implemented — ghost references that would cause compile errors)
- The meal planner moves to a separate Recipe app that will share the Supabase `recipes` / `recipe_ingredients` tables

#### Supabase Infrastructure
- **`supabase/config.toml`** — project config (ID: `puuyawhfjpttffyqfbrb`, region: eu-west-2)
- **`supabase/migrations/001_clearlist_schema.sql`** — full 14-table schema:
  - `clearlist_profiles` — user prefs; auto-created on `auth.users` insert via trigger
  - `grocery_lists` — CloudKit-backed list backup with `cloudkit_record_id`
  - `list_items` — item backup with `source` enum (manual/recipe/receipt/suggestion/siri/share)
  - `purchase_history` — receipt header backup; optional image in Supabase Storage
  - `purchase_items` — receipt line items with `raw_name`, `normalized_name`, `variant_label`, `confidence`
  - `item_variants` — learned product variants per user (drives ReceiptVariantStrip UI)
  - `budget_history` — weekly budget carryover ledger with generated `delta` column
  - `frequently_bought_together` — co-occurrence cache (alphabetically ordered pairs)
  - `recipes` — shared recipes for ClearList + future Recipe app; `share_code` for deep links
  - `recipe_ingredients` — with `grocery_category` mapped to `AisleCategory` raw values
  - `recipe_imports` — tracks imports; auto-increments `recipe.import_count` via trigger
  - `recipe_saves` — bookmarks; auto-syncs `recipe.save_count` via trigger
  - `shared_lists` — Supabase-native collaborative shopping (Phase 2 alternative to CloudKit shares)
  - `clearlist_api_usage` — rate-limiting log; service_role-only insert; 90-day auto-cleanup
  - RLS enabled on all tables; convenience views: `user_spending_summary`, `user_top_items`

#### Supabase Edge Function
- **`supabase/functions/parse-receipt/index.ts`** — Deno-based receipt parsing function:
  - Validates Supabase JWT on every request
  - 30 scans/user/day rate limit via `clearlist_api_usage` table
  - Calls `claude-sonnet-4-6` with the same structured receipt prompt
  - Returns `{receipt: {...}, scansUsedToday, scansRemaining}`
  - Anthropic API key stored as `ANTHROPIC_API_KEY` Deno env secret — never in client binary
  - Deploy: `supabase secrets set ANTHROPIC_API_KEY=sk-ant-...` then `supabase functions deploy parse-receipt`

#### iOS Supabase Client
- **`ServicesSupabaseManager.swift`** — `@MainActor` singleton, zero external dependencies:
  - Auth: `signUp`, `signIn`, `signOut`, `refreshSession` — all using Supabase REST auth API
  - Session stored as base64 JSON blob in Keychain; auto-refreshed when expired
  - `parseReceipt(imageBase64:)` — calls the Edge Function with the user's JWT
  - `fetchRecipe(shareCode:)` + `fetchIngredients(for:)` — public recipe reads (anon key)
  - `recordRecipeImport(recipeId:listId:)` — non-fatal post to `recipe_imports`
  - `backupReceipt(...)` — upserts receipt header to `purchase_history` (opt-in backup)

#### ClaudeReceiptService — Updated Routing
- New priority chain in `parse(image:)`:
  1. **Supabase Edge Function** (if `SupabaseManager.shared.isAuthenticated`)
  2. **Cloudflare Worker proxy** (if `ReceiptProxyService.isAvailable`)
  3. **Direct Anthropic API** (user's own Keychain key)
- `isConfigured` now also returns `true` when Supabase session is active

---

### Session 9 — Security, Budget Intelligence & More (2026-03-26)
- **Smart budget suggestions**: `AnalyticsService.suggestedBudget(for:in:)` — averages last 5 receipts, shown as a pill in `NewListSheet` and budget edit alert
- **Budget carryover**: `weeklyBudgetResetDate` + `budgetCarryover` on `ClearList`; `ContentView.resetPermanentListBudgetsIfNeeded()` computes weekly savings/overage
- **Auto-archive nudge**: `completedAt: Date?` on `ClearList`; `HomeView` shows a dismissible nudge card when a list stays at 100% for 30+ minutes
- **Frequently bought together**: `AnalyticsService.frequentlyBoughtTogether(with:in:)` — co-occurrence analysis across receipts; surfaced as suggestion chips in `ListDetailView`
- **API key security architecture**: Cloudflare Worker proxy (`cloudflare-worker.js`); `ReceiptProxyService.swift` on iOS; `ClaudeReceiptService` routes to proxy when proxy URL configured — raw Anthropic key never ships in the binary

---

## Known Patterns & Gotchas (Xcode 26 SDK)

### Semantic system colours
**Never** use `Color(.systemBackground)` — the Xcode 26 type checker can't resolve it. Use the static extensions in `UtilitiesExtensions.swift`:
```swift
Color.systemBackground
Color.secondarySystemBackground
Color.systemGroupedBackground
Color.systemFill
Color.systemGray3
Color.systemGray4
```
Platform bridging lives exclusively in `UtilitiesExtensions.swift` under `#if canImport(UIKit)` / `#elseif canImport(AppKit)`. Never `import UIKit` in a view file.

### iOS-only modifiers
Wrap these in `#if canImport(UIKit)`:
- `.navigationBarTitleDisplayMode(.inline)`
- `.keyboardType(.decimalPad)`
- `.pickerStyle(.navigationLink)`
- `ToolbarItem(placement: .topBarTrailing)` — use `.automatic` on macOS

### @Query + Bool SortDescriptor
`Bool` is not `Comparable` in Swift. Never do `SortDescriptor(\ClearList.isPinned)`. Split into two `@Query` properties instead.

### Set.remove() in closures
`Set.remove()` returns `Element?`, not `Void`. Discard it: `withAnimation { _ = mySet.remove(x) }`

### UIKit-dependent structs
For structs that depend on `UIKit` (e.g. services that take `UIImage`): put non-UIKit config/types outside `#if canImport(UIKit)`, extend inside:
```swift
struct MyService {
    static let someConfig = "..."
}
#if canImport(UIKit)
extension MyService {
    static func parse(image: UIImage) async throws -> ... { ... }
}
#endif
```

---

## API Key Security Architecture

### The Problem
Shipping the Anthropic API key in the app binary (even in Keychain for the *user's own* key) is fine for Xav's personal use. But for **App Store distribution**, the key must:
- Never appear in the app binary
- Not be extractable by users via proxy tools (Charles, mitmproxy)
- Rate-limit usage per device so one user can't exhaust the quota
- Reject requests that aren't receipt-image scans (prevent general Claude API abuse)

### The Solution: Cloudflare Worker Proxy

```
iPhone (ClearList)
    │
    │  POST /scan-receipt
    │  Headers: X-Device-Token: <per-install UUID>
    │  Body: { "imageBase64": "...", "mimeType": "image/jpeg" }
    │  (HTTPS — TLS terminates at Cloudflare edge)
    │
    ▼
Cloudflare Worker (cloudflare-worker.js)
    │
    ├── Validate request structure
    ├── Rate-limit: max 20 scans/device/day (KV store)
    ├── Check device token is not banned
    │
    ├── Build Anthropic API request (adds the real API key from env var)
    │
    ▼
Anthropic API
    │
    ▼
Cloudflare Worker (returns JSON to app)
    │
    ▼
iPhone — ReceiptReviewView
```

**What ships in the app binary:**
- The proxy URL (e.g. `https://receipt-proxy.yourworker.workers.dev`) — obfuscated but not secret
- A per-install UUID (generated on first launch, stored in Keychain) — identifies the device for rate limiting

**What never ships in the app binary:**
- The Anthropic API key — lives only in Cloudflare Worker environment variables

**Why Cloudflare Workers specifically?**
- Free tier: 100,000 requests/day
- KV store for per-device rate limiting
- Deployed globally in seconds
- No server to manage
- TLS is handled automatically
- Alternatives: Supabase Edge Functions, AWS Lambda, Vercel Functions — all viable

**Configuration in the iOS app:**
```
Settings → Receipt AI
  ┌────────────────────────────────────────────┐
  │  [○] Use shared AI (app default)           │  ← uses proxy URL built into app
  │  [○] Use my own API key                    │  ← enters key, stored in Keychain
  └────────────────────────────────────────────┘
```

`ReceiptProxyService.swift` handles the proxy path. `ClaudeReceiptService.swift` checks which mode is active and routes accordingly.

### Request signing (future hardening)
For stronger security, the app can sign each request with an HMAC using a shared secret. The Worker verifies the signature. This prevents replay attacks and blocks non-app clients even if someone discovers the proxy URL. Not implemented yet — worth adding before high-volume launch.

---

## Supabase Architecture

### Overview

Supabase serves as the **backend layer** for two apps: ClearList and the future Recipe App. It is **additive to CloudKit** — SwiftData + CloudKit remain the source of truth for list/item sync on Apple devices. Supabase adds:

1. **AI proxy** — Anthropic API key lives in Supabase secrets; iOS never holds it
2. **Receipt + purchase backup** — cloud backup with server-side analytics
3. **Recipe platform** — public/private recipe sharing across both apps
4. **User accounts** — opt-in auth for cross-device access outside the Apple ecosystem

### File Structure

```
supabase/
  migrations/
    001_initial_schema.sql   — All tables, indexes, RLS policies, views
    002_functions.sql        — Stored procedures (resolve_recipe_share, rate limits)
  functions/
    receipt-scan/
      index.ts               — Edge Function: Claude API proxy with rate limiting
```

### Database Schema (15 tables)

```
auth.users  (Supabase-managed)
    │
    ├── profiles             (1:1 extension — display name, tier, currency)
    │
    ├── lists                (ClearList backup — mirrors SwiftData ClearList)
    │     └── list_items     (mirrors SwiftData ListItem)
    │
    ├── receipts             (mirrors SwiftData Receipt)
    │     └── receipt_items  (mirrors SwiftData ReceiptItem)
    │
    ├── purchase_history     (mirrors SwiftData PurchaseHistory)
    ├── item_variants        (receipt scanner variant tracking per store)
    ├── receipt_scan_log     (rate limiting for AI proxy)
    │
    └── [RECIPE PLATFORM]
          recipes            (public/private/link_only)
          ├── recipe_ingredients
          ├── recipe_steps
          ├── recipe_tags
          ├── recipe_shares  (share tokens → ClearList deep links)
          ├── recipe_likes
          └── recipe_imports (audit trail when ClearList imports a recipe)
```

### Receipt Scan Pipeline (updated)

```
iPhone (ClearList)
    │
    │  POST /functions/v1/receipt-scan
    │  Headers: Authorization: Bearer <user-JWT-or-anon>
    │           X-Device-Token: <per-install UUID>
    │  Body: { imageBase64, mimeType }
    │
    ▼
Supabase Edge Function (receipt-scan/index.ts)
    │
    ├── Validate JWT (if present) → extract user_id
    ├── Rate limit: check_scan_rate_limit() — 20/user/day in Postgres
    ├── Build Anthropic request (ANTHROPIC_API_KEY from Supabase secrets)
    │
    ▼
Anthropic claude-sonnet-4-6
    │
    ▼
Edge Function — logs scan, returns structured JSON
    │
    ▼
iPhone — ReceiptReviewView
```

### Recipe Share Flow

```
Recipe App (future)
    │  User taps "Share to ClearList"
    │  → recipe_shares row created (16-byte random token)
    │  → share link: clearlist://importRecipe?token=<hex>
    │
    ▼
ClearList
    │  Receives deep link
    │  → POST /rest/v1/rpc/resolve_recipe_share { p_token: "..." }
    │  → Returns recipe + ingredients JSON
    │  → User picks a list → ingredients added as ListItems
    │  → recipe_imports row logged
```

### iOS Client (`ServicesSupabaseService.swift`)

Four namespaced enums — no third-party SDK dependency:

| Enum | Purpose |
|---|---|
| `SupabaseAuthService` | Email sign-up / sign-in, session in Keychain |
| `SupabaseReceiptProxy` | Sends images to Edge Function (replaces Cloudflare Worker) |
| `SupabaseSyncService` | Upserts lists + purchase history rows |
| `SupabaseRecipeService` | Browse public recipes, resolve share tokens |

### Setup Instructions (one-time)

1. Create a Supabase project at supabase.com
2. Open the SQL Editor and run `001_initial_schema.sql` then `002_functions.sql`
3. Create a Storage bucket named `receipts` (private) and `recipe-images` (public)
4. Deploy the Edge Function: `supabase functions deploy receipt-scan`
5. Set the secret: `supabase secrets set ANTHROPIC_API_KEY=sk-ant-...`
6. In `ServicesSupabaseService.swift`, fill in `SupabaseConfig.url` and `SupabaseConfig.anonKey`
7. Call `SupabaseAuthService.restoreSession()` in `ClearlistApp.init` or app startup

### CloudKit vs. Supabase Responsibilities

| Concern | CloudKit | Supabase |
|---|---|---|
| iPhone ↔ iPad ↔ Mac sync | ✅ Primary | — |
| Offline-first | ✅ SwiftData | — |
| Cross-platform (Android/web) | ❌ | ✅ |
| AI proxy / secret management | ❌ | ✅ |
| Server-side analytics | ❌ | ✅ |
| Recipe sharing between users | ❌ | ✅ |
| Cooperative shopping lists (multi-user, live) | ❌ | ✅ (Session 13) |
| User accounts + subscriptions | Partial | ✅ |

---

## Roadmap & Suggested Next Features

### Near-term (next 1–2 sessions)
- [x] **Barcode scanning** ✅ Session 12
- [x] **Price alerts** ✅ Session 12
- [x] **Shopping Mode: running basket subtotal** ✅ Session 12
- [ ] **Recurring list auto-archive + recreate**: When a permanent list completes a cycle, archive it and create a fresh copy with the same items unchecked
- [ ] **Widget: budget progress ring**: Show budget status directly on the home screen widget
- [ ] **Shopping Mode further improvements**: Voice read-out of next item; AirPods motion detect to auto-advance
- [ ] **HMAC request signing for Cloudflare Worker**: Prevents replay attacks before high-volume launch (see API Key Security section)

### Medium-term
- [ ] **Community recipe sharing** via Supabase
- [ ] **Family plan pricing** with Supabase Auth + RevenueCat
- [ ] **Barcode price database** — build a crowdsourced UK price index
- [ ] **Carbon footprint tracking** per item category
- [ ] **Suggested shop day**: "Based on your patterns, you usually run out of milk on Tuesday — shop Sunday"
- [ ] **Multi-currency support** (£, €, $) for travel lists
- [ ] **Siri conversational receipts**: "How much did I spend on meat last month?"
- [ ] **StoreKit In-App Purchases**: Pro tier for AI features (receipt scanning, analytics, suggestions)

### Longer-term
- [ ] **Android / web app** (SwiftUI → Compose / React; Supabase as backend)
- [ ] **Smart home integration**: Shopping list → Amazon Fresh auto-order
- [ ] **Dietitian mode**: Flag items against dietary restrictions, suggest swaps
- [ ] **Group shopping challenges**: Compete with friends to stay under budget

---

*This document is maintained by Claude Code across sessions. Update the "Last updated" date and add a new section to "Session-by-Session Change Log" whenever significant features are added.*

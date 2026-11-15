# M9e design: price check on links (M9.11, reinstated)

Design for plan §6 M9 extra 11 (`docs/plans/2026-11-holidays-itineraries-bills.md:629-634`): an on-device
"Check price now" in Item Details re-fetches the link's preview and shows the change since the link was added. No
scheduled tracking and no price-drop alerts (§9 is the design note the plan asks for). Builders implement this
without more design decisions.

**History.** The design was §3 and §4.2 of `docs/plans/designs/M9d-grocery-splits-optout-price.md` and its backend
landed in `ef3a6613`. The owner dropped it on 13 November (`fd2fc70e`), and hid the preview's price on both apps
(`f94a4a4d` iOS, `04f0bf3c` Android). On 14 November the owner asked for it back, with this choice: **link previews
show the price again.** This file restores that design, updated for the code as it is now. The backend is restored
in the same change as this file.

**Citations** are `file:line` on `local/m9e` at `05720bbf` (the feature branch after M9d and the F1 design). iOS paths
are relative to `ios/Clearlist/` unless they start with `ClearlistTests/` or `ClearlistUITests/`; Android paths are
relative to `android/`, and `…/` stands for `src/main/kotlin/com/mwbm/clearlist/<module path>/`. F1
(`docs/plans/designs/F1-owner-ui-feedback.md` §2, built on `local/f1-link`) edits `ViewsItemDetailSheet.swift`,
`ViewsListDetailView.swift` (`addLinkItem`) and their Android ports, so **the client work starts after the F1 branches
merge** (§15) and re-finds each anchor by its symbol name.

**Numbering.**
- Migration **`20261107200100_item_link_price.sql`**: the name is kept. It still sorts after every migration on every
  branch and worktree (the newest is `20261107200000_bill_extras.sql`), and nothing from `20261027120000` on has been
  released (`supabase/ROLLOUT.md`, "Step A": the dry run lists them all as pending), so no live history makes the
  number wrong. The file is byte for byte the one `ef3a6613` added.
- Room: **version 9** (`MIGRATION_8_9`). The feature branch, `local/f1-link` and `local/f1-stop` are all at 8
  (`core/database/…/ClearlistDatabase.kt:133`). If anything merges a version 9 first, take the next free one.
- API_CONTRACT invariant **39** (later merges renumbered the list; the "removed" placeholder sat at 39, and the
  invariant is back in its place).

**Edge functions: none change.** `link-preview` still returns `price {amountMinor, currency}`
(`supabase/functions/link-preview/handler.ts:148-150`, `parse.ts:263-342`): the hide-price change was client-only and
left the wire alone. Its bound, 1…9 999 999 999 minor units with ISO exponents (`parse.ts:23`, `:76`), equals
`LinkPreview.maxAmountMinor` (`ServicesLinkPreviewService.swift:49-50`; Android `LinkPreviewReply.MAX_AMOUNT_MINOR`,
`core/network/…/LinkPreviewReply.kt:64-65`), which is `ServerBounds.maxAmount` (99 999 999.99) in minor units, and its
currency rule `^[A-Z]{3}$` equals the CHECK's.

**Not in scope:** scheduled price tracking and price-drop alerts (§9); using a checked price for the item's own price
(`estimatedPrice`) or a plan's cost; converting currencies; checks from list rows, Shopping mode or widgets.

---

## 0. What changed since the M9d text

| | M9d §3 (12 November) | Now |
|---|---|---|
| Where | §3 of the grocery-splits design | this file |
| Preview card | showed the price | showed none from 13 November; **shows it again** (§5.1) |
| Item name | (no rename UI) | F1 adds a rename toast, a pencil and long-press Rename. The name is independent of the link and its price: a check never renames, a rename never touches the baseline (§2.6, §5.6) |
| Sync fields | `SyncedItemFields.linkPrice: LinkPriceBaseline?` | four flat fields, like the cost pair (§3.1, decision P7) |
| Check results | the section's `@State` | kept per link in `LinkPreviews`, in memory, so closing and reopening Item Details shows the last result and the cooldown (§4.2, P8) |
| Add-time baseline | any preview | only one fetched within the cache's 7-day freshness (§2.4, P3) |
| Symbol | `arrow.clockwise` | `arrow.triangle.2.circlepath` (Android already maps it to `ic_sym_sync`; no new icon) |
| UI tests | none (unit tests only) | a DEBUG stub of link-preview replies, two new UI tests, one flipped back (§11.3) |
| Room | "the next free version" | 9 |

---

## 1. What exists today

- **`link-preview`** (`supabase/functions/link-preview/handler.ts:85-161`) fetches a page through the SSRF guard
  (vetted addresses, TLS by hostname, 8 s, 5 MiB, 5 redirects) and returns `title`, `imageURL?`, `price?`, `icon?`.
  Quota per account: 60 per rolling hour and 300 per 24 h, every validated request counted
  (`clearlist_reserve_link_preview`, `20261107120000_item_links.sql:37-74`). **There is no server cache**: every
  request fetches the page.
- **The preview model.** iOS `LinkPreview { title; imageURL?; price: Price? {amountMinor: Int64; currency}; icon? }`
  with `validated()` (`ServicesLinkPreviewService.swift:22-97`); Android `core/network` `LinkPreview` with the same
  rules (`LinkPreviewReply.kt:52-65`). The cache keeps the price (`LinkPreviewCache.Entry`,
  `ServicesLinkPreviewService.swift:118-193`; Android `core/data/…/LinkPreviewCache.kt`).
- **`LinkPreviews`** (`ServicesLinkPreviewService.swift:200-389`; Android `core/data/…/LinkPreviews.kt:34-181`):
  memory, then cache files (`<sha256>.json`, 300 files, fresh for 7 days, `LinkPreviewCache.freshFor`, `:141-142`),
  then the network. `load` answers a fresh entry with no network, joins in-flight loads and answers a stale entry at
  once while it refreshes (`:258-264`); `within` waits up to a limit (`:269-290`); `resolve` backs off 1 h after an
  unavailable answer, 5 min offline, and at least 60 s account-wide after a 429 (`:327-358`). `fetchedAt` is private
  (`:228`). Signed out, nothing is fetched (`isSignedIn`, `:211`, `:331`).
- **Item Details' Link section** (`ViewsItemLinkSection.swift:13-215`; Android `feature/itemdetail/…/LinkSection.kt:73-145`)
  shows add/edit/open/copy/remove and the preview card (`:191-193`; Android `:336`). Since 13 November the card shows
  the picture and title and no price (`LinkPreviewCard`, `:217-260`; Android `:368-391`), pinned by
  `ClearlistUITests.testLinkPreviewCardShowsItsPicture` (`ClearlistUITests.swift:575-597`), `LinkSectionScreenTest`
  ("the preview card shows the title and no price, and opens the page") and `LinkSourcesTest`.
- **The add bar** (`addLinkItem`, `ViewsListDetailView.swift:1732-1762`; Android `ListDetailViewModel.addLinkItem`,
  `feature/listdetail/…/ListDetailViewModel.kt:1243-1263`) waits up to 3 s for the title, inserts the item
  (`insertItem`, `:1633-1694`), and renames it once from a late title (`LinkItemNaming.lateName`). F1 adds the
  "Named from the link" toast after the insert.
- **Nothing durable holds the price the page had when the link was added.**

## 2. The starting price (baseline)

### 2.1 The type

iOS `UtilitiesLinkPrice.swift` (new); Android `core/model/…/LinkPriceBaseline.kt` (new):

```swift
nonisolated struct LinkPriceBaseline: Hashable, Codable, Sendable {
    var amountMinor: Int64      // 1…LinkPreview.maxAmountMinor (9_999_999_999)
    var currency: String        // ^[A-Z]{3}$
    var at: Date                // when the price was read, whole seconds
    var key: String             // LinkPriceBaseline.key(link)

    /// The first 16 lowercase hex digits of SHA-256(UTF-8 of the link as stored): the preview cache's key cut short.
    static func key(_ link: String) -> String          // String(LinkPreviewCache.key(link).prefix(16))
    /// True only for a link whose key is this one's; never for nil.
    func applies(to link: String?) -> Bool
    /// All four within bounds (ServerBounds.linkPrice), else nil: never part of one.
    static func bounded(minor: Int64?, currency: String?, at: Date?, key: String?) -> LinkPriceBaseline?
    /// From a validated preview's price, read at `fetchedAt` (cut to whole seconds), for `link`; nil without a price.
    static func from(_ price: LinkPreview.Price?, link: String, fetchedAt: Date) -> LinkPriceBaseline?
}
```

Android: `data class LinkPriceBaseline(val amountMinor: Long, val currency: String, val at: Instant, val key: String)`
with the same companion functions; `key` uses `MessageDigest` as `LinkPreviewCache.key` does
(`core/data/…/LinkPreviewCache.kt:61-63`), lowercase hex, pinned on ART through `:compat:device`. `core/model` can't
see `core/network`, so Android's `from` takes the amount and the code rather than a `LinkPreview.Price`.

**Key vectors** (`LinkPriceTests.baselineKeyIsTheLinksHashPrefix`; the backend test pins the same three):

| Link | Key |
|---|---|
| `https://www.johnlewis.com/le-creuset-casserole/p123` | `427696a74965f92b` |
| `https://shop.example/p/1?colour=red` | `895027d47b2066f6` |
| `https://example.com/` | `0f115db062b7c0dd` |

### 2.2 Bounds

`ServerBounds` (iOS `ServicesSharedListItemMerge.swift:16`; Android `core/common/…/ServerBounds.kt`) gains:
- `linkPriceKeyLength = 16` (Android `LINK_PRICE_KEY_LENGTH`);
- `linkPrice(minor:currency:at:key:) -> LinkPriceBaseline?`: all four, or nil. `minor` in 1…`LinkPreview.maxAmountMinor`;
  `currency` exactly three ASCII capitals (not uppercased: it only ever comes from a validated preview or the server);
  `at` through `epochSeconds` (a non-finite or out-of-range date is nil); `key` exactly 16 of `0-9a-f`.
  `LinkPriceBaseline.bounded` calls it.

### 2.3 Where it's stored

- **iOS `ListItem`** (`ModelsListItem.swift`, after `link`, `:43-46`): `linkPriceMinor: Int64? = nil`,
  `linkPriceCurrency: String? = nil`, `linkPriceAt: Date? = nil`, `linkPriceKey: String? = nil`. Optional with nil
  defaults, never in `init`, never a stored enum: older builds keep decoding (the SwiftData rule). A computed
  `linkPriceBaseline: LinkPriceBaseline? { get set }` reads them through `bounded` and writes all four (or four nils).
  The doc comment names the CloudKit owner step: deploy `CD_linkPriceMinor`, `CD_linkPriceCurrency`, `CD_linkPriceAt`
  and `CD_linkPriceKey` on `CD_ListItem` to Production before a build with them ships (§13).
- **Copies keep it with the link**: `ListTemplates.copy(of:)` (`ModelsList.swift:599-622`, after `copy.link`);
  Android `Shopping.copyOf` (`core/features-logic/…/Shopping.kt:296-320`). Templates, archives, account copies and
  `TripTreeEdits.movePlan` carry the same link, so the same key.
- **Android `ListItem`** (`core/model/…/ListItem.kt:43-46`): `val linkPrice: LinkPriceBaseline? = null`.
  `ListItemEntity` (`core/database/…/entity/ListEntities.kt:129-174`) gains four nullable columns `linkPriceMinor`
  (Long), `linkPriceCurrency`, `linkPriceAt` (Instant, stored as TEXT through `ColumnConverters`, as `crossedOutAt`)
  and `linkPriceKey`, mapped through `LinkPriceBaseline.bounded` both ways (the two mappers at `:323-342`, `:374-398`).
- **Room version 9**, `ClearlistMigrations.MIGRATION_8_9`, written from the exported `schemas/…/9.json`:
  `ALTER TABLE \`list_items\` ADD COLUMN \`linkPriceMinor\` INTEGER`, then `linkPriceCurrency` TEXT, `linkPriceAt`
  TEXT, `linkPriceKey` TEXT; `ClearlistDatabase.VERSION = 9`; `all` gains it. Every existing item reads as having no
  baseline.
- **Server**: the four `list_items` columns of §10.

### 2.4 When it's written

Only these three, and only on an item this person can edit (`!isReadOnly`: not a viewer's copy, not
`forceReadOnly`, available in the context). A baseline is never written on a passive view: opening Item Details,
rows priming previews, a stale preview's background refresh and realtime all write nothing.

1. **The add bar** (`addLinkItem`). The 3 s preview has a price and its fetch is fresh
   (`LinkPreviews.fetchedAt(link)` within `LinkPreviewCache.freshFor` of now): the item is inserted with
   `LinkPriceBaseline.from(price, link: link, fetchedAt: fetchedAt)`, so its first push carries it
   (`insertItem` gains `linkPrice: LinkPriceBaseline? = nil`, set before `SharedListSyncEngine.itemAdded`). When no
   preview came within 3 s, the existing late task (`:1744-1760`) also sets the baseline when the late preview has a
   price, the item's link is still `link`, and the item has no applicable baseline, **independently of the rename**:
   `lateName` returning nil (the person renamed it, F1) no longer ends the task. One write, one `pushItem`. A stale
   cached preview (older than 7 days) saves nothing at add; the first check does (rule 3).
2. **The Link section, on commit** (`commit`, `ViewsItemLinkSection.swift:117-130`; Android `ItemDetailViewModel.setLink`,
   `feature/itemdetail/…/ItemDetailViewModel.kt:529-536`). `.set(l)` with a link different from the stored one also
   sets the baseline to nil in the same write; `.clear` and Remove Link (`:176-179`) clear it too. The section
   remembers `committedLink = l` (iOS `@State`; Android a view-model field). When its load (`.task(id: link)`, `:39-41`;
   Android `link.collect`, `:258-263`) returns a preview with a price, for `committedLink == link`, with a fresh fetch
   and no applicable baseline, it writes `LinkPriceBaseline.from(price, link:, fetchedAt:)`. Android re-checks against
   the stored row inside `edit`.
3. **Check Price Now** with a price and no applicable baseline (§4): the checked price becomes the baseline, `at` = the
   check's fetch time.

A pure helper decides rules 1–3 so they're unit-tested away from the views:
`LinkPriceRules.toSave(price:link:fetchedAt:now:existing:itemLink:isEditable:) -> LinkPriceBaseline?`
(nil when not editable, no price, the fetch isn't fresh, `itemLink != link`, or `existing` already applies).

### 2.5 Applies, and stale

A baseline **applies** when its key is `key(item.link)`. One whose key isn't (an older app changed the link without
knowing about the baseline, or a check for the old link raced a link change on another device) is **stale**: it's
ignored everywhere (no "Price when added" line; `compare` treats it as nil) and replaced by the next write of §2.4.
An item without a link has no applicable baseline. That's why there's no trigger and no CHECK tying the columns to
`link` (P2): a CHECK would refuse an older app clearing a link.

### 2.6 When it's cleared, and when it isn't

- **Cleared** (four nils, in the same write as the link): this release changing the link to a different one, clearing
  it, or Remove Link, on either app.
- **Not cleared**, because the link and its key don't change: renaming (F1's pencil, toast and long-press Rename),
  ticking, crossing out, assigning, a due date, moving a plan, copying, a check that finds another currency or no
  price. The name is independent of the link and its price: the baseline is keyed on the link, never the name.
- **Left stale, harmlessly**: an older app's link change; `fitServerBounds` dropping a link the server would refuse
  (`ServicesSharedListItemMerge.swift:344-345`; no link, so it can't apply).

## 3. Sync

### 3.1 iOS (`ServicesSharedListItemMerge.swift`, `ServicesSupabaseManager.swift`)

The link price is one merge group, handled like the plan cost pair (`:436-437`, `:563-566`, `:581`, `:594-596`, `:700`).
- **`SyncedItemFields`** (`:393-438`) gains four flat fields with nil defaults: `linkPriceMinor: Int64?`,
  `linkPriceCurrency: String?`, `linkPriceAt: Int?` (whole epoch seconds, like `checkedAt`), `linkPriceKey: String?`.
  Both initialisers (`:440-462` from the model, `:485-510` from a remote row) set them through
  `ServerBounds.linkPrice`, so a remote value is re-bounded and can't look like a local edit. Journals written before
  decode all four as nil (synthesised `Decodable` uses `decodeIfPresent` for optionals), like `link`.
- **Three-way merge** (`merging`, `:514-568`): when any of the four differs from base, the local four win whole: never
  one member's amount with another's currency or key.
- **Full rows** (`fullBodyFields`, `:624-638`): the four only once set (a `linkPriceColumns` helper, like
  `costColumns`). `optionalColumns` (`:607-614`) gains `"link_price_minor", "link_price_currency", "link_price_at",
  "link_price_key"` with the comment `// 20261107200100 (link price): ROLLOUT pushes it before either app ships`, so
  sole-writer rows (the first share, the personal backup) send all four, `null` when unset (`soleWriterBodyFields`,
  `:643-647`). Bulk upserts keep going one POST per column group (`SupabaseManager.columnGroups`,
  `ServicesSupabaseManager.swift:1786`; invariant 15).
- **Patches** (`changes(since:)`, `:664-704`): the four together whenever the group differs; clearing sends four
  explicit `null`s. `link_price_at` goes as a whole-second UTC `Z` string (`SupabaseTimestamp.string`), the amount as a
  JSON integer.
- **Apply** (`apply(to:)`, `:706-748`) writes the four when they differ.
- **`RemoteListItem`** (`ServicesSupabaseManager.swift:427-525`): `linkPriceMinor: Int64? = nil` (bigint, a JSON
  number), `linkPriceCurrency`, `linkPriceAt` (a timestamp string, parsed with `SupabaseTimestamp.parse`),
  `linkPriceKey`, with `CodingKeys` `link_price_minor`, `link_price_currency`, `link_price_at`, `link_price_key`.
  Servers before `20261107200100` send none of them.
- **`fitServerBounds`** (`:333-366`) brings the group within `ServerBounds.linkPrice` (all four or none).
- Edits reach the server as today: `pushItem` from the add bar's paths, and the `ModelContext.didSave` observer for
  Item Details (`ServicesSharedListSyncEngine.swift:1410-1492`), which diffs against the base and sends one PATCH with
  `link` and the four columns together when both changed.

### 3.2 Android (`core/sync`, `core/network`)

`SyncedItemFields` (`core/sync/…/SyncedItemFields.kt:20-70`) gains the same four flat fields (`linkPriceMinor: Long?`,
`linkPriceCurrency: String?`, `linkPriceAt: Long?` whole seconds, `linkPriceKey: String?`, all `= null`, so the
`@Serializable` journals written before decode them as null); `merging` (`:75-135`) takes the group whole;
`fullBodyFields` (`:176-204`) adds it once set; `OPTIONAL_COLUMNS` (`:314-337`) gains the four with the same comment;
`changes` (`:216-256`) sends the four together, nulls to clear; `applyTo` (`:258-302`) maps them into
`ListItem.linkPrice` through `LinkPriceBaseline.bounded`; `from(item)` and `from(remote)` bound them.
`RemoteListItem` (`core/sync/…/RemoteListItem.kt`) gains `@SerialName("link_price_minor") val linkPriceMinor: Long? =
null` and the other three. Android's merge groups are iOS's (SYNC_SPEC §4).

### 3.3 Realtime and permissions

Realtime sends whole rows (no column list), so the columns arrive with no binding change. RLS is `list_items`' own:
owners and editors write, viewers and strangers can't (a viewer's PATCH matches no row, an insert is `42501`). The
apps never send the group from a viewer: the writes of §2.4 are guarded by `!isReadOnly`, and a viewer's journal never
holds a baseline edit.

## 4. Check Price Now

### 4.1 `LinkPreviews.check(_ link: String) async -> LinkPriceFetch`

iOS `ServicesLinkPreviewService.swift`; Android `LinkPreviews.check(link): LinkPriceFetch` (suspending).

```swift
nonisolated enum LinkPriceFetch: Equatable, Sendable {
    case preview(LinkPreview, fetchedAt: Date)
    case rateLimited(until: Date)
    case coolingDown(until: Date)
    case unavailable
    case offline
    case signedOut
}
```

In order:
1. Signed out → `.signedOut`, no request (the button is hidden anyway).
2. The account's 429 backoff (`rateLimitedUntil`, `:234`) still running → `.rateLimited(until)`, no request.
3. A check of this link got a page answer (`.preview` or `.unavailable`) less than **60 s** ago → `.coolingDown(until)`,
   no request.
4. A load of the link is in flight (`inFlight[link]`) → wait for it. If it stored a network answer after the tap
   (`fetchedAt[link] >= tapped`), that preview is the check's answer. Otherwise re-run step 2, then go on.
5. Otherwise **one** `fetch(link)` now, registered in `inFlight[link]` so passive loads join it, **bypassing** the
   7-day freshness and the link's own `unavailable` and `offline` backoffs (a person asked). The answer is handled
   exactly as `resolve` handles it (`:332-345`): a preview is stored and written to the cache (so the card and rows
   update), a 429 sets the account backoff (≥ 60 s), and failures set the link's backoffs for passive loads.
6. The answer is recorded (§4.2).

New accessors: `fetchedAt(_ link:) -> Date?` (the private map, read-only), `canFetch: Bool` (`isSignedIn()`, or the UI
test stub of §11.3), and `lastCheck(_ link:) -> LinkPriceCheckRecord?`.

**Server side unchanged.** A check is one ordinary `link-preview` request and one unit of the 60/h and 300/24 h quota;
there's no server cache to bypass. The abuse limits are the account quota (shared with previews), the 60 s per-link
cooldown, one request in flight per link, the SSRF guard and 8 s deadline, and no retry without a tap.

### 4.2 The last check, per link, in memory

`LinkPreviews` keeps `lastChecks: [String: LinkPriceCheckRecord]` (observed; Android a `StateFlow<Map<…>>`), never on
disk, cleared when the app process ends:

```swift
struct LinkPriceCheckRecord: Equatable, Sendable {
    var at: Date                  // when the answer came
    var fetch: LinkPriceFetch     // never .coolingDown or .signedOut
    var startsCooldown: Bool      // true for .preview and .unavailable (the page was asked for); false for .offline, .rateLimited
}
```

The cooldown ends at `at + 60 s` when `startsCooldown`. Closing and reopening Item Details shows the last result and
keeps the button disabled until then; two items with the same link share the record, and each compares it with its
own baseline.

### 4.3 `LinkPriceCheck.compare(baseline:link:current:) -> Comparison`

Pure (iOS `UtilitiesLinkPrice.swift`; Android `core/features-logic/…/LinkPriceCheck.kt`):

```swift
enum Comparison: Equatable {
    case lower(by: Int64, was: LinkPriceBaseline)
    case higher(by: Int64, was: LinkPriceBaseline)
    case same(was: LinkPriceBaseline)
    case firstPrice                          // a price, and no applicable baseline
    case otherCurrency(was: LinkPriceBaseline)
    case noPrice(was: LinkPriceBaseline?)    // the page had no price (an applicable baseline is shown with it)
}
```

Vectors (`LinkPriceTests.priceComparisonVectors`; L = the John Lewis link, B = GBP 23900, key(L), 2026-10-03T09:41:00Z):

| Baseline | Link | Current | Result |
|---|---|---|---|
| B | L | GBP 19900 | `lower(by: 4000, was: B)` |
| B | L | GBP 25100 | `higher(by: 1200, was: B)` |
| B | L | GBP 23900 | `same(was: B)` |
| nil | L | GBP 19900 | `firstPrice` |
| B | `https://example.com/` | GBP 19900 | `firstPrice` (stale key) |
| B | L | EUR 22900 | `otherCurrency(was: B)` (the baseline is kept) |
| B | L | nil | `noPrice(was: B)` |
| nil | L | nil | `noPrice(was: nil)` |
| B | nil | GBP 19900 | `firstPrice` (no link applies; the button isn't shown without one) |

On `firstPrice` for an editable item, the section writes `LinkPriceBaseline.from(price, link:, fetchedAt:)` through
`LinkPriceRules.toSave`. Nothing else in a check writes anything: never the name (even one never touched since the add
bar named it: `LinkItemNaming.lateName` runs only in the add bar's late task), never `estimatedPrice`, never a plan's
`costMinor`/`currency`.

## 5. UI (iOS `ViewsItemLinkSection.swift`; Android `LinkSection.kt`)

### 5.1 The preview card shows the price again (undoes `f94a4a4d` and `04f0bf3c`)

- iOS `LinkPreviewCard` gets back `let accentColor: Color` and, after the title,
  `if let price = preview.price { Text(MinorUnits.text(price.amountMinor, code: price.currency)).font(.app(size: 15, weight: .semibold)).foregroundStyle(accentColor) }`;
  the call site passes `accentColor` again (`:191-193`); the doc comments say "picture, title and price" again. The
  card's combined VoiceOver label reads the price.
- Android `LinkPreviewCard` gets back `accent: Color` and
  `preview.price?.let { price -> BasicText(MinorUnits.text(price.amountMinor, price.currency), style = appText(15f, accent, FontWeight.SemiBold)) }`
  after the title; `LinkRow` passes `accent` (`:336`).
- Tests flip back on purpose: `testLinkPreviewCardShowsItsPicture` asserts the card's label contains `24.99` and
  `app.staticTexts["£24.99"]` exists; `LinkSectionScreenTest` "the preview card shows the title and price, and opens
  the page" asserts `£239.00` is displayed; `LinkSourcesTest` drops its two "shows no price" pins and pins the price
  line on both cards (`MinorUnits.text(price.amountMinor, code: price.currency)` and `.foregroundStyle(accentColor)` in
  the Swift card, `MinorUnits.text(price.amountMinor, price.currency)` in the Kotlin one). The five Android link
  screenshots (`feature/itemdetail/src/test/screenshots/link/*-light.png`) are re-recorded with the price line, as a
  deliberate visual change listed in the commit.

### 5.2 The price block

`ItemLinkSection` gains `@Binding var baseline: LinkPriceBaseline?` (the sheet passes
`editableBinding(\.linkPriceBaseline)`, next to `editableBinding(\.link)` at `ViewsItemDetailSheet.swift:102`, so a
read-only sheet can't write it whatever the section does). In the "has a link" state (`linkRow`, `:135-195`), below
the preview card (or below the link row when there's no card), a `LinkPriceBlock` (VStack, leading, spacing 8). All
text is `.font(.app(size: 15 or 13))`, wraps, and never truncates.

The block shows when the item has a link, isn't being edited, and either a baseline applies or `canFetch`.

| Part | When | UI |
|---|---|---|
| Baseline line | a baseline applies and there's no record for this link | `Price when added: £239.00 on 3 Oct 2026` (13 pt, secondary, id `item-link-price-baseline`) |
| Result | a record exists for this link (§4.2) | the texts of §5.3, `.accessibilityElement(children: .combine)`, id `item-link-price-result`; for a `.preview` answer, then `Checked at 14:05` (13 pt, secondary) |
| Button, idle | `canFetch` | `Label("Check Price Now", systemImage: "arrow.triangle.2.circlepath")` in the "Add Link" style (`:52-64`: 15 pt medium, accent, full width, 14 pt vertical padding, the accent at 8% in a 12 pt rounded rectangle), id `item-link-check-price` |
| Button, checking | a check of this link is running | disabled; its label a `ProgressView` and `Checking price…`, id `item-link-price-checking` |
| Button, cooling down | `record.startsCooldown` and `now < record.at + 60 s` | disabled, label unchanged; it re-enables at the end (a `.task(id: record?.at)` that sleeps until then) |

Viewers and read-only sheets see the same block (§5.5). The block is hidden while the link field is being edited.

### 5.3 Result texts

Amounts are `MinorUnits.text(_, code:)`; dates `Date.FormatStyle(date: .abbreviated, time: .omitted)` ("3 Oct 2026"),
times through the app's shared `TripText.time` (the weather strip's style, "14:05", "00:17"), in the device's zone and
locale: iOS `LinkPriceText.time` = `TripText.time(_:zone:locale:)`; Android `TripText.time(at, zone, locale, use24Hour)`
with `DateFormat.is24HourFormat(context)`, as Item Details' due time (*updated after the T5 review, 15 November*: the
locale's short style had given "0:17" in en-GB, and the 14:05 pins could not tell the two apart). Dates stay
`MEDIUM` (`ofLocalizedDate`); the tests pin en-GB and 12/24 h. A pure `LinkPriceText` (iOS `UtilitiesLinkPrice.swift`; Android `core/features-logic`) builds every string.

| Answer | First line (15 pt semibold) | Second line (13 pt) |
|---|---|---|
| `lower` | `Now £199.00` | `£40.00 less than when added`, `theme.text`, with `arrow.down` in the accent colour |
| `higher` | `Now £251.00` | `£12.00 more than when added`, with `arrow.up`, both in `Color.warningText` |
| `same` | `Now £239.00` | `Same as when added` |
| `firstPrice`, editable | `Now £199.00` | `Saved as the starting price.` (and the baseline is written) |
| `firstPrice`, read-only | `Now £199.00` | `No starting price was saved for this link.` |
| `otherCurrency` | `Now €229.00` | `The price was in GBP when added, so it can't be compared.` |
| `noPrice` | `No price found on the page.` | with a baseline: `It was £239.00 when added on 3 Oct 2026.` |

The words carry the meaning; colour and arrows only repeat it. "Saved as the starting price." is shown for the
presentation in which the save happened (the section's `@State savedStartingPrice`); reopened later, the same record
compares as `same`.

### 5.4 Offline and failure states

| What happened | Shown | Button | Writes |
|---|---|---|---|
| A preview with a price | §5.3, then `Checked at 14:05` | disabled for 60 s | the baseline only on `firstPrice`, editable |
| A preview without a price | `No price found on the page.` (+ the baseline sentence), `Checked at 14:05` | disabled for 60 s | nothing |
| A server answer without a preview (any 4xx or 5xx but 429, a 504, an unreadable 200): `.unavailable` | `Couldn't check the price. Try again later.` | disabled for 60 s | nothing; the link's passive 1 h backoff |
| No answer (offline, the 12 s client timeout): `.offline` | `You're offline. Try again when you're connected.` | enabled at once | nothing; the passive 5 min backoff |
| A 429, or the account's backoff still running: `.rateLimited(until)` | `Too many checks. Try again in 3 min.` (minutes rounded up, at least 1) | enabled; a tap before `until` answers again at once, with no request | nothing; the account backoff (≥ 60 s) |
| A tap during the cooldown | can't happen (the button is disabled); `.coolingDown` keeps the last result | disabled | nothing |
| Signed out | only the baseline line, if any | hidden | nothing |

### 5.5 What viewers see

A viewer (`isSharedViewer`) and a read-only sheet (`forceReadOnly`, an archived trip's plan) see the Link section only
when the item has a link (as today), the card with its price, the baseline line when a baseline applies, and Check
Price Now. Their check is a request like anyone's, inside their own quota, and writes nothing: `firstPrice` reads `No
starting price was saved for this link.` Members on any device see the same "Price when added" because the baseline
syncs; an item on a personal list carries it through CloudKit (iOS) and the personal backup.

### 5.6 With F1's rename

The rename toast, the pencil (`item-name-edit`) and long-press Rename change only the name; the block, its baseline
and its last result are unchanged by a rename. Opening "for rename" focuses the name field; the block still renders
below the card. The toast's text stays "Named from the link" (it never mentions a price). A check never renames the
item, even when the refreshed preview has a new title: the card shows the new title, the item keeps its name.

### 5.7 Accessibility

When a check finishes, the result's text is announced (iOS `AccessibilityNotification.Announcement`; Android
`liveRegion = LiveRegionMode.Polite` on the result block). *Updated after the T5 review, 15 November:* the announcement
is `LinkPriceText.announcement`, the same text on both platforms and the same words the result shows, including
"Checked at …" (a live region can't announce less than its node says); Android's content description uses the same helper.
The joiner drops a part's own full stop before the next sentence, so "page." never doubles. The button's label is the text shown. The arrows are
decorative (`accessibilityHidden`; Android `contentDescription = null`). Dynamic Type and font scale 2.0: the block
stacks and wraps; Android adds a screenshot at 2.0.

### 5.8 Android

`LinkSection` gains the block's state as parameters (`ItemDetailUiState.linkPrice: LinkPriceUi?`: the baseline text,
the record's texts, `checking`, `coolingDownUntil`, `canCheck`) and `onCheckPrice: () -> Unit`;
`ItemDetailViewModel.checkPrice()` calls `linkPreviews.check(link)`, compares, and on `firstPrice` writes through
`edit` (re-checked against the stored row). `ItemDetailSheet.kt:350` passes them. testTags equal the iOS identifiers.
The symbols are `arrow.triangle.2.circlepath` → `ic_sym_sync`, `arrow.down` → `ic_sym_arrow_downward`, `arrow.up` →
`ic_sym_arrow_upward` (all in `core/designsystem/…/icon/SfSymbolDrawables.kt`).

## 6. Strings and identifiers

| iOS text | Android name (`feature/itemdetail`) |
|---|---|
| `Check Price Now`, `Checking price…` | `item_link_check_price`, `item_link_checking_price` |
| `Price when added: %@ on %@` | `item_link_price_when_added` (`%1$s`, `%2$s`) |
| `Now %@`, `%@ less than when added`, `%@ more than when added`, `Same as when added` | `item_link_price_now`, `item_link_price_lower`, `item_link_price_higher`, `item_link_price_same` |
| `Saved as the starting price.`, `No starting price was saved for this link.` | `item_link_price_saved`, `item_link_price_no_baseline` |
| `The price was in %@ when added, so it can't be compared.` | `item_link_price_other_currency` |
| `No price found on the page.`, `It was %@ when added on %@.` | `item_link_price_none`, `item_link_price_was` |
| `Couldn't check the price. Try again later.`, `Too many checks. Try again in %d min.`, `You're offline. Try again when you're connected.` | `item_link_price_failed`, `item_link_price_rate_limited` (`%1$d`), `item_link_price_offline` |
| `Checked at %@` | `item_link_price_checked_at` |

Identifiers and testTags: `item-link-check-price`, `item-link-price-checking`, `item-link-price-baseline`,
`item-link-price-result`. The card keeps `item-link-preview`.

## 7. Old clients

- Builds before this release never send or read the columns. Their full rows leave them out (merge-duplicates updates
  only the columns sent), so a baseline survives their edits; a link they change leaves a stale baseline, which the
  key makes harmless. An older viewer sees no price block at all.
- An older iOS build on the same iCloud ignores the four CloudKit fields, and CloudKit keeps them.
- Older builds still hide the card's price (they have `f94a4a4d`/`04f0bf3c`); only the UI differs.

## 8. Compliance (plan §9)

On demand only: nothing runs without a tap, nothing is scheduled, no alert is sent, and the request is the same single
page fetch a preview makes (identified User-Agent, no cookies, the user's language; M1 §3.3). No new data category:
the baseline is a public price on an item the members already share. The privacy policy gains one sentence (§12).

## 9. Design note: scheduled price tracking and price-drop alerts (not built)

The plan defers these until the owner signs off (plan §6 M9.11, §9). What a later build would be, and why it needs
sign-off first:

- **Shape, for later:** a server table `link_watches (item_id, user_id, link, baseline, last_checked_at,
  next_check_at)` with RLS for the watcher; a scheduled job (pg_cron calling an Edge function) that re-reads each
  watched link through the existing `link-preview` fetch and parser at most once a day, with a global daily cap,
  per-host spacing and `robots.txt` honoured; a per-item opt-in "Tell me when the price drops" and a push through
  `list-notify`'s transport; watches deleted with the item, the link or the account.
- **Why it's different in kind from Check Price Now:** our servers would fetch retailers' pages repeatedly and
  automatically, on nobody's tap, and keep a record of who watches what. That moves ClearList from "a browser visit
  on the user's behalf" to systematic automated collection.
- **What the owner needs legal sign-off on:**
  1. **Retailers' terms of use.** Many prohibit automated access, scraping or price monitoring. A review should decide
     whether to watch only sites whose terms and `robots.txt` allow it, or to use official feeds or affiliate APIs,
     whose own terms set how prices may be cached and shown.
  2. **UK database right and copyright.** Repeated, systematic extraction of even small parts of a retailer's product
     database, and storing product titles and images, can raise database-right and copyright questions that a single
     on-demand preview doesn't.
  3. **Personal data (UK GDPR).** A watch list is personal data about a user's purchase interests: lawful basis,
     privacy-policy text (`web/src/pages/Legal.tsx`), retention, deletion with the account, and the Play Data Safety
     and App Privacy entries.
  4. **Notifications.** Apple's App Review Guideline 4.5.4 limits push notifications used for promotions and needs
     explicit opt-in for them; whether price-drop alerts count, and Google Play's equivalent, should be confirmed.
  5. **Accuracy and consumer law.** A wrong "price dropped" alert could mislead; the copy, the timestamp shown and a
     "check before buying" label need approval.
  6. **Operations.** Egress costs, retailers blocking the Edge function's addresses (which would also break previews),
     and a kill switch.

## 10. Migration: `supabase/migrations/20261107200100_item_link_price.sql` (restored)

```sql
ALTER TABLE public.list_items
  ADD COLUMN link_price_minor bigint
    CONSTRAINT list_items_link_price_range CHECK (link_price_minor BETWEEN 1 AND 9999999999),
  ADD COLUMN link_price_currency text
    CONSTRAINT list_items_link_price_currency_format CHECK (link_price_currency ~ '^[A-Z]{3}$'),
  ADD COLUMN link_price_at timestamptz
    CONSTRAINT list_items_link_price_at_finite CHECK (isfinite(link_price_at)),
  ADD COLUMN link_price_key text
    CONSTRAINT list_items_link_price_key_format CHECK (link_price_key ~ '^[0-9a-f]{16}$'),
  ADD CONSTRAINT list_items_link_price_whole CHECK (
    (link_price_minor IS NULL) = (link_price_currency IS NULL)
    AND (link_price_minor IS NULL) = (link_price_at IS NULL)
    AND (link_price_minor IS NULL) = (link_price_key IS NULL));
```

(The file's header comment says why.) Non-destructive, step A; it changes no rows, and RLS, grants, the realtime
publication and every function are unchanged. Re-checked on 14 November after M8, M9a–M9d: no function, view or
trigger lists `list_items` columns (`grep` of every migration for `INSERT INTO public.list_items`, `row_to_json` and
`list_items (`; only `plan_votes`' foreign key and a join name the table).

## 11. Tests (names are the contract; Android uses the same names as sentences)

### 11.1 Backend (restored with this design; PGlite, no network)

`supabase/tests/list-item-link-price.test.mjs`:
1. `the four link price columns are all or none, bounded, and need nothing else`
2. `owners and editors write the baseline, viewers can't; an older app's full row without the columns keeps it`
3. `clearing a link leaves the baseline, which the apps ignore by its key` (documents the no-CHECK decision)

`full-schema.test.mjs`'s app-surface test PATCHes the group whole (with the key of its link), and its rollout-order
test needs the file in ROLLOUT's step A list.

### 11.2 iOS unit (Swift Testing, `@MainActor @Suite`)

- `ClearlistTests/LinkPriceTests.swift` (new), with `LinkPreviewTests`' stubbed `LinkPreviews` (`previews(directory:)`,
  `LinkPreviewTests.swift:34`) and a controllable `now`:
  - model and rules: `baselineKeyIsTheLinksHashPrefix`, `priceComparisonVectors`, `aStaleBaselineForAnotherLinkIsIgnored`,
    `boundsTakeAllFourOrNone`, `onlyAFreshPreviewSavesABaseline`, `copiesKeepTheBaselineWithTheLink`;
  - checks: `checkBypassesFreshnessButNotTheRateLimit`, `checksCoolDownPerLinkAfterANetworkAnswer`,
    `anOfflineCheckCanBeRetriedAtOnce`, `aCheckJoinsALoadInFlight`, `theLastCheckIsKeptForTheLink`,
    `aCheckStoresThePreviewForTheCardAndRows`;
  - writes: `addingALinkSavesItsFirstPrice`, `aLatePreviewSavesThePriceForTheSameLinkOnly`,
    `aLatePriceIsSavedEvenAfterARename`, `changingOrRemovingTheLinkClearsTheBaseline`, `viewersCheckButNeverSave`,
    `passiveViewsNeverWriteABaseline`, `renamingKeepsTheBaseline`, `aCheckNeverRenamesTheItem`;
  - text: `resultTextsReadAsDesigned` (every row of §5.3 and §5.4 in en_GB, including `Too many checks. Try again in 1
    min.` for 10 s left and `3 min.` for 2 min 1 s).
- Sync (`ClearlistTests/ItemLinkTests.swift`, which holds the link's `SyncedItemFields` tests; `SoleWriterRowsTests`;
  `OfflineItemJournalTests`): `linkPriceMergesAsOneGroup`, `linkPriceGoesInFullRowsOnlyOnceSet`,
  `soleWriterRowsSendLinkPriceNulls`, `remoteRowsBringTheBaseline`, `journalsWithoutLinkPriceDecode`,
  `aLinkChangeAndItsClearedBaselineGoInOnePatch`.

### 11.3 iOS UI tests and the seam

**The seam** (DEBUG only, in `ServicesLinkPreviewService.swift` beside `UITestLinkPreviewSeed`, `:522-567`):
`-clearlist.uiTestLinkPriceReplies "<reply>,<reply>,…"` makes `LinkPreviews.shared` (now built in a closure that
checks the launch argument first) a stubbed instance: no cache directory (so no file from an earlier run is read or
written), `isSignedIn` true (so the add bar previews and `canFetch` is true while signed out), and a `fetch` that
answers only `https://www.example.com/kettle`, one reply per call in order (the last repeats); any other link is
`.unavailable`. Replies: an integer `n` is a preview titled `Kettle 1.7L` with price GBP `n` and no picture; `none` a
preview with no price; `unavailable`; `offline`; `limited` (`.retryAfter(180)`). Nothing reaches the network.

**Tests** (`ClearlistUITests/ClearlistUITests.swift`, signed out with `-clearlist.skippedAuth YES`, a new grocery list,
the link typed into the add bar as the existing link tests do; the F1 toast may be on screen and is left alone):
- `testCheckPriceNowShowsTheDropSinceTheLinkWasAdded` (replies `2499,1999`): the row `Kettle 1.7L` appears; Item Details
  shows the card with `£24.99` and `item-link-price-baseline` beginning `Price when added: £24.99 on `; tap
  `item-link-check-price`; `item-link-price-result` contains `Now £19.99`, `£5.00 less than when added` and `Checked
  at `; the button is disabled; the name field still reads `Kettle 1.7L`.
- `testCheckPriceNowSavesTheFirstPriceWhenNoneWasSaved` (replies `none,2499`): no baseline line at first; the check
  shows `Now £24.99` and `Saved as the starting price.`; close and reopen Item Details: the result now reads `Same as
  when added` (the record outlives the sheet, and the saved baseline equals it). No assertion on the 60 s cooldown
  after the reopen, which a slow simulator could outlast. Each test makes exactly as many fetches as it has replies.
- `testLinkPreviewCardShowsItsPicture` flips back to asserting the price is shown (§5.1).

The gate's UI tests go up by 2. Failure and offline texts are unit-tested (§11.2).

### 11.4 Android

- `core/model` / `core/features-logic`: `LinkPriceCheckTest` (the model, rules and text names of §11.2; the SHA-256
  vectors pinned on ART through `:compat:device`).
- `core/database`: `ClearlistMigrationsTest` `a version 8 database migrates to version 9 with no link price on any
  item`; the entity round-trip test gains the four columns.
- `core/sync`: `SyncedItemFieldsTest` (the six sync names of §11.2).
- `core/data`: `LinkPreviewsTest` (the check names), with `LinkPreviews(scope, isSignedIn = { true }, fetch = stub,
  cache = null, clock = …)`, no network.
- `feature/itemdetail`: `ItemDetailViewModelTest` (the write and check names), `LinkSectionScreenTest` (each state of
  §5.2–§5.4, and "the preview card shows the title and price, and opens the page"), `LinkSourcesTest` (§6 strings
  and identifiers against `ViewsItemLinkSection.swift`, the restored price lines), `StringResourcesTest`.
- `feature/listdetail`: `ListDetailLinkViewModelTest` (F1's) gains `adding a link saves its first price` and `a late
  price is saved even after a rename`.
- Screenshots (Roborazzi, deliberate): the five `link` captures re-recorded with the price; new captures of the block
  with a lower result and with a first price, the latter also at font scale 2.0 and RTL.

### 11.5 Mutation targets (each must fail a test)

Backend: widen `link_price_range` to 0 or past 9 999 999 999; drop or loosen the key format (15 digits, capitals);
drop the currency format; drop `isfinite`; drop `link_price_whole` or any one of its three clauses; make the amount an
`integer` or the time a `timestamp`; add a CHECK tying the group to `link`. All 16 were killed on 14 November; a
column-level `REVOKE` and `DEFAULT NULL` are equivalent and survive (BACKEND_REVIEW, "14 November: link prices
reinstated").

Apps: the key cut to 15 or 17; a stale key accepted; a check honouring freshness; no cooldown, or a cooldown after an
offline answer; a viewer's check writing; a link change not clearing the baseline; the group merged per field; the
group sent in a shared full row while unset; a passive view writing; a check renaming the item.

## 12. Docs to update

Done with this design: `android/docs/API_CONTRACT.md` (§2.2 columns and the group, §5.2 full rows and the rollout
note, invariant 39), `supabase/ROLLOUT.md` (step A list and entry, smoke check), `supabase/BACKEND_REVIEW.md`,
`docs/plans/designs/M1-links.md` (scope line), the run report's decisions.

For the docs task (§15, T6), once the clients are built: API_CONTRACT's client citations (file:line);
`android/docs/SYNC_SPEC.md` §4 (the item merge's link price group) and `python3 tools/test_port_map.py`;
`android/docs/IOS_FEATURE_INVENTORY.md` §6 (identifiers); `android/STATUS.md`; `web/src/pages/Legal.tsx` (draft, owner
reviews): "When you tap Check Price Now, our server fetches the item's page once to read its price, as it does for
previews; we keep the price the link had when it was added, with the item. Nothing checks prices in the background.";
`android/docs/PLAY_DATA_SAFETY.md` (no new data type); `docs/IOS_RECOMMENDED_CHANGES.md` for anything the ports find;
the run report (the milestone, the screenshots re-recorded, the owner steps).

## 13. Owner steps

1. Push `20261107200100_item_link_price.sql` with step A, **before any build of this release ships, TestFlight
   included** (sole-writer rows send the four columns). No Edge function changes.
2. **CloudKit:** deploy the schema to Production before the iOS build ships: four new optional fields on
   `CD_ListItem`, `CD_linkPriceMinor` (Int64), `CD_linkPriceCurrency` (String), `CD_linkPriceAt` (Date/Time) and
   `CD_linkPriceKey` (String).
3. **Room** needs nothing from the owner: version 9 migrates on the device (§2.3).
4. Review the privacy-policy sentence (§12).
5. Before anything scheduled for prices: the legal sign-off in §9.
6. On a real device: a price check on a retailer page that publishes JSON-LD offers, on both platforms, and the same
   item seen by a second member.

## 14. Decisions

| # | Decision | Rejected | Why |
|---|---|---|---|
| P1 | The starting price is four synced item columns with a link-hash key | the device cache; a device-only file | "Since it was added" must read the same for every member and device; the cache is purgeable and per device |
| P2 | No trigger or CHECK ties the baseline to `link`; the key marks it stale | a clearing trigger; a CHECK | A CHECK would refuse an older app clearing a link; the key needs no server logic |
| P3 | Written on add (add bar, Link section) from a preview fetched within 7 days, and on a first explicit check; never on a passive view; never by viewers | write on every preview load; any cached preview | No writes from merely opening an item; viewers can't write items; a months-old cache entry isn't the price "when added" |
| P4 | Check Price Now bypasses the 7-day freshness and per-link backoffs, not the account 429; 60 s per-link cooldown after a page answer (a preview or `unavailable`); no server change | a `nocache` flag; a separate quota | The server has no cache; the 60/h, 300/day quota already bounds load; an offline tap reached no server |
| P5 | Another currency is shown, never compared, and the baseline is kept | converting with M8's FX | A geo-switched page isn't a price change; conversion would invent one |
| P6 | Scheduled tracking and alerts are a design note only | building them behind a flag | Plan §9; the legal questions in §9 |
| P7 | Four flat fields in `SyncedItemFields`, like the cost pair | a nested `linkPrice` value | Journals stay plain optionals on both platforms; Android's `core/model` has no serialization plugin, so a nested value would need a `Synced…` twin as `SyncedPlace` does |
| P8 | The last check per link lives in `LinkPreviews`' memory | the section's `@State` | A reopened sheet would show a disabled button with no reason; the record is per page, so two items with the link agree |
| P9 | The preview card shows the price again (owner, 14 November) | keeping it hidden beside a price block | The owner's choice when reinstating M9.11 |
| P10 | The name is independent of the link and its price: a check never renames, a rename never clears the baseline | renaming from a checked title | F1 §2: a name the person chose must stay; the baseline is keyed on the link |
| P11 | The migration keeps `20261107200100` | a new later timestamp | It still sorts last on every branch and nothing from `20261027120000` on is live; the file is unchanged from `ef3a6613` |
| P12 | UI tests stub `fetch` through a DEBUG launch argument | a local HTTP server; unit tests only | No network in tests; the stub covers the add bar and the check through the real `LinkPreviews` |

## 15. Tasks

Plan §4 models: sync engines `opus`; iOS and Android UI `sonnet`; docs `haiku`; the extra ends with the `opus`
adversarial review (§8.5). **Start after the F1 branches (`local/f1-link`, `local/f1-stop`) merge**: F1 edits
`ViewsItemDetailSheet.swift`, `ViewsListDetailView.swift` (`addLinkItem`), `ItemDetailSheet.kt`, `ListDetailViewModel.kt`
and the link tests. Never run Gradle and iOS UI tests together. The backend (migration, test, ROLLOUT, BACKEND_REVIEW,
API_CONTRACT) is done in this change.

| # | Task | Model | Platform | After | ∥ with | Files | Tests |
|---|---|---|---|---|---|---|---|
| T1 | Data and sync: `LinkPriceBaseline`, `LinkPriceRules`, `LinkPriceCheck.compare`; `ListItem`'s four fields and `linkPriceBaseline`; copies; `ServerBounds.linkPrice`; `SyncedItemFields` group, `optionalColumns`, `RemoteListItem`, `fitServerBounds`; `LinkPreviews.check`, `fetchedAt`, `canFetch`, `lastChecks`; the UI test stub | opus | iOS | F1 merged | T3 | `UtilitiesLinkPrice.swift` (new), `ModelsListItem.swift`, `ModelsList.swift`, `ServicesSharedListItemMerge.swift`, `ServicesSupabaseManager.swift`, `ServicesLinkPreviewService.swift` | `LinkPriceTests` (model, rules, checks), `ItemLinkTests`, `SoleWriterRowsTests`, `OfflineItemJournalTests` additions (§11.2) |
| T2 | UI: the card's price back, `LinkPriceBlock`, `LinkPriceText`, the baseline binding, the commit and add-bar writes (late task restructured), announcements | sonnet | iOS | T1 | T3 | `ViewsItemLinkSection.swift`, `ViewsItemDetailSheet.swift`, `ViewsListDetailView.swift`, `UtilitiesLinkPrice.swift` (text) | `LinkPriceTests` (writes, text), the two new UI tests and the flipped one (§11.3); iOS gate (unit + UI) |
| T3 | Data and sync: `LinkPriceBaseline`, `ListItem.linkPrice`, `LinkPriceCheck` and rules, `ServerBounds`, `ListItemEntity` columns, `MIGRATION_8_9`, `VERSION = 9`, `9.json`, `SyncedItemFields`, `RemoteListItem`, `Shopping.copyOf`, `LinkPreviews.check` and `lastChecks` | opus | Android | F1 merged (T1 for semantics only) | T1, T2 | `core/model/…/LinkPriceBaseline.kt` (new), `ListItem.kt`, `core/features-logic/…/LinkPriceCheck.kt` (new), `Shopping.kt`, `core/common/…/ServerBounds.kt`, `core/database/…/ListEntities.kt`, `ClearlistMigrations.kt`, `ClearlistDatabase.kt`, `schemas/…/9.json`, `core/sync/…/SyncedItemFields.kt`, `RemoteListItem.kt`, `core/data/…/LinkPreviews.kt` | `LinkPriceCheckTest`, `ClearlistMigrationsTest`, `SyncedItemFieldsTest`, `LinkPreviewsTest` additions (§11.4) |
| T4 | UI: the card's price back, the block, strings verbatim, view-model check and writes, add-bar baseline, wiring | sonnet | Android | T2, T3 | — | `feature/itemdetail/…/LinkSection.kt`, `ItemDetailViewModel.kt`, `ItemDetailSheet.kt`, `res/values/strings.xml`; `feature/listdetail/…/ListDetailViewModel.kt` | `ItemDetailViewModelTest`, `LinkSectionScreenTest`, `LinkSourcesTest`, `StringResourcesTest`, `ListDetailLinkViewModelTest`, screenshots (§11.4); Android gate |
| T5 | Adversarial review of the backend and T1–T4: wire rules (one group, nulls, sole-writer rows, column groups), stale keys, viewer writes, cooldown and quota, F1 interplay, parity, tests that would pass on broken code (§11.5); fixes | opus | both | T2, T4 | T6 (draft) | as found | as found; both gates again |
| T6 | Docs (§12): API_CONTRACT client citations, SYNC_SPEC §4 + port map, IOS_FEATURE_INVENTORY, STATUS, Legal draft, PLAY_DATA_SAFETY, the run report | haiku | docs | T5 (draft after T2, T4) | T5 | `android/docs/API_CONTRACT.md`, `android/docs/SYNC_SPEC.md`, `android/docs/TEST_PORT_MAP.md`, `android/docs/IOS_FEATURE_INVENTORY.md`, `android/STATUS.md`, `web/src/pages/Legal.tsx`, `android/docs/PLAY_DATA_SAFETY.md`, `docs/plans/2026-11-overnight-report.md` | `npm test --prefix web`; `python3 tools/test_port_map.py` |

# M9 extras 9–11 design: grocery splits, "I didn't have any", price check on links

Design for plan §6 M9 items 9, 10 and 11 (`docs/plans/2026-11-holidays-itineraries-bills.md:623-634`). Builders
implement this without more design decisions. It builds on M7 as built (`docs/plans/designs/M7-bills.md`,
`supabase/migrations/20261107160000_bills.sql`, `android/docs/SYNC_SPEC.md` §12) and M1 as built
(`docs/plans/designs/M1-links.md`, `supabase/functions/link-preview/`).

Citations are `file:line` on `feature/holiday-planning` at `0a161acf` (after M7). iOS paths are relative to
`ios/Clearlist/` unless they start with `ClearlistTests/`; Android paths are relative to `android/`, and `…/`
stands for `src/main/kotlin/com/mwbm/clearlist/<module path>/`. M8 lands before these and may move lines: re-find
each anchor by its symbol name.

**Numbering.**
- Migrations: **`20261107200000_bill_extras.sql`** (M9.9 and M9.10 together: both touch the bill tables and ship
  in one probe-gated step) and **`20261107200100_item_link_price.sql`** (M9.11). If M8 or an earlier M9 item took
  a later number, take the next free ones; they may be re-sequenced at build time.
- Room: M9.10 takes the next free version after M8's (7 if M8 bumps none); M9.11 the one after that. Each
  migration is one `ALTER TABLE … ADD COLUMN` group, written from the exported schema JSON (as M7 §1.6).

**Edge functions: none change.** `parse-receipt` (the grocery path is snapshot-pinned, M7 §3.2), `list-notify` and
`link-preview` are untouched, so ROLLOUT deploys only the two migrations.

**Not in scope:** scheduled price tracking and price-drop alerts (§3.9 is the design note the plan asks for);
a bill-level "I didn't have anything"; splitting a receipt across two lists; grocery splits on personal lists.

---

## 0. Summary of the three decisions that shape everything

| Extra | Representation | Backend | Why |
|---|---|---|---|
| 9. Grocery splits | A normal M7 `one_paid` bill, `source = scan`, paid by the scanner, lines from the saved grocery `Receipt`, claims pre-filled from who each matched item is for. `bills.receipt_id` links it to the receipt. | `bills.receipt_id uuid` + a partial unique index (one live bill per receipt per list) + a pin trigger. | One bill model, so M8 balances, the claim screen and the alert all work unchanged. The server, not just the device, guarantees one bill per receipt. |
| 10. "I didn't have any" | A `bill_claims` row with `parts = 0` and **`had_none = true`**. A claim (parts > 0) always clears it. | `bill_claims.had_none boolean NOT NULL DEFAULT false`, a CHECK, one trigger. RLS unchanged. | Same key, policies, realtime binding, outbox op and upsert as a claim. A separate table would need new RLS, a new binding behind its own probe, and two non-atomic writes to claim after opting out. A sentinel (`parts = -1`) would corrupt every capacity sum in three guards. |
| 11. Price check | The link's starting price is four synced item fields (`link_price_minor`, `_currency`, `_at`, `_key`), set when this device adds the link or on the first explicit check. `_key` is the link's hash prefix, so a baseline for another link is ignored. | `list_items` gains four nullable columns with CHECKs; no trigger, no RLS change. | "Since it was added" is a fact about the item: every member and device must see the same starting price. The preview cache is purgeable and per device (`ServicesLinkPreviewService.swift:121-195`), so it can't hold it. |

---

## 1. M9.9 Automatic grocery splits

### 1.1 What exists today

- After a grocery scan, `ReceiptReviewView.saveReceipt()` saves a SwiftData `Receipt` with its `ReceiptItem`s
  (`ViewsReceiptReviewView.swift:607-660`), then offers "Check off grocery items?" for unchecked list items whose
  canonical name matches a receipt line's keys (`:113-121`, `:662-685`; `ReceiptCheckOff.matches`, `:762-767`;
  `ReceiptScannerService.matchKeys`, `ServicesReceiptScannerService.swift:331-333`). The target list is the scan's
  list, else the oldest permanent grocery list (`ReceiptCheckOff.targetList`, `:752-760`). Android:
  `ReceiptMatching.kt:31-35`, `ReceiptReviewSaving.kt:62-129`.
- Receipt amounts are `Double` major units in `Receipt.currency` (the device's currency at save,
  `ViewsReceiptReviewView.swift:618`); savings and coupons are zero or negative lines (`ModelsReceipt.swift:183-188`).
  Receipts never reach the server.
- Item people: `ListItem.assignedTo` (a name) and `assignedToUserID` (a member's account, or nil for someone
  without the app; `ModelsListItem.swift:36-40`; server `20261017120000_list_item_assignees.sql:12-45`).
  **"Added by" is stored only as a display name**: `ListItem.addedBy` (`ModelsListItem.swift:35`), the server's
  frozen `list_items.added_by` (`20261014120000_list_item_attribution.sql:8-26`). The adder's **account** is
  `list_items.user_id`: RLS requires it to be the inserter, and it's pinned on update
  (`android/docs/API_CONTRACT.md:267`; `20260926182918_account_deletion_lifecycle.sql:102-123`). The apps don't
  decode it (`RemoteListItem`, `ServicesSupabaseManager.swift:380-440`).
- M7's OCR path already turns a grocery-style receipt into a draft: amounts by `BillScanService.ocrMinor`
  (half up at the ISO exponent, `ServicesBillScanService.swift:81-88`), negative lines into the discount
  (`:126-141`).

### 1.2 When the split is offered

`GrocerySplit.canOffer(target:)` is true when all hold:
1. the receipt's target list (`ReceiptCheckOff.targetList`, as for check-off) exists, `isSharedRemotely`, and isn't
   a template;
2. `SharedBills.shared.extrasAvailable == true` (the new probe, §1.6.3);
3. `SharedBills.shared.canCreate(listID:)` (owners and editors, `ServicesSharedBills.swift:553-555`);
4. the receipt has at least one line with a positive amount after §1.3.

Personal lists, viewers, signed-out users and servers without `20261107200000` get no offer and no new UI.

**Already split.** `GrocerySplit.existingSplit(receiptID:in:)` = the first live bill of the target list whose
`receiptID` equals the receipt's id (`SharedBills.shared.bills(listID:)`, after `open(listID:)`'s pull). When there
is one, the offer becomes the "already split" alert (§1.7.1).

**Two entry points:**
- **Right after a scan** (`ReceiptReviewView`). Sequence: `saveReceipt()` keeps a value snapshot of the saved
  receipt (`GrocerySplit.Receipt`, §1.3) → the existing check-off alert, if it has matches → its two buttons (and
  the no-match path) call `continueAfterCheckOff()` → the split alert when `canOffer`, else `dismiss()`. Check-off
  runs first, so matched items are ticked before they're read (the matching accepts recent ticks, §1.4).
- **Later, from Receipt details** (`ReceiptDetailView` actions, after "Buy Again", `ViewsReceiptDetailView.swift:552-562`):
  `Split This Receipt`, shown when at least one shared list passes 1–3. One such list → the split sheet at once;
  several → the `Split With` sheet listing them (newest `updatedAt` first), then the split sheet. This is how a
  "Not Now" or a receipt scanned before this release gets split.

### 1.3 Receipt → bill draft (normative)

Input `GrocerySplit.Receipt`: `id`, `storeName`, `receiptDate`, `currency`, `total: Double`, `tax: Double?`, and
`items: [(id, name, normalizedName, quantity: Int, unitPrice: Double, totalPrice: Double)]` **in order**: right
after a scan, the order the review saved them (`ViewsReceiptReviewView.swift:628-643`); from Receipt details,
`uniqueItems` sorted by (name, lowercase id), since `uniqueItems` (`ModelsReceipt.swift:87-91`) has no stable order.

`GrocerySplit.draft(receipt:)`:
1. `currency` = `BillDraft.validCurrency(receipt.currency) ?? CurrencyFormat.currencyCode`; `currencyFromReceipt =
   true` (the receipt was reviewed in it; no "check the currency" footnote).
2. For each item, `t = BillScanService.ocrMinor(totalPrice, code:)` (nil → skip the item):
   - `t < 0` → `discount += −t` (a saving or coupon; pro rata, as M7's OCR path);
   - `t == 0` → dropped (a bag, a points line: nothing to owe);
   - `t > 0` → a line: `name` as printed; `quantity = ReceiptQuantity.clamped(quantity)` (1…999,
     `ModelsReceipt.swift:198-205`); `unitPriceMinor = ocrMinor(unitPrice)` only when `quantity > 1` and
     `unit × quantity == t`, else nil; `totalMinor = t`.
3. `L = Σ line totals`, `D = discount`, `P = ocrMinor(total)` when ≥ 0, `X = ocrMinor(tax)` when > 0.
   - **Tax on top** (US sales tax) when `X` and `P` exist, `|L − D + X − P| ≤ 1` and `|L − D − P| > 1`: `tax = X`,
     `pro_rata`.
   - Otherwise, when `X` exists, it's included VAT: `taxIncludedMinor = X` (info only, M7 D5).
4. `receiptTotalMinor = P` (the editor's `.totalMismatch` warning then flags a misread).
5. `merchant` = `storeName` trimmed, nil when empty or `"Unknown Store"`; `billDate` = the receipt's day in the
   device's zone (`BillDates.string(from: receiptDate)`, `UtilitiesBillText.swift:241-245`).
6. `source = .scan`, `receiptID = receipt.id`, mode `onePaid`, payer `.me`.
7. Then `bounded()` (`UtilitiesBillMath.swift:730-748`), which also drops each removed line's claimants (§1.5).

Promotions printed under one item can't be told apart reliably from basket-level savings at the end of a
receipt (both are just negative lines in the grocery parse, `supabase/functions/parse-receipt/anthropic.ts:14-51`,
whose prompt can't change). So every saving is the bill's discount, shared by what each person had; a manager
who wants a saving on one line edits that line's price (decision G4).

Vectors (`GrocerySplitTests.receiptLinesBecomeBillLinesInMinorUnits` and the next two):

| # | Receipt | Draft |
|---|---|---|
| R1 (GBP, VAT included) | Milk q1 1.75; Bread q2 unit 1.40 total 2.80; "Clubcard Price Saving" −0.50; "Bag for life" 0.00; Eggs q1 3.25; tax 0.83; total 7.30 | lines Milk 175, Bread q2 280 (unit 140), Eggs 325; discount 50 pro rata; `taxIncludedMinor` 83, tax 0; `receiptTotalMinor` 730; bill total 730, no mismatch |
| R2 (USD, tax on top) | Milk 3.49; Bread 2.99; tax 0.52; total 7.00 | lines 349, 299; tax 52 pro rata; total 700 |
| R3 (tax misread) | Milk 3.49; Bread 2.99; tax 0.52; total 9.99 | tax included (info 52), `.totalMismatch(999, 648)` |
| R4 (JPY) | 卵 q1 298; total 298 | line 298 |
| R5 (only savings) | Saving −0.50 | no lines: `canOffer` false |
| R6 | q 5000 | quantity 999 |

### 1.4 Matched items → people (normative)

Inputs:
- the draft's lines with their receipt items' `name` and `normalizedName`;
- `candidates`: the target list's live items as `(id, name, isChecked, checkedAt, assignedTo, assignedToUserID,
  addedBy)`;
- `members`: the list's members `(userID lowercase, name)` as the M7 editor builds them
  (`BillEditorView.members(of:)`, `ViewsBillEditorView.swift:70-79`: `membersByList` plus the device's user);
- `me`: the signed-in user id, lowercase;
- `adders: [itemID: userID]?`: the items' `list_items.user_id`, fetched for this split (§1.6.4); nil when the fetch
  failed or the device is offline.

`GrocerySplit.claimants(...)`, for each line ℓ:
1. `keys(ℓ) = matchKeys(name, normalizedName)`.
2. `M(ℓ)` = candidates whose `ProductName.canonical(item.name)` is in `keys(ℓ)` and that are **unchecked, or checked
   at or after the cutoff** = 00:00 of the day *before* the receipt's day, device zone (a late shop scanned the next
   morning still matches; last month's ticked milk doesn't). Crossed-out items count (it's on the receipt: someone
   bought it). Order: the list's `sortOrder`, then lowercase id.
3. Each item in `M(ℓ)` resolves to at most one person, first rule that answers:
   1. **Assignee with an account:** `assignedToUserID` (lowercased) is in `members` → that member (`.me` when it's me).
   2. **Assignee by name:** `assignedTo` trimmed is non-empty → if exactly one member's name equals it
      (`caseInsensitiveCompare` on iOS, `equals(ignoreCase = true)` on Android) → that member; otherwise a **guest**
      with that name, bounded by `ServerBounds.billGuestNameLength` (M7 §1.7).
   3. **Adder:** `adders` non-nil: `adders[item.id]` in `members` → that member; **no row on the server** (the id
      is missing from the reply) → `.me` (an item waiting to upload was added on this account's device).
      `adders` nil: `addedBy` trimmed equals exactly one member's name (case-insensitive) → that member.
   4. Nobody.
4. `claimants(ℓ)` = the distinct people of `M(ℓ)`, in order; guests are distinct by case-insensitive name, first
   spelling kept. Empty = unclaimed.

At save (§1.5), a line with one claimant is all theirs; with several it's shared evenly
(`BillMath.shareAmong`, `UtilitiesBillMath.swift:435-446`).

**The bill's people** (`GrocerySplit.people`): the device's user, every other member (all included, as M7's editor
does), then each guest from rule 3.2, in first-appearance order. The payer is `.me`.

Vectors (`GrocerySplitTests.assigneesWinThenAddersThenNobody` and the tests after it). Members: me (A), Sam (B),
Jo (C). Receipt day 2026-11-12; cutoff 2026-11-11 00:00.

| Line | Matching list items | Claimants |
|---|---|---|
| Milk | "Milk", assignee Sam (account) | Sam |
| Bread | "white bread", unassigned, adder = A on the server | me |
| Eggs | two "free range eggs": one assigned to Sam, one added by Jo | Sam, Jo |
| Bananas | none | unclaimed |
| Yogurt | "greek yogurt", assignee name "Tom" (no account) | guest Tom |
| Cheese | "cheddar", assignee name "jo" (no account) | Jo (one member is named Jo) |
| Ham | "ham", ticked 2026-11-09 18:00 | unclaimed (before the cutoff) |
| Apples | "apples", added on this device, not yet uploaded (no server row) | me |
| Coffee | "coffee", `adders` nil, `addedBy` "Sam" | Sam |
| Tea | "tea", `adders` nil, `addedBy` "Alex" (not a member) | unclaimed |

Money for a small split (`GrocerySplitTests.prefilledClaimsSplitExactly`; bill `b1`, A/B/C as M7 §2.7, so the
rank order is B, C, A): Milk q2 250 → B; Bread 145 → A; Eggs 300 → B and C (`shareAmong` gives each 360360);
Bananas 82 unclaimed; discount 50 pro rata. Totals: A **136**, B **374**, C **140**, unclaimed **77** (discount
A 9, B 26, C 10, unclaimed 5); Σ = 727 = the bill total. These sum exactly by M7 §2.3.

### 1.5 Model changes (iOS first; Android mirrors them)

- `BillDraft` (`UtilitiesBillMath.swift:696-770`) gains `var receiptID: UUID? = nil`, and `BillDraft.Line` gains
  `var claimants: [BillPerson] = []` ("who it's pre-claimed for, shared evenly; empty: unclaimed"). `bounded()`
  keeps both; a line it drops takes its claimants with it.
- `BillSnapshot` (`:571-671`) gains `var receiptID: UUID?` (shared bills only; personal bills never have one).
- `BillEditorForm` (`UtilitiesBillEditorForm.swift:40-294`): `receiptID`, `Line.claimants: [Person.Key]`, and
  `var isGrocerySplit: Bool { receiptID != nil }`. `init(draft:people:)` maps claimants to keys (`.member(me)` →
  `.me`). `draft()` writes each line's **effective** claimants: those still `included`, mapped back with
  `Person.person`. Removing a person in "Who Was There?" therefore empties their lines' assignment at once.
  `assignmentText(line:)` gives the row's label (§1.7.2).
- `BillStore.create(draft:…)` (`ServicesBillStore.swift:86`), both stores: after the participants are built,
  for each line with claimants, map them to the new participant ids (dropping any not on the bill) and apply
  `BillMath.shareAmong(ids, line:, in: bill.input)` through `BillRules.applyingClaims` (`:131-148`). The protocol
  signature doesn't change.
- `BillStoreError.alreadySplit`: `This receipt is already split.`
- `SharedBills.create` (`ServicesSharedBills.swift:578-646`):
  - refuses `.alreadySplit` when `draft.receiptID` matches a live bill of the list;
  - `BillWire.billInsert` (`:368-379`) sends `receipt_id` only when set;
  - op order: bill insert → participants → lines → payer patch → **one `claim` op per pre-filled claim, lines in
    step order, people in rank order** → `announceIfNeeded` (`:644`) last, as now. The creator is a manager, so
    claims for others pass `clearlist_can_claim` (`20261107160000_bills.sql:223-231`).
- The notification is M7's, unchanged: `source = scan` reads "Sam scanned a receipt at Tesco — pick what you had"
  (M7 §4.2). Pre-filled people can still check and change their share; people with nothing pre-filled get the
  pick banner.

### 1.6 Backend and sync

#### 1.6.1 `bills.receipt_id` (in `20261107200000_bill_extras.sql`, §4.1)

- `receipt_id uuid`, nullable, no FK (receipts aren't on the server; it's the scanner's record id, nothing more).
- `CREATE UNIQUE INDEX bills_one_per_receipt ON bills (list_id, receipt_id) WHERE receipt_id IS NOT NULL AND
  deleted_at IS NULL`: one **live** bill per receipt per list. Deleting the split frees the receipt; closing it
  doesn't.
- `bills_receipt_fixed` (BEFORE UPDATE OF receipt_id) keeps the inserted value for everyone.
- RLS, grants and realtime are unchanged (table-level grants; the publication has no column list).
- PostgREST's `resolution=ignore-duplicates` is `ON CONFLICT (id) DO NOTHING`: a retried insert with the same id is
  ignored as today, and a **different** bill for the same receipt and list fails the unique index with **409
  `23505`**.

#### 1.6.2 The refusal

`SharedBills.refuse` already drops every op of a bill whose insert is refused (`ServicesSharedBills.swift:1241-1243`;
Android `SharedBills.kt:1725`). Add one mapping before the closed/forbidden fallback: a `bills` insert refused with
`23505` whose body has `receipt_id` → `.alreadySplit`. The list is pulled as for any refusal, so the existing split
appears.

#### 1.6.3 The extras probe (gates M9.9 and M9.10)

`SharedBills.extrasAvailable: Bool?`. Once per session, after the bills probe answers `true`
(`probeIfNeeded`, `ServicesSharedBills.swift:1317-1334`):
`GET /rest/v1/bills?select=receipt_id&id=eq.00000000-0000-0000-0000-000000000000` (a primary-key lookup that finds
nothing, like M7's probe, `:441`).
- 2xx → `true`;
- 400 with code `42703` (undefined column: a server without `20261107200000`) → `false` for the session;
- anything else → nil, asked again at the next reconnect or bill screen.
`resetForAccountTransition` forgets it with the bills probe.

#### 1.6.4 Who added the items

`SupabaseManager.itemAdders(listID: UUID, itemIDs: [UUID]) async throws -> [UUID: String]`:
`GET /rest/v1/list_items?select=id,user_id&list_id=eq.<L>&id=in.(<ids>)`, at most 50 ids per request
(sequential), 10 s each, through `sharingRequest`. It asks only for items in some `M(ℓ)` that rules 3.1–3.2
didn't resolve. Any throw → `adders = nil` for the whole split. Members already read these rows (`select=*` pulls,
`ServicesSupabaseManager.swift:1450`), so nothing new is exposed. Android: `SupabaseRest.itemAdders(listId,
itemIds)`.

Why not store the adder's account on each item: it would be a new SwiftData field (a CloudKit schema deploy), a Room
migration, and receive-path changes in both sync engines, for a value read once per split (decision G2).

### 1.7 UI

#### 1.7.1 The offer and "already split" (iOS `ReceiptReviewView`, then `ReceiptDetailView`)

| State | UI |
|---|---|
| Offer | `.alert("Split this shop?")`, message `Items go to whoever they're assigned to, or whoever added them. You can check before saving.`, buttons `Split Receipt` (id `receipt-split`) and `Not Now` (role cancel, id `receipt-split-skip`). Not Now dismisses the review as today. |
| Already split | `.alert("This receipt is already split.")`, buttons `Open Split` (id `receipt-open-split`: opens `BillClaimView(ref:)` in the split sheet) and `OK` (cancel). |
| Receipt details | A full-width button styled like "Buy Again", `Label("Split This Receipt", systemImage: "person.2")`, id `receipt-detail-split`, between Buy Again and Delete Receipt. |
| Several lists | Sheet `Split With`: a list of the eligible lists (emoji + name rows, id `receipt-split-list-<name>`), Cancel. |

#### 1.7.2 The split sheet (`ViewsGrocerySplitSheet.swift`, new)

A sheet with its own `NavigationStack`, `.interactiveDismissDisabled(true)`:
1. **Matching** (until the draft is ready, at most the adders' 10 s per request): `ProgressView("Matching items to people…")`,
   id `bill-split-matching`. Building the draft runs `GrocerySplit.draft` + `claimants` + `people` off the main actor
   except the SwiftData reads.
2. **Review:** `BillEditorView(mode: .new(draft, list: target))`, which for a grocery draft (`form.isGrocerySplit`):
   - uses the navigation title `Split Receipt` (not `New Bill`);
   - starts with `Who Was There?` built from `GrocerySplit.people` (members included, guests added);
   - shows a new section **`Who Had What`** after `Lines` (`ViewsBillEditorView.swift:194`):
     - one row per named line (`bill-assign-<i>`): the line's name (1 line, truncating), and a trailing `Menu`
       whose label is `assignmentText`: `Unclaimed` (in `Color.warningText`), one person's name (`You` for me),
       `<A> & <B>` for two, `Shared by <n>` for three or more. Its items: `Unclaimed`, then each included person by
       name, then `Everyone` (all included people). A checkmark marks the current choice when it is one of these.
     - footer: `<m> of <n> lines matched to the list.` then
       `Items go to whoever they're assigned to, or whoever added them. The rest stay unclaimed for people to pick.`
       (id `bill-split-matched`);
     - when `adders` was nil, one more footer line `You're offline, so items are matched to who added them by name.`
       (id `bill-split-offline`).
   - `Save Bill` (`bill-save`) is M7's, with its latch (`BillSaveLatch`, `UtilitiesBillEditorForm.swift:30-37`).
3. **After saving**, the stack pushes `BillClaimView(ref:, embedded: true)` with a toolbar `Done` (id `bill-done`)
   that closes the sheet and then the scanner (or returns to Receipt details).

Accessibility: each `Who Had What` row is one element, label `<line name>`, value = the menu's label, hint
`Double-tap to choose who had it.` (Android: `onClick(label = "choose who had it")`). Dynamic Type: rows wrap; at
accessibility sizes the menu label moves under the name (`AnyLayout`, as `ViewsComponentsBillLineRow.swift:84-86`).

#### 1.7.3 Android

- `feature/receipts` `ReceiptReviewViewModel` gains the same sequence; the two alerts are `AlertDialog`s with the
  testTags above. `:feature:bills` depends on `:feature:receipts` (M7 §6), so the receipts module can't open the
  bills editor: `ReceiptReviewScreen` takes `onSplit: (GrocerySplitRequest) -> Unit`, hoisted to `ClearlistShell`,
  which navigates to the bills editor route with the request; Receipt details (`feature/analytics`
  `ReceiptDetailScreen.kt`) likewise.
- `:feature:bills` `BillEditorViewModel` builds the form from the request (`GrocerySplit` in `core/features-logic`,
  `itemAdders` from `core/network`), `BillEditorScreen` shows `Who Had What`, and after saving navigates to the
  claim screen.
- `core/data` `GrocerySplit.kt` (pure JVM, beside `BillScanner.kt`) ports §1.3–1.4. It reuses
  `BillScanner.ocrMinor` (`core/data/…/BillScanner.kt:147-160`, the port of iOS `ocrMinor`) and
  `ReceiptParser.matchKeys` / `ProductName.canonical` from `core/features-logic`; `core/data` can't be reached from
  `core/features-logic`, so it doesn't go there. The cutoff uses `java.time` in the device zone; a JVM test pins
  it, and `:compat:device` runs it on ART.

### 1.8 Strings and identifiers (iOS first; Android copies them verbatim)

Modules: **r** = `feature/receipts`, **a** = `feature/analytics`, **b** = `feature/bills`.

| iOS text | Android name (module) |
|---|---|
| `Split this shop?` | `receipt_split_title` (r) |
| `Items go to whoever they're assigned to, or whoever added them. You can check before saving.` | `receipt_split_message` (r) |
| `Split Receipt` | `receipt_split` (r); `bill_split_receipt_title` (b) |
| `Not Now` | `receipt_split_not_now` (r) |
| `This receipt is already split.` | `receipt_already_split` (r, a); Kotlin text `BillStoreError.AlreadySplit` (core/data) |
| `Open Split`, `OK` | `receipt_open_split`, `receipt_already_split_ok` (r, a) |
| `Split This Receipt`, `Split With` | `receipt_detail_split`, `receipt_split_with` (a) |
| `Matching items to people…` | `bill_split_matching` (b) |
| `Who Had What` | `bill_section_who_had_what` (b) |
| `%d of %d lines matched to the list.` → `%1$d of %2$d lines matched to the list.` | `bill_split_matched` (b) |
| `Items go to whoever they're assigned to, or whoever added them. The rest stay unclaimed for people to pick.` | `bill_split_footer` (b) |
| `You're offline, so items are matched to who added them by name.` | `bill_split_offline` (b) |
| `Everyone`, `%@ & %@` → `%1$s & %2$s`, `Shared by %d` → `Shared by %1$d` | `bill_assign_everyone`, `bill_assign_two`, `bill_assign_shared` (b); `Unclaimed` reuses `bill_unclaimed` |
| `Double-tap to choose who had it.` | `bill_assign_hint` = `choose who had it` (the `bill_line_hint` convention, M7 §5.8) |

Identifiers (Android testTags identical): `receipt-split`, `receipt-split-skip`, `receipt-open-split`,
`receipt-detail-split`, `receipt-split-list-<name>`, `bill-split-matching`, `bill-assign-<i>`, `bill-split-matched`,
`bill-split-offline`, and M7's `bill-save`, `bill-done`.

---

## 2. M9.10 "I didn't have any"

### 2.1 Representation (decided)

A **mark** is the `bill_claims` row for (line, participant) with `parts = 0` and `had_none = true`.
- **A claim wins.** `parts > 0` clears `had_none`, on the server (trigger) and in every snapshot. So tapping a line
  you'd marked simply claims it, and an older app's claim overrides a mark it can't see.
- **Who may mark:** a person their own place; a bill's managers a **guest's** or a **former member's** place. Nobody
  marks another member, managers included (the server refuses, the UI never offers it). Unmarking: whoever may claim
  for that place (self or manager), since a manager can already claim for anyone (M7 D7).
- **Closed bills** take no marks (the claims guard already refuses any end-user claim write on a closed bill,
  `20261107160000_bills.sql:525-531`).
- **No money effect:** the split maths (M7 §2.3) is unchanged. A mark only changes who Split the Rest Evenly gives
  a line to, what the row and banner say, and Share Among's captions.

### 2.2 Server (in `20261107200000_bill_extras.sql`, §4.1)

- `had_none boolean NOT NULL DEFAULT false`; `CHECK (NOT had_none OR parts = 0)`.
- `bill_claims_had_none` (BEFORE INSERT OR UPDATE, SECURITY DEFINER). Triggers fire in name order, so it runs
  **after** `bill_claims_guard`: the guard's refusals (not a member, a closed or deleted bill, a claim for someone
  else by a non-manager, `:504-531`) come first and tell a stranger nothing new (M7 review rule,
  `bills-rls.test.mjs:211`). It:
  1. `parts > 0` → `had_none := false` (a claim wins; also keeps the CHECK for an older app's merge-upsert, which
     sets only `parts`);
  2. a mark being set (`had_none` and, on UPDATE, `NOT OLD.had_none`) by an end user on a place whose `user_id` is
     another account → `42501` `Only they can say they had none`.
  Rule 2 only fires when the mark is *set*: an older manager app's `{parts:0}` upsert onto a member's marked row
  leaves the column out, keeps the mark and passes.
- RLS (`clearlist_can_claim`, `:223-231`), grants, realtime, `bill_lines_guard`'s and `bill_participants_guard`'s
  capacity sums (`:366-371`, `:461-476`), and account deletion are unchanged: a mark has no parts.

### 2.3 Maths (`UtilitiesBillMath.swift`; Android `core/features-logic` `BillMath.kt`)

- `BillMath.LinePerson: Hashable { lineID; participantID }`.
- `BillMath.Input` (`:96-125`) gains `var hadNone: Set<LinePerson> = []`. A mark **counts** only for a known line and
  participant without a counted claim (`countedClaims`, `:239-249`): `BillMath.countedHadNone(input) -> [UUID:
  Set<UUID>]` (line → people).
- `split`, `problems`, `nextTapParts`, `claimAllParts`, `claimPartParts`, `shareAmong`: unchanged.
- **`splitTheRestEvenly`** (`:451-469`): per line, the takers are `rankOrder(participants)` minus that line's
  counted marks. A line with no takers is skipped (it stays unclaimed). Leftover parts go one each in the takers'
  rank order. Running it twice changes nothing.
- `BillSnapshot` gains `var hadNone: Set<BillMath.LinePerson> = []`, passed into `input` (`:643-646`). Android:
  `Bills.kt:77-106`, `BillMath.kt:56-75`, `:481-500`.

Vectors, appended to `ClearlistTests/BillVectors.json` (and its Kotlin twin, M7 §2.7) under a new key
`"splitRest"`: `{name, bill, participants, lines, claims, hadNone[], extras, expected{claims[], totals{}}}`. Ids and
ranks as M7 (rank order D, B, C, A). Computed with a reference implementation of M7 §2.3 that reproduces M7's V2
and V14.

| # | Input | Split the Rest Evenly gives | Totals after |
|---|---|---|---|
| V16 | c1 q1 900, c2 q2 1000, no claims; A, B, C; C had none of c1 | c1: B 360360, A 360360; c2: B, C, A 480480 each | A **783**, B **784**, C **333**; unclaimed 0 |
| V17 | c1 q1 600, c2 q1 300; A, B both had none of c1 | c2: B 360360, A 360360; c1 untouched | A **150**, B **150**; unclaimed **600**. Running it again: no change |
| V18 (a claim voids a stale mark) | c1 q2 1000; A has U and a mark on c1; A, B, C | B 240240, C 240240, A 960960 | A **666**, B **167**, C **167** |
| V19 (with pro-rata service) | c1 wine q1 3000, c2 q1 1200 → D; D had none of c1; service 525 pro rata; A, B, C, D | c1: B, C, A 240240 each | A, B, C **1125** each, D **1350**; service A, B, C 125, D 150 |

### 2.4 Clients: stores and sync

**`BillStore.setHadNone(_ hadNone: Bool, line: UUID, participant: UUID, bill: UUID) throws`** (new, both stores):
1. `BillRules.requireOpen`; line and participant on the bill (else `.notFound`);
2. `BillRules.canMarkHadNone(participant, in: bill, mine:, manages:)`: the place is mine, or I manage the bill and
   the place is a guest or former (personal bills: me or any guest). Else `.forbidden`;
3. `true` sets the pair's parts to 0 too (one write); `false` clears the mark and leaves parts at 0.

Personal bills:
- SwiftData `BillClaim` (`ModelsBill.swift:71-80`) gains `var hadNone: Bool = false` (CloudKit-safe; owner step:
  deploy `CD_hadNone` on `CD_BillClaim`). `currentClaims` (`:231-244`) keeps records with `parts > 0 || hadNone`
  (the newest record per pair still wins, so a mark and a claim made on two devices resolve to the later one);
  `snapshot()` puts a winning record with `parts == 0 && hadNone` into `hadNone`, one with `parts > 0` into
  `claims`; `apply` (`:193-216`) writes the snapshot's marks as records with `parts = 0, hadNone = true`.
- Android `BillClaimEntity` (`core/database/…/entity/BillEntities.kt:122-129`) gains `val hadNone: Boolean = false`,
  `MIGRATION_n_(n+1)`: `ALTER TABLE \`bill_claims\` ADD COLUMN \`hadNone\` INTEGER NOT NULL DEFAULT 0`;
  `RoomBillStore` mirrors iOS.

Shared bills (`ServicesSharedBills.swift`; Android `SharedBills.kt`, same names):
- **The mark op** is a `claim` op on the pair with body `{line_id, participant_id, parts: 0, had_none: <bool>}`.
  Plain claim ops keep M7's body `{line_id, participant_id, parts}` (`BillWire.claimBody`, `:397-399`): the server
  clears a mark itself when parts > 0, and an unclaim never touches a mark. Coalescing (SYNC_SPEC §12.5) is
  unchanged: the pair's last op replaces the earlier one in place, and every body is a complete state.
- **Snapshots** (`snapshots`, `:277-334`; Android `:443-474`): a `bill_claims` row with `parts > 0` is a claim (as
  now); one with `parts == 0 && had_none == true` is a mark; `had_none` absent reads false.
- **Optimistic apply** (`apply(_ op:)`, `:1272-1297`; Android `:2143`): a claim row is held when `parts > 0 ||
  had_none == true`, removed otherwise.
- **Pull:** the claims GET loses its `parts=gt.0` filter (`:1392`; Android `:1854`): `bill_claims?list_id=…` pages
  every row. A pull replaces the held rows, so a filtered pull would drop marks; the unfiltered one works against
  servers with and without the column, needs no probe, and only adds the few `parts = 0` rows left by unclaims.
- **Refusals:** a mark refused with `42501` maps to the existing `You can't change this bill.` (the UI never
  offers the forbidden case).
- **Gate:** marking UI shows only while `extrasAvailable == true` (§1.6.3). Personal bills: always.

### 2.5 UI (iOS; Android mirrors with the same strings and testTags)

`BillRowContext` (`UtilitiesBillText.swift:310-347`) gains `hadNoneNames(line:) -> [String]` (counted marks, in
`names.ordered` order, `You` for me) and `allHadNone(line:) -> Bool` (every participant marked).

**The line row** (`ViewsComponentsBillLineRow.swift`):
- `Content` gains `hadNone: String?` (the caption) and `noneToggle: NoneToggle?`
  (`struct NoneToggle { isOn: Bool; label: String; identifier: String }`); `Actions` gains `toggleNone: (() -> Void)?`.
- **Caption** (under the claimers, before the unclaimed note, subheadline, `theme.textSecondary`):
  `Didn't have any: Jo, You` (names joined `", "`); when `allHadNone` and unclaimed > 0: `Nobody had this` in
  `Color.warningText`.
- **The one-tap control** (`None`), a nested `Button` in the row's trailing column under the total, like the item
  row's checkbox inside its plain Button (M1 §4.3):
  - shown when the bill is open, the claiming-for person (`BillClaimTarget.resolve`, `ViewsBillClaimView.swift:42-47`)
    is markable by me (`canMarkHadNone`), has 0 parts on the line, and either the line has unclaimed parts or the
    person is marked (so it can be undone);
  - off: a capsule outline, `Label("None", systemImage: "minus.circle")`, footnote semibold,
    `theme.textSecondary`; on: filled `theme.field`, `Label("None", systemImage: "checkmark")`, `theme.text`,
    `.accessibilityAddTraits(.isSelected)`; at least 44×44 pt hit area (`contentShape` with padding);
  - id `bill-had-none-<line name>`;
  - tap → `store.setHadNone(!isOn, …)` through the screen's `act` (`:498-505`) with a `.selection` haptic.
  The row's own tap still claims one more; it claims for a marked person too (and the mark clears).
- **Context menu** (`menu`, `:136-157`), after `Claim Part`: `I Didn't Have Any` (claiming for me) or
  `<name> Didn't Have Any` (a manager claiming for a guest), systemImage `minus.circle`; when marked,
  `Undo Didn't Have Any`, systemImage `arrow.uturn.backward`. Same visibility as the capsule, except it needs no
  unclaimed parts.
- **VoiceOver** (the row is one element, `:56-72`): the same texts as named actions
  (`.modifier(OptionalAction(name:…))`); the value for a marked target is `You didn't have any` /
  `<name> didn't have any`, then `, <units> unclaimed` as now (`lineValue`, `UtilitiesBillText.swift:335-346`).
  Android: the row merges its descendants (M7 §6), so the capsule is `clearAndSetSemantics {}` inside it and
  TalkBack reaches it through the row's `customActions` with the same labels, and `stateDescription` carries the
  value, as VoiceOver does.

**Split the Rest Evenly** (`ViewsBillClaimView.swift:192-202`, `:428-431`):
- shown for managers on open bills when `BillMath.splitTheRestEvenly(input)` is non-empty (was: unclaimed > 0);
- message `BillText.splitRestMessage(bill, result:)`: with `changes` = the action's claims, `after =
  split(input.applying(changes))`, `shared = result.unclaimed.total − after.unclaimed.total`:
  - no counted mark on any line it touches or skips: M7's `The unclaimed <shared> is shared equally by everyone on the bill.`;
  - otherwise `The unclaimed <shared> is shared equally, leaving out anyone who didn't have a line.`;
  - then, when `after.unclaimed.total > 0`, a second sentence: `<after.unclaimed.total> that nobody had stays unclaimed.`

**Share Among** (`ViewsBillShareAmongSheet.swift`): a person marked on that line shows the caption `Didn't have any`
under their name. Choosing them is allowed (a manager's explicit choice); their new parts clear the mark.

**Pick banner** (`BillText.billToPick`, `UtilitiesBillText.swift:252-259`; Android `BillPresentation.kt:202-210`):
also requires that my place has **no counted mark**. Saying "I didn't have any" to any line counts as having looked.

**States:** open / closed (read-only: captions shown, no capsule, no menu items); not on the bill yet (the first
mark joins the bill first, as `claim` does, `ViewsBillClaimView.swift:481-496`); offline (optimistic, outbox);
extras unavailable (shared bills show no capsule or menu items; marks from the cache still show as captions).

**Old clients' behaviour with the new state** (M7 builds):
- they pull claims with `parts=gt.0` and drop `parts = 0` rows from realtime, so they never see marks: a marked
  person looks like someone who hasn't picked;
- an old manager's Split the Rest Evenly gives marked people a share, which clears their marks (a claim wins);
  everyone on a current build sees the result. Listed in BACKEND_REVIEW as accepted;
- an old build that edits a **personal** bill drops its marks (its `apply` deletes empty claim records).

### 2.6 Strings and identifiers

| iOS text | Android name (`feature/bills`) |
|---|---|
| `None` | `bill_had_none` |
| `I Didn't Have Any`, `%@ Didn't Have Any`, `Undo Didn't Have Any` | `bill_i_had_none`, `bill_they_had_none` (`%1$s Didn't Have Any`), `bill_undo_had_none` |
| `Didn't have any: %@`, `Nobody had this` | `bill_line_had_none`, `bill_line_nobody_had` |
| `You didn't have any`, `%@ didn't have any` | `bill_line_mine_none`, `bill_line_theirs_none` |
| `The unclaimed %@ is shared equally, leaving out anyone who didn't have a line.` | `bill_split_rest_message_skipping` |
| `%@ that nobody had stays unclaimed.` | `bill_split_rest_nobody_had` |
| `Didn't have any` | `bill_share_among_had_none` |

Identifier: `bill-had-none-<line name>`.

---

## 3. M9.11 Price check on links

### 3.1 What exists today

- `link-preview` (`supabase/functions/link-preview/handler.ts:86-163`) fetches a page through the SSRF guard
  (vetted addresses, TLS by hostname, 8 s, 5 MiB, 5 redirects; M1 §3.3) and returns `price {amountMinor,
  currency}` from JSON-LD offers, `og:`/`product:` price tags or microdata (`parse.ts:263-342`), bounded to
  1…9 999 999 999 with ISO exponents (`parse.ts:57`, `_shared/money.ts:1-26`).
- Quota per account: 60 per rolling hour, 300 per 24 h, every attempt counted (`clearlist_reserve_link_preview`,
  `20261107120000_item_links.sql:37-71`). **There is no server cache**: every request fetches the page.
- Devices cache previews in `Library/Caches/link-previews/<sha256>.json` (Android `cacheDir`), 300 files, fresh for
  7 days (`LinkPreviewCache.freshFor`, `ServicesLinkPreviewService.swift:142`); `load` answers a fresh entry with no
  network, joins in-flight loads, and backs off 1 h after an unavailable answer, 5 min offline, ≥ 60 s account-wide
  after a 429 (`:218-222`, `:258-264`, `:327-358`). Android `core/data` `LinkPreviews.kt:75-147`.
- Item Details' Link section shows the preview card with its price (`ViewsItemLinkSection.swift:135-195`,
  `:218-266`; Android `feature/itemdetail` `LinkSection.kt:74`, `:337`, `:369-381`).
- The price the page had when the link was added isn't kept anywhere durable.

### 3.2 The starting price (baseline)

`LinkPriceBaseline` (iOS `UtilitiesLinkPrice.swift`, new; Android `core/model` `LinkPriceBaseline.kt`):

```swift
nonisolated struct LinkPriceBaseline: Hashable, Codable, Sendable {
    var amountMinor: Int64      // 1…9_999_999_999 (the preview's bound)
    var currency: String        // ^[A-Z]{3}$
    var at: Date                // when the price was read, whole seconds
    var key: String             // LinkPriceBaseline.key(link)
    /// The first 16 lowercase hex digits of SHA-256(UTF-8 link): the preview cache's key cut short.
    static func key(_ link: String) -> String
    func applies(to link: String?) -> Bool   // link.map { Self.key($0) == key } ?? false
    /// All four within bounds, else nil.
    static func bounded(minor: Int64?, currency: String?, at: Date?, key: String?) -> LinkPriceBaseline?
}
```

Key vectors (`LinkPriceTests.baselineKeyIsTheLinksHashPrefix`): `https://www.johnlewis.com/le-creuset-casserole/p123`
→ `427696a74965f92b`; `https://shop.example/p/1?colour=red` → `895027d47b2066f6`; `https://example.com/` →
`0f115db062b7c0dd`.

**Where it's stored:** on the item, synced.
- iOS `ListItem` (`ModelsListItem.swift`, after `link`, `:43-46`): `linkPriceMinor: Int? = nil`,
  `linkPriceCurrency: String? = nil`, `linkPriceAt: Date? = nil`, `linkPriceKey: String? = nil`, optional with
  defaults, not in `init`; a computed `linkPriceBaseline: LinkPriceBaseline? { get set }` over them. CloudKit
  owner step: `CD_linkPriceMinor`, `CD_linkPriceCurrency`, `CD_linkPriceAt`, `CD_linkPriceKey` on `CD_ListItem`.
- Copies keep it with the link (`ListTemplates.copy(of:)`, `ModelsList.swift:618`).
- Android `ListItem` (`core/model/…/ListItem.kt:41-46`): `val linkPrice: LinkPriceBaseline? = null`;
  `ListItemEntity` (`entity/ListEntities.kt:129-157`) four columns (`linkPriceMinor` Long?, `linkPriceCurrency`,
  `linkPriceAt` Instant? through `ColumnConverters`, `linkPriceKey`) and a Room migration.
- Server: four `list_items` columns (§4.2).

**When it's written** (never on a passive view, so showing Item Details writes nothing):
1. **The add bar** (`addLinkItem`, `ViewsListDetailView.swift:1732-1762`): when the 3 s preview has a price, the new
   item is inserted with `linkPriceBaseline = (price, key(link), at: now)` so its first push carries it. When the
   preview comes late, the late-title task also sets the baseline if the item's link is still `link` and it has no
   applicable baseline (independently of the rename), then pushes as it does for the name.
2. **The Link section, on commit** (`commit`, `ViewsItemLinkSection.swift:117-130`): `.set(l)` with a different link
   also sets `linkPriceBaseline = nil`; `.clear` and Remove Link clear it. The section remembers
   `@State committedLink = l`; when its `.task(id: link)` load returns a preview with a price for
   `committedLink == link` and no applicable baseline exists, it writes one with `at` =
   `LinkPreviews.shared.fetchedAt(link) ?? now` (a new accessor; the price may come from a cached fetch).
3. **Check Price Now** with no applicable baseline, on an editable item (§3.4): the checked price becomes it.
Read-only items (viewers, archived) never write it.

A baseline whose `key` doesn't match the item's link is **stale** (an older app changed the link without knowing
about the baseline): it's ignored everywhere and replaced by the next write above. That's why there's no trigger
and no CHECK tying the columns to `link`: a CHECK would refuse an older app clearing a link.

### 3.3 Sync

As M5's cost pair (`ServicesSharedListItemMerge.swift:541-553`, `:581-583`, `:687`):
- `SyncedItemFields` (`:380-425`; Android `core/sync/…/SyncedItemFields.kt:43-67`) gains
  `linkPrice: LinkPriceBaseline?` with `at` as whole epoch seconds, bounded by `LinkPriceBaseline.bounded`.
- **Three-way merge:** one group: when local differs from base, the local value wins whole (never one member's amount
  with another's currency or key).
- **Full rows:** the four columns only once set (`fullBodyFields`, `:611-625`); sole-writer rows send all four, null
  when unset (`optionalColumns`, `:594-601`, gains them with the comment `// 20261107200100 (link price): ROLLOUT
  pushes it before either app ships`).
- **Patches:** `changes(since:)` (`:651-691`) sends the four together whenever the group differs; clearing sends four
  explicit nulls.
- **Apply** (`:693-735`) writes all four. `RemoteListItem` (`ServicesSupabaseManager.swift:380-440`) decodes the
  four (`link_price_minor` is a bigint, a JSON number). Journals written before decode the group as nil, as `link`
  (`:400-402`).
- `ServerBounds`: `linkPriceKeyLength = 16`; the amount bound reuses the preview's (`ServerBounds.maxAmount`, M1 §3.4).
- Realtime sends whole rows; nothing to bind. Viewers' writes are refused by list_items RLS as for every column.

### 3.4 Check Price Now

**`LinkPreviews.check(_ link: String) async -> LinkPriceFetch`** (`ServicesLinkPreviewService.swift`; Android
`LinkPreviews.kt`), `enum LinkPriceFetch: Equatable { case preview(LinkPreview), rateLimited(until: Date),
coolingDown(until: Date), unavailable, offline, signedOut }`:
1. signed out → `.signedOut` (the button is hidden anyway);
2. the account's 429 backoff (`rateLimitedUntil`, `:233-234`) still running → `.rateLimited(until)` with no request;
3. this link was checked less than **60 s** ago (`lastCheck[link]`, in memory only) → `.coolingDown(until)`;
4. a network load of the link in flight → its answer is the check's;
5. otherwise **one** `fetch(link)` now, **bypassing** the 7-day freshness and the link's own `unavailable`/`offline`
   backoffs (a person asked). The answer is handled exactly as `resolve` handles it (`:332-345`): a preview is
   stored and written to the cache (so the card and rows update), a 429 sets the account backoff (≥ 60 s),
   failures set the link's backoffs for passive loads.
6. `lastCheck[link] = now` after any network answer.

The server side is unchanged: a check is one ordinary `link-preview` request and one unit of the 60/h and 300/24 h
quota. There's no server cache to bypass. Abuse limits are therefore: the account quota (shared with previews),
the 60 s per-link cooldown, one request in flight per link, the existing SSRF guard and 8 s deadline, and no
retries without a tap.

**`LinkPriceCheck.compare(baseline:link:current:) -> Comparison`** (pure, `UtilitiesLinkPrice.swift`; Android
`core/features-logic` `LinkPriceCheck.kt`):

```swift
enum Comparison: Equatable {
    case lower(by: Int64, was: LinkPriceBaseline)
    case higher(by: Int64, was: LinkPriceBaseline)
    case same(was: LinkPriceBaseline)
    case firstPrice                          // a price, and no applicable baseline
    case otherCurrency(was: LinkPriceBaseline)
    case noPrice(was: LinkPriceBaseline?)    // the page had no price (or an applicable baseline, shown)
}
```

Vectors (`LinkPriceTests.priceComparisonVectors`; L = the John Lewis link, B = GBP 23900, key(L), 2026-10-03):

| Baseline | Link | Current | Result |
|---|---|---|---|
| B | L | GBP 19900 | `lower(by: 4000)` |
| B | L | GBP 25100 | `higher(by: 1200)` |
| B | L | GBP 23900 | `same` |
| nil | L | GBP 19900 | `firstPrice` |
| B | `https://example.com/` | GBP 19900 | `firstPrice` (stale key) |
| B | L | EUR 22900 | `otherCurrency(was: B)` (the baseline is kept) |
| B | L | nil | `noPrice(was: B)` |
| nil | L | nil | `noPrice(was: nil)` |

### 3.5 UI (iOS `ViewsItemLinkSection.swift`; Android `LinkSection.kt`)

`ItemLinkSection` gains `@Binding var baseline: LinkPriceBaseline?`
(`editableBinding(\.linkPriceBaseline)`, `ViewsItemDetailSheet.swift:62-70`, `:102`). Below the preview card in the
"Has link" state (`:191-193`), a price block, all 15 pt / 13 pt `.font(.app(...))` text that wraps:

| State | UI |
|---|---|
| Baseline applies, nothing checked yet | `Price when added: £239.00 on 3 Oct 2026` (13 pt secondary, id `item-link-price-baseline`; the date as `BillText.dateText`'s style, abbreviated, device zone) |
| Idle | Button `Label("Check Price Now", systemImage: "arrow.clockwise")`, tinted like "Add Link" (`:52-64`), id `item-link-check-price`. Hidden when signed out. Viewers see it (checking writes nothing for them). |
| Checking | the button disabled, its label `ProgressView` + `Checking price…`, id `item-link-price-checking` |
| Result | a block (id `item-link-price-result`), `.accessibilityElement(children: .combine)`, then `Checked at 14:05` (13 pt secondary). The button stays, disabled until the cooldown ends. |

Result texts, by `Comparison` (amounts `MinorUnits.text`):
- `lower`: `Now £199.00` (15 pt semibold) / `£40.00 less than when added` (13 pt, `theme.text`, with
  `arrow.down` in the accent colour); `higher`: `Now £251.00` / `£12.00 more than when added` (`arrow.up`,
  `Color.warningText`); `same`: `Now £239.00` / `Same as when added`. The words carry the meaning; colour only
  repeats it.
- `firstPrice`: `Now £199.00` / editable: `Saved as the starting price.` (and the baseline is written); read-only:
  `No starting price was saved for this link.`
- `otherCurrency`: `Now €229.00` / `The price was in GBP when added, so it can't be compared.`
- `noPrice`: `No price found on the page.` and, with a baseline, `It was £239.00 when added on 3 Oct 2026.`
- `.unavailable`: `Couldn't check the price. Try again later.`; `.rateLimited(until)`:
  `Too many checks. Try again in <m> min.` (m = ceil(minutes), at least 1); `.offline`:
  `You're offline. Try again when you're connected.`; `.coolingDown`: the last result stays (the button is disabled).

Accessibility: when a check finishes, post the result's text (iOS `AccessibilityNotification.Announcement`;
Android `liveRegion = LiveRegionMode.Polite` on the block). The button's label is the text shown. Dynamic Type and
font scale 2.0: the block stacks; a screenshot at 2.0 is added on Android.

### 3.6 Strings and identifiers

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

Identifiers: `item-link-check-price`, `item-link-price-checking`, `item-link-price-baseline`, `item-link-price-result`.

### 3.7 Old clients

- Builds before this release never send or read the columns: their full rows leave them out (merge-duplicates
  updates only the columns sent), so a baseline survives their edits; a link they change leaves a stale baseline,
  which the key makes harmless.
- An older iOS build on the same iCloud ignores the four CloudKit fields; CloudKit keeps them.

### 3.8 Compliance (plan §9)

On demand only: nothing runs without a tap, nothing is scheduled, no alert is sent, and the request is the same
single page fetch a preview makes (identified User-Agent, no cookies, the user's language; M1 §3.3). No new data
category: the baseline is a public price on an item the members already share.

### 3.9 Design note: scheduled price tracking and price-drop alerts (not built)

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
  1. **Retailers' terms of use.** Many prohibit automated access, scraping or price monitoring. A review should
     decide whether to watch only sites whose terms and `robots.txt` allow it, or to use official feeds or affiliate
     APIs, whose own terms set how prices may be cached and shown.
  2. **UK database right and copyright.** Repeated, systematic extraction of even small parts of a retailer's
     product database, and storing product titles and images, can raise database-right and copyright questions
     that a single on-demand preview doesn't.
  3. **Personal data (UK GDPR).** A watch list is personal data about a user's purchase interests: lawful basis,
     privacy-policy text (`web/src/pages/Legal.tsx`), retention, deletion with the account, and the Play Data
     Safety and App Privacy entries.
  4. **Notifications.** Apple's App Review Guideline 4.5.4 limits push notifications used for promotions and needs
     explicit opt-in for them; whether price-drop alerts count, and Google Play's equivalent, should be confirmed.
  5. **Accuracy and consumer law.** A wrong "price dropped" alert could mislead; the copy, the timestamp shown and a
     "check before buying" label need approval.
  6. **Operations.** Egress costs, retailers blocking the Edge function's addresses (which would also break
     previews), and a kill switch.

---

## 4. Migrations (complete files as designed)

House style as `20261107160000_bills.sql`: comments that say why, `SET search_path = ''`, fully qualified names,
grants revoked from clients on functions.

### 4.1 `supabase/migrations/20261107200000_bill_extras.sql`

```sql
-- Bill extras (holiday plan M9.9 and M9.10, 12 November 2026).
--
-- M9.9, grocery splits: a grocery receipt scanned on a shared list can become
-- a bill whose lines are the receipt's and whose claims start from who each
-- matched item is for. receipt_id is the scanner's own receipt record's id
-- (receipts stay on their devices; nothing else of them comes here), so a
-- receipt is split at most once per list while that bill is live. It's set on
-- insert and never changes.
--
-- M9.10, "I didn't have any": a person says they had none of a line, so Split
-- the Rest Evenly leaves them out of it. The mark is the pair's claim row with
-- no parts and had_none set: the same key, policies, realtime and upsert as a
-- claim. People mark their own places; a bill's managers mark guests' and
-- former members' places, never another member's. A claim always wins: any
-- parts clear the mark, so an older app that claims the line (or runs Split
-- the Rest Evenly) simply overrides it.
--
-- Step A. Non-destructive: two columns with defaults, a partial unique index,
-- two triggers. Older apps never send the columns and pull claims with
-- parts > 0 only, so they never see a mark.

ALTER TABLE public.bills ADD COLUMN receipt_id uuid;
-- One live split per receipt and list. A deleted bill frees the receipt; a
-- closed one still counts. A second insert with another id is a 23505.
CREATE UNIQUE INDEX bills_one_per_receipt ON public.bills (list_id, receipt_id)
  WHERE receipt_id IS NOT NULL AND deleted_at IS NULL;

-- The insert's receipt_id stays, whoever writes the row.
CREATE FUNCTION public.bills_receipt_fixed() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  NEW.receipt_id := OLD.receipt_id;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.bills_receipt_fixed() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER bills_receipt_fixed BEFORE UPDATE OF receipt_id ON public.bills
  FOR EACH ROW EXECUTE FUNCTION public.bills_receipt_fixed();

ALTER TABLE public.bill_claims
  ADD COLUMN had_none boolean NOT NULL DEFAULT false,
  ADD CONSTRAINT bill_claims_had_none_no_parts CHECK (NOT had_none OR parts = 0);

-- Runs after bill_claims_guard (a table's triggers fire in name order), so
-- the guard's refusals (not on the list, a closed or deleted bill, someone
-- else's place for a non-manager) come first and tell a stranger nothing more.
-- Only a mark being set is judged: an older manager app's {parts: 0} upsert
-- onto a member's marked row leaves the column out and keeps the mark.
CREATE FUNCTION public.bill_claims_had_none() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_user uuid;
BEGIN
  IF NEW.parts > 0 THEN
    NEW.had_none := false;
    RETURN NEW;
  END IF;
  IF NEW.had_none AND auth.uid() IS NOT NULL AND (TG_OP = 'INSERT' OR NOT OLD.had_none) THEN
    SELECT p.user_id INTO v_user FROM public.bill_participants p WHERE p.id = NEW.participant_id;
    IF v_user IS NOT NULL AND v_user <> auth.uid() THEN
      RAISE EXCEPTION 'Only they can say they had none' USING ERRCODE = '42501';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.bill_claims_had_none() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER bill_claims_had_none BEFORE INSERT OR UPDATE ON public.bill_claims
  FOR EACH ROW EXECUTE FUNCTION public.bill_claims_had_none();
```

Builder checks (stop and report if one fails; don't weaken the design):
- the trigger order really is `bill_claims_guard` then `bill_claims_had_none` (`pg_trigger` by `tgname`);
- PostgREST's ignore-duplicates insert is `ON CONFLICT (id) DO NOTHING`, so a different id for a split receipt is a
  `23505` and not ignored (assert it with that exact SQL in PGlite);
- `bills-schema.test.mjs` ("the file adds only its five tables…", `:40`) still passes: it reads only `20261107160000`.

### 4.2 `supabase/migrations/20261107200100_item_link_price.sql`

```sql
-- The link's starting price (holiday plan M9.11, 12 November 2026). "Check
-- Price Now" in Item Details fetches the page again through link-preview, on
-- the person's tap (nothing runs on a schedule), and shows the change since
-- the link was added. The four columns are one value: the price in minor
-- units, its currency, when it was read, and which link it was read from
-- (link_price_key: the first 16 hex digits of the link's SHA-256). A baseline
-- whose key isn't the item's link is stale (an older app changed the link):
-- the apps ignore it and replace it. No CHECK ties it to link, so an older
-- app can still clear a link.
--
-- Non-destructive: four nullable columns with CHECKs. RLS, grants and realtime
-- are unchanged: owners and editors write them, viewers read them. Apps send
-- them only once set, except the owner's sole-writer rows (the first share,
-- the personal backup), which send them as nulls: this must be live before any
-- build of this release ships (ROLLOUT).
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

Builder check: no function or view lists `list_items` columns explicitly (M1 found none,
`20261107120000_item_links.sql:8-9`; re-check after M5 and M8 with a grep for `list_items (` in function bodies).

---

## 5. Tests (names are the contract; Android uses the same names as sentences)

### 5.1 Backend (`supabase/tests`, PGlite; fixtures from `bills-fixture.mjs`)

`bill-extras.test.mjs` (new):
1. `the file adds receipt_id with one live split per receipt and list, had_none with its check, and two triggers, and nothing else`
2. `receipt_id is kept from the insert; nobody changes it, the service role included`
3. `a second live bill for a receipt on the list is refused 23505, also as an ignore-duplicates insert with another id; the same id again is ignored; a deleted split frees the receipt; a closed one doesn't; another list may split it`
4. `a member marks their own line and unmarks it; a claim clears the mark; parts and had_none never both hold`
5. `managers mark guests and former places, never another member; members mark nobody else`
6. `mark refusals tell someone off the list nothing: the guard answers first, whatever the place` (a stranger's mark on a member place and on a guest place both get the guard's `Not a member of this list`)
7. `a closed or deleted bill refuses marks until reopened`
8. `an older app's claim on a marked line clears the mark; an older manager's unclaim of a member's marked row keeps it`
9. `marks don't count in capacity: line edits, over-claim checks and returning places sum parts only`
10. `the extras probe is one primary-key lookup that finds nothing; without the migration it's 42703` (plan check as `bills-rls.test.mjs:302`)
11. `the unfiltered claims pull returns marks and unclaims to members only`

`list-item-link-price.test.mjs` (new):
1. `the four link price columns are all or none, bounded, and need nothing else`
2. `owners and editors write the baseline, viewers can't; an older app's full row without the columns keeps it`
3. `clearing a link leaves the baseline, which the apps ignore by its key` (documents the no-CHECK decision)

Updates: the rollout-order test needs both ROLLOUT entries; `full-schema.test.mjs` replays both migrations.
**Mutation targets** (each must fail a test above): drop `deleted_at IS NULL` from the index (3); drop `list_id`
from it (3); drop the pin trigger (2); drop the `parts > 0` normalisation (4, 8); drop the CHECK (4); let managers
mark members (5); rename the trigger to sort before the guard (6); drop `OR NOT OLD.had_none` (8); widen
`link_price_range` to 0 (1); drop the key format (1); drop `link_price_whole` (1).

### 5.2 iOS (Swift Testing, `@MainActor @Suite`)

- `ClearlistTests/GrocerySplitTests.swift` (new): `receiptLinesBecomeBillLinesInMinorUnits` (R1, R4, R6),
  `negativeLinesBecomeTheDiscountAndZeroLinesGo`, `taxIsAddedOnTopOnlyWhenTheTotalSaysSo` (R2, R3),
  `onlySavingsIsNothingToSplit` (R5), `assigneesWinThenAddersThenNobody`, `nameOnlyAssigneesBecomeGuestsUnlessTheyNameOneMember`,
  `severalPeopleOnOneLineShareIt`, `oldTicksDontMatchButLastNightsDo`, `offlineAddersFallBackToNames`,
  `itemsNotYetUploadedAreMine`, `prefilledClaimsSplitExactly`, `theOfferNeedsASharedListYouCanBillAndTheExtras`,
  `aSplitReceiptOpensItsBillInsteadOfASecond`.
- `BillEditorFormTests`: `groceryAssignmentsFollowWhoIsThere`, `assignmentLabelsReadOneTwoOrShared`,
  `editingAQuantityKeepsTheAssignment`.
- `BillMathTests`: `splitTheRestSkipsPeopleWhoHadNone` (V16, V19), `splitTheRestLeavesLinesNobodyHad` (V17, twice),
  `aClaimVoidsAStaleHadNoneMark` (V18), `sharedVectorsSplitTheRest` (the JSON `splitRest` set).
- `BillPresentationTests`: `hadNoneShowsOnTheRowAndInVoiceOver`, `nobodyHadThisWhenEveryoneSaysSo`,
  `theNoneControlShowsOnlyForPlacesYouMayMark`, `pickBannerHidesOnceYouSayYouHadNone`,
  `splitRestMessageSaysWhoIsLeftOutAndWhatStays`, `splitTheRestHidesWhenItWouldChangeNothing`.
- `BillModelTests`: `personalBillsKeepHadNoneMarks`, `theNewestRecordWinsBetweenAMarkAndAClaim`.
- `SharedBillsTests`: `prefilledClaimsGoAfterTheLinesAndBeforeTheAlert`, `receiptIDGoesOutOnlyWhenSet`,
  `aSecondSplitIsRefusedAsAlreadySplitAndDropsItsOps`, `hadNoneGoesOutAsAClaimWithTheMark`,
  `aPlainUnclaimStillSendsOnlyParts`, `pullsKeepMarksAndSnapshotsReadThem`, `aClaimOverAMarkShowsTheClaim`,
  `managersCantMarkMembers`, `extrasWaitForTheProbe`, `signOutForgetsTheExtrasProbe`.
- `ClearlistTests/LinkPriceTests.swift` (new): `baselineKeyIsTheLinksHashPrefix`, `priceComparisonVectors`,
  `aStaleBaselineForAnotherLinkIsIgnored`, `checkBypassesFreshnessButNotTheRateLimit`, `checksCoolDownPerLink`,
  `aCheckJoinsALoadInFlight`, `addingALinkSavesItsFirstPrice`, `aLatePreviewSavesThePriceForTheSameLinkOnly`,
  `changingOrRemovingTheLinkClearsTheBaseline`, `viewersCheckButNeverSave`, `passiveViewsNeverWriteABaseline`.
- Sync (`SharedListItemMergeTests` or the suite that holds `SyncedItemFields` tests): `linkPriceMergesAsOneGroup`,
  `linkPriceGoesInFullRowsOnlyOnceSet`, `soleWriterRowsSendLinkPriceNulls`, `remoteRowsBringTheBaseline`,
  `journalsWithoutLinkPriceDecode`.
- UI (`ClearlistUITests/BillUITests.swift`, signed out, personal bill): `testHadNoneLeavesYouOutOfSplitTheRest`:
  manual bill, lines "Wine" 30.00 and "Pasta" 12.00, guest Sam; `bill-claiming-for-Sam`, tap `bill-had-none-Wine`;
  `bill-menu` ▸ `bill-split-rest` ▸ `Split Evenly`; `bill-claiming-for-You`; assert `bill-your-total` reads
  "Your total £36.00" (you get all the wine and half the pasta), and `bill-progress` reads "£42.00 of £42.00 claimed".
  The gate's UI tests go up by 1. M9.9 and M9.11 need a server, so their flows are unit-tested.

Mutation targets (each must fail a test): `splitTheRestEvenly` ignoring marks; a mark not voided by a claim; the
banner ignoring marks; `had_none` sent on plain unclaims; the pull keeping `parts=gt.0`; a marked row with parts read
as a mark; adder before assignee; guests deduped case-sensitively; the cutoff a day late or early; negative lines
kept as lines; the tax tolerance 0 or 2; the key cut to 15 or 17; a stale key accepted; a check honouring
freshness; no cooldown; a viewer's check writing; the link change not clearing the baseline; the group merged per
field.

### 5.3 Android (names follow iOS)

- `core/features-logic`: `GrocerySplitTest`, `BillMathTest` additions, `LinkPriceCheckTest` (each iOS name; the cutoff
  and SHA-256 pinned on ART through `:compat:device`).
- `core/database`: `ClearlistMigrationsTest`: `a version n database migrates with had none false on every claim`,
  `a version n database migrates with no link price on any item`; `BillDaoTest`: `had none marks round trip`.
- `core/data`: `SharedBillsTest` (the SharedBillsTests names), `LinkPreviewsTest` (the check names), `RoomBillStoreTest`
  (`personal bills keep had none marks`).
- `core/sync`: `SyncedItemFieldsTest` (the five sync names).
- `core/network`: `BillRowsTest` (`a mark's body has had none; a claim's doesn't`), `SupabaseRestTest`
  (`item adders are asked fifty at a time`).
- `feature/bills`: `BillClaimViewModelTest` (marking, the menu's visibility, Split the Rest's message),
  `BillEditorViewModelTest` (grocery assignment), `BillSourcesTest` additions (§1.8, §2.6 strings and identifiers
  against `ViewsBillClaimView.swift`, `ViewsComponentsBillLineRow.swift`, `ViewsBillEditorView.swift`,
  `ViewsGrocerySplitSheet.swift`).
- `feature/receipts`, `feature/analytics`, `feature/itemdetail`: the sources tests for their new strings and ids
  (`LinkSourcesTest` gains §3.6).
- `:app`: `BillVectorsSourcesTest` (the JSON still equals iOS's), `StringResourcesTest`.
- Screenshots (Roborazzi, new and deliberate): the claim screen with marks; the grocery review's Who Had What; the
  Link section with a lower and a first-price result; the last at font scale 2.0 and RTL.

---

## 6. Docs to update

- **`android/docs/API_CONTRACT.md`:** §2.2 (the four `link_price_*` columns, `:293` neighbourhood); §2.11 Bills
  (`bills.receipt_id`, the index, `bill_claims.had_none`, both triggers); §5.20 (the mark body, the unfiltered
  claims pull, the extras probe, `itemAdders`); §7 (none); §10 invariants: a claim always wins over a mark; a mark
  op carries `had_none`, a claim op doesn't; `receipt_id` only on a grocery split's insert; the link price group
  travels whole and is ignored unless its key matches `link`.
- **`android/docs/SYNC_SPEC.md` §12:** §12.3 the extras probe; §12.4 the unfiltered claims pull; §12.5 the mark op,
  the `alreadySplit` refusal; §12.1 marks in snapshots. §4 (item merge): the link price group. Then
  `python3 tools/test_port_map.py`.
- **`supabase/ROLLOUT.md`:** both migrations in step A, with: "adds `bills.receipt_id`, `bill_claims.had_none` and
  two triggers; older apps never read them; new apps hide grocery splits and 'I didn't have any' until the probe
  finds the column" and "adds four `list_items` columns; required before any build of this release ships (sole-writer
  rows send them)". Smoke checks: a second split of one receipt gives 409; a viewer can't write `link_price_minor`.
- **`supabase/BACKEND_REVIEW.md`:** "12 November: bill extras and link prices (local only)": the trigger order as
  the information-leak guard, "a claim wins" with older clients, the 23505 path, the no-CHECK decision on link
  prices, and the deferred tracking note (§3.9).
- **`android/docs/IOS_FEATURE_INVENTORY.md`** §6 identifiers; **`android/STATUS.md`** log lines;
  **`docs/IOS_RECOMMENDED_CHANGES.md`** for anything the ports find.
- **`web/src/pages/Legal.tsx`** (draft, owner reviews): "When you tap Check Price Now, our server fetches the item's
  page once to read its price, as it does for previews; we keep the price the link had when it was added, with the
  item. Nothing checks prices in the background." Grocery splits add no new data category (they are bills, already
  covered).
- **`android/docs/PLAY_DATA_SAFETY.md`:** no new data type; note that receipt ids (random identifiers) go with
  shared bills.
- **`docs/plans/2026-11-overnight-report.md`:** the decisions below, the owner steps, the M8 notes.

## 7. Owner steps

1. Deploy `20261107200000_bill_extras.sql` and `20261107200100_item_link_price.sql` before any build of this release
   (no Edge function changes).
2. Deploy the CloudKit schema: `CD_hadNone` on `CD_BillClaim`; `CD_linkPriceMinor`, `CD_linkPriceCurrency`,
   `CD_linkPriceAt`, `CD_linkPriceKey` on `CD_ListItem`.
3. Review the privacy-policy sentence (§6).
4. Before anything scheduled for prices: the legal sign-off in §3.9.
5. On a real device: a grocery split from a shared list on both platforms; "None" on both; a price check on a
   retailer page that publishes JSON-LD offers.

## 8. Interface with M8 (being designed in parallel; not redesigned here)

- **Grocery-split bills are ordinary bills.** `one_paid`, the scanner pays, `source = scan`. M8's balances must count
  them like any bill: no filter on `source` or `receipt_id`. A household's running balance from shared shops comes
  for free.
- **Marks have no money effect.** M8's debts per bill are `BillMath.Result.owed` pairs (M7 §2.4), unchanged. If M8's
  quick expense ("split between Sam, Alex and me") builds claims with `shareAmong` or `splitTheRestEvenly`, the new
  `hadNone` input defaults to empty.
- **Shared types grow here:** `BillSnapshot.receiptID`, `BillSnapshot.hadNone`, `BillMath.Input.hadNone`,
  `BillDraft.receiptID`, `BillDraft.Line.claimants`, `BillStore.setHadNone`, `BillStoreError.alreadySplit`,
  `SharedBills.extrasAvailable`. If M8 adds fields to the same types, whichever lands second rebases; defaults keep
  every existing call site compiling.
- **Settlements** made by M8's "Mark as paid" on a grocery split reference its `bill_id` as for any bill.
- **Numbering:** M8's migrations and Room bump come first; this design takes the next free numbers (header).
- **Notification:** unchanged, so M8's own alerts (if any) don't interact.

## 9. Decisions

| # | Decision | Rejected | Why |
|---|---|---|---|
| G1 | A grocery split is an M7 bill (`one_paid`, scanner pays, `source = scan`) built from the **saved** receipt | a new bill kind; a new `source` value | One model for claims, balances, alerts; widening `source` needs a CHECK change and old clients read unknown values as `manual` |
| G2 | The adder is the server's `list_items.user_id`, fetched for the split (50 ids a request), falling back to an exact unique name match on `addedBy` when offline | storing the adder's account on every item | A CloudKit field, a Room migration and two receive paths for a value read once per split |
| G3 | Assignee (account) → assignee (name: a member if exactly one matches, else a guest) → adder → nobody; several people on a line share it evenly | first match only; assignee names always guests | Follows the plan's order; a name-only assignee is usually someone without the app, but a legacy name that matches one member is that member |
| G4 | Every negative line is the bill's discount, pro rata; zero lines dropped | attaching a saving to the line above | The grocery parse (pinned byte for byte) can't tell item savings from basket savings; M7's OCR path already does this |
| G5 | Tax counts as added on top only when the receipt's total says so (±1 minor unit) | trusting the parse's `tax` | The grocery parse doesn't say whether tax is included; UK VAT is the common case |
| G6 | Matching takes unticked items and items ticked since 00:00 the day before the receipt | unticked only (check-off's rule) | People tick while shopping; check-off runs first |
| G7 | `bills.receipt_id` with a partial unique index on live bills per list | a device-only guard; deterministic bill ids | The server enforces one split even across devices; deterministic ids break after a deleted split, which can't be restored |
| G8 | Offered after check-off, and from Receipt details; review in the M7 editor plus "Who Had What"; the claim screen opens after saving | a new editor | Reuses M7's tested save path, latch and people section |
| H1 | A mark is a claim row with `parts = 0, had_none = true`; a claim always wins | a separate table; `parts = -1` | Same key, RLS, realtime, outbox and upsert; a table needs its own probe-gated binding and two writes; a sentinel corrupts three guards' sums |
| H2 | People mark themselves; managers mark guests and former members only | managers mark anyone | The plan: only the person, or a manager for guests |
| H3 | The mark trigger runs after the claims guard | rewriting the guard | No copy of the as-built guard to drift; the guard's refusals stay first, so nothing leaks |
| H4 | Claims pull unfiltered | `or=(parts.gt.0,had_none.is.true)` | Works with and without the column, needs no probe; a full-replacement pull mustn't drop marks |
| H5 | One-tap `None` capsule on the row, plus menu and VoiceOver actions; shown only where it changes something | menu only | The plan's "one tap"; hidden on lines already claimed or fully taken, to keep rows quiet |
| H6 | Marking counts as having looked for the pick banner | banner until every line is answered | Keeps M7's first-contact meaning; Dismiss still exists |
| H7 | One extras probe (`bills?select=receipt_id`) gates M9.9 and M9.10 UI | per-feature probes | One migration, one probe; old servers degrade quietly |
| P1 | The starting price is four synced item columns with a link-hash key | the device cache; a device-only file | "Since it was added" must read the same for every member and device; the cache is purgeable |
| P2 | No trigger or CHECK ties the baseline to `link`; the key marks it stale | a clearing trigger; a CHECK | A CHECK would refuse an older app clearing a link; the key needs no server logic |
| P3 | Written on add (add bar, Link section) and on a first explicit check; never on a passive view; never by viewers | write on every preview load | No writes from merely opening an item; viewers can't write items |
| P4 | Check Price Now bypasses the 7-day freshness and per-link backoffs, not the account 429; 60 s per-link cooldown; no server change | a new `nocache` flag; a separate quota | The server has no cache; the existing 60/h, 300/day quota already bounds load |
| P5 | Another currency is shown, never compared, and the baseline is kept | converting with M8's FX | A geo-switched page isn't a price change; conversion would invent one |
| P6 | Scheduled tracking and alerts are a design note only | building them behind a flag | Plan §9; the legal questions in §3.9 |

## 10. Tasks (dependency order; ∥ = can run in parallel; files each touches)

Plan §4 models: maths, SQL and RLS `opus`; sync engines `opus`; Edge, iOS and Android implementation `sonnet`; docs
`haiku`; every extra ends with the `opus` adversarial review (§8.5). Never run Gradle and iOS UI tests together.

| # | Task | Model | After | ∥ with | Files |
|---|---|---|---|---|---|
| 1 | Backend: `20261107200000_bill_extras.sql`, `bill-extras.test.mjs`, ROLLOUT entry; run the mutation list | opus | — | 2, 7 | `supabase/migrations/20261107200000_bill_extras.sql`, `supabase/tests/bill-extras.test.mjs`, `supabase/ROLLOUT.md` |
| 2 | iOS maths and values: `LinePerson`, `Input.hadNone`, `countedHadNone`, `splitTheRestEvenly`, `BillSnapshot.hadNone/receiptID`, `BillDraft.receiptID`, `Line.claimants` + `bounded()`; vectors V16–V19 into `BillVectors.json`; `BillMathTests` | opus | — | 1, 7 | `UtilitiesBillMath.swift`, `ClearlistTests/BillVectors.json`, `ClearlistTests/BillMathTests.swift` |
| 3 | iOS `GrocerySplit` core (§1.3–1.4) and `GrocerySplitTests` | opus | 2 | 1, 7, 8 | `UtilitiesGrocerySplit.swift` (new), `ClearlistTests/GrocerySplitTests.swift` (new) |
| 4 | iOS bill stores and sync: `setHadNone`, `BillRules.canMarkHadNone`, `alreadySplit`, pre-filled claims in `create` (both stores), SwiftData `BillClaim.hadNone`, mark op, unfiltered pull, snapshots and optimistic apply, extras probe, `23505` mapping, `itemAdders` | opus | 2 | 3, 8 | `ServicesBillStore.swift`, `ServicesSharedBills.swift`, `ModelsBill.swift`, `ServicesSupabaseManager.swift`, `ClearlistTests/SharedBillsTests.swift`, `ClearlistTests/BillModelTests.swift` |
| 5 | iOS M9.10 UI: row caption, `None` capsule, menu, VoiceOver, Split the Rest message and visibility, Share Among caption, banner rule; presentation tests; the UI test | sonnet | 4 | 6 (different files) | `ViewsComponentsBillLineRow.swift`, `ViewsBillClaimView.swift`, `ViewsBillShareAmongSheet.swift`, `UtilitiesBillText.swift`, `ClearlistTests/BillPresentationTests.swift`, `ClearlistUITests/BillUITests.swift` |
| 6 | iOS M9.9 UI: offer sequence, already-split alert, Receipt details entry and `Split With`, `ViewsGrocerySplitSheet`, editor `Who Had What`, form assignment; form tests | sonnet | 3, 4 | 5 | `ViewsReceiptReviewView.swift`, `ViewsReceiptDetailView.swift`, `ViewsGrocerySplitSheet.swift` (new), `ViewsBillEditorView.swift`, `UtilitiesBillEditorForm.swift`, `ClearlistTests/BillEditorFormTests.swift` |
| 7 | Backend: `20261107200100_item_link_price.sql`, `list-item-link-price.test.mjs`, ROLLOUT entry | opus | — | 1, 2, 3 | `supabase/migrations/20261107200100_item_link_price.sql`, `supabase/tests/list-item-link-price.test.mjs`, `supabase/ROLLOUT.md` (after 1, or merge the two entries) |
| 8 | iOS link price model and sync: `LinkPriceBaseline`, `ListItem` fields, copies, `SyncedItemFields` group, `RemoteListItem`, `ServerBounds`; sync tests | opus | 7 (semantics only) | 3, 4 | `UtilitiesLinkPrice.swift` (new), `ModelsListItem.swift`, `ModelsList.swift`, `ServicesSharedListItemMerge.swift`, `ServicesSupabaseManager.swift`, the merge test suite |
| 9 | iOS Check Price Now: `LinkPreviews.check`, `fetchedAt`, `LinkPriceCheck.compare`, Link section price block, add-bar baseline; `LinkPriceTests` | sonnet | 8 | 5, 6 | `ServicesLinkPreviewService.swift`, `UtilitiesLinkPrice.swift`, `ViewsItemLinkSection.swift`, `ViewsItemDetailSheet.swift`, `ViewsListDetailView.swift`, `ClearlistTests/LinkPriceTests.swift` (new) |
| 10 | iOS gate, then `opus` review of 1–9 (wire rules, RLS, maths, tests that would pass on broken code); fixes | opus | 1–9 | — | as found |
| 11 | Android maths and `GrocerySplit` port; `BillVectors.kt`; tests | sonnet | 2, 3 | 12 | `core/features-logic/…/BillMath.kt`, `Bills.kt`, `BillVectors.kt` and their tests; `core/data/…/GrocerySplit.kt` (new) and `GrocerySplitTest` |
| 12 | Android `LinkPriceBaseline`, `LinkPriceCheck`, `ListItem`, `ListItemEntity`, Room migration (M9.11), `SyncedItemFields` group | sonnet (opus review in 15) | 8 | 11 | `core/model/…/LinkPriceBaseline.kt` (new), `ListItem.kt`, `core/features-logic/…/LinkPriceCheck.kt` (new), `core/database/…/ListEntities.kt`, `ClearlistMigrations.kt`, `ClearlistDatabase.kt`, schema JSON, `core/sync/…/SyncedItemFields.kt`, `core/network` remote rows |
| 13 | Android bills data: `BillClaimEntity.hadNone` + Room migration (M9.10), `RoomBillStore`, `BillStore.setHadNone`, `SharedBills` (mark op, pull, snapshots, probe, `23505`), `SupabaseRest.itemAdders` | sonnet (opus review in 15) | 4, 11 | 12 (different files; Room migrations are re-sequenced by whichever lands second) | `core/database/…/BillEntities.kt`, `RoomBillStore.kt`, `ClearlistMigrations.kt`, `core/data/…/BillStore.kt`, `SharedBills.kt`, `core/network/…/SupabaseRest.kt` |
| 14 | Android UI: `feature/bills` (row, menu, Split the Rest, Share Among, Who Had What, split route), `feature/receipts` and `feature/analytics` (offer, already split, detail entry, `onSplit`), `feature/listdetail` (banner), `feature/itemdetail` (price block), shell wiring, strings, sources tests, screenshots | sonnet | 5, 6, 9, 11–13 | — | the modules named |
| 15 | Android gate, then `opus` review of 11–14 (parity, wire rules, Room); fixes | opus | 14 | 16 | as found |
| 16 | Docs (§6): API_CONTRACT, SYNC_SPEC + port map, ROLLOUT text, BACKEND_REVIEW, IOS_FEATURE_INVENTORY, STATUS, Legal draft, PLAY_DATA_SAFETY, report | haiku | 10 (iOS facts), 15 (Android facts) | 15 (draft early, finish after) | `android/docs/API_CONTRACT.md`, `android/docs/SYNC_SPEC.md`, `android/docs/TEST_PORT_MAP.md`, `supabase/ROLLOUT.md`, `supabase/BACKEND_REVIEW.md`, `android/docs/IOS_FEATURE_INVENTORY.md`, `android/STATUS.md`, `web/src/pages/Legal.tsx`, `android/docs/PLAY_DATA_SAFETY.md`, `docs/plans/2026-11-overnight-report.md` |

If time runs short, the plan's order holds: 9 (tasks 1–6, 11, 13–14), then 10 (it shares tasks 1, 2, 4, 5, 13, 14),
then 11 (tasks 7–9, 12, 14). Migration 1 carries both 9 and 10; if 10 is dropped, its column stays unused and
harmless.

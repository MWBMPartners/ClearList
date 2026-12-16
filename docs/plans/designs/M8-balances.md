# M8 design: balances, settle up, payment links, currencies, quick expenses, recurring shared bills

Design for plan §6 M8 (`docs/plans/2026-11-holidays-itineraries-bills.md:544-583`), within the ground rules
(`:12-62`), the model assignments (§4, `:141-166`), the checks (§8, `:657-679`), the compliance guardrails (§9,
`:681-708`: ClearList never holds, starts or routes money) and the owner steps (§10, `:710-721`). It builds on M7
(`docs/plans/designs/M7-bills.md`, all committed) and M5's trip trees (`docs/plans/designs/M5-trips.md`). Builders
implement this without more design decisions. Order: maths core and its vectors first (iOS, then the Android port),
backend in parallel, then iOS data and screens, then Android, then docs.

Citations are `file:line` on `feature/holiday-planning` at `0a161acf`. iOS paths are relative to `ios/Clearlist/`
unless they start with `ClearlistTests/`; Android paths are relative to `android/`; backend paths to `supabase/`.
Re-find an anchor by its symbol if a line has moved.

**Numbering.** Migration **`20261107170000_balances.sql`**. It runs after the cross-milestone seams fix
`20261107160100_trip_bill_seams.sql`, which this design assumes: the tree guard refuses moving a stop that has bills
or settlements to another root (`23514`, hint `has_bills`), and `clearlist_set_list_muted` resolves a stop to its
root. So a trip's set of lists, and with it a trip's balance, can't lose a stop's bills by a move. That file also
replaces `clearlist_bill_list_role` (every ancestor must be live), which every M8 check goes through unchanged. M9's
`20261107200000_bill_extras.sql` (being written) sorts after this file and replaces none of the functions M8
replaces; its `bills.receipt_id` and `bill_claims.had_none` don't affect balances (claims of 0 parts count for
nothing). **Room version 7.** **CloudKit:** four new optional fields on the existing `CD_BillSettlement` record type.

**Bill UI on trips.** The seams work is adding "Scan Bill" and "Bills" to the trip screens on both apps now (M7 had
none: `ViewsTripRootView.swift:325-365` has no bill entries). M8 adds "Add Expense" and "Balances" beside them
(§9.2). If the seams work hasn't landed when M8's UI is built, M8 adds all four, with the identifiers in §9.6.

**Scope:**
- balances of a shared list, of a whole trip tree, and of personal bills; debt simplification; per-currency netting;
- "Settle Up" / "Mark as Paid" (settlements both sides see and **both sides agree to**: one side says it's sent, the
  other confirms it, §3.5, the owner's rule of 13 November), undo, per-currency or converted on request;
- payment links (Settings ▸ Payments; Monzo, PayPal, Revolut) and opening them;
- the `fx` Edge function (ECB daily rates) and converted display;
- quick expenses (one line, equal or by shares);
- recurring shared bills (fixed shares; weekly, every 2 weeks, monthly);
- the M7 → M8 inputs (BACKEND_REVIEW M7 residual risks 9–11, `supabase/BACKEND_REVIEW.md:1062-1074`) and the
  conductor's trip-settlement question.

**Not in scope:** in-app payments, payment requests or reminders, push alerts for expenses or recurring bills (a
payment's three steps do alert, §3.5.6),
historical exchange rates per bill date, natural-language expense entry, recurring bills on personal lists or trips,
Splitwise-style "show the original debts" toggle.

---

## 0. The model in one paragraph

A **balance** is never stored: each phone derives it from the bills and settlements it already syncs (M7 §7). Every
`one_paid` bill says that each person on it owes its payer their share (`BillMath.split`, M7 §2.3); a `pay_at_table`
bill says nothing is owed. A **settlement** says someone paid someone. Adding these up per **party** (a member by
account, a guest by name, "You" on personal bills) and per **currency** gives each party's **net**: positive is owed
to them. **Simplification** turns the nets of one currency into the fewest payments that clear them (exactly the
fewest for up to 15 people with a non-zero net; a greedy match above that). The phone shows its user's position, the
payments, and, where the European Central Bank publishes both rates, an approximate total in the user's own currency.
"Mark as Paid" records settlements. **Both sides agree** (§3.5): a payer's record of a payment to someone who can
confirm it is **pending** until that person confirms it or declines it ("I haven't received it"); a recipient's own
record, or one to a guest, counts at once; **balances count confirmed settlements only**. A **payment link** (the
payee's own Monzo, PayPal or Revolut handle) opens the
provider's app with the amount where it can carry one. A **quick expense** is a bill with one line split equally or
by shares; a **recurring bill** is a server template that makes such a bill each week, fortnight or month, once,
whichever phone of the list's owners and editors asks first.

---

## 1. Balances: what is counted

### 1.1 Scopes

| Scope | Bills | Settlements | Opened from |
|---|---|---|---|
| **Shared list** (shared, not in a trip tree) | `SharedBills.bills(listID:)` (`ServicesSharedBills.swift:543`) | `SharedBills.settlements(listID:)` (`:550`) | the list's More menu, its Bills screen |
| **Shared trip** (a shared trip root and its live stops) | every list of the tree (`SharedListSyncEngine.liveTreeIDs(root)`, the set M7 already pulls together, `ServicesSharedListSyncEngine.swift:452-466`) | every list of the tree | the trip's More menu on any node (always the whole trip), the trip's Bills screen |
| **Personal list** | `LocalBillStore.bills(listID:)` (`ServicesBillStore.swift:207-212`) | `LocalBillStore.settlements(listID:)` (`:396-400`) | the list's More menu, its Bills screen |
| **Personal trip** | `LocalBillStore` bills of every list of the tree (`TripTreeReader`, `ViewsTripRootView.swift:21-31`) | `LocalBillStore` settlements of those lists | the trip's More menu |
| **Unlisted personal** | personal bills whose `listID` is nil or names no live personal (unshared) list | personal settlements with `listID == nil` | Receipts ▸ Bills (`BillsListView(scope: .personal)`) |

Rules:
- **Shared scopes never include personal bills** (M7 D14: they'd show different balances on different members'
  phones). A personal list shared later leaves its old personal bills to the unlisted scope.
- **Open and closed bills both count.** An open bill's balance moves live as people claim. Deleted bills don't
  count (their tombstones are already out of the snapshots).
- A trip settlement is recorded on the **root** (`list_id = root_list_id`, M7 §1.1). A settlement tied to one bill
  (`bill_id` set) is recorded on **that bill's own list**, a stop's for a stop's bill. Trip balances count
  settlements on every list of the tree, so both net the same way. M8's screens never set `bill_id` (balances are
  list- or trip-level); see D4 for the conductor's C1 question.

### 1.2 Parties and party keys

Every party has an ASCII **key**; keys order everything deterministically on both platforms (plain `<` /
`compareTo` on ASCII strings, which is byte order).

| Party | Key | Display name |
|---|---|---|
| A member (shared bills and settlements) | `m:` + lowercase user id | "You" for the device's user; else the list's member name (`BillNames.members`, `UtilitiesBillText.swift:51-80`, from `membersByList` of the trip root), else the newest stamped participant `name` for that user in scope, else "Member" |
| The device's user on personal bills (`Participant.Kind.me`, `BillSettlementSnapshot.Party.me`) | `me` | "You" |
| A guest | `g:` + lowercase hex SHA-256 of UTF-8(**guestNorm**(name)) | the spelling on the earliest bill in scope that names them (bills by `createdAt` ascending, then id string), else the settlement's spelling |
| A former member (account deleted: `Kind.former`, `Party.former`) | `f` (all pooled) | "Former members" |

- **guestNorm**(name) = NFC(name) (Swift `precomposedStringWithCanonicalMapping`, Kotlin
  `Normalizer.normalize(s, NFC)`), then `lowercased()` (Swift) / `lowercase()` (Kotlin, `Locale.ROOT`). Stored guest
  names are already trimmed and bounded (`BillRules.guestName`, `ServicesBillStore.swift:166-168`). So "Sam" on one
  bill and "sam" on another are one person, which is how `bill_settlements_guard` already compares guests
  (`20261107160000_bills.sql:579`). Vectors: `guestKeys` in Appendix A.
- A guest participant without a name (never produced) counts as `f`.
- **Members who left the list** keep their key; their rows read "Left the list" (§9.3). They can still be settled
  with (the server lets a settlement name someone who holds a place on a bill in scope, §3.4).

### 1.3 What a bill contributes

For each live bill in scope:
1. `mode == pay_at_table`: nothing (everyone paid their own share at the table).
2. `mode == one_paid` with no payer (`payerParticipantID` nil or not a participant): nothing; it counts in
   `noPayer` (§9.3 shows "One bill has no payer, so it isn't counted.").
3. `BillMath.split(bill.input)` is nil (too large; impossible after §2.9's cap, kept for safety): nothing; counts in
   `tooLarge`.
4. Otherwise, with P the payer's key, for every other participant p with share total s = `result.shares[p].total`
   (M7 §2.4):
   - s > 0: **p owes P s**;
   - s < 0 (an equal discount's credit, M7 D10): **P owes p −s**;
   - s = 0: nothing.
5. The bill's `result.unclaimed.total` (> 0) adds to `unclaimed[currency]`. Unclaimed money is owed by nobody (M7
   §2.4); the screen says how much isn't counted.

Two participants of one bill with the same key (two guests both called "Sam") produce a self-debt, which is dropped.

### 1.4 What a settlement contributes

A live **confirmed** settlement "F paid T amount a in currency c" reduces F's debt to T: it is booked exactly as **T
owes F a**. `settled_at` doesn't affect counting (null counts as paid; M8 always sends it).

A live **pending** settlement (§3.5) counts for nothing: the debt stays, and the ledger reports it in `pending`, added
up per (from, to, currency) with its ids, so the screen can say "£23.40 sent, waiting for Sam to confirm" (§9.3).
Status as the apps read it (iOS `BillSettlementSnapshot.status`, `UtilitiesBillMath.swift:720`; Android the same):
- no `status` (a row from a server without `20261107170000`, or a personal settlement) → **confirmed**;
- `"confirmed"` → confirmed; `"pending"` → pending; **any other value → pending** (never counted, so a status an
  older build doesn't know can't move a balance);
- a pending settlement whose recipient isn't a member account (a guest, a former member, `me`) counts as **confirmed**
  (`BalanceMath.isPending`, `UtilitiesBalances.swift:282`). The server never stores one (§3.5.1); it can appear only
  after an Auth delete without the release step (§3.5.8).

Personal (local) settlements are always confirmed: nobody else is asked. Vectors B11–B13 (Appendix A).

### 1.5 Nets, former members

"d owes c a" adds `+a` to `nets[cur][c]` and `−a` to `nets[cur][d]`, **unless** d or c is `f`:
- one side `f`: the amount goes to `former[cur][other]` (positive: former members owe `other`; negative: `other`
  owes former members);
- both `f`: dropped.

Former members are never in the simplification and can't be settled with: nobody can pay a deleted account, and
`bill_settlements_guard` refuses a party that is neither an account nor a guest (`20261107160000_bills.sql:578`).
Removing the edges that touch `f` removes equal and opposite amounts, so each currency's nets still sum to 0.

### 1.6 Currencies

Everything above is per bill or settlement currency. Each currency is simplified on its own. Conversion is display
only (§2.5), plus the converted settle-up the user explicitly chooses (§2.6). The **home currency** is the device's
currency setting (`CurrencyFormat.currencyCode`, `UtilitiesCurrency.swift:51`; Android `CurrencyFormat`,
`core/common/…/CurrencyFormat.kt`).

---

## 2. The maths (normative; opus writes the core and its tests first)

### 2.1 Where it lives

Pure code only (no SwiftUI, SwiftData, network), as M7 §2.1:

| iOS (new) | Android (`core/features-logic/…/featureslogic/`, new) | Contents |
|---|---|---|
| `UtilitiesBalances.swift` | `Balances.kt` | `PartyKey`, `BalanceLedger`, `BalanceMath.ledger`, `.simplify`, `.greedy`, `SettleUp` (§2.6), `BalanceMath.chunks` |
| `UtilitiesBalanceText.swift` | `BalanceText.kt` | the sentences of §9.3–9.4 from a ledger, names and the home currency |
| `UtilitiesFx.swift` | `Fx.kt` | `FxTable` (parse), `FxMath.convert`, `FxMath.total` |
| `UtilitiesPaymentLinks.swift` | `PaymentLinks.kt` | `PaymentProvider`, `normalise`, `url`, `amountText`, `domain` |
| `UtilitiesRecurrence.swift` | `Recurrence.kt` | `QuickSplit.parts(weights:)`, `RecurrenceDates.date(anchor:repeats:index:)`, `isDue`, `QuickExpense`, `RecurrenceSnapshot` |

Edits: `UtilitiesBillMath.swift` / `BillMath.kt` (§2.9 cap), `BillSource` gains `expense` and `recurring`
(`UtilitiesBillMath.swift:49-55`; Android `Bills.kt`), `BillSettlementSnapshot` gains `groupID`, `paidMinor`,
`paidCurrency`, `fxDate` (`UtilitiesBillMath.swift:673-692`; Android `Bills.kt:211-…`).

Every amount is a 64-bit integer (Swift `Int64`, Kotlin `Long`). Conversion intermediates are 128-bit (Swift
`Int128`, available from iOS 18; the deployment target is 26.2, `Clearlist.xcodeproj/project.pbxproj:1009`) and
`java.math.BigInteger` on Android (pinned on ART by `:compat:device`).

### 2.2 The ledger

```
BalanceMath.ledger(bills: [BillSnapshot], settlements: [BillSettlementSnapshot]) -> BalanceLedger
  BalanceLedger {
    nets:      [currency: [key: Int64]]        // zero entries removed; empty currencies removed
    transfers: [currency: [Transfer]]          // simplify(nets[currency]) for each currency
    former:    [currency: [key: Int64]]        // zero entries removed
    unclaimed: [currency: Int64]               // only > 0
    noPayer:   Int
    tooLarge:  Int
    parties:   [key: BalanceParty]             // kind (member userID / me / guest name / former) + display spelling
    pending:   [PendingPayment]                // §1.4; by currency, then from, then to; not in the nets
  }
  Transfer { from: key, to: key, amount: Int64 > 0 }
  PendingPayment { currency, from: key, to: key, amount: Int64 (Σ), settlementIDs (by id string) }
```

§1.3–1.5 define the entries exactly. The result never depends on the order of `bills`, of `settlements`, or of the
participants inside a bill (a property test shuffles them).

### 2.3 Simplification

Input: one currency's nets (`[key: Int64]`, summing to 0). Output: transfers.

```
simplify(nets):
  P = keys with net ≠ 0, ascending by key
  n = |P|;  if n == 0 → []
  groups = n <= 15 ? maxZeroSumPartition(P) : [P]            // exactLimit = 15
  result = concat(greedy(g) for g in groups)
  return result sorted by (amount descending, from ascending, to ascending)

maxZeroSumPartition(P):                                       // indices i = 0..n−1 in P's order, v[i] = nets[P[i]]
  sum[0] = 0; for mask in 1..<2^n: low = lowest set bit; sum[mask] = sum[mask ^ (1<<low)] + v[low]
  dp[0] = 0
  for mask in 1..<2^n ascending:
    dp[mask] = max over i in mask of dp[mask ^ (1<<i)]  +  (sum[mask] == 0 ? 1 : 0)
  order = []; mask = full
  while mask != 0:
    z = sum[mask] == 0 ? 1 : 0
    i = the smallest index in mask with dp[mask ^ (1<<i)] + z == dp[mask]
    insert i at the front of order; mask ^= 1<<i
  walk order, accumulating v; each time the running sum is 0, close a group (its indices in walking order)

greedy(group):                                                 // Σ = 0
  loop:
    creditors = entries > 0, debtors = entries < 0;  stop when there are no creditors
    c = the creditor with the largest amount (tie: smaller key)
    d = the debtor with the largest |amount| (tie: smaller key)
    t = min(amount[c], −amount[d]);  emit Transfer(from: d, to: c, amount: t)
    amount[c] −= t;  amount[d] += t
```

Why it's minimal for n ≤ 15: the fewest transfers that clear n non-zero nets is n − k, where k is the most groups
the parties can be split into with each group summing to 0. `dp` finds k (each order of adding parties counts its
zero-sum prefixes; the best order realises the best partition), and greedy clears a zero-sum group of m parties in
exactly m − 1 transfers (each step zeroes at least one party; a group with a smaller zero-sum subset would have
been split). `2^15 = 32,768` masks × 15 is under 0.5 M steps (well under 5 ms); 64-bit sums can't overflow (§2.10).

Properties (tests, §11): every party's received − paid equals its net; every amount > 0; nobody both pays and
receives (greedy never flips a sign); at most n − 1 transfers; for n ≤ 15 exactly the brute-force minimum.

### 2.4 What the screen shows (from the ledger)

- **My position** per currency: `nets[cur][myKey]` (`myKey` = `m:<my id>` on shared scopes, `me` on personal).
- **Rows**: each currency's transfers, ordered by (group: 0 = from me, 1 = to me, 2 = others), then currency code
  ascending, then amount descending, then from key, then to key.
- **Former rows**: each `former[cur][k]` ≠ 0.
- **Notes**: `unclaimed` per currency, `noPayer`.
- **History**: the scope's live settlements, by `settledAt` descending (null as `createdAt`), then `createdAt`
  descending, then id string ascending.

### 2.5 Exchange rates and conversion

`FxTable { date: "yyyy-MM-dd", micros: [code: Int64] }`, built from the `fx` reply (§4.3):
- each rate string must match `^[0-9]{1,9}(\.[0-9]{1,6})?$` (checked character by character, no regex on Android,
  as M7's maths) and be > 0; it becomes **micro-units per euro**: whole × 10⁶ + the decimals padded to 6
  ("0.83595" → 835950, "20225.76" → 20225760000);
- `EUR` is always 1,000,000; a malformed entry is dropped, a reply without `date` or rates is refused.

```
FxMath.convert(m, from A, to B, table) -> Int64?
  A == B → m
  either rate missing → nil
  num = m × micros[B] × 10^exp(B)            // 128-bit
  den = micros[A] × 10^exp(A)
  q, r = |num| divmod den;  if 2r ≥ den: q += 1          // half away from zero
  result = sign(m) × q;  nil if it doesn't fit Int64
```
`exp` is the ISO 4217 exponent (`MinorUnits.exponent`, `UtilitiesCurrency.swift:118-131`; Android `MinorUnits.kt`).

`FxMath.total(amounts: [code: Int64], to home, table) -> (total: Int64, missing: [code])`: each currency's amount
converted and **rounded on its own**, then summed; currencies without a rate are left out and listed. So the
converted figures shown beside each currency add up to the converted total shown (D10). When the home currency
itself has no rate (AED, say), nothing converts, no total shows, and `missing` is `[home]`.

Vectors (rates of 12 Nov 2026, Appendix A `fx`): €10.00 → £8.36; £23.40 → €27.99; £23.40 → ¥4,953; ¥150,000 →
£708.59; −€10.00 → −£8.36; €100.00 → £83.60 (exactly 8359.5, half away from zero; −€100.00 → −£83.60); 1 ISK → €0.01;
$5.00 → £3.77; KWD → nil (the ECB has no KWD); £10,000,000.00 → IDR 241,949,398,887.49 (the product needs 128 bits).

### 2.6 Settle up

**Per currency (the default).** A row "d owes c t" settles with one settlement `d → c`, amount t, currency c's.
The user may lower the amount (a partial payment), never raise it: 1 ≤ amount ≤ t. The rest stays owed.

**Converted (only when the user turns it on).** Offered on the Settle Up sheet for parties X and Y when:
- the transfers between X and Y (either direction) span ≥ 2 currencies;
- the table has a rate for every one of them and for the home currency H;
- every one of those transfers is ≤ 10⁹ and |net| ≤ 10⁹.

```
SettleUp.converted(me X, other Y, transfers, home H, table) -> ConvertedPlan?
  parts[c] = Σ (X→Y amounts in c) − Σ (Y→X amounts in c)          // signed, from X's side
  partsH[c] = FxMath.convert(parts[c], c, H, table)
  net = Σ partsH[c]
  payer = net > 0 ? X : Y;  paid = |net|  (0 allowed: the currencies cancel out)
  rows = every X↔Y transfer in full, each in its own currency and direction
  → ConvertedPlan(parts, payer, paid, paidCurrency: H, fxDate: table.date, rows)
```
Recording a converted plan inserts one settlement per row, all with one new `group_id` and the same `paid_minor`,
`paid_currency`, `fx_date` (§3.3), so **each currency's balance between them clears exactly**, and the history says
"Settled together as £27.99". Vectors X1–X3 (Appendix A `converted`): X1 £23.40 + €10.00 − $5.00 → I pay £27.99; X2
Sam owes £23.40, I owe €10.00 → Sam pays £15.04; X3 with AED → no plan.

**What the stores record.** `SettleUp` returns a `SettlementPlan { rows: [(from: Party, to: Party, amountMinor,
currency)], groupID: UUID?, paid: (minor, currency, fxDate)? }`. Party keys map back to
`BillSettlementSnapshot.Party` (`UtilitiesBillMath.swift:673-681`): `m:<id>` → `.member(userID:)`, `me` → `.me`, a
guest key → `.guest(name:)` with the party's display spelling (the server matches it case-insensitively, §3.2). `f`
never appears in a plan. Trip plans go on the root's list id; unlisted personal plans on `listID == nil`.

**Large amounts.** A settlement row is at most 10⁹ (§2.9). `BalanceMath.chunks(a)` gives rows of 10⁹ and the
remainder ([2,500,000,000] → [10⁹, 10⁹, 5×10⁸]); at most 20 rows (2×10¹⁰), above which the sheet says "This amount
is too large to record." Chunked rows share one `group_id` without the paid fields. Chunking and converted plans
need the M8 server (§8.1); against an M7 server, amounts above 10⁹ are refused on the device.

**Status (§3.5).** Every row of a plan carries the status the app expects the server to store, for the optimistic
copy (`SettleUp.status(recipient:recorder:)`, `UtilitiesBalances.swift:566`): **pending** when the recipient is a
member other than the recorder (the device user's key; nil on a personal scope, where everything is confirmed),
else confirmed (since 13 November the server agrees for a member who left the list but holds a place on one of its
bills: D34). Chunked rows share their one row's status. **A converted plan takes one status for all its rows:
pending when the other person (not the recorder) is a member**, whichever way the money went, because the server
decides it that way (§3.5.1: it can't check the rates, so it never takes the recorder's word that they're the net
recipient). The row the server returns (`return=representation`) replaces the optimistic one, so its status wins.

### 2.7 Shares as parts (quick expenses, recurring bills)

`QuickSplit.parts(weights: [Int64]) -> [Int64]`: 720,720 (`BillMath.partsPerUnit`) shared by the weights with
largest remainders; ties go to the lower position (array index). Σ = 720,720 exactly, so nothing is left
unclaimed. Equal shares are weights of 1. Vectors: [1,1,1] → 240240 each; [40,30,30] → [288288, 216216, 216216];
[33,33,34] → [237838, 237837, 245045]; [2,1,1] → [360360, 180180, 180180]; 17 × [1] → five of 42396, twelve of 42395.

The bill's money then follows from `BillMath.split` (one line, quantity 1, total = the amount, claims = these parts),
with its own tie-breaking (M7 §2.3). The taxi vector B1: £40.00 split three ways on bill `b1` gives the extra penny
to Sam by rank: Me £13.33, Sam £13.34, Alex £13.33.

### 2.8 Recurrence dates

`RecurrenceDates.date(anchor, repeats, index)`: `weekly` anchor + 7·index days; `biweekly` + 14·index; `monthly`
anchor + index months, clamped to the month's last day and always counted **from the anchor** (Swift
`Calendar(identifier: .gregorian)` in UTC `date(byAdding: .month, …)`; Kotlin `LocalDate.plusMonths`; Postgres
`anchor + make_interval(months => index)`: all three clamp the same way). `repeats` holds `RecurringInterval`'s raw
values (`ModelsEnums.swift:187-201`; Android `core/model/…/Trips.kt:43-56`). No case is added to that enum
(ground rule `:55-57`). `isDue(nextDue, today)` = today ≥ nextDue, where today is the device's own calendar date.
Vectors: 31 Jan → 28 Feb → 31 Mar → 30 Apr → (index 12) 31 Jan 2027 → (13) 28 Feb 2027; 31 Jan 2028 + 1 → 29 Feb 2028;
30 Aug 2026 + 6 → 28 Feb 2027; 28 Feb 2027 + 1 → 28 Mar 2027; weekly 2 Nov + 3 → 23 Nov; biweekly 28 Dec + 1 → 11 Jan.

### 2.9 One bound for every amount (M7 input N4)

**A bill's gross total — Σ lines + service + tip + tax — is at most 1,000,000,000 minor units, on every tier.**
- `parse-receipt` already refuses a scanned bill past it (`functions/parse-receipt/bill-validation.ts:107`).
- `BillMath.problems` reports `.tooLarge` when it's passed: `isTooLarge` (`UtilitiesBillMath.swift:202-213`; Android
  `BillMath.kt`) adds the check Σ lines + service + tip + tax > `maxMinor`. `split` then returns nil, the editor
  won't save, and the stores throw `.tooLarge` (`BillRules.requireWithinBounds`, `ServicesBillStore.swift:122-127`).
  M7's property generator stays valid (its bills are far smaller), but **M7's vectors V16 and V17 now pass the gross
  cap** (their bills sit at M7's per-line 10⁹ bound with extras on top): the iOS tests pin them as too large
  (`ClearlistTests/BillMathTests.swift:269-299`, `:553`; `BillEditorFormTests.swift:352`) and `BillVectors.json` is
  unchanged; Android's `BillMathTest` and editor test must make the same change. (Corrected 13 November; this line
  first said every M7 vector stayed valid.)
- The server refuses it in two new triggers (§3.2).

So every share is within ±10⁹ (a pro-rata share ≤ the gross total; an equal discount's credit ≤ the discount ≤
10⁹), `one_paid`'s "Everyone else owes you" ≤ 10⁹, and a settlement row (`amount_minor` 1…10⁹, unchanged) can carry
any one bill's debt. Nets across many bills can be larger; §2.6 chunks them. This replaces widening `amount_minor`,
which would have left a single share able to exceed every other bound.

### 2.10 Overflow

Shares ≤ 10⁹ per bill; nets are sums over bills (≤ 9.2×10⁹ bills before 64 bits overflow). DP sums are ≤ 15 × the
largest net. Conversion: |m| ≤ 10¹⁵ × micros ≤ 2.1×10¹⁰ × 10⁴ ≈ 2×10²⁹ < 1.7×10³⁸ (`Int128`); BigInteger has no limit.

### 2.11 Payment links (pure)

`PaymentProvider`: `monzo`, `paypal`, `revolut` (raw values stored as the column suffixes). Handle rules (lowercase
ASCII; providers' own rules as published, the owner verifies them on real accounts, §12.3):

| Provider | Domain | Handle | Amount in the link |
|---|---|---|---|
| `monzo` | `monzo.me` | `^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$` (2–40) | GBP only: `https://monzo.me/<h>/<amount>`; not offered for other currencies |
| `paypal` | `paypal.me` | `^[a-z0-9]{1,20}$` (PayPal: letters and numbers, at most 20) | `https://paypal.me/<h>/<amount><CODE>` |
| `revolut` | `revolut.me` | `^[a-z0-9]{3,32}$` | none: `https://revolut.me/<h>`, with "Copy Amount" |

`normalise(provider, input) -> .cleared | .handle(String) | .invalid`:
1. trim whitespace and newlines; empty → `.cleared`;
2. lowercase;
3. drop a leading `https://` or `http://`, then a leading `www.`;
4. drop a leading `<domain>/`; for PayPal also `paypal.com/paypalme/`. Otherwise, if what's left contains `/` and
   its first segment contains `.`, it's another site → `.invalid`;
5. drop leading `@`s;
6. keep everything before the first `/`, `?` or `#`;
7. check the provider's rule (character by character on Android; Swift may use `Regex`) → `.handle` or `.invalid`.

`amountText(m, code)`: ASCII digits, `.` before the ISO exponent's digits, no grouping, never the locale's
("23.40", "1500", "12.345", "0.05"). `url(provider, handle, m, code)` builds only from the three fixed
`https://<domain>/` prefixes, so no other host can be produced (a test asserts the host of every URL built over the
vectors is one of the three). Vectors: Appendix A `paymentLinks`.

### 2.12 Shared vectors

The canonical file is **`ios/ClearlistTests/BalanceVectors.json`**, exactly Appendix A. Android carries it as a Kotlin
raw string in `core/features-logic/src/test/…/BalanceVectors.kt` (`object BalanceVectors { const val JSON: String =
"""…""" }`, each line indented by 8 spaces, as `BillVectors.kt`). `:app`'s **`BalanceVectorsSourcesTest`** asserts they
match line for line, a copy of `BillVectorsSourcesTest` (`app/src/test/kotlin/com/mwbm/clearlist/BillVectorsSourcesTest.kt`)
with its Gradle input beside `billVectors` (`app/build.gradle.kts:197-205`). The file contains no `$` and no `"""`.

Every expected value was computed with a reference implementation of §1–§2 and M7 §2.3 (which reproduces M7's V2,
V3 and V10). Highlights:

| # | Input | Expected |
|---|---|---|
| B1 | £40.00 taxi on `b1`, paid by Me (e1), split Me, Sam (e2), Alex (e3) equally | nets Me +2667, Sam −1334, Alex −1333; Sam → Me 13.34, Alex → Me 13.33 |
| B2 | the same bill, `pay_at_table` | nothing |
| B3 | `one_paid`, no payer | nothing; `noPayer` 1 |
| B4 | £10.00 line, Sam claims half, Me paid | Sam → Me 5.00; unclaimed GBP 500 |
| B5 | GBP £20 bill (Me paid, Me + Sam) and EUR €30 bill (Sam paid, three ways) | GBP Sam → Me 10.00; EUR Me → Sam 10.00, Alex → Sam 10.00 |
| B6 | B1 + "Sam paid Me £13.34" | Alex → Me 13.33 only |
| B7 | guest "Sam" owes Me £5.00 on one bill, guest "sam" £3.00 on another | one guest party (spelled "Sam") → Me 8.00 |
| B8 | a former member owes Me £7.00, Sam £3.00 | Sam → Me 3.00; former members owe Me 7.00 |
| B9 | M7 V10 with Sam (e2) paying | Sam → Me 1.00 (Me's credit) |
| B10 | guest "Émile" paid €25.00 for Me; Me paid "émile" €10.00 | Me → Émile 15.00 |
| B11 | B1 + "Sam paid Me £13.34", pending | the debt stays (Sam → Me 13.34, Alex → Me 13.33); `pending` Sam → Me 13.34 |
| B12 | the same, confirmed | Alex → Me 13.33 only (as B6); `pending` empty |
| B13 | two pending GBP rows Sam → Me (4.00 + 6.00), a pending EUR row Me → Sam, a "pending" row to the guest Émile | `pending` adds up per pair and currency (Me → Sam EUR 10.00, Sam → Me GBP 10.00); the guest's counts as confirmed |
| S2 | nets +30, +40, −30, −20, −20 (×100) | exact: 3 transfers (e3→e1, e4→e2, e5→e2); greedy alone: 4 |
| S5 | 17 non-zero parties | the greedy path: 12 transfers |
| S6 | +2.5×10⁹, −1.5×10⁹, −10⁹ | two transfers; settling the first chunks it |
| S7 | +100, +100, +100, −100, −200 | the DP's walk back keeps the smallest index: e4 → e3, e5 → e1, e5 → e2 |

### 2.13 Property tests (identical on both platforms)

The generator is M7's SplitMix64 (`M7-bills.md` §2.8, `r(n) = (next() >>> 1) mod n`). Trial t ∈ 0…999 uses seed
`0xBA1A0000 + t`; party keys are `"m:" + idPrefix + 12-hex(counter)` with the counter from `0x200000`, restarting each
trial. Groups g = 1 + r(3); each group has size s = 2 + r(3): s − 1 values `(1 + r(50)) × 100`, negated when `r(2) == 1`,
then the last value = −(their sum) (a 0 takes no part).

1. **`simplifyIsMinimalOnSmallSets`**: the transfer count equals a brute force over set partitions (f(S) = max over
   zero-sum T ⊆ S containing S's lowest index of 1 + f(S \ T)), and the pinned totals hold: **5,868 parties, 3,900
   transfers; greedy alone 4,192; the exact path wins in 250 trials** (they prove both platforms generate and solve
   the same sets).
2. **`simplifyPreservesEveryNet`**, **`nobodyBothPaysAndReceives`**, **`atMostOneFewerTransferThanParties`**.
3. **`inputOrderNeverChangesTransfers`**: shuffling the nets dictionary's construction order (and, for ledgers, the
   bills, settlements and participants) gives the same output.
4. **`ledgersSumToZeroPerCurrency`**: over M7's 1,000 generated bills (M7 §2.8), each made `one_paid` with its first
   participant (in generation order) paying and every participant a member whose user id is its participant id, Σ
   of each currency's nets is 0 and every bill's Σ of the other participants' shares equals its payer's net gain.

---

## 3. Server: `supabase/migrations/20261107170000_balances.sql`

### 3.1 Summary of changes

| Object | Change |
|---|---|
| `bills` | `bills_source_check` widened to `scan`, `manual`, `expense`, `recurring`; new nullable `recurrence_id` (FK `bill_recurrences`, `ON DELETE SET NULL`), `recurrence_index`; unique `(recurrence_id, recurrence_index)`; trigger `bills_limits` (gross cap, recurrence columns server-owned) |
| `bill_lines` | trigger `bill_lines_limits` (gross cap) |
| `bill_settlements` | new nullable `group_id`, `paid_minor`, `paid_currency`, `fx_date` with a shape CHECK; **both sides agree (§3.5)**: `status` (`pending`/`confirmed`, NOT NULL default `confirmed`), `confirmed_at`, `confirmed_by` (FK SET NULL, indexed), `declined_at`, `notified_at`, `answer_notified_at`, all server-owned, with `bill_settlements_status_values` and `bill_settlements_status_shape`; **`bill_settlements_guard` replaced** (party rules, currency tied to the bill, the status, one-request groups, duplicates, fixed columns); UPDATE policy replaced ("cancel, undo or restore") |
| `bill_recurrences` | new table, guard, 4 policies, realtime |
| `clearlist_profiles` | new nullable `pay_monzo`, `pay_paypal`, `pay_revolut` with format CHECKs (written by the owner's own-row PATCH, read by co-members only through the RPC) |
| Functions | new: `clearlist_settlement_member`, `clearlist_settlement_guest`, `clearlist_recurrence_date`, `clearlist_settlement_party`, `clearlist_settlement_authority`, `clearlist_settlement_counterpart`, `clearlist_answer_settlement` (internal); `clearlist_manages_recurrence` (caller-only, like M7's); `clearlist_add_recurring_bill`, `clearlist_payment_links`, `clearlist_confirm_settlement`, `clearlist_decline_settlement` (authenticated RPCs); `clearlist_prepare_settlement_notification`, `clearlist_reserve_fx_call` (service role). Replaced: `clearlist_release_bills` |
| Realtime | `bill_recurrences` added to `supabase_realtime` |

Old apps: M7 builds never send the new columns, read `expense` and `recurring` as `manual` (`BillSource(stored:)`,
`UtilitiesBillMath.swift:53-54`), never bind `bill_recurrences`, and their recurring bills arrive as ordinary bills.
M7 builds had no settlement UI, so the stricter settlement rules change nothing they do.

### 3.2 The SQL as designed

The migration is the authority once written; deviations go in BACKEND_REVIEW, as M7's did. **Stale in this listing (14 November):** the duplicate window is five minutes as built (`a52e5795`, owner's decision of 13 November), and only a backstop since the two-sided flow (§3.5.3); the SQL below keeps the first listing's ten-minute text. **The settlement parts of
the SQL below (`bill_settlements_guard`, the UPDATE policy, `clearlist_release_bills`) are as first designed on 12
November; §3.5 (13 November) supersedes them, and the migration has the two-sided version, with the M8 backend
review's fixes of the same day (§3.5, D34, BACKEND_REVIEW "13 November: the M8 backend review's fixes").** House style as
`20261107160000_bills.sql`: comments that say why, `SET search_path = ''`, fully-qualified names, `clock_timestamp()`
stamps (`:243-248`), the off-list refusal before any read (BACKEND_REVIEW `:878-890`), grants like `:602-611`.

```sql
-- Balances, settle up, payment links, quick expenses and recurring bills
-- (holiday plan M8, 12 November 2026). Balances are derived on the phones
-- from the bills and settlements of a list or a trip's tree
-- (20261107160000); the server keeps none. This file:
-- - caps a bill's gross total (lines + service + tip + tax) at 1,000,000,000
--   minor units, so every share and every one-bill debt fits a settlement;
-- - ties a bill's settlement to the bill's currency; lets only its recorder,
--   its recipient or the list's owner undo one; requires a guest party to be
--   on a bill of the list (or trip); lets someone who left the list still be
--   settled with when they hold a place on one of its bills; refuses the
--   same payment twice within ten minutes; groups a converted settle-up's
--   rows;
-- - adds the bill sources 'expense' (quick expenses) and 'recurring' (made
--   from a template), and recurring templates (bill_recurrences) whose bills
--   the server makes once, under the template's row lock, when an owner's or
--   editor's app asks;
-- - adds payment handles to clearlist_profiles (own row only) and an RPC that
--   reads them for the members of a list the caller is on;
-- - adds the fx function's per-account limit.
--
-- Step A. Non-destructive: one table, nullable columns with CHECKs, a widened
-- CHECK, three trigger functions, eight functions, one replaced policy and two
-- replaced function bodies. Older apps never send the new columns and read
-- 'expense' and 'recurring' as 'manual'.

-- ── Recurring templates ─────────────────────────────────────────────────────

CREATE TABLE public.bill_recurrences (
  id uuid PRIMARY KEY,
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  created_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  name text NOT NULL CONSTRAINT bill_recurrences_name_length CHECK (char_length(name) BETWEEN 1 AND 200),
  currency text NOT NULL CONSTRAINT bill_recurrences_currency_format CHECK (currency ~ '^[A-Z]{3}$'),
  amount_minor bigint NOT NULL CONSTRAINT bill_recurrences_amount_range CHECK (amount_minor BETWEEN 1 AND 1000000000),
  -- RecurringInterval's raw values (the apps' item recurrence).
  repeats text NOT NULL CONSTRAINT bill_recurrences_repeats_values CHECK (repeats IN ('weekly', 'biweekly', 'monthly')),
  -- The first bill's date. Monthly dates count from it and keep its day,
  -- falling on a shorter month's last day (31 Jan, 28 Feb, 31 Mar).
  anchor_date date NOT NULL
    CONSTRAINT bill_recurrences_anchor_range CHECK (anchor_date BETWEEN DATE '2000-01-01' AND DATE '2999-12-31'),
  payer_user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  payer_guest text CONSTRAINT bill_recurrences_payer_guest_length CHECK (char_length(payer_guest) BETWEEN 1 AND 60),
  -- [{"user_id": "<uuid>" | "name": "<guest>", "weight": 1..1000, "parts": 0..720720}],
  -- normalised by bill_recurrences_guard; the parts add up to 720720.
  shares jsonb NOT NULL
    CONSTRAINT bill_recurrences_shares_size CHECK (jsonb_typeof(shares) = 'array' AND octet_length(shares::text) <= 16384),
  paused boolean NOT NULL DEFAULT false,
  -- Server-owned: how many bills it has made, the next one's date and the
  -- latest one (no FK, so the two tables embed without ambiguity).
  next_index integer NOT NULL DEFAULT 0 CONSTRAINT bill_recurrences_next_index_range CHECK (next_index BETWEEN 0 AND 100000),
  next_due date NOT NULL DEFAULT DATE '2000-01-01',
  last_bill_id uuid,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  last_modified_by uuid,
  deleted_at timestamptz,
  CONSTRAINT bill_recurrences_payer_one CHECK (payer_user_id IS NULL OR payer_guest IS NULL)
);
CREATE INDEX bill_recurrences_list ON public.bill_recurrences (list_id);
CREATE INDEX bill_recurrences_created_by ON public.bill_recurrences (created_by);
CREATE INDEX bill_recurrences_payer ON public.bill_recurrences (payer_user_id);

-- ── Bills: two sources, recurring bills ─────────────────────────────────────

-- The inline CHECK's generated name (20261107160000_bills.sql:33).
ALTER TABLE public.bills DROP CONSTRAINT bills_source_check;
ALTER TABLE public.bills ADD CONSTRAINT bills_source_check
  CHECK (source IN ('scan', 'manual', 'expense', 'recurring'));
ALTER TABLE public.bills
  ADD COLUMN recurrence_id uuid REFERENCES public.bill_recurrences(id) ON DELETE SET NULL,
  ADD COLUMN recurrence_index integer
    CONSTRAINT bills_recurrence_index_range CHECK (recurrence_index BETWEEN 0 AND 100000);
-- One bill per occurrence, whatever races.
CREATE UNIQUE INDEX bills_recurrence_occurrence ON public.bills (recurrence_id, recurrence_index)
  WHERE recurrence_id IS NOT NULL;

-- ── Settlements: converted and chunked groups ───────────────────────────────

ALTER TABLE public.bill_settlements
  -- The rows of one converted settle-up, or of one payment past 10^9.
  ADD COLUMN group_id uuid,
  -- A converted settle-up: what was paid, in which currency, at which day's rates.
  ADD COLUMN paid_minor bigint CONSTRAINT bill_settlements_paid_range CHECK (paid_minor BETWEEN 0 AND 1000000000),
  ADD COLUMN paid_currency text CONSTRAINT bill_settlements_paid_currency_format CHECK (paid_currency ~ '^[A-Z]{3}$'),
  ADD COLUMN fx_date date CONSTRAINT bill_settlements_fx_date_range CHECK (fx_date BETWEEN DATE '1999-01-04' AND DATE '9999-12-31'),
  ADD CONSTRAINT bill_settlements_paid_shape CHECK (
    (paid_minor IS NULL) = (paid_currency IS NULL) AND (paid_currency IS NULL) = (fx_date IS NULL)
    AND (paid_minor IS NULL OR group_id IS NOT NULL));
CREATE INDEX bill_settlements_group ON public.bill_settlements (group_id) WHERE group_id IS NOT NULL;

-- ── Payment handles (own row; co-members read them through the RPC) ─────────

-- Profiles stay owner-only for SELECT (20260926182918:51-54): the handles
-- reach co-members only through clearlist_payment_links, never through REST.
-- Lowercase; the apps normalise what's typed or pasted first.
ALTER TABLE public.clearlist_profiles
  ADD COLUMN pay_monzo text
    CONSTRAINT clearlist_profiles_pay_monzo_format CHECK (pay_monzo ~ '^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$'),
  ADD COLUMN pay_paypal text
    CONSTRAINT clearlist_profiles_pay_paypal_format CHECK (pay_paypal ~ '^[a-z0-9]{1,20}$'),
  ADD COLUMN pay_revolut text
    CONSTRAINT clearlist_profiles_pay_revolut_format CHECK (pay_revolut ~ '^[a-z0-9]{3,32}$');

-- ── Helpers ─────────────────────────────────────────────────────────────────

-- The index-th date of a template. Postgres clamps a month's addition to the
-- month's end, from the anchor each time, as the apps do.
CREATE FUNCTION public.clearlist_recurrence_date(p_anchor date, p_repeats text, p_index integer)
RETURNS date
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE p_repeats
    WHEN 'weekly' THEN p_anchor + 7 * p_index
    WHEN 'biweekly' THEN p_anchor + 14 * p_index
    ELSE (p_anchor + make_interval(months => p_index))::date END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_recurrence_date(date, text, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_recurrence_date(date, text, integer) TO service_role;

-- Whether p_user may be a party to a settlement on p_list, in the tree whose
-- root is p_root: on the list now, or holding a member's place on a live bill
-- of the tree (someone who left can still pay or be paid back). Internal.
CREATE FUNCTION public.clearlist_settlement_member(p_root uuid, p_list uuid, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT public.clearlist_bill_list_role(p_list, p_user) IS NOT NULL
      OR EXISTS (SELECT 1 FROM public.bill_participants p JOIN public.bills b ON b.id = p.bill_id
                 WHERE p.user_id = p_user AND p.deleted_at IS NULL AND b.deleted_at IS NULL
                   AND p.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = p_root OR l.root_list_id = p_root));
$$;

-- Whether a guest called p_name (NFC, case-insensitive, as the apps match
-- guests) holds a place on a live bill of the tree whose root is p_root.
-- Internal.
CREATE FUNCTION public.clearlist_settlement_guest(p_root uuid, p_name text)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (SELECT 1 FROM public.bill_participants p JOIN public.bills b ON b.id = p.bill_id
                 WHERE p.kind = 'guest' AND p.deleted_at IS NULL AND b.deleted_at IS NULL
                   AND p.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = p_root OR l.root_list_id = p_root)
                   AND lower(normalize(p.name, NFC)) = lower(normalize(p_name, NFC)));
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_settlement_member(uuid, uuid, uuid)', 'clearlist_settlement_guest(uuid, text)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO service_role', fn);
  END LOOP;
END $$;

-- The caller manages a template: its creator, its paying member or the
-- list's owner, while still on the list (as clearlist_bill_manager, M7 §1.1).
CREATE FUNCTION public.clearlist_manages_recurrence(p_recurrence uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (
    SELECT 1 FROM public.bill_recurrences r
    CROSS JOIN LATERAL (SELECT public.clearlist_bill_list_role(r.list_id, auth.uid()) AS role) x
    WHERE r.id = p_recurrence AND r.deleted_at IS NULL AND x.role IS NOT NULL
      AND (x.role = 'owner' OR r.created_by = auth.uid() OR r.payer_user_id = auth.uid()));
$$;
REVOKE ALL ON FUNCTION public.clearlist_manages_recurrence(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_manages_recurrence(uuid) TO authenticated, service_role;

-- ── Guards ──────────────────────────────────────────────────────────────────

-- Fires after bills_guard (trigger names sort 'bills_guard' < 'bills_limits').
-- Recurring bills come only from clearlist_add_recurring_bill, which marks
-- its transaction with the template it serves (clearlist.recurrence; clients
-- can't set it: PostgREST runs only functions in the exposed schemas, and
-- set_config is pg_catalog's). A referential SET NULL (pg_trigger_depth > 1)
-- is let through, as bill_settlements_guard does (M7 review N3).
CREATE FUNCTION public.bills_limits() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_making boolean := NEW.recurrence_id IS NOT NULL
    AND current_setting('clearlist.recurrence', true) IS NOT DISTINCT FROM NEW.recurrence_id::text;
  v_lines bigint;
BEGIN
  IF auth.uid() IS NOT NULL AND pg_trigger_depth() = 1 AND NOT v_making THEN
    IF TG_OP = 'INSERT' THEN
      NEW.recurrence_id := NULL; NEW.recurrence_index := NULL;
      IF NEW.source = 'recurring' THEN NEW.source := 'manual'; END IF;
    ELSE
      NEW.recurrence_id := OLD.recurrence_id; NEW.recurrence_index := OLD.recurrence_index;
      IF (NEW.source = 'recurring') IS DISTINCT FROM (OLD.source = 'recurring') THEN NEW.source := OLD.source; END IF;
    END IF;
  END IF;
  -- The gross total (the lines plus what's added on top) fits 10^9. The
  -- row's own lock (an UPDATE's) or nothing to add yet (an INSERT) means no
  -- line can be added meanwhile: line writes lock this row first.
  IF NEW.deleted_at IS NULL AND (TG_OP = 'INSERT' OR OLD.deleted_at IS NOT NULL
      OR (NEW.service_minor, NEW.tip_minor, NEW.tax_minor) IS DISTINCT FROM (OLD.service_minor, OLD.tip_minor, OLD.tax_minor)) THEN
    SELECT COALESCE(sum(l.total_minor), 0) INTO v_lines
    FROM public.bill_lines l WHERE l.bill_id = NEW.id AND l.deleted_at IS NULL;
    IF v_lines + NEW.service_minor + NEW.tip_minor + NEW.tax_minor > 1000000000 THEN
      RAISE EXCEPTION 'The bill is too large to split' USING ERRCODE = '23514';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

-- Fires after bill_lines_guard, which has refused anyone off the list or not
-- managing the bill and locked the bill row (FOR NO KEY UPDATE) in this
-- statement. Adds the extras to bill_lines_guard's sum of the lines.
CREATE FUNCTION public.bill_lines_limits() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_extras bigint;
  v_others bigint;
BEGIN
  IF NEW.deleted_at IS NULL THEN
    SELECT b.service_minor + b.tip_minor + b.tax_minor INTO v_extras FROM public.bills b WHERE b.id = NEW.bill_id;
    SELECT COALESCE(sum(l.total_minor), 0) INTO v_others
    FROM public.bill_lines l WHERE l.bill_id = NEW.bill_id AND l.deleted_at IS NULL AND l.id <> NEW.id;
    IF v_others + NEW.total_minor + COALESCE(v_extras, 0) > 1000000000 THEN
      RAISE EXCEPTION 'The bill is too large to split' USING ERRCODE = '23514';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

-- 20261107160000's body with M8's rules. A settlement names two different
-- parties of the list's tree (on the list, or a member who holds a place on
-- one of its live bills, or a guest on one of its live bills); a bill's
-- settlement is in the bill's currency and on the bill's own list (a trip's
-- settlement that names no bill sits on the root; one that names a stop's
-- bill sits on that stop, and trip balances count both). The same payment
-- (parties, currency, amount, in the tree) recorded again within ten minutes
-- is refused: two phones marking one debt paid. After it's recorded, an end
-- user changes only whether it's deleted. A referential action is let
-- through (M7 review N3).
CREATE OR REPLACE FUNCTION public.bill_settlements_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_bill record;
BEGIN
  NEW.updated_at := clock_timestamp();
  IF v_uid IS NOT NULL THEN NEW.last_modified_by := v_uid; END IF;
  IF TG_OP = 'UPDATE' THEN
    IF v_uid IS NOT NULL AND pg_trigger_depth() = 1 THEN
      NEW.list_id := OLD.list_id; NEW.bill_id := OLD.bill_id;
      NEW.from_user_id := OLD.from_user_id; NEW.from_guest := OLD.from_guest;
      NEW.to_user_id := OLD.to_user_id; NEW.to_guest := OLD.to_guest;
      NEW.amount_minor := OLD.amount_minor; NEW.currency := OLD.currency;
      NEW.settled_at := OLD.settled_at; NEW.created_by := OLD.created_by;
      NEW.group_id := OLD.group_id; NEW.paid_minor := OLD.paid_minor;
      NEW.paid_currency := OLD.paid_currency; NEW.fx_date := OLD.fx_date;
    END IF;
    NEW.id := OLD.id; NEW.created_at := OLD.created_at;
    RETURN NEW;
  END IF;
  -- Before anything is read: someone off the list learns nothing (M7's oracle fix).
  IF v_uid IS NOT NULL AND (NOT public.clearlist_account_active()
                           OR public.clearlist_bill_list_role(NEW.list_id, v_uid) IS NULL) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
  END IF;
  IF v_uid IS NOT NULL THEN NEW.created_by := v_uid; END IF;
  NEW.created_at := now();
  NEW.settled_at := CASE WHEN NEW.settled_at IS NULL OR NEW.settled_at > now() + interval '1 day' THEN now()
                         ELSE NEW.settled_at END;
  NEW.from_guest := NULLIF(trim(NEW.from_guest), '');
  NEW.to_guest := NULLIF(trim(NEW.to_guest), '');
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = NEW.list_id;
  IF (NEW.from_user_id IS NULL AND NEW.from_guest IS NULL) OR (NEW.to_user_id IS NULL AND NEW.to_guest IS NULL)
     OR NEW.from_user_id = NEW.to_user_id
     OR lower(normalize(NEW.from_guest, NFC)) = lower(normalize(NEW.to_guest, NFC))
     OR (NEW.from_user_id IS NOT NULL AND NOT public.clearlist_settlement_member(v_root, NEW.list_id, NEW.from_user_id))
     OR (NEW.to_user_id IS NOT NULL AND NOT public.clearlist_settlement_member(v_root, NEW.list_id, NEW.to_user_id))
     OR (NEW.from_guest IS NOT NULL AND NOT public.clearlist_settlement_guest(v_root, NEW.from_guest))
     OR (NEW.to_guest IS NOT NULL AND NOT public.clearlist_settlement_guest(v_root, NEW.to_guest)) THEN
    RAISE EXCEPTION 'A settlement is between two people on the list' USING ERRCODE = '23514';
  END IF;
  IF NEW.bill_id IS NOT NULL THEN
    SELECT b.list_id, b.currency INTO v_bill FROM public.bills b WHERE b.id = NEW.bill_id;
    IF NOT FOUND OR v_bill.list_id <> NEW.list_id THEN
      RAISE EXCEPTION 'A settlement is between two people on the list' USING ERRCODE = '23514';
    END IF;
    IF v_bill.currency <> NEW.currency THEN
      RAISE EXCEPTION 'A bill is settled in its own currency' USING ERRCODE = '23514';
    END IF;
  END IF;
  -- The same payment twice. The lock queues two phones recording it at once;
  -- the second then sees the first's committed row. A retried insert of the
  -- same id (a lost reply) passes and is then ignored as a duplicate.
  PERFORM pg_advisory_xact_lock(hashtextextended('settlement:' || v_root::text || ':'
    || COALESCE(NEW.from_user_id::text, 'g:' || lower(NEW.from_guest)) || ':'
    || COALESCE(NEW.to_user_id::text, 'g:' || lower(NEW.to_guest)) || ':' || NEW.currency, 0));
  IF EXISTS (SELECT 1 FROM public.bill_settlements s
             WHERE s.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = v_root OR l.root_list_id = v_root)
               AND s.deleted_at IS NULL AND s.id <> NEW.id
               AND (NEW.group_id IS NULL OR s.group_id IS DISTINCT FROM NEW.group_id)
               AND s.currency = NEW.currency AND s.amount_minor = NEW.amount_minor
               AND s.from_user_id IS NOT DISTINCT FROM NEW.from_user_id
               AND lower(s.from_guest) IS NOT DISTINCT FROM lower(NEW.from_guest)
               AND s.to_user_id IS NOT DISTINCT FROM NEW.to_user_id
               AND lower(s.to_guest) IS NOT DISTINCT FROM lower(NEW.to_guest)
               AND s.created_at > now() - interval '10 minutes') THEN
    RAISE EXCEPTION 'This payment was already recorded' USING ERRCODE = '23505';
  END IF;
  RETURN NEW;
END;
$$;

-- A template's own columns: who made it and its counters are the server's;
-- its people are on the list, its shares add up to the whole bill. Fields
-- are checked when they change, so the template survives someone leaving.
-- The service role (account deletion) and referential actions skip the
-- checks; a payer released by an account deletion pauses the template.
CREATE FUNCTION public.bill_recurrences_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_user boolean := auth.uid() IS NOT NULL AND pg_trigger_depth() = 1;
  v_making boolean;
  v_share jsonb;
  v_shares jsonb := '[]'::jsonb;
  v_sum bigint := 0;
  v_users uuid[] := '{}';
  v_names text[] := '{}';
  v_member uuid;
  v_name text;
  v_weight integer;
  v_parts integer;
  v_today date := (now() AT TIME ZONE 'UTC')::date;
  v_k integer;
BEGIN
  NEW.updated_at := clock_timestamp();
  IF v_uid IS NOT NULL THEN NEW.last_modified_by := v_uid; END IF;
  IF TG_OP = 'INSERT' THEN
    IF v_uid IS NOT NULL AND (NOT public.clearlist_account_active()
                             OR public.clearlist_bill_list_role(NEW.list_id, v_uid) IS NULL) THEN
      RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
    END IF;
    IF v_uid IS NOT NULL THEN NEW.created_by := v_uid; END IF;
    NEW.created_at := now();
    NEW.next_index := 0;
    NEW.last_bill_id := NULL;
  ELSE
    NEW.id := OLD.id; NEW.list_id := OLD.list_id; NEW.created_at := OLD.created_at;
    v_making := current_setting('clearlist.recurrence', true) IS NOT DISTINCT FROM NEW.id::text;
    IF v_user THEN
      NEW.created_by := OLD.created_by;
      IF NOT v_making THEN NEW.next_index := OLD.next_index; NEW.last_bill_id := OLD.last_bill_id; END IF;
    END IF;
  END IF;
  NEW.name := trim(NEW.name);
  NEW.payer_guest := NULLIF(trim(NEW.payer_guest), '');
  IF v_user THEN
    IF TG_OP = 'INSERT' AND (SELECT count(*) FROM public.bill_recurrences r
                             WHERE r.list_id = NEW.list_id AND r.deleted_at IS NULL) >= 20 THEN
      RAISE EXCEPTION 'A list can have at most 20 recurring bills' USING ERRCODE = '23514';
    END IF;
    IF (TG_OP = 'INSERT' OR NEW.anchor_date IS DISTINCT FROM OLD.anchor_date)
       AND (NEW.anchor_date < v_today - 62 OR NEW.anchor_date > v_today + 366) THEN
      RAISE EXCEPTION 'Choose a first date within a year' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'INSERT' OR NEW.shares IS DISTINCT FROM OLD.shares THEN
      IF jsonb_typeof(NEW.shares) <> 'array' OR jsonb_array_length(NEW.shares) NOT BETWEEN 1 AND 50 THEN
        RAISE EXCEPTION 'Choose who shares it' USING ERRCODE = '23514';
      END IF;
      FOR v_share IN SELECT e.value FROM jsonb_array_elements(NEW.shares) e LOOP
        -- COALESCE: a missing key reads as NULL, and NULL !~ … would let it through.
        IF jsonb_typeof(v_share) <> 'object' OR COALESCE(v_share->>'weight', '') !~ '^[0-9]{1,4}$'
           OR COALESCE(v_share->>'parts', '') !~ '^[0-9]{1,6}$' OR (v_share ? 'user_id') = (v_share ? 'name') THEN
          RAISE EXCEPTION 'The shares aren''t valid' USING ERRCODE = '23514';
        END IF;
        v_weight := (v_share->>'weight')::integer;
        v_parts := (v_share->>'parts')::integer;
        IF v_weight NOT BETWEEN 1 AND 1000 OR v_parts > 720720 THEN
          RAISE EXCEPTION 'The shares aren''t valid' USING ERRCODE = '23514';
        END IF;
        IF v_share ? 'user_id' THEN
          IF COALESCE(v_share->>'user_id', '') !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN
            RAISE EXCEPTION 'The shares aren''t valid' USING ERRCODE = '23514';
          END IF;
          v_member := lower(v_share->>'user_id')::uuid;
          IF v_member = ANY (v_users) OR public.clearlist_bill_list_role(NEW.list_id, v_member) IS NULL THEN
            RAISE EXCEPTION 'Only members of the list can share it' USING ERRCODE = '23514';
          END IF;
          v_users := v_users || v_member;
          v_shares := v_shares || jsonb_build_array(jsonb_build_object('user_id', v_member, 'weight', v_weight, 'parts', v_parts));
        ELSE
          v_name := NULLIF(trim(v_share->>'name'), '');
          IF v_name IS NULL OR char_length(v_name) > 60 OR lower(v_name) = ANY (v_names) THEN
            RAISE EXCEPTION 'Each guest needs a different name' USING ERRCODE = '23514';
          END IF;
          v_names := v_names || lower(v_name);
          v_shares := v_shares || jsonb_build_array(jsonb_build_object('name', v_name, 'weight', v_weight, 'parts', v_parts));
        END IF;
        v_sum := v_sum + v_parts;
      END LOOP;
      IF v_sum <> 720720 THEN
        RAISE EXCEPTION 'The shares must add up to the whole bill' USING ERRCODE = '23514';
      END IF;
      NEW.shares := v_shares;
    END IF;
    IF NOT NEW.paused AND (TG_OP = 'INSERT' OR OLD.paused
        OR NEW.payer_user_id IS DISTINCT FROM OLD.payer_user_id OR NEW.payer_guest IS DISTINCT FROM OLD.payer_guest) THEN
      IF NEW.payer_user_id IS NULL AND NEW.payer_guest IS NULL THEN
        RAISE EXCEPTION 'Choose who pays it' USING ERRCODE = '23514';
      END IF;
      IF NEW.payer_user_id IS NOT NULL AND public.clearlist_bill_list_role(NEW.list_id, NEW.payer_user_id) IS NULL THEN
        RAISE EXCEPTION 'The payer must be on the list' USING ERRCODE = '23514';
      END IF;
    END IF;
    -- Resuming skips the dates that passed while it was paused.
    IF TG_OP = 'UPDATE' AND OLD.paused AND NOT NEW.paused THEN
      v_k := NEW.next_index;
      WHILE v_k < 100000 AND public.clearlist_recurrence_date(NEW.anchor_date, NEW.repeats, v_k) < v_today LOOP
        v_k := v_k + 1;
      END LOOP;
      NEW.next_index := v_k;
    END IF;
  ELSIF TG_OP = 'UPDATE' AND OLD.payer_user_id IS NOT NULL AND NEW.payer_user_id IS NULL THEN
    NEW.paused := true;
  END IF;
  NEW.next_due := public.clearlist_recurrence_date(NEW.anchor_date, NEW.repeats, NEW.next_index);
  RETURN NEW;
END;
$$;

DO $$ DECLARE spec record; BEGIN
  FOR spec IN SELECT * FROM (VALUES ('bills_limits', 'bills'), ('bill_lines_limits', 'bill_lines'),
                                    ('bill_recurrences_guard', 'bill_recurrences')) AS t(fn, tab) LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%I() FROM PUBLIC, anon, authenticated', spec.fn);
    EXECUTE format('CREATE TRIGGER %I BEFORE INSERT OR UPDATE ON public.%I FOR EACH ROW EXECUTE FUNCTION public.%I()',
                   spec.fn, spec.tab, spec.fn);
  END LOOP;
END $$;

-- ── Row-level security ──────────────────────────────────────────────────────

ALTER TABLE public.bill_recurrences ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.bill_recurrences FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE ON TABLE public.bill_recurrences TO authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.bill_recurrences TO service_role;
CREATE POLICY "clearlist: active account" ON public.bill_recurrences AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));
CREATE POLICY "bill_recurrences: member read" ON public.bill_recurrences FOR SELECT TO authenticated
  USING (public.clearlist_bill_role(list_id) IS NOT NULL);
CREATE POLICY "bill_recurrences: owner or editor create" ON public.bill_recurrences FOR INSERT TO authenticated
  WITH CHECK (created_by = (SELECT auth.uid()) AND public.clearlist_bill_role(list_id) IN ('owner', 'editor'));
CREATE POLICY "bill_recurrences: manager update" ON public.bill_recurrences FOR UPDATE TO authenticated
  USING (public.clearlist_manages_recurrence(id))
  WITH CHECK (public.clearlist_bill_role(list_id) IS NOT NULL);

-- Who may undo (soft-delete) or restore a settlement: whoever recorded it,
-- whoever it says received the money, or the list's owner. Not the payer
-- named by someone else's record (M7 input N15). The INSERT policy is
-- 20261107160000's, unchanged.
DROP POLICY "bill_settlements: party or owner update" ON public.bill_settlements;
CREATE POLICY "bill_settlements: recorder, recipient or owner update" ON public.bill_settlements FOR UPDATE TO authenticated
  USING (public.clearlist_bill_role(list_id) IS NOT NULL
         AND (created_by = (SELECT auth.uid()) OR to_user_id = (SELECT auth.uid())
              OR public.clearlist_bill_role(list_id) = 'owner'))
  WITH CHECK (public.clearlist_bill_role(list_id) IS NOT NULL);

-- ── Realtime ────────────────────────────────────────────────────────────────

DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'supabase_realtime') THEN
    BEGIN
      ALTER PUBLICATION supabase_realtime ADD TABLE public.bill_recurrences;
    EXCEPTION WHEN duplicate_object THEN NULL;
    END;
  END IF;
END $$;

-- ── Recurring bills: made once, by whichever owner's or editor's app asks ───

-- Makes the template's p_index-th bill when it's due (its date is at most
-- tomorrow in UTC: no time zone is east of UTC+14) and p_index is the next
-- one: the bill (source 'recurring', closed), one line, a place for each
-- share's person still on the list and each guest, the shares' claims, and
-- the payer. Under the template's row lock, so two phones asking at once make
-- one bill; the other gets 'exists'. The caller becomes the bill's creator.
CREATE FUNCTION public.clearlist_add_recurring_bill(p_recurrence uuid, p_index integer)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_list uuid;
  v_role text;
  v_rec record;
  v_bill uuid := gen_random_uuid();
  v_line uuid := gen_random_uuid();
  v_share jsonb;
  v_person uuid;
  v_payer uuid;
  v_member uuid;
  v_pos integer := 0;
  v_existing uuid;
BEGIN
  IF v_uid IS NULL OR p_recurrence IS NULL OR p_index IS NULL OR NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Not allowed' USING ERRCODE = '42501';
  END IF;
  -- Authorised before the lock (a template's list never changes under an end
  -- user), so nobody else can make this lock a template.
  SELECT r.list_id INTO v_list FROM public.bill_recurrences r WHERE r.id = p_recurrence;
  v_role := CASE WHEN v_list IS NOT NULL THEN public.clearlist_bill_list_role(v_list, v_uid) END;
  IF v_role IS NULL OR v_role NOT IN ('owner', 'editor') THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;
  SELECT * INTO v_rec FROM public.bill_recurrences r WHERE r.id = p_recurrence FOR UPDATE;
  IF v_rec.deleted_at IS NOT NULL THEN RETURN json_build_object('status', 'gone'); END IF;
  IF p_index < v_rec.next_index THEN
    SELECT b.id INTO v_existing FROM public.bills b WHERE b.recurrence_id = p_recurrence AND b.recurrence_index = p_index;
    RETURN json_build_object('status', 'exists', 'bill_id', v_existing, 'next_index', v_rec.next_index, 'next_due', v_rec.next_due);
  END IF;
  IF p_index > v_rec.next_index THEN
    RETURN json_build_object('status', 'stale', 'next_index', v_rec.next_index, 'next_due', v_rec.next_due);
  END IF;
  IF v_rec.paused THEN
    RETURN json_build_object('status', 'paused', 'next_index', v_rec.next_index, 'next_due', v_rec.next_due);
  END IF;
  IF v_rec.next_due > (now() AT TIME ZONE 'UTC')::date + 1 THEN
    RETURN json_build_object('status', 'not_due', 'next_index', v_rec.next_index, 'next_due', v_rec.next_due);
  END IF;

  PERFORM set_config('clearlist.recurrence', p_recurrence::text, true);
  INSERT INTO public.bills (id, list_id, source, mode, currency, merchant, bill_date, status, recurrence_id, recurrence_index)
  VALUES (v_bill, v_rec.list_id, 'recurring', 'one_paid', v_rec.currency, v_rec.name, v_rec.next_due, 'open',
          p_recurrence, v_rec.next_index);
  INSERT INTO public.bill_lines (id, bill_id, name, quantity, total_minor, position)
  VALUES (v_line, v_bill, v_rec.name, 1, v_rec.amount_minor, 0);
  FOR v_share IN SELECT e.value FROM jsonb_array_elements(v_rec.shares) e LOOP
    IF v_share ? 'user_id' THEN
      v_member := (v_share->>'user_id')::uuid;
      -- Someone who left the list: their share stays unclaimed on this bill.
      CONTINUE WHEN public.clearlist_bill_list_role(v_rec.list_id, v_member) IS NULL;
      v_person := gen_random_uuid();
      INSERT INTO public.bill_participants (id, bill_id, user_id, position) VALUES (v_person, v_bill, v_member, v_pos);
      IF v_member = v_rec.payer_user_id THEN v_payer := v_person; END IF;
    ELSE
      v_person := gen_random_uuid();
      INSERT INTO public.bill_participants (id, bill_id, name, position) VALUES (v_person, v_bill, v_share->>'name', v_pos);
      IF lower(v_share->>'name') = lower(v_rec.payer_guest) THEN v_payer := v_person; END IF;
    END IF;
    v_pos := v_pos + 1;
    IF (v_share->>'parts')::integer > 0 THEN
      INSERT INTO public.bill_claims (line_id, participant_id, parts) VALUES (v_line, v_person, (v_share->>'parts')::integer);
    END IF;
  END LOOP;
  -- A payer outside the shares has a place with no claims.
  IF v_payer IS NULL AND v_rec.payer_user_id IS NOT NULL
     AND public.clearlist_bill_list_role(v_rec.list_id, v_rec.payer_user_id) IS NOT NULL THEN
    v_payer := gen_random_uuid();
    INSERT INTO public.bill_participants (id, bill_id, user_id, position) VALUES (v_payer, v_bill, v_rec.payer_user_id, v_pos);
  ELSIF v_payer IS NULL AND v_rec.payer_guest IS NOT NULL THEN
    v_payer := gen_random_uuid();
    INSERT INTO public.bill_participants (id, bill_id, name, position) VALUES (v_payer, v_bill, v_rec.payer_guest, v_pos);
  END IF;
  IF v_payer IS NOT NULL THEN
    UPDATE public.bills SET payer_participant_id = v_payer WHERE id = v_bill;
  END IF;
  UPDATE public.bills SET status = 'closed' WHERE id = v_bill;
  UPDATE public.bill_recurrences SET next_index = next_index + 1, last_bill_id = v_bill WHERE id = p_recurrence;
  PERFORM set_config('clearlist.recurrence', '', true);
  RETURN json_build_object('status', 'created', 'bill_id', v_bill, 'next_index', v_rec.next_index + 1,
    'next_due', public.clearlist_recurrence_date(v_rec.anchor_date, v_rec.repeats, v_rec.next_index + 1));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_add_recurring_bill(uuid, integer) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_add_recurring_bill(uuid, integer) TO authenticated, service_role;

-- ── Payment links of the people on a list ───────────────────────────────────

-- The handles of the members of p_list's tree (its root's owner and members)
-- who have set one and whose accounts are active, for a caller on that list.
-- Someone off the list, or a list that doesn't exist, gets the same 42501.
CREATE FUNCTION public.clearlist_payment_links(p_list uuid)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_root uuid;
  v_owner uuid;
  v_links json;
BEGIN
  IF auth.uid() IS NULL OR NOT public.clearlist_account_active()
     OR public.clearlist_bill_list_role(p_list, auth.uid()) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = v_root;
  SELECT COALESCE(json_agg(json_build_object('user_id', p.id, 'monzo', p.pay_monzo, 'paypal', p.pay_paypal,
                                             'revolut', p.pay_revolut) ORDER BY p.id), '[]'::json)
  INTO v_links
  FROM public.clearlist_profiles p
  WHERE (p.id = v_owner OR p.id IN (SELECT s.user_id FROM public.list_shares s
                                    WHERE s.list_id = v_root AND s.role IN ('owner', 'editor', 'viewer')))
    AND (p.pay_monzo IS NOT NULL OR p.pay_paypal IS NOT NULL OR p.pay_revolut IS NOT NULL)
    AND public.clearlist_user_active(p.id);
  RETURN v_links;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_payment_links(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_payment_links(uuid) TO authenticated, service_role;

-- ── fx: per-account limit (service role) ────────────────────────────────────

-- One row of clearlist_api_usage (endpoint 'fx') per validated request, cache
-- hits included: 10 a minute, 60 an hour, 300 a day per account. The rates
-- themselves are user-free rows of clearlist_apple_cache (keys fx:v1:*).
CREATE FUNCTION public.clearlist_reserve_fx_call(p_user uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  c_minute CONSTANT integer := 10;
  c_hour CONSTANT integer := 60;
  c_day CONSTANT integer := 300;
  v_minute integer;
  v_hour integer;
  v_day integer;
  v_until timestamptz;
BEGIN
  IF p_user IS NULL THEN RAISE EXCEPTION 'Invalid fx reservation' USING ERRCODE = '22023'; END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('allowed', false, 'reason', 'account_unavailable', 'retry_after', NULL);
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('fx:' || p_user::text, 0));
  SELECT count(*) FILTER (WHERE a.called_at > now() - interval '1 minute'),
         count(*) FILTER (WHERE a.called_at > now() - interval '1 hour'),
         count(*)
    INTO v_minute, v_hour, v_day
  FROM public.clearlist_api_usage a
  WHERE a.user_id = p_user AND a.endpoint = 'fx' AND a.called_at > now() - interval '24 hours';
  IF v_minute >= c_minute OR v_hour >= c_hour OR v_day >= c_day THEN
    v_until := greatest(
      CASE WHEN v_minute >= c_minute THEN (SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = 'fx' AND a.called_at > now() - interval '1 minute'
        ORDER BY a.called_at OFFSET v_minute - c_minute LIMIT 1) + interval '1 minute' END,
      CASE WHEN v_hour >= c_hour THEN (SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = 'fx' AND a.called_at > now() - interval '1 hour'
        ORDER BY a.called_at OFFSET v_hour - c_hour LIMIT 1) + interval '1 hour' END,
      CASE WHEN v_day >= c_day THEN (SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = 'fx' AND a.called_at > now() - interval '24 hours'
        ORDER BY a.called_at OFFSET v_day - c_day LIMIT 1) + interval '24 hours' END);
    RETURN json_build_object('allowed', false, 'reason', 'rate_limited',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_until - now())))::int);
  END IF;
  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success) VALUES (p_user, 'fx', true);
  RETURN json_build_object('allowed', true, 'reason', NULL, 'retry_after', NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_reserve_fx_call(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_reserve_fx_call(uuid) TO service_role;

-- ── Account deletion ────────────────────────────────────────────────────────

-- 20261107160000's body, plus: the payment handles go; templates the person
-- paid lose their payer and pause; their shares leave the templates (which
-- pause, as their parts no longer add up); templates they made lose the
-- creator. delete-account already calls this (functions/delete-account/handler.ts:108-111).
CREATE OR REPLACE FUNCTION public.clearlist_release_bills(p_user uuid)
RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_count integer;
  tab text;
BEGIN
  IF NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
    WHERE user_id = p_user AND phase = 'apple_revoked') THEN
    RAISE EXCEPTION 'No authorized pending deletion' USING ERRCODE = '42501';
  END IF;
  UPDATE public.bill_participants SET user_id = NULL WHERE user_id = p_user;
  GET DIAGNOSTICS v_count = ROW_COUNT;
  UPDATE public.bill_settlements SET from_user_id = NULL WHERE from_user_id = p_user;
  UPDATE public.bill_settlements SET to_user_id = NULL WHERE to_user_id = p_user;
  UPDATE public.bill_settlements SET created_by = NULL WHERE created_by = p_user;
  UPDATE public.bills SET created_by = NULL WHERE created_by = p_user;
  UPDATE public.bills SET closed_by = NULL WHERE closed_by = p_user;
  UPDATE public.clearlist_profiles SET pay_monzo = NULL, pay_paypal = NULL, pay_revolut = NULL WHERE id = p_user;
  UPDATE public.bill_recurrences SET payer_user_id = NULL, paused = true WHERE payer_user_id = p_user;
  UPDATE public.bill_recurrences
    SET shares = (SELECT COALESCE(jsonb_agg(e.value), '[]'::jsonb) FROM jsonb_array_elements(shares) e
                  WHERE e.value->>'user_id' IS DISTINCT FROM p_user::text),
        paused = true
    WHERE shares @> jsonb_build_array(jsonb_build_object('user_id', p_user));
  UPDATE public.bill_recurrences SET created_by = NULL WHERE created_by = p_user;
  FOREACH tab IN ARRAY ARRAY['bills', 'bill_lines', 'bill_participants', 'bill_claims', 'bill_settlements', 'bill_recurrences'] LOOP
    EXECUTE format('UPDATE public.%I SET last_modified_by = NULL WHERE last_modified_by = $1', tab) USING p_user;
  END LOOP;
  RETURN v_count;
END;
$$;
```

**Checked while designing** (a throwaway PGlite probe over `billFixture`, not committed): the file applies after
every migration through `20261107160100`, and `20261107200000` applies after it (`20261107200100`, the M9.11 price check, was dropped by the owner on 13 November). On that database:
the trigger order is `bills_guard`, `bills_limits`, `bills_receipt_fixed`; `normalize(…, NFC)` works; a template
normalises its shares (" Gus " → "Gus") and refuses a bad sum, a share without parts and a viewer; a forged
`next_index` stays 0; the RPC answers a viewer `forbidden`, makes one closed `recurring` bill for an editor (3
people, 720,720 parts, the owner paying, the editor as creator) and then `exists`, then `not_due`; a client's
`recurring` source and recurrence columns are stripped; the duplicate settlement is `23505` while a retry of the same
id passes; an invented guest and a wrong currency are `23514`; a stranger is `42501`; the payer can't undo the
owner's record and the recipient can (with `amount_minor` kept); the paid fields' shape CHECK holds; the tip past the
cap is refused; handles are checked, another's row can't be set, the RPC returns co-members' links (also through a
stop) and refuses strangers and missing lists alike; `clearlist_reserve_fx_call` works for the service role only;
the monthly dates clamp; the release clears a handle.

Notes for the SQL builder (prove each on PGlite while writing the tests; stop and report if one doesn't hold):
- `bills_source_check` is Postgres's generated name for M7's inline CHECK (`20261107160000_bills.sql:33`); read it
  from `pg_constraint` in the test before relying on it, as M7 did for the notification kind check.
- `normalize(text, NFC)` exists (Postgres 13+, UTF8 database). If PGlite lacks it, report: don't drop the NFC.
- A share without `weight`, `parts` or `user_id` must be refused, not read as NULL (the `COALESCE`s); test each.
- BEFORE triggers fire in name order: `bills_guard` before `bills_limits`, `bill_lines_guard` before
  `bill_lines_limits`, so a stranger still gets `42501` "Not a member of this list" from the M7 guards first (read
  `pg_trigger` and assert the order in the schema test).
- `auth.uid()` inside `clearlist_add_recurring_bill` (SECURITY DEFINER) is still the caller (it reads the request's
  claims), and the M7 guards accept its writes: the caller is on the list and is the new bill's creator, so a
  manager. RLS doesn't apply inside the definer function (the table owner), so the guards are the only checks there.
- `set_config('clearlist.recurrence', …, true)` is transaction-local; a statement failing in the RPC aborts it all.
- The participants guard reads profiles for member names inside the RPC exactly as for a client insert.
- `bill_settlements_guard`'s lock and the RPC's `FOR UPDATE` can't be shown concurrent on PGlite; the tests read the
  function bodies for them (as M7's line-lock test, `pg_get_functiondef`), and ROLLOUT gets a two-connection smoke.
- `bills-schema.test.mjs` diffs the catalog across `20261107160000` alone; give M8 its own diff (§11.1).

### 3.3 Settlement rules, settled

| Question (BACKEND_REVIEW `:1062-1074`, conductor C1) | Decision |
|---|---|
| N4: a bill can total 4×10⁹ but a settlement ≤ 10⁹ | Cap the bill's gross total at 10⁹ on every tier (§2.9); settlements stay ≤ 10⁹; larger nets chunk into rows of one group (§2.6). |
| N15: currency not tied to the bill | A settlement naming a bill must be in the bill's currency (`23514` "A bill is settled in its own currency"). A list-level settlement may be in any currency (it nets in that currency). |
| N15: a party may delete the other's record | **Superseded 13 November (§3.5.4):** a pending settlement is cancelled (and its cancel undone) only by its **recorder**; a confirmed one is undone or restored only by its **recipient** (`to_user_id`) or **whoever confirmed it** (`confirmed_by`), and undone (never restored) by the **list's owner** (D34); a declined one by nobody. The payer still can't erase a record someone else made of their payment; the recipient declines a pending one ("I haven't received it") through an RPC. After insert, an end user changes only `deleted_at` (`settled_at` and the status columns are fixed too). |
| N15: the owner can record any amount between made-up guests | A guest party must be a guest on a live bill of the list's tree (NFC, case-insensitive). The owner (or a bill's manager for that bill) can still record between two real guests; nobody can invent one. |
| C1: a trip-level settlement can't name a stop's bill | Kept unlinked: trip settlements have `bill_id` null and sit on the root; a settlement for one bill sits on that bill's own list (the stop's). Trip balances count settlements on every list of the tree, so either nets the same. The guard keeps `bills.list_id = list_id` (`20261107160000_bills.sql:582-583`); M8's screens never set `bill_id`. |
| Two phones mark the same debt paid | **Superseded 13 November (§3.5.3):** while one record of a payment is pending, another is refused whatever its age (`23505` "This payment is waiting to be confirmed"; the person who confirms it gets "This payment is waiting for you to confirm it" with the pending row's id in `hint`, and confirms that one); a confirmed one recorded or confirmed in the last 5 minutes is refused again (`23505` "This payment was already recorded"), a backstop. |
| Who is believed (the owner, 13 November) | "One side says I've sent it, the other confirms it, and when both sides agree it's done": the recipient is the authority (§3.5). |
| Someone who left the list still owes | A member who holds a place on a live bill of the tree can still be a party (§3.2 `clearlist_settlement_member`), and (D34) confirms or declines a payment to them while they hold it. Their payment link isn't shown (they no longer share a list). |

### 3.4 Access matrices (what the RLS tests prove)

**Settlements: recording** (`bill_settlements`; the INSERT policy is M7's, `20261107160000_bills.sql:639-643`, with
the new guard; the stored status is §3.5.1's):

| Actor | Read | Record a payment they're a party to | Record between two others | Record with a guest on a bill of the tree | Record with an invented guest |
|---|---|---|---|---|---|
| List (trip root) owner | ✓ | ✓ | ✓ | ✓ | ✗ |
| Editor or viewer | ✓ | ✓ | ✗ | ✓ (when they're the other party) | ✗ |
| Manager of a bill, for a settlement naming that bill | ✓ | ✓ | ✓ (people on the list or the tree's bills) | ✓ | ✗ |
| Member of a stop's trip (any role), on a stop's list | as on the root | | | | |
| Member who left the list | ✗ | ✗ | ✗ | ✗ | ✗ |
| …named by someone still on the list, holding a place on a live bill of the tree | (row is recordable) | | | | |
| Stranger (any list id, real or not) | ✗ | ✗ `42501` "Not a member of this list", before any read | | | |
| Account pending deletion | ✗ (restrictive policy) | ✗ | ✗ | ✗ | ✗ |
| anon | ✗ | ✗ | ✗ | ✗ | ✗ |

**Settlements: answering and taking back** (§3.5.2, §3.5.4; "who confirms it" is the recipient, or for a converted
settle-up the person who didn't record it; every actor must be on the list, on an active account):

| Actor | Confirm / decline a pending one (RPC) | Cancel a pending one, or undo that (PATCH `deleted_at`) | Undo / restore a confirmed one (PATCH `deleted_at`) | Touch a declined one |
|---|---|---|---|---|
| Who confirms it | ✓ (the whole group at once, only while all of it waits) | ✗ (they decline instead) | ✓ (as its recipient or its confirmer) | ✗ |
| …after leaving the list, while holding a place on a live bill of the tree (D34) | ✓ | ✗ | ✗ (off the list) | ✗ |
| Its recorder (the payer, or an owner or bill manager who recorded for others) | ✗ `forbidden` | ✓ | only if they confirmed it themselves (they stood in for a recipient without an account) | ✗ |
| The payer named by someone else's record | ✗ `forbidden` | ✗ | ✗ | ✗ |
| List (trip root) owner, not a party | ✗ `forbidden` | ✗ (unless they recorded it) | undo ✓; restore ✗ (`[]`) unless they're its recipient or confirmer (D34) | ✗ |
| Any other member, a stranger, someone who left | ✗ `forbidden` (the same for an id that doesn't exist) | ✗ | ✗ | ✗ |
| Account pending deletion, a null id, no user | ✗ `42501` "Not allowed" | ✗ | ✗ | ✗ |
| anon | ✗ (no EXECUTE) | ✗ | ✗ | ✗ |

Plus the guard's cells: a bill's settlement in another currency `23514`; a bill on another list `23514`; another
record of a payment while one is pending `23505` (whatever its age; not within one group); a confirmed one again
within 5 minutes of its recording or confirmation `23505` (after 5 minutes, or deleted, or in the same group:
accepted); a group's rows from more than one request, recorder, pair of people or set of paid fields, chunks in two
directions or currencies, a converted group recorded by someone who isn't one of its two people, or a 21st row
`23514`; a write leaving part of a group deleted (one row's PATCH, a group PATCH the policy applies to only some rows,
a row POSTed deleted) `23514` at commit; a restore whose people are no longer parties `23514` "A settlement is between
two people on the list", or of a group with a declined row `23514`; a deleted stop's rows and places counting for
nothing;
`settled_at` in the far future becomes now; every column but `deleted_at` fixed on update (status, `confirmed_*`,
`declined_at` and the notify marks included); the paid fields all or none and only with a group.

**Recurring templates** (`bill_recurrences`):

| Actor | Read | Create | Edit, pause, delete | Ask for its bill (`clearlist_add_recurring_bill`) |
|---|---|---|---|---|
| List owner | ✓ | ✓ | ✓ (any) | ✓ |
| Editor | ✓ | ✓ | its creator or paying member | ✓ |
| Viewer | ✓ | ✗ | only as its paying member | `forbidden` |
| Stranger, or a template that doesn't exist | ✗ | ✗ (`42501` first) | ✗ | `forbidden` (the same answer) |
| Account pending deletion | ✗ | ✗ | ✗ | `42501` |
| anon | ✗ | ✗ | ✗ | ✗ (no EXECUTE) |

Server-owned columns (`created_by`, `next_index`, `next_due`, `last_bill_id`; on bills `recurrence_id`,
`recurrence_index`, `source = 'recurring'`) can't be forged by an insert or an update. At most 20 live templates per
**tree** (a trip's root and stops together), counted under a per-tree lock (BACKEND_REVIEW, 13 November, N7).

**Payment links:**

| Actor | Set own (`PATCH clearlist_profiles?id=eq.<self>`) | Set another's | Read own (`GET …?id=eq.<self>`) | Read a co-member's through `clearlist_payment_links(list)` | Read anyone's through REST |
|---|---|---|---|---|---|
| Signed-in user | ✓ (CHECKs refuse bad handles: `23514`) | ✗ (0 rows) | ✓ | ✓ for members of a list (tree) they're on, active accounts only | ✗ (owner-only SELECT) |
| Member of another list only | | ✗ | | ✗ `42501` for a list they're not on; their own lists never return the user | ✗ |
| Someone who left the list | | | | ✗ `42501`; and they're no longer returned to others | |
| Account pending deletion | ✗ | ✗ | ✗ | ✗; and their handles are no longer returned to others | ✗ |
| anon | ✗ | ✗ | ✗ | ✗ | ✗ |

### 3.5 Both sides agree (the owner's request, 13 November)

The owner: "one side says I've sent it, the other confirms it, and when both sides agree it's done." Built in
`20261107170000` (unreleased, edited in place). The **recipient is the authority**: what they say about money they
received is believed; what a payer says waits for them.

**3.5.1 Status.** `bill_settlements.status` ∈ `pending`, `confirmed` (NOT NULL, default `confirmed`, so a row from
before reads as confirmed), with server-stamped `confirmed_at`, `confirmed_by`. `bill_settlements_guard` sets them at
insert from the row alone, whatever the client sent:
- **Who confirms it** (`clearlist_settlement_authority`): its recipient (`to_user_id`); for a **converted settle-up**
  (paid fields set) the person who didn't record it, whichever way its rows go. A converted plan nets debts in several
  currencies at one phone's rates; the server can't check them and stores no direction, so it never takes the
  recorder's word that they're the net recipient (that would let anyone clear their own debts in other currencies
  without the other side). A converted group must be recorded by one of its two people (`23514`).
- **Confirmed at once** (`confirmed_at` now, `confirmed_by` the recorder) when the recorder *is* the one who confirms
  it (the recipient recording money they got), or when that person **can't confirm**: a guest, a former member (a
  deleted account), an account being deleted. The recorder stands in for them, as today's rules let them record.
- **Pending** otherwise: a payer's record of a payment to a member; an owner's or a bill manager's record between two
  members, or of a guest's payment to a member; every converted settle-up with another member; and (D34, 13
  November) a payment to someone who **left the list but holds a place on one of its bills**, whoever records it,
  the list's owner or a manager standing in included: that place is what lets them be paid, so it lets them confirm
  it (the design doesn't need the stand-in there, so it's gone).
- The status columns are stamped before the retried-id shortcut (§3.5.3), so a raced insert is never stored with
  what the client sent.
- The rows of a group take one status (they share their people and recorder, §3.5.5).

**3.5.2 Answering.** Only the one who confirms it, on an active account, on the list or (D34) having left it while
holding a live place on a live bill of the tree, through two RPCs that act on the **whole group** (any row's id)
atomically, under the rows' locks (id order), after authorising the caller (before any lock; a missing id answers as
someone else's), and **only while every row of it is live and pending**: a group part cancelled, undone or declined is
`gone`, never half answered (BACKEND_REVIEW 13 November, B1):

```
POST /rest/v1/rpc/clearlist_confirm_settlement  {"p_settlement":"<id>"}   "Confirm"
POST /rest/v1/rpc/clearlist_decline_settlement  {"p_settlement":"<id>"}   "I haven't received it"
→ {"status": …, "rows": [<the payment's rows as stored, by id>]}     ("rows" absent for forbidden)
```

| Reply | confirm | decline |
|---|---|---|
| `confirmed` | all its rows are now confirmed (`confirmed_at` now, `confirmed_by` the caller) | all of it was confirmed already: nothing changed (undo it instead) |
| `declined` | – | all its rows are tombstoned with `declined_at` = `deleted_at` = now; still `pending`; final |
| `already` | all of it was confirmed already (a retry, or the other phone) | all of it was declined already |
| `gone` | anything else: cancelled, declined or undone meanwhile, even in part | the same |
| `forbidden` | not the one who confirms it, not on the list, or no such row | the same |

An account being deleted, a null id or no user: `42501` "Not allowed". Anon: no EXECUTE. The status columns change
only inside these RPCs (their transaction-local marker names the payment, `clearlist.settlement`); an end user's
PATCH keeps them.

**3.5.3 No double counting.** Under one advisory lock per tree and **pair of people** (either direction), at insert
and when a cancelled pending record is brought back:
1. while a record of the same payment (payer, recipient, currency, amount, anywhere on the tree's **live** lists: a row
   on a deleted stop, which nobody can answer or cancel, blocks nothing) is **live and pending**, another is refused whatever its age, except rows of the same group: `23505` **"This payment is waiting
   for you to confirm it"** with `hint` = the pending row's id when the caller is the one who confirms it (the app
   confirms that row instead, §9.10), else `23505` **"This payment is waiting to be confirmed"**;
2. a **confirmed** record of it recorded *or confirmed* in the last **5 minutes** (`COALESCE(confirmed_at,
   created_at)`) refuses another: `23505` "This payment was already recorded" (the backstop for a recipient recording
   the same payment twice, or a payer saying "sent" just after the recipient recorded it).
A retried insert of an id that's already there passes both and is ignored (`resolution=ignore-duplicates`), its status
columns stamped first (§3.5.1).

**3.5.4 Taking back** (PATCH `deleted_at`, the RLS UPDATE policy "cancel, undo or restore"): a **pending** record,
only its recorder ("Cancel Payment", and the toast's Undo, which is checked as a new record by §3.5.3); a
**confirmed** one, its recipient or whoever confirmed it ("Remove Payment" and its Undo, unchecked for doubles), and
the list's owner may remove a live one but **never bring one back** unless they're its recipient or confirmer (D34);
a **declined** one, nobody. Anything brought back is checked again for its two people (§3.3: a former member, someone
who left with no place left, or a guest whose place went can't be settled with: `23514`), and never when a row of its
group is declined. **A group is taken back whole** (one PATCH `?group_id=eq.<G>`): a deferred constraint trigger refuses,
at commit, any write that leaves a group's rows part deleted (`23514`), so a single row's PATCH, or a group PATCH the
policy applies to only some rows (the recorder of a converted settle-up who received one of its rows), changes
nothing. The payer named by someone else's record can do none of it. (The brief said "only the
recipient or the owner" undoes a confirmed one; "whoever confirmed it" adds only the recorder who stood in for a
recipient without an account — a payment to a guest — who otherwise couldn't take back their own mistake.)

**3.5.5 Groups are one payment.** A group's rows (a converted settle-up, or chunks past 10⁹) go in **one request** (one
POST with a JSON array, one transaction), recorded by one person, in one tree, between the same two people, with the
same paid fields; chunks also in one direction and currency; **at most 20 rows**. A row joining a group written by an
earlier request, or breaking any of these, is `23514` "A group is one payment between two people, recorded at once".
So a group is never seen half-written, it's deleted and brought back whole (§3.5.4), and one answer covers all of it.

**3.5.6 Alerts** (list-notify kind `settlement`, §3.5.7's prepare RPC; one per step, all a group's rows together):

| Step | Who calls list-notify | Who hears it | Body |
|---|---|---|---|
| recorded, pending | its recorder, once the insert is accepted | the one who confirms it | `Alex says they paid you £23.40` (someone else recorded it: `Olive says Vera paid you £23.40`; converted: `Alex says you're settled up: £27.99 in total`) |
| confirmed (through the RPC) | whoever confirmed it, once the RPC answered `confirmed` | the payer (converted: its recorder) | `Sam confirmed your £23.40` (converted: `Sam confirmed your settle-up of £27.99`) |
| declined | whoever declined it, once the RPC answered `declined` | the same | `Sam hasn't received your £23.40 yet` (converted: `Sam hasn't agreed to your settle-up of £27.99 yet`) |

A record that counted at once announces nothing. The title is the list's (a stop's own). The amount is the group's
(chunks added up; a converted one's paid total), written with ISO 4217's exponent in British English (`moneyText`,
`_shared/money.ts`: "£23.40", "JP¥4,953", "KWD 1.234"); names are cleaned as every kind's (`cleanText`, `"Someone"`
when nothing is left). APNs `{"aps":…,"listID","settlementID"}`; FCM `data: {"listID","settlementID"}`.

**3.5.7 `clearlist_prepare_settlement_notification(p_list, p_settlement, p_actor)`** (service role): authorises the
actor (active; the row's recorder, on the list, or the one who confirms it, on the list or holding a place as §3.5.2
lets them answer; else `forbidden`, as for a missing row or another list's) before locking the group's rows, then reads them again and picks the actor's step: `pending` (live,
pending, they recorded it), `confirmed` (live, confirmed by them through the RPC), `declined` (declined, theirs to
answer); none → `nothing`. The audience must be on the list (a stop's members are the trip's), active, and not muting
it (read on the root): otherwise `nothing`, unmarked. Once per step: `notified_at` (pending) or
`answer_notified_at` (answers) on every row of the payment, set even when no device is reached. **At most one alert of
each kind a minute from one person to another** in the tree (`wait` with `retry_after`), read from those marks under
an advisory lock, so settling with three people in a row reaches all three (not `clearlist_list_notifications`'s
per-actor minute, whose kind CHECK is unchanged).

**3.5.8 Account deletion** (`clearlist_release_bills`): pending records that name the person (payer, recipient or
recorder) are withdrawn (tombstoned, not declined: they never counted, and a former member can't be settled with);
`confirmed_by` naming them is cleared. Without the release (an Auth delete alone) the foreign keys null the person's
columns and a pending row can be left with no recipient account; the apps count such a row as confirmed (§1.4).

**3.5.9 Old servers and old rows.** A row from before `20261107170000` has `status` `confirmed` (the default). A server
without the file has no `status` column: the apps read its rows as confirmed (§1.4), and **shared-scope Mark as Paid
is withheld once the balances probe says the server lacks the file** (§8.1), since such a server would count a
payer's word at once.

---

## 4. The `fx` Edge function

### 4.1 Files

`functions/fx/index.ts` (entry: `serviceAdapter`, `fetch`), `functions/fx/handler.ts` (`createFxHandler(store,
fetcher, options)`), `functions/fx/frankfurter.ts` (`fetchLatest`, `parseLatest`). `config.toml` gains
`[functions.fx] verify_jwt = true` with a comment like weather's (`config.toml:49-52`). No secrets: the upstream is
free and keyless, so there is no "unconfigured" 503.

Reuse (`_shared/apple.ts`): `AppleCache` (`:115-162`), `pause` / `pausedFor` (`:213-222`), `reservation` (`:45-53`),
`readObject` (`:255-265`), `fail`, `unavailable` (`:239-250`). `AppleCache`'s constructor takes
`Pick<AppleStore, "cacheGet" | "cachePut">` (a type-only widening; places and weather are unchanged). The store:

```ts
export interface FxStore {
  user(jwt: string): Promise<{ id: string } | null>;
  reserve(userID: string): Promise<Reservation>;            // rpc clearlist_reserve_fx_call {p_user}
  cacheGet(keys: string[]): Promise<Record<string, CacheHit>>;  // rpc clearlist_apple_cache_get (unchanged)
  cachePut(entries: CacheEntry[]): Promise<void>;          // rpc clearlist_apple_cache_put (unchanged)
}
```

### 4.2 Behaviour

- **Upstream:** `GET https://api.frankfurter.dev/v1/latest` (`Accept: application/json`, `redirect: "error"`, 5 s
  timeout, body read up to 64 KiB). The plan's `https://api.frankfurter.app/latest` now answers 301 to exactly this
  URL; v1 serves the ECB's daily reference rates against the euro, "updated daily around 16:00 CET" (frankfurter.dev,
  checked 12 Nov 2026). Its reply: `{"amount":1.0,"base":"EUR","date":"2026-11-12","rates":{"AUD":1.6246,…}}`.
- **Parse (`parseLatest`)**: an object; `base === "EUR"`; `date` a real `YYYY-MM-DD` from 1999-01-04 to today (UTC)
  + 1; `rates` an object; each key `^[A-Z]{3}$` and not `EUR`, each value a finite number with 1×10⁻⁶ ≤ v < 10⁹,
  written as `v.toFixed(6)` with trailing zeros (and a trailing `.`) removed, and a value that rounds up to 10⁹ as
  `999999999.999999` (the apps' nine whole digits); entries failing are dropped, and **at least 10 must be left**
  (counted after dropping, `EUR` not counted: BACKEND_REVIEW 13 November, S3). `EUR: "1"` is added. Anything else is a
  failure (the pause, and the last good rates served as stale).
- **Cache** (the shared, user-free `clearlist_apple_cache`, `20261107140000_list_places_and_weather.sql:140-150`):
  `fx:v1:latest` → `{date, rates, fetchedAt: <epoch ms>}`, ttl 30 days (the table's maximum), so the last rates
  outlive an outage; `fx:v1:pause` → `{until}` (the breaker). No user id, query or IP is stored.
- **Refresh slot:** `slot(t) = floor((t_seconds − 57600) / 86400)`: each slot starts at 16:00 UTC (an hour or two
  after the ECB's publication). The cached rates are **fresh** while `slot(fetchedAt) == slot(now)`; so upstream is
  called at most once per slot while it works.
- **Flow:**
  1. `authenticate` → 401 (`_shared/auth.ts`).
  2. `readObject(req, 256)` → 400 `invalid_body` / 413 `body_too_large`. The body is `{}`; keys are ignored.
  3. `store.reserve(user.id)` → 403 `account_unavailable`, 429 `rate_limited` (+ `retryAfter` and `Retry-After`), or
     500 when the check fails (`reserveCall`'s shape, `_shared/apple.ts:269-284`).
  4. `cache.get(["fx:v1:latest", "fx:v1:pause"])`.
  5. Fresh → reply from the cache, `stale: false`.
  6. Paused (`pausedFor`) → the cached rates with `stale: true`, or, with none, 503 `fx_unavailable` with
     `retryAfter` = the pause's seconds left.
  7. Otherwise fetch. Success → `cache.put` latest → reply `stale: false`. Upstream 429 → pause for its
     `Retry-After` clamped to 60–900 s (else 900); any other failure (network, timeout, non-2xx, a reply that doesn't
     parse) → pause 900 s; then as step 6.
  8. Logs carry no values: `FX upstream failed: http 503` / `: timeout` / `: invalid`.
- Several isolates can fetch at once at a slot's start (no cross-isolate lock); at most a handful of calls a day.

### 4.3 Contract

```
POST /functions/v1/fx      Authorization: Bearer <supabase_jwt>      body: {}   (≤ 256 bytes)

200 {"source":"ECB","base":"EUR","date":"2026-11-12",
     "rates":{"AUD":"1.6246","BRL":"6.2241",…,"EUR":"1",…,"ZAR":"18.5219"},
     "fetchedAt":"2026-11-12T16:03:00Z","stale":false,"expiresIn":86123}
```
- `expiresIn`: fresh → seconds to the next slot's start, clamped to 300–86,400; stale → the pause's seconds left,
  clamped to 60–900.
- Errors `{error, code}` (401 is `{error}`): 400 `invalid_body`, 413 `body_too_large`, 403 `account_unavailable`,
  429 `rate_limited` (`retryAfter`), 503 `fx_unavailable` (`retryAfter`), 500.

### 4.4 The apps

- **Service:** iOS `ServicesFxRates.swift` (`@MainActor @Observable final class FxRates`, `static let shared`);
  Android `core/data/…/FxRates.kt` over `core/network` `SupabaseRpc.fx()`. Same rules:
  - `table: FxTable?` (`FxTable.parse`, §2.5);
  - disk cache `Library/Caches/fx-rates.json` / `cacheDir/fx-rates.json`: `{"v":1,"date":"…","rates":{…the reply's
    strings…},"fetchedAt":<epoch s>,"expiresAt":<epoch s>,"stale":false}`. Public data, so not account-scoped and
    kept on sign-out;
  - `refreshIfNeeded()` runs when a Balances or Settle Up screen shows an amount in a currency other than home,
    signed in, the cache missing or past `expiresAt`, and not inside a back-off; single-flight. Never prefetched
    (plan §9);
  - 503 → don't ask again for its `retryAfter` (60 s–6 h), 429 → its `retryAfter` (60 s–1 day), other failures →
    5 minutes, as `WeatherReplies` (`ServicesWeatherService.swift:162-206`).
- **Shown:** `Rates from the European Central Bank, 12 Nov 2026` (the table's `date`, formatted as `BillText.dateText`,
  `UtilitiesBillText.swift:185-191`) under any converted figure, which always reads `≈ £8.36`. Old rates show their
  old date; there is no other staleness text. Signed out (personal balances), the cached table is used if there is
  one; otherwise amounts show unconverted.

---

## 5. Payment links

### 5.1 Setting your own (Settings ▸ Payments)

- **Read:** `GET /rest/v1/clearlist_profiles?id=eq.<me>&select=pay_monzo,pay_paypal,pay_revolut` when the section
  appears. 400 `42703` (or `PGRST204`) → the server has no M8 migration: the section shows
  "Payment links aren't available yet." and its fields are disabled.
- **Write:** `PATCH /rest/v1/clearlist_profiles?id=eq.<me>` with `{"pay_<provider>": "<handle>"}` or `null`,
  `Prefer: return=representation`, one provider per request, after `PaymentLinks.normalise` (§2.11) on submit or
  focus loss. `.invalid` shows the provider's rule under the field and sends nothing. An empty array reply or a
  `23514` → "Couldn't save your payment link. Try again." The own-row update policy
  (`bootstrap/public-schema.sql:1828`) and the restrictive active-account policy are the server's checks; the
  CHECKs refuse any other shape whatever sends it. No app can name another user's row: the request always uses the
  signed-in id, and the policy refuses others (a test proves 0 rows change).

### 5.2 Reading co-members' links

- `POST /rest/v1/rpc/clearlist_payment_links {"p_list": "<the scope's list id>"}` → `[{user_id, monzo, paypal,
  revolut}]` (nulls for providers not set). Called when a shared scope's Balances screen opens and before a Settle
  Up sheet shows pay buttons; cached **in memory only** per root list for 10 minutes (other people's details never go
  to disk), and forgotten on sign-out, account switch and `forget(listIDs:)`.
- 404 `PGRST202` (no RPC) → links unavailable for the session (no pay buttons, no "hasn't added" text); 403 /
  `42501` → none for that list; network errors → none, retried on the next screen.

### 5.3 Paying

- Offered only when **I'm the payer** of the row and the payee is a member who set a link. Monzo only when the
  amount's currency is GBP; PayPal any currency; Revolut any (no amount).
- Before anything opens, a confirmation names the destination domain (§9.4), then the URL from `PaymentLinks.url`
  opens with the system opener (iOS `@Environment(\.openURL)`; Android `Intent.ACTION_VIEW`), not an in-app browser,
  so universal and app links reach the provider's app.
- When the app comes back to the foreground within 30 minutes of opening a link, it asks once "Did you pay Sam
  £23.40?" with "Mark as Paid" / "Not Yet". ClearList never learns whether a payment happened (plan §9).
- Provider names appear as text only, never logos (plan §9).

### 5.4 Deletion

The handles are cleared by `clearlist_release_bills` during account deletion (§3.2) and go with the profile row at
the Auth delete (`clearlist_profiles_id_fkey … ON DELETE CASCADE`, `bootstrap/public-schema.sql:1469-1470`).
`clearlist_payment_links` already stops returning them once the deletion is pending (`clearlist_user_active`).

---

## 6. Quick expense

"I paid £40 for the taxi, split between Sam, Alex and me": a form, not a sentence parser (D17).

- **Model:** the M7 `Bill` with `source = expense`, `mode = one_paid`, one line `{name, quantity 1, total = amount}`,
  extras 0, a participant for each person in the split plus the payer if they aren't in it (no claims), claims =
  `QuickSplit.parts(weights)` per person in the split, and the payer. **Created closed** (it's complete; nobody
  needs to pick, and the pick banner and bill alert never fire for it). `billToPick`
  (`UtilitiesBillText.swift:252-259`; Android `BillPresentation.kt:202-…`) also skips `expense` and `recurring` bills,
  for an expense a manager reopens.
- **Value type** (`UtilitiesRecurrence.swift`, Android `Recurrence.kt`):
  `QuickExpense { name, amountMinor, currency, date ("yyyy-MM-dd"), payer: BillPerson, people: [BillPerson] (the
  split, in order), weights: [Int64]? (nil = equally; each 1–99) }` with `parts()`, `draft()` (a bounded `BillDraft`,
  `source .expense`) and `validate() -> [Problem]` (name 1–200 after bounding; amount 1…10⁹; ≥ 1 person; payer set).
- **Stores:** `BillStore` gains `createExpense(_:listID:) throws -> BillSnapshot` and `updateExpense(_:bill:)`.
  - **Shared** (`SharedBills`), in outbox order: insert bill (`status: "open"`, `source: "expense"`), insertMany
    participants, insertMany the line, one `claim` op per person with parts > 0, patch the payer, patch
    `{status: "closed"}` (a barrier, M7 §7.3). No `notify` op. Edit: patch `{status: "open"}` (barrier), the changed
    header and line fields, participant inserts and tombstones, absolute claims (0 for people taken out), the payer,
    then `{status: "closed"}` (barrier). Same rules as any bill: managers only.
  - **Personal** (`LocalBillStore`): one write of the whole snapshot with `status = closed`; edit the same.
- **Who:** shared lists' owners and editors (`SharedBills.canCreate`, `ServicesSharedBills.swift:553-555`); any
  personal list; never the read-only views.

---

## 7. Recurring shared bills

- **Where the template lives:** server rows `bill_recurrences` (§3.2), read by every member, on **shared lists that
  aren't in a trip tree** (the UI offers it there only). Not on personal lists (D19).
- **Template fields on the device:** `RecurrenceSnapshot { id, listID, createdBy, name, currency, amountMinor,
  repeats (RecurringInterval raw), anchorDate, payer (member userID or guest name or nil), shares [{userID? | name?,
  weight, parts}], paused, nextIndex, nextDue, lastBillID }`, decoded from rows like `BillWire.snapshots`
  (`ServicesSharedBills.swift:277-334`).
- **Shares:** weights 1–1000 (the editor offers 1–99, default 1); the device computes parts with
  `QuickSplit.parts` and sends both. The server checks Σ parts = 720,720.
- **Who makes the next bill, and when:** the server, inside `clearlist_add_recurring_bill`, when an owner's or
  editor's app asks. An app asks for each live, unpaused template of a list whose `next_due` ≤ the device's local
  date:
  - after every successful pull of that list's bills (`refresh(listIDs:)`, `ServicesSharedBills.swift:1372`, which
    already runs on channel join, reconnect and screen open), and on foreground for the lists with open channels;
  - with `p_index = next_index`, one call at a time per template, repeating while the reply is `created` and the next
    date is still due, **at most 12 bills per template per pull** (a year of monthly rent after a long absence), and
    24 per template per session;
  - then pulls the list once if anything was created (realtime also delivers the rows).
- **Idempotency:** the template's row lock serialises callers; `p_index` must equal `next_index`; `next_index`
  advances in the same transaction as the bill; the unique `(recurrence_id, recurrence_index)` index refuses a second
  bill whatever happens. A second phone gets `exists`; an out-of-date phone gets `stale` and pulls. Offline, nothing
  is made; the bill appears when any owner's or editor's phone next comes online, dated its due date.
- **Replies:** `created` (pull), `exists` / `stale` (pull), `not_due` / `paused` / `gone` / `forbidden` (skip), 404
  `PGRST202` (no RPC: stop for the session), network / 5xx (stop; the next pull retries).
- **The bill:** `source = recurring`, closed, one line named after the template, dated `next_due`; members who left
  are skipped (their share shows as unclaimed), a payer who left means no payer (the bill is listed under "no payer").
  No alert. Managers can reopen and edit it like any bill; edits never change the template.
- **Pause, resume, delete:** pausing stops new bills; resuming skips the dates that passed while paused (the guard
  moves `next_index` past them); deleting (a tombstone) stops new bills and keeps the ones made.
- **A list back from the bin** (13 November, BACKEND_REVIEW N4): its live, unpaused templates keep at most their
  latest due date and the three before it (trigger `grocery_lists_restore_recurrences`, on the list, its trip or the
  stop above it); the older dates that passed while it was deleted are skipped, as a resume skips a pause's. So a
  restore makes at most four bills a template, not one per missed week. A template nobody asked for while its list
  was live still catches up in full (twelve a pull, above): that's money owed while the list was in use.

---

## 8. Sync (consistent with M7 §7 and SYNC_SPEC §12)

### 8.1 Availability

A second probe, once per signed-in session after the bills probe: `GET
/rest/v1/bill_recurrences?select=id&id=eq.00000000-0000-0000-0000-000000000000` (a primary-key miss, as M7 S2,
`ServicesSharedBills.swift:441`), read by `BillWire.availability` (`:445-450`) into **`SharedBills.balancesAvailable:
Bool?`**. It stands for the whole `20261107170000` file. While it isn't `true`:
- no `bill_recurrences` binding or pull (a binding to an unpublished table could break the channel's join, M7 D13);
- no Recurring Bills, no converted settle-up, no chunked rows, no payment links;
- **no Mark as Paid on shared scopes once the probe has answered `false`** (changed 13 November, §3.5.9; while it's
  still unknown, offline, the row is queued as usual, since ROLLOUT deploys the server first): such a server has no
  `status`, so it would count a payer's word at once; the Settle Up sheet shows `Payments on shared lists aren't
  available yet.` (`settle-unavailable`) instead of its button. Its settlement rows (none exist in practice: M7 had
  no settlement UI) read as confirmed;
- balances and quick expenses still work: they need only M7's tables (a quick expense's `source: "expense"` fails
  M7's CHECK, so **quick expenses on shared lists also wait for the probe**; on personal lists they always work, as
  does Mark as Paid).

### 8.2 Reads

- Balances read **only what's already synced**: `billsByList` and `settlementsByList` (`ServicesSharedBills.swift:477-479`)
  for the scope's lists, recomputed (`BalanceMath.ledger`) whenever they change (`@Observable`; Android `StateFlow`
  `combine`). There is no balance on the server and no new pull for balances. Opening a Balances screen calls
  `SharedBills.open(listID:)` for the scope's root (`:1341`), which pulls its unit once (M7's pull mark).
- `BillTables.names` (`:95`) gains `bill_recurrences`; the pull (`:1393`) adds a sixth paged GET
  `bill_recurrences?list_id=…&deleted_at=is.null` when `balancesAvailable == true`; the cache file keeps `v: 1` (a
  missing key reads as none).
- `settlementsByList` decode the new fields (`BillWire.settlements`, `:349-362`): the group fields and, from §3.5,
  `status` (missing → confirmed, unknown → pending), `confirmed_at`, `confirmed_by`, `declined_at`, `notified_at`,
  `answer_notified_at`. `recurrencesByList` is new.
- **Declined payments are pulled for 30 days** so the payer's phone can say so after being offline: when
  `balancesAvailable == true` the settlement GET is `bill_settlements?list_id=…&or=(deleted_at.is.null,declined_at.gte.<now
  − 30 days, whole-second Z>)&order=id.asc…` (an M7 server has no `declined_at`, so it keeps M7's
  `deleted_at=is.null`). A declined row never counts; it's shown to its payer and recorder until dismissed (§9.3).

### 8.3 Realtime

- `BillWire.bindings(listIDs:)` (`:431`; Android `CoopChannel.billBindings`, `RealtimeClient.kt:501`) adds
  `{"event":"*","schema":"public","table":"bill_recurrences","filter":"list_id=eq.<id>"}` per list when
  `balancesAvailable == true`. Rows apply by key `id` under the echo rule (SYNC_SPEC §12.6): the guard stamps
  `updated_at` with `clock_timestamp()`.
- A settlement from another phone arrives as an INSERT on `bill_settlements`; a confirmed one moves the balance at
  once, a pending one shows under Waiting to Be Confirmed (§9.3). A confirmation arrives as an UPDATE (`status`
  `confirmed`, `confirmed_*`): the balance moves then. A decline is an UPDATE with `deleted_at` and `declined_at`; a
  cancel or undo an UPDATE with `deleted_at` (a tombstone that hides the row and keeps its stamp). list-notify's marks
  (`notified_at`, `answer_notified_at`) arrive as UPDATEs too and change nothing on screen.

### 8.4 Outbox

| Change | Ops (M7 kinds) |
|---|---|
| Mark as Paid / Mark as Sent, one row | `insert` `bill_settlements` `{id, list_id, amount_minor, currency, from_user_id \| from_guest, to_user_id \| to_guest, settled_at}` (`Prefer: resolution=ignore-duplicates,return=representation`); never `status` or the other §3.5 columns. When the stored row comes back `pending` with `notified_at` null: a `notify` op `{"listId":<its list_id>,"kind":"settlement","settlementId":<its id>}` after it |
| Converted or chunked | **one `insertMany` of all its rows in one POST** (a JSON array: one request, as §3.5.5 requires), each also with `group_id` (and `paid_minor, paid_currency, fx_date` together for a converted plan), every row with the same keys: all four party columns, `null` where unset (PostgREST refuses mixed keys, API_CONTRACT §10.15). Then one `notify` op (any row's id) when they come back pending |
| Confirm / I haven't received it | an `answer` op (new kind) `{settlementID, confirm: true \| false}` → `POST rpc/clearlist_confirm_settlement` / `clearlist_decline_settlement` `{"p_settlement":…}`; the reply's `rows` go in by the echo rule; on `confirmed` / `declined` a `notify` op with the same id |
| Cancel (pending, recorder) / Undo (confirmed) | one `patch` `{deleted_at: "<now, whole-second UTC Z>"}` filtered `id=eq.<id>`, or for a group **`group_id=eq.<group>`** (one request, every row; a barrier) |
| Restore (the toast's Undo) | the same filter with `{deleted_at: null}` (a barrier) |
| New template | `insert` `bill_recurrences` `{id, list_id, name, currency, amount_minor, repeats, anchor_date, shares, paused: false}` + `payer_user_id` or `payer_guest` |
| Edit template | `patch` with the changed fields only (explicit `null` when clearing the payer side being replaced: send both payer columns together) |
| Delete template | `patch` `{deleted_at}` (barrier) |
| Quick expense | §6 |

Never sent: `created_by`, `created_at`, `updated_at`, `last_modified_by`, `next_index`, `next_due`, `last_bill_id`,
`recurrence_id`, `recurrence_index`, a bill `source` of `recurring`. Optimistic apply (`apply`, `:1272-1301`) adds
`created_by = me` to `bill_recurrences` inserts as to bills, and computes `next_due` locally with `RecurrenceDates`
for a new template (index 0) until the server's row arrives.

**Refusals** (`refuse`, `:1231-1267`; Android `SharedBills.refuse`, `SharedBills.kt:1703`), dropped, pulled and
explained as M7:
- `bill_settlements` insert, `23505` "This payment was already recorded" → "Someone already recorded this payment."
  (`BillStoreError.alreadyRecorded`).
- `bill_settlements` insert, `23505` "This payment is waiting to be confirmed" → "This payment is already waiting to
  be confirmed." (`.alreadyPending`).
- `bill_settlements` insert, `23505` "This payment is waiting for you to confirm it" → not an error: the op is dropped
  and the recipient's prompt (§9.10) opens for the row named in `hint` (`.confirmInstead(settlementID:)`), after the
  pull. The participants' `23505` remap (M7 §7.3) stays only for `bill_participants`.
- `bill_settlements`, `42501` or an empty PATCH → "You can't change this payment." (`.paymentForbidden`).
- `bill_settlements`, `23514` → "This payment couldn't be recorded." (`.paymentRefused`).
- `answer` replies: `confirmed`, `declined`, `already` → done (apply `rows`); `gone` → "This payment was cancelled."
  (`.paymentGone`) and pull; decline's `confirmed` → "This payment was already confirmed." (`.paymentConfirmed`) and
  apply `rows`; `forbidden`, `42501`, 4xx → "You can't change this payment."; `404 PGRST202` (an older server) → the
  same, and pull; network, 5xx → retry as any op.
- `notify` (kind `settlement`) replies as kind `bill`'s (API_CONTRACT §3.12): 429 waits `retryAfter` once, every
  other refusal is dropped silently.
- `bill_recurrences`, any → "You can't change this recurring bill." (`.recurrenceForbidden`), except `23514` "A list
  can have at most 20 recurring bills" → "A list can have at most 20 recurring bills." (`.tooManyRecurrences`).
- a bill write refused with `23514` "The bill is too large to split" → `.tooLarge` "This bill is too large to split."

### 8.5 Conflicts

| Conflict | Rule |
|---|---|
| Two phones mark one debt paid | the server's lock queues them; the second is refused `23505`, dropped, pulled, explained |
| The payer says "sent" as the recipient records "received" | the lock queues them: payer first → the recipient's insert is "waiting for you to confirm it" and the app confirms that row; recipient first → the payer's is "already recorded". Either way one confirmed row |
| The recipient confirms as the payer cancels | the rows' locks queue them: confirm first → the cancel's PATCH matches nothing (it's the recipient's now: "You can't change this payment."); cancel first → the confirm answers `gone` |
| The recipient's two phones answer at once | the second answer finds the first's (`already`, or decline's `confirmed`) |
| Mark as Paid while the debt changed (a new claim arrived) | the settlement records what the user confirmed; the balance shows what's left, possibly reversed |
| Undo by one phone, restore by another | per-row last writer wins (field-level `deleted_at`, ordered by the server's stamp) |
| Two phones ask for the same recurring bill | one bill (row lock, `next_index`, the unique index) |
| A template edited while its bill is being made | the edit waits for the RPC's row lock; the bill uses the old values, the next uses the new |
| A share's member leaves | the template keeps them; their share on new bills stays unclaimed until a manager edits the template |
| Payment handle changed while a Settle Up sheet is open | the sheet uses the links it fetched (≤ 10 minutes old) |

---

## 9. iOS (the reference; then Android copies verbatim)

### 9.1 Files

| New file | Contents |
|---|---|
| `UtilitiesBalances.swift`, `UtilitiesBalanceText.swift`, `UtilitiesFx.swift`, `UtilitiesPaymentLinks.swift`, `UtilitiesRecurrence.swift` | §2 (pure) |
| `ServicesFxRates.swift` | §4.4 |
| `ServicesPaymentLinks.swift` | §5: `PaymentLinksService` (`mine`, `set(_:handle:)`, `links(listID:)`, the 10-minute memory cache, `resetForAccountTransition()`) |
| `ViewsBalancesView.swift` | `BalancesView(scope: BalanceScope)` (§9.3) and `BalanceScope` (`.list(ClearList)`, `.trip(rootID: UUID)`, `.unlisted`) |
| `ViewsSettleUpSheet.swift` | §9.4, with the link confirmation and the return prompt |
| `ViewsQuickExpenseSheet.swift` | §9.5 |
| `ViewsRecurringBillsView.swift` | the template list and `RecurringBillEditor` (§9.7) |
| `ViewsPaymentLinksSection.swift` | Settings ▸ Payments (§9.8) |

Edits:
- `UtilitiesBillMath.swift`: `BillSource.expense = "expense"`, `.recurring = "recurring"`; `isTooLarge` (§2.9);
  `BillSettlementSnapshot` fields.
- `ModelsBill.swift`: `BillSettlement` gains `var groupID: UUID? = nil`, `var paidAmountMinor: Int? = nil`,
  `var paidCurrency: String? = nil`, `var fxDate: String? = nil` (CloudKit-safe optional additions, `:82-96`), and
  `snapshot()` (`:247-257`) maps them.
- `ServicesBillStore.swift`: `BillStoreError` cases `alreadyRecorded`, `paymentForbidden`, `paymentRefused`,
  `paymentTooLarge`, `recurrenceForbidden`, `tooManyRecurrences` (`:28-62`); `BillStore` (`:70-104`) gains
  `settlements(listID:)`, `record(_ plan: SettlementPlan, listID:)`, `canRemove(_:)`, `remove(settlements:)`,
  `restore(settlements:)`, `createExpense`, `updateExpense`; `LocalBillStore` implements them (`:394-433`).
- `ServicesSharedBills.swift`: §8 (probe, table, bindings, ops, refusals, `materializeDue(listIDs:)`,
  `recurrencesByList`, recurrence CRUD), `canRemove`, `canRecord(from:to:listID:)`.
- `ServicesSharedListSyncEngine.swift`: bindings through `treeBindings` (`:452-457`); materialise after
  `refreshBills` (`:463-466`) and on foreground; `PaymentLinksService.shared.resetForAccountTransition()` beside
  `bills?.resetForAccountTransition()` (`:152`).
- `ServicesSupabaseManager.swift`: the fx call (as `parseBill`), the profile GET/PATCH and the two RPCs through
  `sharingRequest`.
- `ServicesSharedListItemMerge.swift` `ServerBounds` (`:16-22`): `paymentHandleLength = 40`, `expenseMaxShares = 99`,
  `recurrenceMaxWeight = 1000`, `recurrenceMaxPerList = 20`, `settlementMaxRows = 20`.
- `UtilitiesBillText.swift`: `billToPick` (§6).
- `ViewsListDetailView.swift`, `ViewsTripRootView.swift`, `ViewsBillsListView.swift`, `ViewsBillClaimView.swift`,
  `ViewsSettingsView.swift`: entry points (§9.2).

### 9.2 Entry points

- **List More menu**, the bills section (`ViewsListDetailView.swift:1204-1219`): after "Scan Bill",
  `Button { showExpense = true } label: { Label("Add Expense", systemImage: "plus.circle") }` id `list-add-expense`,
  shown when `billScanShown` (`:1302-1305`) and, on a shared list, `SharedBills.shared.balancesAvailable == true`;
  after "Bills (n)", `Label("Balances", systemImage: "arrow.left.arrow.right")` id `list-balances`, shown when
  `billCount > 0` (`:1307-1309`) or the list has settlements. The section's condition widens to include them. Sheets
  join `BillSheets` (`ViewsBillsListView.swift:204-229`), and their state joins `isPresentingSomething`.
- **Trip More menu** (`ViewsTripRootView.swift:325-365`), the seams work's bill section: `Add Expense` (id
  `trip-add-expense`; the expense goes on the node on screen, root or stop) and `Balances` (id `trip-balances`;
  always the whole trip, `.trip(rootID:)`). Shown with the same conditions on the node, and `!readOnly`.
- **Bills screen** toolbar (`ViewsBillsListView.swift:94-112`): a `Menu` labelled `More` (`ellipsis.circle`, id
  `bills-more`) with `Add Expense` (`bills-add-expense`, when `canCreate`), `Balances` (`bills-balances`), and
  `Recurring Bills` (`bills-recurring`, shared non-trip lists with `balancesAvailable == true`). On the personal scope
  (Receipts ▸ Bills) the menu holds `Add Expense` (an unlisted personal expense) and `Balances` (`.unlisted`).
- **Claim screen** Bill Options (M7 §5.5 item 6): for `source == expense` and managers, `Edit Expense`
  (`bill-edit-expense`) replaces `Edit Bill`.
- **Settings** (`ViewsSettingsView.swift:118-131`): `PaymentLinksSection()` right after `ListAlertsSection()`, signed
  in only.

### 9.3 Balances screen (`BalancesView`)

Navigation title `Balances`. A `List` of sections, top to bottom:
1. **Summary** (`balances-summary`): per currency where my net ≠ 0, `You're owed %@` or `You owe %@` (the amount in
   that currency); none → `You're all settled up`. With ≥ 2 such currencies and rates: one more row
   (`balances-total`): `In total you're owed ≈ %@` / `In total you owe ≈ %@` / `In total you're even`.
   Left out when it is only `You're all settled up` and Settle Up has no rows: `Everyone's settled up.` says it
   (house style §14).
2. **Settle Up** (section header `Settle Up`): the rows of §2.4. Text:
   - from me: `You owe %1$@ %2$@` ("You owe Sam £23.40");
   - to me: `%1$@ owes you %2$@`;
   - others: `%1$@ owes %2$@ %3$@`.
   - A second line, when it applies: `≈ %@` (converted to home), and `Left the list` for a member no longer on the list.
   - A trailing `Settle Up` button (id `balances-settle-<from>-<to>-<CODE>`, names as displayed, "You" for me) when I
     may record it: I'm a party, or I'm the list's owner, or the scope is personal. The row itself
     (`balances-transfer-<from>-<to>-<CODE>`) opens the same sheet.
   - With no rows: `Everyone's settled up.` (`balances-settled`).
3. **Former Members** (`balances-former`), only when there are rows: `Former members owe you %@`, `You owe former
   members %@`, `Former members owe %1$@ %2$@`, `%1$@ owes former members %2$@`; footer `Their accounts were deleted,
   so this can't be settled in ClearList.`
4. **Notes** (`balances-notes`, no header), when any: `%@ still unclaimed isn't counted.` per currency; `One bill has
   no payer, so it isn't counted.` / `%d bills have no payer, so they aren't counted.`; a `Show Bills` button
   (`balances-show-bills`) opening the scope's bills.
5. **Payments** (`balances-history`): the history (§2.4) of **confirmed** payments, each row `You paid %1$@ %2$@` /
   `%1$@ paid you %2$@` / `%1$@ paid %2$@ %3$@`, second line the settled date (`BillText.dateText` of `settledAt`),
   joined by ` · ` to `Settled together as %@` for a converted group. Swipe action `Remove Payment` (destructive) when
   `canRemove` for every row of its group (§3.5.4: its recipient, whoever confirmed it, or the list's owner): an alert
   `Remove this payment?` (`Remove these payments?` for a group of more than one) / `Balances go back to what they were
   before.` / `Remove`; then a toast `Payment removed.` with `Undo` (restore), as the trip's undo toast
   (`ViewsTripRootView.swift:430-445`). Rows are ids `balances-payment-<index>`.

6. **Footer** of the last section: `Calculated from the receipts; check before paying.` (`balances-compliance`,
   13 pt, `theme.textSecondary`, `info.circle`, as M7's `bill-compliance`); `Rates from the European Central Bank, %@`
   (`balances-rates`) when a converted figure shows; `No exchange rate for %@.` (codes joined by ", ") when one
   couldn't be converted; `Showing what this phone last saw.` (`balances-offline`) when the scope's bills came from
   the cache and no pull of them has succeeded this session (`SharedBills` records each list's last successful pull).

**Waiting to Be Confirmed** (§3.5; section header `Waiting to Be Confirmed`, id `balances-pending`), a section
shown between Settle Up (2) and Former Members (3), only when there are rows. One row per **payment** (a group's rows together, by `group_id`; else one per
settlement), from the scope's live pending settlements and, for its payer and recorder, its declined ones of the last
30 days not dismissed on this device; order: mine to answer first, then mine waiting, then declined, then others',
each by `settledAt` descending, then id. Ids `balances-pending-<index>`. Amounts: a single row's, chunks added up, a
converted group's paid total. Texts and actions:

| I am | Row text | Actions (ids with the row's index) |
|---|---|---|
| the one who confirms it, its payer recorded it | `%1$@ says they paid you %2$@` ("Alex says they paid you £23.40") | `Confirm` (`balances-pending-confirm-<i>`), `I haven't received it` (`balances-pending-decline-<i>`) |
| the one who confirms it, someone else recorded it | `%1$@ says %2$@ paid you %3$@` ("Olive says Vera paid you £23.40") | the same |
| the one who confirms a converted settle-up | `%1$@ says you're settled up: %2$@ in total` | `Confirm`, `Not Yet` (`balances-pending-decline-<i>`) |
| its recorder and payer | `%1$@ sent, waiting for %2$@ to confirm` ("£23.40 sent, waiting for Sam to confirm") | `Cancel Payment` (`balances-pending-cancel-<i>`) |
| its recorder, for others | `%1$@ paid %2$@ %3$@, waiting for %2$@ to confirm` ("Vera paid Paula £23.40, waiting for Paula to confirm") | `Cancel Payment` |
| its recorder, a converted settle-up | `Settled up as %1$@, waiting for %2$@ to confirm` | `Cancel Payment` |
| anyone else on the list | `%1$@ paid %2$@ %3$@, waiting to be confirmed` | none |
| its payer or recorder, declined | `%1$@ hasn't received your %2$@ yet` (converted: `%1$@ hasn't agreed to your settle-up of %2$@ yet`) | `Dismiss` (`balances-declined-dismiss-<i>`; a local set of dismissed ids, per account; the debt is still in Settle Up, so they can settle it again there) |

Second line: the recorded date (`BillText.dateText` of `settledAt`). `I haven't received it` / `Not Yet` asks first
(declining is final): alert `Tell %@ you haven't received it?` (converted: `Tell %@ you're not settled up?`) /
`It won't count, and they can send it again.` / `I Haven't Received It` (converted: `Not Settled`) / `Cancel`.
`Cancel Payment` asks: `Cancel this payment?` / `%@ won't be asked to confirm it.` / `Cancel Payment` / `Keep`; then
a toast `Payment cancelled.` with `Undo` (restore, §3.5.4). `Confirm` needs no alert; it shows the toast `Payment
confirmed.` and the balance moves.

A Settle Up row (section 2) whose (from, to, currency) has a live pending payment shows a second line `%@ waiting to
be confirmed` (the pending amount, `pendingAmount(from:to:currency:)`). When that covers the whole transfer the row
has no `Settle Up` button (the payment is on its way); otherwise its sheet is prefilled with what's left. (The server
refuses the same pending payment twice, §3.5.3.)

Toolbar: `Add Expense` (`balances-add-expense`, plus icon) when allowed; `Done` (`balances-done`) when presented as a
sheet. Empty scope (no bills and no settlements): `ContentUnavailableView("No Balances Yet", systemImage:
"arrow.left.arrow.right", description: Text("Add a bill or an expense to see who owes whom."))` (`balances-empty`)
with an `Add Expense` button (`balances-empty-add`) when allowed. A shared scope on a server without bills
(`isAvailable == false`): `Bills on shared lists aren't available yet.` (`BillStoreError.unavailable`,
`ServicesBillStore.swift:62`). Refusals arrive through the existing `.billRefusals` modifier
(`ViewsBillsListView.swift:149-151`) as an alert titled `Couldn't Record This Payment`.

### 9.4 Settle Up sheet

Title `Settle Up`, `Cancel`. For a row d → c, amount t, currency C:
- Header (`settle-title`): `You owe %@` (c's name) / `%@ owes you` (d's) / `%1$@ owes %2$@`.
- `Amount` field (`settle-amount`, `.decimalPad`, parsed with `MinorUnits.parse`, `UtilitiesBillMath.swift:517-519`),
  prefilled with t; above t or below 1: `Enter an amount up to %@.` and Mark as Paid disabled.
- When converted is offered (§2.6), a toggle `Settle Everything in %@` (the home code; id `settle-convert`). On, it
  shows one row per currency `%1$@ ≈ %2$@` ("€10.00 ≈ £8.36"; ids `settle-part-<CODE>`; an opposite-direction part
  shows with a minus sign), `Total %@` (`settle-total`), and `Rates from the European Central Bank, %@`; the amount field is replaced by
  the total. If the plan's payer isn't the row's debtor, the header follows the plan.
- **Pay With** (only when I'm paying and links exist): buttons `Monzo` / `PayPal` / `Revolut` with the domain as a
  second line (`settle-pay-monzo`, `settle-pay-paypal`, `settle-pay-revolut`; labels `Pay with %1$@, opens %2$@`), and
  `Copy Amount` (`settle-copy-amount`, copies `amountText`; toast `Copied %@`). A payee without links:
  `%@ hasn't added a payment link.` (`settle-no-links`).
- `Mark as Paid` (`settle-mark-paid`, the primary button): records the per-currency row, the chunks, or the
  converted plan; dismisses. When the plan's status (§2.6) is **pending**, the button reads **`Mark as Sent`** (same
  id) with the line `%@ will be asked to confirm it.` under it (`settle-confirm-note`; the person who confirms it),
  and the payment appears under Waiting to Be Confirmed, the balance unchanged until they confirm. When it counts at
  once (I'm receiving it, the other person is a guest or has left, or a personal scope) the button stays `Mark as
  Paid` and the balance updates at once (optimistic). The stored row's status replaces the guess.
- On a shared scope when `balancesAvailable == false` (§8.1): no button; `Payments on shared lists aren't available
  yet.` (`settle-unavailable`).
- Footer: `Calculated from the receipts; check before paying.` and `ClearList doesn't handle payments. Links open the
  provider's own app or website.` (`settle-disclaimer`).
- Link confirmation (`confirmationDialog`): title `Open %@?` (domain); message `You're paying %1$@ %2$@ with %3$@.
  ClearList doesn't see or handle the payment.` (Revolut: `You're paying %1$@ %2$@ with Revolut. Enter the amount
  there: Revolut links don't include it. ClearList doesn't see or handle the payment.`); buttons `Open %@` and
  `Cancel`.
- Return prompt (alert): `Did you pay %1$@ %2$@?`, buttons `Mark as Paid` (`Mark as Sent` when it will wait) /
  `Not Yet`.
- Too large: `This amount is too large to record.`

### 9.5 Add Expense sheet

An expense is a bill, not a settlement: it needs nobody's confirmation (its people pick nothing; it's closed).

Titles `Add Expense` / `Edit Expense`; `Cancel`; `Save` (`expense-save`, disabled while `validate()` has problems).
A `Form`:
- First section: TextField `What was it for?` (`expense-name`); `Amount` (`expense-amount`, `.decimalPad`) with the
  currency button (`expense-currency`, M7's `CurrencyPickerView`, default the scope's newest bill's currency, else
  home); DatePicker `Date` (`expense-date`, today).
- `Paid By` (`expense-payer`): a Picker over the people, `You` first, default me.
- `Split Between`: a toggle per person (`expense-person-<name>`), everyone on by default (shared: the list's members
  as M7's editor, `ViewsBillEditorView.swift` "Who Was There?"; personal: `You`), guests with M7's `Add Guest`
  (`expense-add-guest`) alert and suggestions.
- `Split` (`expense-split`): segmented `Equally` / `By Shares`. By Shares adds a Stepper per included person
  (`expense-shares-<name>`, 1–99, label `Shares`, value `1 share` / `%d shares`).
- Each included person's row shows their amount, computed live by `BillMath.split` of `draft()` with the sheet's bill
  id, which is the id the saved bill gets (so the preview is the pennies that will be stored). A new expense's place
  ids are `ExpenseForm.placeID`: the first 16 bytes of SHA-256 of `expense-place|<bill id lowercase>|<me | m:<user> |
  g:<name>>`, as a UUIDv4 (the same vectors on both platforms). An edit previews with the places it keeps; a person
  an edit adds gets a random place, so a tied penny with them can still differ (14 November milestone review,
  finding 5, accepted residual).
- Footer: `Everyone in the split owes you their share.` / `Everyone in the split owes %@ their share.`; with nobody
  included: `Choose who it's split between.`

### 9.6 Strings and identifiers (iOS first; Android copies them verbatim)

Android modules: **b** `feature/bills`, **ld** `feature/listdetail`, **t** `feature/trip`, **s** `feature/settings`,
**d** Kotlin texts in `core/data` (`BillStoreError`, pinned by `IosBillSourcesTest` as M7's).

| iOS text | Android name (module) |
|---|---|
| `Balances` | `balances_title` (b), `menu_balances` (ld), `trip_balances` (t), `bills_balances` (b) |
| `Add Expense`, `Edit Expense` | `expense_new` (b), `menu_add_expense` (ld), `trip_add_expense` (t), `bills_add_expense` (b), `expense_edit` (b) |
| `More` (bills toolbar menu) | `bills_more` (b) |
| `You're owed %@`, `You owe %@`, `You're all settled up` | `balances_you_are_owed`, `balances_you_owe_total`, `balances_settled_you` (b) |
| `In total you're owed ≈ %@`, `In total you owe ≈ %@`, `In total you're even` | `balances_total_owed`, `balances_total_owe`, `balances_total_even` (b) |
| `Settle Up` | `balances_settle_up`, `settle_title` (b) |
| `You owe %1$@ %2$@`, `%1$@ owes you %2$@`, `%1$@ owes %2$@ %3$@` | `balances_row_you_owe`, `balances_row_owes_you`, `balances_row_owes` (b) |
| `≈ %@`, `Left the list`, `Everyone's settled up.` | `balances_converted`, `balances_left`, `balances_everyone_settled` (b) |
| `Former Members`, `Former members owe you %@`, `You owe former members %@`, `Former members owe %1$@ %2$@`, `%1$@ owes former members %2$@`, `Their accounts were deleted, so this can't be settled in ClearList.` | `balances_former_title`, `balances_former_owe_you`, `balances_you_owe_former`, `balances_former_owe`, `balances_owes_former`, `balances_former_footer` (b) |
| `%@ still unclaimed isn't counted.`, `One bill has no payer, so it isn't counted.`, `%d bills have no payer, so they aren't counted.`, `Show Bills` | `balances_unclaimed`, `balances_no_payer_one`, `balances_no_payer_many`, `balances_show_bills` (b) |
| `Payments`, `You paid %1$@ %2$@`, `%1$@ paid you %2$@`, `%1$@ paid %2$@ %3$@`, `Settled together as %@` | `balances_history_title`, `balances_paid_you_paid`, `balances_paid_paid_you`, `balances_paid_paid`, `balances_paid_together` (b) |
| `about %@` (the spoken converted amount) | `balances_converted_spoken` (b) |
| `Remove Payment`, `Remove this payment?`, `Remove these payments?`, `Balances go back to what they were before.`, `Remove`, `Payment removed.`, `Undo` | `balances_remove_payment`, `balances_remove_title`, `balances_remove_title_many`, `balances_remove_message`, `balances_remove`, `balances_removed`, `balances_undo` (b) |
| `Calculated from the receipts; check before paying.` | `balances_compliance` (b) |
| `Rates from the European Central Bank, %@`, `No exchange rate for %@.`, `Showing what this phone last saw.` | `balances_rates`, `balances_no_rate`, `balances_offline` (b) |
| `No Balances Yet`, `Add a bill or an expense to see who owes whom.`, `Couldn't Record This Payment` | `balances_empty_title`, `balances_empty_message`, `balances_error_title` (b) |
| `Double-tap to settle up.` | `balances_row_hint` = `settle up` (what follows TalkBack's "Double-tap to", as M7's `bill_line_hint`) |
| `You owe %@`, `%@ owes you`, `%1$@ owes %2$@` (sheet header) | `settle_you_owe`, `settle_owes_you`, `settle_owes` (b) |
| `Amount`, `Enter an amount up to %@.`, `Settle Everything in %@`, `%1$@ ≈ %2$@`, `Total %@` | `settle_amount`, `settle_amount_limit`, `settle_convert`, `settle_part`, `settle_total` (b) |
| `Pay With`, `Monzo`, `PayPal`, `Revolut`, `Pay with %1$@, opens %2$@`, `Copy Amount`, `Copied %@`, `%@ hasn't added a payment link.`, `Mark as Paid` | `settle_pay_with`, `settle_monzo`, `settle_paypal`, `settle_revolut`, `settle_pay_label`, `settle_copy_amount`, `settle_copied`, `settle_no_links`, `settle_mark_paid` (b) |
| `ClearList doesn't handle payments. Links open the provider's own app or website.` | `settle_disclaimer` (b) |
| `Open %@?`, `You're paying %1$@ %2$@ with %3$@. ClearList doesn't see or handle the payment.`, `You're paying %1$@ %2$@ with Revolut. Enter the amount there: Revolut links don't include it. ClearList doesn't see or handle the payment.`, `Open %@` | `settle_open_title`, `settle_open_message`, `settle_open_message_revolut`, `settle_open` (b) |
| `Did you pay %1$@ %2$@?`, `Not Yet` | `settle_did_you_pay`, `settle_not_yet` (b) |
| `What was it for?`, `Split Between`, `By Shares`, `Shares`, `1 share`, `%d shares`, `Everyone in the split owes you their share.`, `Everyone in the split owes %@ their share.`, `Choose who it's split between.` | `expense_name`, `expense_split_between`, `expense_split_shares`, `expense_shares`, `expense_shares_one`, `expense_shares_count`, `expense_footer_you`, `expense_footer`, `expense_need_people` (b). `Amount`, `Currency`, `Date`, `Paid By`, `Split`, `Equally`, `Add Guest` reuse M7's `settle_amount`, `bill_currency`, `bill_date`, `bill_paid_by`, `bill_split`, `bill_split_equal`, `bill_add_guest` |
| `Recurring Bills`, `Add Recurring Bill`, `New Recurring Bill`, `Edit Recurring Bill` | `recurring_title`, `recurring_add`, `recurring_new`, `recurring_edit` (b) |
| `%1$@ · %2$@ · Next %3$@`, `%1$@ · %2$@ · Paused` | `recurring_row`, `recurring_row_paused` (b) |
| `No Recurring Bills`, `Add rent or a bill you share the same way every time.` | `recurring_empty_title`, `recurring_empty_message` (b) |
| `Name`, `Rent` (placeholder), `Repeats`, `First Bill`, `Pause`, `Delete Recurring Bill` | `recurring_name`, `recurring_name_placeholder`, `recurring_repeats`, `recurring_first`, `recurring_pause`, `recurring_delete_button` (b); `Weekly`, `Every 2 Weeks`, `Monthly` are `RecurringInterval.displayName` (`ModelsEnums.swift:193-200`; Android `RecurringInterval.displayName`) |
| `Each bill is added on its date, the next time someone on the list opens it.` | `recurring_footer` (b) |
| `Delete This Recurring Bill?`, `Bills it already added stay.`, `Delete` | `recurring_delete_title`, `recurring_delete_message`, `recurring_delete` (b) |
| `Payments` (Settings), `username` (placeholder) | `settings_payments`, `settings_payments_username` (s); `Monzo`/`PayPal`/`Revolut` as `settings_payments_monzo` … (s) |
| `Use 2 to 40 letters, numbers or hyphens.`, `Use up to 20 letters or numbers.`, `Use 3 to 32 letters or numbers.` | `settings_payments_monzo_rule`, `settings_payments_paypal_rule`, `settings_payments_revolut_rule` (s) |
| `Add your own payment links so people on your shared lists can pay you back. Only people you share a list with can see them. ClearList never handles the money.` | `settings_payments_footer` (s) |
| `Couldn't save your payment link. Try again.`, `Payment links aren't available yet.` | `settings_payments_save_failed`, `settings_payments_unavailable` (s) |
| `Someone already recorded this payment.`, `You can't change this payment.`, `This payment couldn't be recorded.`, `This amount is too large to record.`, `You can't change this recurring bill.`, `A list can have at most 20 recurring bills.` | `BillStoreError.AlreadyRecorded`, `PaymentForbidden`, `PaymentRefused`, `PaymentTooLarge`, `RecurrenceForbidden`, `TooManyRecurrences` (d) |
| **Both sides agree (§3.5, 13 November):** | |
| `Waiting to Be Confirmed` | `balances_pending_title` (b) |
| `%1$@ says they paid you %2$@`, `%1$@ says %2$@ paid you %3$@`, `%1$@ says you're settled up: %2$@ in total` | `balances_pending_paid_you`, `balances_pending_paid_you_by`, `balances_pending_settled_you` (b) |
| `%1$@ sent, waiting for %2$@ to confirm`, `%1$@ paid %2$@ %3$@, waiting for %2$@ to confirm`, `Settled up as %1$@, waiting for %2$@ to confirm`, `%1$@ paid %2$@ %3$@, waiting to be confirmed` | `balances_pending_sent`, `balances_pending_sent_for`, `balances_pending_settled_sent`, `balances_pending_others` (b) |
| `%1$@ hasn't received your %2$@ yet`, `%1$@ hasn't agreed to your settle-up of %2$@ yet`, `Dismiss` | `balances_declined`, `balances_declined_settled`, `balances_declined_dismiss` (b) |
| `%@ waiting to be confirmed` (a Settle Up row's second line) | `balances_row_pending` (b) |
| `Confirm`, `I haven't received it`, `Not Yet` (the converted decline), `Cancel Payment`, `Keep` | `balances_confirm`, `balances_decline`, `settle_not_yet` (M8's, reused), `balances_cancel_payment`, `balances_keep` (b) |
| `Tell %@ you haven't received it?`, `Tell %@ you're not settled up?`, `It won't count, and they can send it again.`, `I Haven't Received It`, `Not Settled` | `balances_decline_title`, `balances_decline_title_settled`, `balances_decline_message`, `balances_decline_button`, `balances_decline_button_settled` (b) |
| `Cancel this payment?`, `%@ won't be asked to confirm it.`, `Payment cancelled.`, `Payment confirmed.` | `balances_cancel_title`, `balances_cancel_message`, `balances_cancelled`, `balances_confirmed` (b); the toast's `Undo` is `balances_undo` |
| `Mark as Sent`, `%@ will be asked to confirm it.`, `Payments on shared lists aren't available yet.` | `settle_mark_sent`, `settle_confirm_note`, `settle_unavailable` (b) |
| The recipient's prompt (§9.10; its titles are the row texts above): `Confirm it once the money has arrived.`, `Confirm it if that's right.`, `Later` | `prompt_message`, `prompt_message_settled`, `prompt_later` (b) |
| `This payment is already waiting to be confirmed.`, `This payment was cancelled.`, `This payment was already confirmed.` | `BillStoreError.AlreadyPending`, `PaymentGone`, `PaymentConfirmed` (d) |

**Identifiers** (Android testTags identical):
- entry points: `list-add-expense`, `list-balances`, `trip-add-expense`, `trip-balances`, `bills-more`,
  `bills-add-expense`, `bills-balances`, `bills-recurring`, `bill-edit-expense`;
- balances: `balances-summary`, `balances-total`, `balances-transfer-<from>-<to>-<CODE>`,
  `balances-settle-<from>-<to>-<CODE>`, `balances-settled`, `balances-former`, `balances-notes`, `balances-show-bills`,
  `balances-history`, `balances-payment-<index>`, `balances-compliance`, `balances-rates`, `balances-offline`,
  `balances-empty`, `balances-empty-add`, `balances-add-expense`, `balances-done`;
- both sides agree: `balances-pending`, `balances-pending-<index>`, `balances-pending-confirm-<index>`,
  `balances-pending-decline-<index>`, `balances-pending-cancel-<index>`, `balances-declined-dismiss-<index>`,
  `settle-confirm-note`, `settle-unavailable`, `prompt-confirm`, `prompt-decline`, `prompt-later`;
- settle up: `settle-title`, `settle-amount`, `settle-convert`, `settle-part-<CODE>`, `settle-total`,
  `settle-pay-monzo`, `settle-pay-paypal`, `settle-pay-revolut`, `settle-copy-amount`, `settle-no-links`,
  `settle-mark-paid`, `settle-disclaimer`;
- expense: `expense-name`, `expense-amount`, `expense-currency`, `expense-date`, `expense-payer`,
  `expense-person-<name>`, `expense-add-guest`, `expense-split`, `expense-shares-<name>`, `expense-save`;
- recurring: `recurring-add`, `recurring-row-<name>`, `recurring-name`, `recurring-amount`, `recurring-currency`,
  `recurring-repeats`, `recurring-first`, `recurring-payer`, `recurring-person-<name>`, `recurring-shares-<name>`,
  `recurring-paused`, `recurring-delete`, `recurring-save`;
- settings: `payments-monzo`, `payments-paypal`, `payments-revolut`, `payments-error-<provider>`.

### 9.7 Recurring Bills screen

`RecurringBillsView(list:)`: title `Recurring Bills`; rows (`recurring-row-<name>`) `name` over
`%1$@ · %2$@ · Next %3$@` (amount, `RecurringInterval.displayName`, `BillText.dateText(nextDue)`), or
`%1$@ · %2$@ · Paused`; toolbar `Add Recurring Bill` (`recurring-add`, owners and editors); empty state `No Recurring
Bills` / `Add rent or a bill you share the same way every time.`. Tapping a row opens `RecurringBillEditor` (managers
edit; others see it read-only). Editor: `Name` (placeholder `Rent`), `Amount`, `Currency`, `Repeats` (menu picker),
`First Bill` (DatePicker, today − 62 days … today + 366 days), `Paid By`, `Split Between` with `Shares` steppers (as
§9.5, guests allowed), `Pause` (edit only), `Delete Recurring Bill` (destructive, managers; the alert of §9.6),
footer `Each bill is added on its date, the next time someone on the list opens it.`, `Save` (`recurring-save`).

Validation (T8 review, 35dccef3): the first date's window (today − 62 … today + 366) is checked only when the schedule
changes, that is when `repeats` or the anchor date differs from the template's (`RecurrenceDraft.validate(today,
editing:)` on Android; iOS `keepsSchedule(of:)`). An edit that keeps the schedule skips it, so an older template's
amount, people or pause can still be changed; a schedule change replaces the template and is checked as a new one. The
server checks the window only at insert or when `anchor_date` moves (`20261107170000_balances.sql:609-611`).

Loaded weights: the editor clamps a template's weights to 99 on load, while the server and the data layer allow 1000.
Saving a template another writer made above 99 rewrites its shares. Accepted (14 November milestone review, finding 13):
both apps write at most 99, and only another writer could exceed it.

### 9.8 Settings ▸ Payments

`Section("Payments")`, signed in only: one row per provider, a `Text` label (`Monzo`), then an `HStack` with the
prefix `monzo.me/` (not localised) and a `TextField("username", …)` (`payments-monzo`, `.textInputAutocapitalization(.never)`,
`.autocorrectionDisabled()`, `.keyboardType(.asciiCapable)` under `#if canImport(UIKit)`), the rule text under it in
orange when `.invalid` (`payments-error-monzo`). Saved on submit and focus loss. Emptying the field and leaving it (or
submitting) sends `null`, which clears the handle; there is no clear button on either platform (14 November milestone
review, finding 12: accepted, parity holds). Footer
`Add your own payment links so people on your shared lists can pay you back. Only people you share a list with can
see them. ClearList never handles the money.`

### 9.9 Accessibility

- A Settle Up row is one element (`.accessibilityElement(children: .combine)`): label the row's text ("You owe Sam
  €10.00"), then `, ` and `about %@` with the converted amount when one shows (so VoiceOver never reads "≈"), then
  `, Left the list` when it applies; hint `Double-tap to settle up.`; a named action `Settle Up`. A row I can't
  record has no hint or action.
- History rows: label `You paid Sam £23.40, 12 Nov 2026`; named action `Remove Payment` when allowed.
- Waiting to Be Confirmed rows are one element each: the row's text, `, ` and its date; named actions `Confirm` and
  `I haven't received it` (or `Not Yet`), `Cancel Payment` or `Dismiss`, as the row shows them; the visible buttons stay
  separate elements too. A pending payment never reads as paid: the words say "waiting".
- The summary rows are headers (`.accessibilityAddTraits(.isHeader)`).
- Pay buttons' labels `Pay with Monzo, opens monzo.me`; the Settle Everything switch's value reads its state, then the
  total: `On, Total £27.99` / `Off, Total £27.99` (`BalanceText.convertValue`; the first iOS build replaced the switch's
  own on/off word with the total, and both platforms now keep it: 14 November milestone review, finding 4).
- Amount fields have labels (`Amount`); validation text is attached as the field's hint.
- Dynamic Type: `.font(.app(...))` everywhere, rows wrap; UI tests run the Balances screen at the largest
  accessibility size once. Colour is never the only cue (owe and owed rows say so in words).

### 9.10 The recipient's prompt, and opening a payment's alert

When the device user is the one who confirms a live pending payment (§3.5.1), the app asks once per payment per
session: on opening the scope's Balances screen or the list, after the pull, and when a `settlement` alert is tapped
(APNs `userInfo["settlementID"]`, FCM `data.settlementID`, stored lowercase under `clearlist.openSettlementID` before
`clearlist.openListID`; the list opens, then its Balances screen, then the prompt for that payment). An alert:
- title: the row's text (`Alex says they paid you £23.40` / `Olive says Vera paid you £23.40` / `Alex says you're
  settled up: £27.99 in total`);
- message: `Confirm it once the money has arrived.` (converted: `Confirm it if that's right.`);
- buttons: `Confirm` (`prompt-confirm`; the `answer` op), `I haven't received it` (`prompt-decline`; converted `Not
  Yet`; opens the decline alert of §9.3), `Later` (`prompt-later`; it stays under Waiting to Be Confirmed).

The same prompt opens when the user records a payment that's already waiting for them ("This payment is waiting for
you to confirm it", the `hint` row, §8.4), instead of an error. A `confirmed` or `declined` alert opens the list's
Balances screen with that payment's row (`balances-payment-<i>` or `balances-pending-<i>`) scrolled to.

---

## 10. Android port

| iOS | Android |
|---|---|
| `UtilitiesBalances/BalanceText/Fx/PaymentLinks/Recurrence.swift` | `core/features-logic` `Balances.kt`, `BalanceText.kt`, `Fx.kt`, `PaymentLinks.kt`, `Recurrence.kt` (explicit API, no regex, `MessageDigest` SHA-256, `java.text.Normalizer`, `BigInteger`); `Bills.kt` and `BillMath.kt` edits |
| `ServerBounds` | `core/common/…/ServerBounds.kt` |
| `BillSettlement` fields | `core/database` `BillSettlementEntity` (`BillEntities.kt:131-146`) gains `groupId: UUID?`, `paidAmountMinor: Long?`, `paidCurrency: String?`, `fxDate: String?`; `snapshot()` (`:220-240`); `ClearlistDatabase.VERSION = 7` (`ClearlistDatabase.kt:133`); `MIGRATION_6_7` (four `ALTER TABLE bill_settlements ADD COLUMN`, copied from the exported `7.json`; add it to `all`, `ClearlistMigrations.kt:143`); commit `schemas/…/7.json` |
| `BillStore` additions | `core/data` `BillStore.kt` (`:201-217`), `RoomBillStore` |
| `SharedBills` additions | `core/data` `SharedBills.kt` (settlements `:537-560`, `:1230-1295`; refuse `:1703`; probe `:1766`; pull `:1828-1860`); `BillOp` gains the kind `answer` (§8.4), the settlement `notify`, the group's one-POST `insertMany` and the group-filtered PATCH |
| REST/RPC | `core/network` `BillRows.kt` (`BillSettlementInsertRow` gains the four fields, encoded only when set — a group's rows encode all four party columns, `null` where unset, §8.4; `BillSettlementRow` decodes the §3.5 columns, `status` missing → confirmed, unknown → pending; `BillRecurrenceRow`), `SupabaseRest` (`patchOwnProfile`, `ownPaymentHandles`, `paymentLinks(listId)`, `addRecurringBill(id, index)`, `confirmSettlement(id)`, `declineSettlement(id)`, the recurrence probe and pull, the declined-rows pull), `SupabaseRpc.fx()`, `SupabaseRpc.notifySettlement(listId, settlementId)` |
| Personal settlements | Room's `bill_settlements` gets no status: personal settlements are always confirmed (§1.4) |
| Push | `SharedListPush.of` reads `data.settlementID`; a tap opens `clearlist://list?id=<LIST>&settlement=<id lowercase>`, stored as `AppSetting.OPEN_SETTLEMENT_ID` (`clearlist.openSettlementID`) before `OPEN_LIST_ID` (§9.10) |
| Bindings | `CoopChannel.billBindings` (`RealtimeClient.kt:501`) gains the recurrence binding when `balancesAvailable` |
| `FxRates`, `PaymentLinksService` | `core/data` `FxRates.kt`, `PaymentLinks.kt` (repository; memory cache; `forget` on account transitions in `SharedListAccountTransitions`) |
| Screens | `feature/bills`: `BalancesScreen.kt` + `BalancesViewModel.kt`, `SettleUpSheet.kt`, `QuickExpenseSheet.kt` + `QuickExpenseViewModel.kt`, `RecurringBillsScreen.kt` + `RecurringBillEditor.kt`; `BillsScope` (`BillsListViewModel.kt:25-32`) gains the trip scope if the seams work hasn't added it; `feature/settings` `PaymentLinksSection.kt` added to `settingsSections` after `alertsSection` (`SettingsSections.kt:63-118`, `:257`) |
| Menus | `ListDetailScreen.kt` `MoreMenu` bill entries (`:1110-1122`) gain `menu_add_expense` / `menu_balances` with their tags; `TripScreen.kt` menu (`:387-411`) gains `trip_add_expense` / `trip_balances` |
| Opening links | `Intent(Intent.ACTION_VIEW, uri)` with `FLAG_ACTIVITY_NEW_TASK`; the return prompt on `Lifecycle.Event.ON_RESUME` within 30 minutes |
| Copy amount | `ClipboardManager.setPrimaryClip` |

Rules: comments cite the iOS `file:line` they port; `strings.xml` comments cite the Swift lines (StringResourcesTest);
the Settle Up row's semantics: `mergeDescendants`, `contentDescription` = the iOS label, `onClick(label = "settle
up")`, `customActions` = Settle Up; history rows' custom action Remove Payment. **Screenshots** (Roborazzi, new and
deliberate): Balances (with transfers, former members and notes), Balances with Waiting to Be Confirmed (one to answer,
one waiting, one declined), Balances empty, Settle Up (per currency and converted, with pay buttons; Mark as Sent),
Add Expense (equally and by shares), Recurring Bills list and editor, Settings ▸
Payments (valid and invalid), Balances at font scale 2.0, Balances in RTL. The new RTL screenshot must pass (the 5
known baseline failures are the existing ones only).

**Android as built (14 November milestone review, `a0933dc3`; T9/T10 notes):**
- Personal payments are read from Room (`BillDao` / `PersonalBillStore.observeSettlements`), a flow every screen
  shares. An earlier `ChangeSignalingStore` signalled only the view model that wrapped it, so Balances missed a payment
  recorded on Settle Up in the app (the UI test passed only because it shared one fake). A personal list's and a trip's
  "Balances" in More read `hasSettlements` from the same flow, so the entry appears after the last payment goes and
  disappears when the last one is deleted (`personalSettlementCount`).
- Settle Up records once per sheet (`recordOnce`, the record held at a gate in the test); Add Expense saves once per sheet
  (the view model's `saving` flag). A double tap is one payment, as iOS's is (iOS records synchronously, then dismisses).
- Add Expense's preview uses the sheet's bill id and `ExpenseForm.placeID` (§9.5), as iOS does.
- Icons added to `android/tools/generate_icons.py`: `arrow.left.arrow.right` (Balances, `swap_horiz`) and `repeat`
  (Recurring Bills). Roborazzi's `IconSheetScreenshotTest` (`all-symbols.png`) fails until the image is re-recorded; it
  was left for the owner (STATUS log).
- Logic-built sentences (`BalanceText`, `BalancePending`, `PaymentRows`) stay English literals in `core/features-logic`,
  pinned against the Swift by `BalanceTextSourcesTest` (app) and `BalanceSourcesTest` (`feature/bills`);
  `docs/LOCALISATION.md` §7 lists them.

---

## 11. Tests

### 11.1 Backend (`supabase/tests`; PGlite, stubbed fetch)

**`balances-schema.test.mjs`** (a catalog diff across `20261107170000` alone, as `bills-schema.test.mjs` does for
M7): exactly the objects of §3.1, the policies' exact expressions, the trigger order (`bills_guard` before
`bills_limits`, `bill_lines_guard` before `bill_lines_limits`), every new function `SECURITY DEFINER` (except
`clearlist_recurrence_date` and the three settlement-party helpers) with `search_path = ''` and its EXECUTE grants,
the widened `bills_source_check`, the settlement status columns and CHECKs, and the publication gaining
`bill_recurrences`.

**`settlements-rules.test.mjs`** (every cell of §3.4's settlement matrices, each test in a rolled-back transaction but
one that commits; as built, 16, 24 after the 13 November review, and 26 after the 14 November milestone review, which
added the viewer's matrix and the group check against partial writes):
1. `parties, the owner and a bill's managers record; strangers learn nothing`
2. `a bill's settlement is in the bill's currency and on its own list; a trip's settlement sits on the root`
3. `a guest party must be on a bill of the list or the trip; names match after NFC and case`
4. `someone who left can still be settled with while they hold a place on one of its bills`
5. `who confirms it: a payer's record waits for a recipient who can confirm it; the recipient's own, or one to someone
   without an account here, counts at once` (owner and manager records, guests, someone who left, an account being
   deleted, a stop, forged status columns, chunk and converted groups, the service role, a row from before the file)
6. `only the one who confirms it answers, for the whole payment at once; a second answer says what happened` (the RPC
   matrix, `already` / `gone` / `confirmed`, groups by any row's id, a converted settle-up answered by the other
   person, a recipient who left)
7. `cancel, undo and restore: the recorder cancels a pending payment; the recipient or whoever confirmed it undoes and
   restores a confirmed one, the owner only undoes it; a declined one stays declined` (and the status columns pinned,
   the marker scoped)
8. `after it's recorded only deleted_at changes; settled_at is stamped when missing or far ahead`
9. `one live pending record of a payment: another is refused, and the one who confirms it is told to confirm it
   instead` (any age, spellings, the tree, cancel and decline, a restore checked, groups, a converted row)
10. `the five-minute check is a backstop: a payment just recorded or confirmed isn't recorded again` (aged rows; the
    window from `confirmed_at`; the lock before both checks, by body)
11. `a retried insert of the same id passes the duplicate checks and is ignored`
12. `a group is one payment between two people, recorded at once by one of them`
13. `two phones at once: the guard takes the pair's lock before it looks, the answer locks the payment's rows before it
    reads them, and either order ends with one record` (bodies, both orders, two answers, cancel against confirm)
14. `an account deletion withdraws the pending payments that name them and forgets who confirmed`
15. `converted fields come all together and only with a group`
16. `a bill's hard delete and an account deletion still reach settlements` (N3 unchanged)
17. (13 November review) `a group is answered whole or not at all: with part of it cancelled, undone or declined,
    either answer is gone and changes nothing (review B1)`
18. `a group is cancelled, undone and restored whole: at commit, a write leaving part of a group deleted is refused and
    nothing of it is kept (review B1)` (real commits)
19. `a retried id is stamped before its shortcut: a row raced away by another commit is stored as the guard decides,
    never as sent (review S1)` (a test-only trigger stands in for the other commit)
20. `the list's owner who owes money can't make their own payment count without its recipient (review S2, probe
    C1-C5)`
21. `a payment brought back is checked as a new one: both its people must still be parties (review N1, probe D)`
22. `a deleted stop's settlements and places don't count: a payment waiting there no longer blocks the trip (review N2,
    probe E)`
23. `someone who left answers from a place on a live list, for a payment on a live list: not a deleted stop's, nor a
    deleted trip's (review N2, S2)`
24. `a group holds at most 20 rows (review N5)`

**`settlement-notify.test.mjs`** (the prepare RPC): `a pending payment is announced once, by its recorder, to the one
who confirms it`; `the answer is announced once, by whoever answered it, to the payer (a converted settle-up's to its
recorder)`; `the caller is authorised before the rows are locked: only the recorder's or the answerer's call locks
them` (xmax, as M7's bill test); `muted lists are kept, people who left or whose accounts go hear nothing; one alert a
minute from one person to another`; `a stop's payment: who hears it and the mutes are the trip's, and the alert names
the stop`.

**`settlement-notify-handler.test.mjs`** (list-notify through the real handler, stubbed store, APNs and FCM): `money
is written with the currency's ISO exponent, in British English`; `wording: a payment sent, confirmed or declined;
someone else's record names the payer; a converted settle-up doesn't say who paid`; `settlementId is required, ids are
lowercased, and APNs and FCM payloads carry settlementID`; `forbidden, wait and nothing are the usual answers; a send
without its payment is a 500`; `the store adapter insists on the payment it asked about`; `other kinds' payloads are
unchanged`.

**`bills-cap.test.mjs`**: `lines plus service, tip and tax can't pass 1,000,000,000` (line insert, line total
raise, restoring a line, raising each extra, an insert with extras past it); `deleted lines don't count`; `the cap
runs after the guards: a stranger still gets 42501`; M7's tests unchanged.

**`recurrences-rls.test.mjs`**: the template matrix; `shares are normalised and must add up to one unit`
(Σ ≠ 720720, a member off the list, a duplicate member or guest name, 51 shares, weights 0 and 1001, junk shapes);
`server-owned columns can't be forged` (`created_by`, `next_index`, `next_due`, `last_bill_id`; bills'
`recurrence_id`, `recurrence_index`, `source = 'recurring'` on insert and update); `anchor dates beyond a year are
refused`; `20 templates per list`; `a payer released by account deletion pauses the template`.

**`recurrences-make.test.mjs`**: `a due template makes one closed bill with its line, people, claims and payer`
(every row's values); `asking again for the same index answers exists with that bill; a later index is stale`;
`not due until the day before its date in UTC`; `paused, deleted, viewers and strangers make nothing`
(`forbidden` the same for a missing id); `members who left are skipped and the payer outside the shares gets a
place`; `monthly dates clamp to the month's end from the anchor` (Appendix A dates through
`clearlist_recurrence_date`); `resuming skips the dates that passed`; `the unique index refuses a second bill for an
occurrence` (insert one as the service role); the RPC's body locks the template `FOR UPDATE` before it reads
`next_index`.

**`payment-links.test.mjs`**: `users set and clear their own handles; the formats are checked` (the
`normalise` vectors' valid and invalid handles through the CHECKs); `nobody can set another user's handles` (a
PATCH on another's id changes 0 rows); `co-members read handles through the RPC only` (owner and shares of the
root; a stop's id resolves to the trip; REST SELECT of another's profile returns nothing); `strangers, missing lists,
left members and anon are refused alike` (`42501`, one message); `pending deletions are neither returned nor
served`; `account deletion clears the handles` (`clearlist_release_bills`) and the profile goes with the Auth delete.

**`fx-handler.test.mjs`** (stubbed `fetch` and store): `the first request fetches and caches; the slot's later
requests don't fetch`; `a new slot at 16:00 UTC fetches again`; `upstream failure serves the last rates as stale and
pauses for 15 minutes`; `upstream 429 pauses for its Retry-After within 60 to 900 seconds`; `no rates and no upstream
answers 503 with retryAfter`; `replies that aren't ECB-shaped are refused` (base, date, too few rates, bad values);
`rates become decimal strings of at most six places and EUR is 1`; `expiresIn counts to the next slot`; `the account
limit answers 429 and an inactive account 403`; `401 without a JWT, 405 for GET, 400 and 413 bodies`; `cache rows
carry no user id`; `the upstream URL is exactly https://api.frankfurter.dev/v1/latest and redirects are refused`.

**`fx-quota.test.mjs`**: `ten a minute, sixty an hour, three hundred a day, with retry_after`; `inactive accounts are
refused`; `only the service role may reserve`.

**Updated:** `account-deletion*.test.mjs` (the release step's new effects), `full-schema.test.mjs` (the new table and
RPCs beside every surface; the deletion lifecycle), `bootstrap.test.mjs:37` (publication count **10**, the comment
naming `bill_recurrences`), `edge-entrypoints.test.mjs` (the `fx` entry), the ROLLOUT-order test.

**Mutation targets** (each must make a test fail, then the file restored with `cmp`): the settlement UPDATE policy
still allowing `from_user_id`; the currency check removed; the guest-on-a-bill check removed; the left-member place
check removed (and widened to anyone); the duplicate window removed, set to 1 minute, without the lock, or without
`s.id <> NEW.id`; `settled_at` not fixed; the paid fields not fixed; the cap ignoring an extra, counting deleted
lines, or off by one; `bills_limits` named so it fires before `bills_guard`; clients able to set `recurrence_id` or
`source = 'recurring'`; the RPC without `FOR UPDATE`, letting viewers in, with the due tolerance at + 2, not advancing
`next_index`, not closing the bill, not setting the payer, or keeping members who left; the guard re-checking
unchanged shares; the payment RPC returning another list's members, inactive accounts, or not resolving a stop to its
root; a handle CHECK loosened; the release leaving a handle; fx's slot offset wrong, stale rates not served, the pause
not stored, the reservation skipped on a cache hit. **Both sides agree (§3.5):** a payer's record confirmed at once, or
a recipient's left pending; someone who left (or an inactive account) treated as able to confirm; status columns
forgeable at insert or by PATCH; the marker unscoped; the UPDATE policy letting the recipient tombstone a pending one,
the payer undo a confirmed one, or anyone touch a declined one; the answer letting the payer (or anyone) answer, not
covering the whole group, without its row lock, or deciding before re-reading; decline not marking `declined_at`; the
pending-duplicate check removed, windowed, or ignoring groups; "confirm it instead" for someone who isn't the one to
confirm it; the five-minute window from `created_at`; the lock per currency instead of per pair, or after the checks;
a restored pending one unchecked; groups across requests, recorders, pairs or paid fields; a converted group by a
non-party; the prepare RPC announcing to the wrong side, twice, without the per-pair minute, before authorising, to
someone who left or muted; the release leaving pending rows or `confirmed_by`; the handler's money digits from CLDR,
the wrong body per step, or a payload without `settlementID`.

### 11.2 iOS (Swift Testing, `@MainActor @Suite`)

`ClearlistTests/BalanceMathTests.swift`: `sharedVectorsBalanceExactly`, `guestKeysMatchSHA256OfTheNormalisedName`,
`payAtTableBillsOweNothing`, `unclaimedAndPayerlessBillsAreReportedNotCounted`, `settlementsNetAgainstDebts`,
`formerMembersStayOutOfTheTransfers`, `creditsMakeThePayerOwe`, `simplifyVectorsMatch`,
`simplifyIsMinimalOnSmallSets`, `simplifyPreservesEveryNet`, `nobodyBothPaysAndReceives`,
`atMostOneFewerTransferThanParties`, `aboveFifteenPartiesTheGreedyMatchRuns`, `inputOrderNeverChangesTransfers`,
`ledgersSumToZeroPerCurrency`, `largePaymentsChunkIntoRows`, `convertedPlansSettleEveryCurrency`,
`rowsOrderMeFirstThenByCurrencyAndAmount`, `billsPastTheGrossCapAreTooLarge`.

`ClearlistTests/FxTests.swift`: `sharedVectorsConvertExactly`, `ratesParseToMicros`, `halfwayRoundsAwayFromZero`,
`missingRatesLeaveAmountsUnconverted`, `convertedFiguresAddUpToTheTotalShown`, `fxRepliesDecode` (200, stale, 429,
503), `ratesCacheRoundTripsAndExpires`, `refreshWaitsOutRetryAfter`.

`ClearlistTests/PaymentLinkTests.swift`: `handlesNormaliseAndValidatePerProvider`, `urlsCarryTheAmountWhereSupported`,
`onlyAllowedHostsAreEverBuilt`, `monzoOnlyForPounds`, `amountTextIgnoresTheLocale`,
`coMembersLinksAreCachedPerListAndForgottenOnSignOut`, `ownLinksPatchOnlyTheSignedInRow`.

`ClearlistTests/RecurrenceTests.swift`: `occurrencesClampToMonthEnds`, `dueWhenTheLocalDateArrives`,
`partsFromWeightsAddUpToOneUnit`, `materializeAsksOnlyForDueTemplatesAsOwnersOrEditors`,
`materializeStopsAtTwelvePerPull`, `existsAndStaleRepliesPull`, `templatesSendOnlySetColumns`.

`ClearlistTests/QuickExpenseTests.swift`: `theTaxiSplitsAsTheVectorSays`, `sharesBecomeParts`,
`aSharedExpenseQueuesOneLineThenClosesTheBill` (op order, the final barrier, no notify),
`aPayerOutsideTheSplitOwesNothing`, `aPersonalExpenseIsSavedClosed`, `expensesAndRecurringBillsNeverAskToPick`.

`ClearlistTests/SharedBillsTests.swift` (added): `settlementsSendGroupFieldsTogether`,
`aDuplicateSettlementIsDroppedPulledAndExplained`, `undoTombstonesEveryRowOfAGroupAndRestoreBringsThemBack`,
`onlyTheRecorderRecipientOrOwnerMayRemove` (now: `aPendingPaymentIsCancelledOnlyByItsRecorder`,
`aConfirmedPaymentIsUndoneByItsRecipientConfirmerOrOwner`, `aDeclinedPaymentCantBeRestored`),
`recurrenceBindingsWaitForTheBalancesProbe`, `recurrenceRowsApplyByTheEchoRule`,
`aServerWithoutM8KeepsBalancesButHidesItsFeatures` (and shared Mark as Paid). Both sides agree (§3.5):
`settlementStatusDecodesMissingAsConfirmedAndUnknownAsPending`, `aPaymentToAMemberIsRecordedPendingAndAnnounced`
(the optimistic status, then the stored row's; one `notify` after the insert), `aGroupGoesInOnePostWithUniformKeys`,
`confirmAndDeclineAnswerTheWholeGroupAndAnnounceIt` (the `answer` op, `rows` by the echo rule, `notify` on
`confirmed` / `declined` only), `answerRepliesAreExplained` (`already`, `gone`, decline's `confirmed`, `forbidden`,
`PGRST202`), `waitingForYouToConfirmOpensThePromptForTheHintedRow`, `aSecondPendingRecordIsExplained`,
`cancelAndUndoPatchAGroupByItsGroupID`, `declinedPaymentsArePulledForThirtyDaysAndDismissedLocally`,
`theSettlementAlertOpensTheBalancesPrompt`.
`ClearlistTests/BillModelTests.swift` (added): `settlementGroupFieldsRoundTripThroughSwiftData`.
`ClearlistTests/BalanceMathTests.swift` (as built by the maths agent, bb364d63): the status vectors B11–B13
(`pendingPaymentsAreReportedNotCounted`), plans' status (`settleUpPlansCarryTheStatusTheServerWillStore`; a converted
plan pending whenever the other person is a member, §2.6).

UI tests (`ClearlistUITests/BalancesUITests.swift`, signed out, personal, deterministic):
- `testQuickExpenseShowsWhoOwesWhomAndSettles`: new personal list; More ▸ `list-add-expense`; "Taxi" 30.00; add
  guests "Sam" and "Alex"; `expense-save`; More ▸ `list-balances`; assert `balances-transfer-Sam-You-GBP` reads "Sam
  owes you £10.00" and the summary "You're owed £20.00"; tap `balances-settle-Sam-You-GBP`, `settle-mark-paid`;
  assert the Sam row is gone and `balances-payment-0` reads "Sam paid you £10.00"; `balances-compliance` exists.
  (£30.00 three ways is exact, so the test doesn't depend on random ids.)
- `testBalancesAtLargestTextSize`: the summary and the first row are hittable.
- The gate's UI tests go up by 2. (A personal scope never waits for anyone, so these still settle at once; the
  two-sided flow needs two accounts and is covered by the unit tests and ROLLOUT's smoke check.)

### 11.3 Android (names follow iOS, as sentences)

- `core/features-logic`: `BalanceMathTest`, `FxTest`, `PaymentLinksTest`, `RecurrenceTest`, `QuickExpenseTest`
  (every §11.2 pure test name), also run on ART through `:compat:device` (SHA-256, `Normalizer`, `BigInteger`,
  `LocalDate.plusMonths`, unsigned compare).
- `core/database`: `ClearlistMigrationsTest` `a version 6 database migrates to version 7 keeping its settlements`;
  `BillDaoTest` `settlement group fields round trip`.
- `core/data`: `SharedBillsTest` (the added iOS names), `FxRatesTest`, `PaymentLinksRepositoryTest`,
  `RecurringBillsTest`.
- `core/network`: `BillRowsTest` `settlement and recurrence rows encode as the contract says` (golden JSON from
  API_CONTRACT); `RealtimeClientTest` `recurrence bindings join only when balances are available`.
- `feature/bills`: `BalancesViewModelTest`, `SettleUpTest` (permissions, partial amounts, converted plans, chunks,
  link offering), `QuickExpenseViewModelTest`, `RecurringBillsViewModelTest`; **`BalanceSourcesTest`** pins every
  §9.6 string and identifier against `ViewsBalancesView.swift`, `ViewsSettleUpSheet.swift`,
  `ViewsQuickExpenseSheet.swift`, `ViewsRecurringBillsView.swift`, plus logic pins `"exactLimit = 15"`,
  `"partsPerUnit = 720_720"`, the three handle rules and the three domains.
- `feature/settings`: `PaymentLinksSourcesTest` against `ViewsPaymentLinksSection.swift`.
- `feature/listdetail`, `feature/trip`: the new menu strings and tags.
- `:app`: `BalanceVectorsSourcesTest`; `StringResourcesTest` passes.
- `core/data` `SharedBillsTest` and `core/network` `BillRowsTest` carry the §11.2 both-sides names; `feature/bills`
  `BalanceSourcesTest` pins the §9.6 both-sides strings and identifiers too.
- Screenshots as §10.

---

## 12. Docs, privacy, owner steps

### 12.1 Docs to update (haiku, from this design and the built code)

- **`android/docs/API_CONTRACT.md`:** §1 new "1.8 Payment handles" (§5.1–5.2: GET, PATCH, the RPC); §2.7
  `clearlist_profiles` gains the three columns and their CHECKs; §2.11 Bills: `source` values, `recurrence_id`,
  `recurrence_index`, the gross cap, the settlement columns, the replaced guard's rules and the UPDATE policy; new
  §2.12 `bill_recurrences` (W/R/S per column); §2.9 the new RPCs (`clearlist_add_recurring_bill`,
  `clearlist_payment_links` for clients; `clearlist_reserve_fx_call` service only; the internal helpers); §2.10 the
  new `ServerBounds`; new §3.17 Edge function `fx` (§4.3); §4.2/§4.7 the `bill_recurrences` binding and publication;
  §5.20 the settlement, recurrence and expense patterns (§6, §8.4) with their Prefer headers (§5.16); §7.11 `source`
  and `repeats` values; §10 invariants (balances are derived, never stored; settlements are insert-and-tombstone
  only; recurrence bills only through the RPC; payment handles never cached on disk; M8 features behind the probe).
  **13 November:** the §3.5 columns, RPCs, refusals, the `settlement` kind of list-notify, the group's one POST, the
  `answer` op and the declined-rows pull (done with the server change).
- **`android/docs/SYNC_SPEC.md`:** new §12.9 "Balances, settlements and recurring bills (M8)" (§8 here) and the new
  tests under §9.17; regenerate `docs/TEST_PORT_MAP.md` (`python3 tools/test_port_map.py`).
- **`supabase/ROLLOUT.md`:** `#   20261107170000_balances` in step A after `20261107160100`; counts; a paragraph
  ("adds a table, the gross cap, settlement rules, recurring bills, payment handles, the fx limit; older apps
  unaffected; deploy it, then `fx`, before either app ships M8"); smoke checks: two connections marking one payment
  paid (one `23505`); two connections asking for one recurring bill (one `exists`); `fx` returns rates and a second
  call within the slot makes no upstream call; `clearlist_payment_links` from a stranger is `42501`.
- **`supabase/BACKEND_REVIEW.md`:** "12 November: balances (local only, not deployed)": the threat model (handles as
  personal data; member probing through the payment RPC; forged recurrence and settlement attribution; double
  settlements; the GUC marker), the decisions of §3.3, the triggers' order, the new residual risks (the duplicate
  window can refuse an honest second identical payment within 5 minutes; templates trust their creator's shares;
  column grants still deferred (N8) for the new server-owned columns; several isolates may fetch fx at a slot's
  start), and the test and mutation counts.
- **`android/docs/IOS_FEATURE_INVENTORY.md`** §6 (identifiers), **`android/STATUS.md`** (a log line),
  **`docs/IOS_RECOMMENDED_CHANGES.md`** (anything the port finds).

### 12.2 Privacy-policy draft (`web/src/pages/Legal.tsx`, for the owner; haiku polishes)

**DRAFT, not yet approved by the owner.** Written from the built code and the notes of 13–14 November; the points
marked (to confirm) are not settled by the code.

> **Balances and payment links.** ClearList works out who owes whom from the bills and payments on a list; it doesn't
> store a balance. When you mark a payment as made on a shared list, who paid whom, how much and when are stored on
> our servers and visible to the list's members, and, unless the person who received the money recorded it, it counts only once they confirm it.
> On your own lists they stay on your device and in your iCloud. Recurring bills on a shared list (rent, for example)
> are made by our server on their dates for the list's members, and are stored like other shared bills. You can add
> your own Monzo, PayPal or Revolut username in Settings so people you share a list with can open your payment page;
> only they can see it, and you can remove it at any time. ClearList never sees, holds or moves money: a payment link
> opens the provider's own app or website, and whether you pay is between you and them. To show amounts in your
> currency, our server fetches the European Central Bank's daily reference rates through Frankfurter and keeps the
> latest ones for everyone, so the stored rates hold no information about you or your bills. Your requests to our
> server for rates are counted against your account to keep the service within its limits (to confirm: the retention
> of that count). If you delete your account, your payment usernames are deleted; payments others recorded with you
> stay without your name, so their balances still add up.

**`android/docs/PLAY_DATA_SAFETY.md`** (DRAFT): a row under Financial info → "Other financial info", collected,
optional, not shared with third parties, deletable: payment usernames (shared with co-members only, through the
payment-links RPC), settlements on shared lists (who paid whom, how much, when), and recurring bills' amounts and
schedules on shared lists. Personal payments stay on the phone. The rates request is not a data type (to confirm).
**App Store privacy label** (DRAFT): "Other Financial Info", linked to the user, app functionality, the same data as
above (`PrivacyInfo.xcprivacy`'s `NSPrivacyCollectedDataTypeOtherFinancialInfo`, an owner decision).

### 12.3 Owner steps (for the final report)

1. **CloudKit:** deploy the schema with `CD_BillSettlement`'s new fields (`CD_groupID`, `CD_paidAmountMinor`,
   `CD_paidCurrency`, `CD_fxDate`) before the iOS build ships.
2. **Deploy** `20261107170000_balances.sql` (after `20261107160100`), then the `fx` function. No new secrets.
3. **Smoke checks** (ROLLOUT): the two-connection checks of §12.1; `fx` live; payment links opening the Monzo,
   PayPal and Revolut apps from both platforms with the amount (Monzo, PayPal) on real devices; confirm each
   provider's handle rules (§2.11) against real usernames, and widen a CHECK in a later migration if one is too
   strict.
4. **Review:** the privacy, Data Safety and App Privacy drafts; Google Play's financial features declaration
   (ClearList only calculates and opens the payee's own link: "no financial features" should still hold; plan §9);
   Frankfurter's and the ECB's terms for showing the rates with "Rates from the European Central Bank, <date>".
5. **Decided (13 November):** the owner set the duplicate window to 5 minutes (was 10), to revisit once it's in use;
   since the two-sided flow it's only a backstop (§3.5.3).
6. **Decided (13 November):** both sides agree (§3.5). To check on staging with two accounts: a payer's Mark as Sent
   alerts the recipient once ("Alex says they paid you £23.40"); their Confirm alerts the payer and moves both
   balances; "I haven't received it" alerts the payer and leaves the debt (ROLLOUT "Balances").
7. **Open:** whether a recipient's own record should also alert the payer ("Sam recorded your £23.40"); built without
   it, as asked.
8. **Open (14 November, milestone review finding 14):** a recipient who has left the list but still holds a place on one
   of its bills can confirm or decline a payment through the server (the owner's rule), but the apps forget a list you
   leave and list-notify doesn't alert people who left. Such a payment waits until they rejoin, or until its recorder
   cancels it. Keep that, or show a leaver their waiting payments and alert them? (The apps' behaviour is the owner's
   decision; the server matches the rule.)

---

## 13. Decisions

| # | Decision | Why |
|---|---|---|
| D1 | Balances are derived on each phone from synced bills and settlements; no server balance, no new pull | Every member already holds the rows (M7 §7); a stored balance would need its own sync and could disagree with the bills it summarises |
| D2 | Scopes: a shared list, a shared trip's whole tree, a personal list or trip, and unlisted personal bills; shared scopes never include personal bills | Members must see the same balance (M7 D14); a trip's stops share one membership (M5) |
| D3 | Open and closed bills count; `pay_at_table` counts nothing; `one_paid` without a payer counts nothing but is reported; unclaimed money is reported, never spread | Live balances while claiming; the plan's "unclaimed amounts are shown, not silently spread" (`:523-525`) |
| D4 | Trip settlements are unlinked (`bill_id` null, on the root); a bill's settlement sits on the bill's own list; trip balances count both (conductor C1) | Keeps M7's guard rule and its tests; M8's screens never link a settlement to a bill; no balance depends on where the row sits |
| D5 | Guests are one party per NFC-lowercased name within a scope; former members are pooled, shown, and kept out of the transfers | Guests have no ids; the server already compares guests case-insensitively; nobody can pay a deleted account |
| D6 | Simplification: exact (max zero-sum partition) up to 15 non-zero parties per currency, greedy largest-creditor/largest-debtor above; ASCII party keys break every tie | The plan's greedy plus "minimal for small groups"; the DP is cheap at 15 and provably minimal; ASCII keys sort identically on both platforms |
| D7 | Each currency is netted and settled on its own; converting is display only unless the user turns on "Settle Everything in <home>" | Plan `:569`; a conversion never changes what's owed in a bill's own currency |
| D8 | A converted settle-up records one row per currency in full, grouped, with what was paid and the rates' date | Each currency clears exactly; the history can say "Settled together as £27.99"; no balance depends on a rate later |
| D9 | One bound: a bill's gross total ≤ 10⁹ everywhere; settlements ≤ 10⁹; bigger nets chunk into ≤ 20 grouped rows (M7 N4) | parse-receipt already uses that total; every share and every one-bill debt fits a row; widening `amount_minor` would leave shares unbounded |
| D10 | Conversion: ECB micro-rates, integer half-away-from-zero rounding per currency, then summed | Exact and identical on both platforms; the converted figures shown add up to the total shown |
| D11 | `fx` uses Frankfurter v1 (`api.frankfurter.dev/v1/latest`; the plan's `.app` URL 301s there), one fetch per daily slot from 16:00 UTC, the last rates kept 30 days and served as stale when the upstream fails | ECB reference rates, free and keyless; "once a day" with a margin after publication; outages show yesterday's rates with their date |
| D12 | `fx` reuses the user-free `clearlist_apple_cache` and its RPCs, with its own per-account limit RPC and a 15-minute breaker | No new table for two keys; the M4 cache is already reviewed as holding no user data |
| D13 | A bill's settlement must be in the bill's currency; list-level ones may be in any (M7 N15) | A bill's debt is in its currency; a list-level payment nets wherever it's recorded |
| D14 | Undo and restore: the recorder, the recipient or the list's owner; `settled_at` is fixed after insert (M7 N15). **Amended 13 November by D28–D31:** a pending one only its recorder; a confirmed one its recipient, its confirmer or the owner; a declined one nobody. **And by D34:** the owner undoes a confirmed one but never restores one they didn't receive or confirm | The recipient knows whether money arrived; the payer can't erase someone else's record of their payment |
| D15 | Guest parties must be on a bill of the tree; members who left can still be parties while they hold a place on one (M7 N15) | Stops invented guests; lets a flat settle with someone who moved out |
| D16 | The same payment within 5 minutes is refused (`23505`) under an advisory lock | Two people marking one debt paid at once is the commonest double count; an honest repeat can wait or differ. The owner set 5 minutes on 13 November (was 10). **Since D30 a backstop only**, from `confirmed_at` |
| D17 | Quick expense: a form (not a sentence parser), one line, equal or by shares (1–99), created closed, no alert | The plan's "same Bill model, one line"; parsing would need AI (a scan) or a fragile grammar; closed means nobody picks and nothing announces |
| D18 | Recurring templates are server rows; the server makes each bill inside an RPC under the template's row lock when an owner's or editor's app asks after a pull; no cron | Two phones and offline: the lock, `next_index` and a unique index make it exactly once; no server time zones (the device decides "due", the server allows up to tomorrow in UTC); no scheduler to deploy |
| D19 | Recurring bills only on shared lists outside trips; not on personal lists | Flatmates are members; personal templates on two iPhones would need CloudKit de-duplication of generated bills |
| D20 | Fixed shares are stored as parts (computed once by the creator's phone with largest remainders, ties by position) and weights for display | The SQL needs no maths; every generated bill is identical; `BillMath` then splits the money exactly |
| D21 | Generated bills: source `recurring`, closed, the caller as creator, members who left skipped, no alert | Visible and fixed like an expense; `bills_guard` stamps the creator; a leaver's share shows as unclaimed rather than being reassigned |
| D22 | Payment handles: three columns on `clearlist_profiles` with format CHECKs, written by the owner's own-row PATCH, read by co-members only through a SECURITY DEFINER RPC scoped to a list they're on | Plan `:553-556`; profiles stay owner-only for SELECT (email, tier); one RPC is the whole read surface to test |
| D23 | Handles are lowercase; Monzo 2–40 letters, digits, hyphens; PayPal 1–20 letters and digits; Revolut 3–32 letters and digits; pasted links are reduced to the handle; the owner verifies on real accounts | The providers' published rules, a path-safe alphabet, and an owner smoke check |
| D24 | Links open with the system opener after a confirmation naming the domain; Monzo only for GBP; Revolut without an amount but with Copy Amount; a "Did you pay?" prompt on return | Plan `:557-562`, §9; universal links reach the providers' apps; the app never learns about payments |
| D25 | M8's shared features wait for a second probe (`bill_recurrences`); balances ~~and per-currency Mark as Paid~~ work against an M7 server (**13 November:** shared Mark as Paid waits too, D31) | A new build on an old server never binds an unpublished table or sends unknown columns |
| D26 | Account deletion: `clearlist_release_bills` is replaced to clear the handles and pause the person's templates | `delete-account` already calls it, so no Edge change and the step is retried with the rest |
| D27 | Trip bill UI comes from the seams work; M8 adds Add Expense and Balances beside it | Avoids two milestones editing one menu (the conductor's note) |
| D28 | **The owner's request (13 November): "one side says I've sent it, the other confirms it, and when both sides agree it's done."** Settlements are `pending` or `confirmed`; balances count confirmed ones only; the recipient is the authority (§3.5) | The owner's rule. A payer's word alone no longer moves anyone's balance; a recipient's word about money they received can only cost them |
| D29 | Confirmed at once: the recipient's own record, or one whose recipient can't confirm (a guest, a former member, ~~someone who left~~, an account being deleted), with the recorder standing in; pending otherwise, the owner's and managers' records between members included (**13 November, D34:** someone who left but holds a place confirms) | Nobody waits for someone who can't answer; nobody else speaks for a member who can |
| D30 | One live pending record per payment (tree, payer, recipient, currency, amount), whatever its age; the person who'd confirm it is told to (`hint` = its id) rather than add another; the 5-minute check stays as a backstop, from `confirmed_at` | No double counting: a pending record and a fresh confirmed one can never both count; "confirm instead" turns two records into one |
| D31 | Confirm and decline are RPCs acting on a whole group atomically under its row locks; cancel and undo stay PATCHes (a group's by `group_id=eq.…`, one request); a group's rows are written in one request; decline is final (`declined_at`, tombstoned); shared Mark as Paid waits for the M8 server. **13 November (review B1):** a group is answered only while all of it waits, and a deferred constraint trigger refuses at commit any write leaving a group part deleted, so cancel, undo and restore stay one PATCH by `group_id` and a single row's PATCH is refused (chosen over "applies to all rows": a trigger rewriting siblings would bypass the policy for rows the caller may not touch) | Status changes need the recipient's authority and the group's atomicity, which a PATCH can't express; a half-written group could be half-confirmed; an M7 server would count a payer's word at once |
| D32 | A converted settle-up waits for the other person whichever way its money went | The server can't check the netting rates and stores no direction; believing the recorder's "I'm the net recipient" would let anyone clear their own debts in other currencies unasked |
| D33 | Alerts: list-notify kind `settlement` — pending to the one who confirms it, confirmed and declined to the payer — once per step, at most one a minute from one person to another, decided in SQL; a record that counts at once alerts nobody |
| D34 | **13 November (the conductor's decision, applying the owner's "both sides agree" rule to the backend review's S2):** (a) a confirmed settlement is restored only by its recipient or whoever confirmed it, never by the list's owner in that role (the owner still undoes one); (b) a payment to someone who has left the list but still holds a place on one of its bills is **pending**, whoever records it (the payer, the owner, a bill's manager), and that person confirms or declines it through the RPCs while they hold a live place on a live bill of the tree, and their answer is announced; guests, former members (deleted accounts) and accounts being deleted still count at once | An owner who owes money could otherwise make their own payment count without its recipient: by restoring what the recipient took back, or by removing the recipient, recording, and adding them back (review probes C1–C5). The departed person's place is what lets them be named and paid, so it's their authority to agree; nothing in the design needs a manager to stand in for someone who can answer | The bill kind's pattern; a per-pair minute lets someone settle with three people in a row |

---

## 14. Task breakdown (dependency order; models per plan §4)

| # | Task | Model | Depends on | Files |
|---|---|---|---|---|
| T1 | **Maths core, iOS**: §2 (balances, simplify, fx maths, settle-up plans, chunks, parts, dates, payment-link pure code, the gross cap, `BillSource` cases), `BalanceVectors.json` = Appendix A, every pure test of §11.2 | opus | – | `UtilitiesBalances/BalanceText/Fx/PaymentLinks/Recurrence.swift`, `UtilitiesBillMath.swift`, `ClearlistTests/BalanceMathTests.swift`, `FxTests.swift`, `PaymentLinkTests.swift` (pure parts), `RecurrenceTests.swift` (pure parts), `BalanceVectors.json` |
| T2 | **Migration and backend tests**: §3 SQL, §11.1's SQL tests, the mutation run | opus | – (parallel with T1) | `supabase/migrations/20261107170000_balances.sql`, `supabase/tests/balances-schema`, `settlements-rules`, `bills-cap`, `recurrences-rls`, `recurrences-make`, `payment-links`, `fx-quota` `.test.mjs`, updates to `account-deletion*`, `full-schema`, `bootstrap` |
| T3 | **`fx` Edge function** and its handler tests | sonnet | the RPC names of §3 (parallel with T1, T2) | `supabase/functions/fx/*`, `_shared/apple.ts` (the type widening), `config.toml`, `supabase/tests/fx-handler.test.mjs`, `edge-entrypoints.test.mjs` |
| T4 | **Backend security review** of T2 + T3 (§3.3, §3.4, the GUC marker, the oracle order, the deletion) | opus | T2, T3 | review notes into BACKEND_REVIEW (T11) |
| T5 | **Maths core, Android port** with `BalanceVectors.kt`, `BalanceVectorsSourcesTest` and the Gradle input | opus | T1 | `core/features-logic` §10, `app/build.gradle.kts`, `app/src/test/…/BalanceVectorsSourcesTest.kt` |
| T6 | **iOS data and sync**: SwiftData fields, `BillStore` additions, `SharedBills` (probe, recurrences, settlement ops, refusals, materialise), `PaymentLinksService`, `FxRates`, `ServerBounds`; their tests | sonnet | T1, the contract of T2 | §9.1 services; `SharedBillsTests`, `BillModelTests`, `QuickExpenseTests`, service parts of `FxTests`, `PaymentLinkTests`, `RecurrenceTests` |
| T7 | **iOS screens**: Balances, Settle Up, Add Expense, Recurring Bills, Settings ▸ Payments, the entry points; UI tests | sonnet | T6 (and the seams work's trip bill UI) | §9.1 views, `ViewsListDetailView`, `ViewsTripRootView`, `ViewsBillsListView`, `ViewsBillClaimView`, `ViewsSettingsView`, `ClearlistUITests/BalancesUITests.swift` |
| T8 | **iOS review** (sync, money, the strings table, accessibility) | opus | T7 | fixes in place |
| T9 | **Android data and sync port** (Room v7, network rows and calls, `SharedBills`, repositories) | sonnet | T5, T6 (parallel with T7, but not while iOS UI tests run: plan §4) | §10 data rows |
| T10 | **Android screens port** + parity source tests + screenshots | sonnet | T7, T8, T9 | §10 screen rows; `BalanceSourcesTest`, `PaymentLinksSourcesTest`, menu tests |
| T11 | **Docs**: API_CONTRACT, SYNC_SPEC (+ TEST_PORT_MAP), ROLLOUT, BACKEND_REVIEW (with T4's notes), IOS_FEATURE_INVENTORY, STATUS, the privacy, Data Safety and App Privacy drafts | haiku | contract parts after T2/T3/T4; the rest after T10 | §12 |
| T12 | **Milestone adversarial review** before the push (plan §8.5): wire rules, RLS, money maths, parity, tests that would pass on broken code | opus | all | – |

Parallel lanes: **T1 ‖ T2 ‖ T3** first; then **T4 ‖ T5 ‖ T6**; then **T7**, with **T9** alongside it when Gradle and
the iOS UI tests don't overlap; **T11**'s contract sections can start after T4. The checks of plan §8 run before the
push.

**13 November (both sides agree, §3.5):** the server side, list-notify's `settlement` kind, this design and
API_CONTRACT are done together (T2b, after T2). T1's plan status for converted groups changes to "pending when the
other person is a member" (§2.6). T6/T9 add §8.4's `answer` op, the group's one POST, the group-filtered PATCH, the
declined-rows pull, the `settlement` notify and the refusals; T7/T10 add §9.3's Waiting to Be Confirmed, §9.4's Mark as
Sent and §9.10's prompt.

---

## Appendix A. `ios/ClearlistTests/BalanceVectors.json` (canonical; copy byte for byte)

Generated by the reference implementation used for every value in this design. Keys: `m:<short>` is
`"m:" + idPrefix + short` left-padded to 12 hex digits (so `m:e1` is `m:00000000-0000-4000-8000-0000000000e1`), `g:<name>`
is that name's key from `guestKeys`. Bill people ids and line ids are shorts likewise. In `former`, a positive amount
means former members owe that party. In `converted`, `parts` are signed from `me`'s side in the home currency. A
chunk entry with `rowCount` stands for that many rows of `each`; `rows: null` means "too large to record". A
settlement's `status` absent means confirmed (§1.4); an expected ledger's `pending` lists §2.2's `PendingPayment`s
(absent: none). Re-copied from the iOS file on 13 November (it added B11–B13 and S7).

```json
{
  "about": ["M8 balances, currency and payment-link vectors, shared by iOS and Android (docs/plans/designs/M8-balances.md §2).", "This is the canonical file. Android's BalanceVectors.kt carries the same text; BalanceVectorsSourcesTest checks it.", "An id is idPrefix + the short id left-padded with 0 to 12 hex digits. m:<short> is a member's party key, g:<name> a guest's (see guestKeys).", "Amounts are minor units."],
  "idPrefix": "00000000-0000-4000-8000-",
  "partsPerUnit": 720720,
  "guestKeys": [
    {"name": "Sam", "key": "g:e96e02d8e47f2a7c03be5117b3ed175c52aa30fb22028cf9c96f261563577605"},
    {"name": "sam", "key": "g:e96e02d8e47f2a7c03be5117b3ed175c52aa30fb22028cf9c96f261563577605"},
    {"name": "Émile", "key": "g:a56b363ca23dd9db9bd117840f28aab076b474f8cbea85416f715281dc809d56"},
    {"name": "émile", "key": "g:a56b363ca23dd9db9bd117840f28aab076b474f8cbea85416f715281dc809d56"}
  ],
  "ledgers": [
    {"name": "B1 taxi, three ways",
     "bills": [
       {"id": "b1", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
     ],
     "settlements": [],
     "expected": {"nets": {"GBP": {"m:e1": 2667, "m:e2": -1334, "m:e3": -1333}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 1334}, {"from": "m:e3", "to": "m:e1", "amount": 1333}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
    {"name": "B2 pay at the table owes nothing",
     "bills": [
       {"id": "b2", "currency": "GBP", "mode": "pay_at_table", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
     ],
     "settlements": [],
     "expected": {"nets": {}, "transfers": {}, "former": {}, "unclaimed": {}, "noPayer": 0}},
    {"name": "B3 one paid without a payer",
     "bills": [
       {"id": "b3", "currency": "GBP", "mode": "one_paid", "payer": null, "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
     ],
     "settlements": [],
     "expected": {"nets": {}, "transfers": {}, "former": {}, "unclaimed": {}, "noPayer": 1}},
    {"name": "B4 unclaimed is reported, not owed",
     "bills": [
       {"id": "b4", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 1000}], "claims": [{"line": "c1", "person": "a2", "parts": 360360}]}
     ],
     "settlements": [],
     "expected": {"nets": {"GBP": {"m:e1": 500, "m:e2": -500}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 500}]}, "former": {}, "unclaimed": {"GBP": 500}, "noPayer": 0}},
    {"name": "B5 each currency on its own",
     "bills": [
       {"id": "b5", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}], "lines": [{"id": "c1", "position": 0, "quantity": 2, "total": 2000}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}, {"line": "c1", "person": "a2", "parts": 720720}]},
       {"id": "b6", "currency": "EUR", "mode": "one_paid", "payer": "a2", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 3, "total": 3000}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}, {"line": "c1", "person": "a2", "parts": 720720}, {"line": "c1", "person": "a3", "parts": 720720}]}
     ],
     "settlements": [],
     "expected": {"nets": {"GBP": {"m:e1": 1000, "m:e2": -1000}, "EUR": {"m:e1": -1000, "m:e2": 2000, "m:e3": -1000}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 1000}], "EUR": [{"from": "m:e1", "to": "m:e2", "amount": 1000}, {"from": "m:e3", "to": "m:e2", "amount": 1000}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
    {"name": "B6 a settlement nets the debt",
     "bills": [
       {"id": "b1", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
     ],
     "settlements": [{"id": "f1", "from": {"kind": "member", "user": "e2"}, "to": {"kind": "member", "user": "e1"}, "amount": 1334, "currency": "GBP"}],
     "expected": {"nets": {"GBP": {"m:e1": 1333, "m:e3": -1333}}, "transfers": {"GBP": [{"from": "m:e3", "to": "m:e1", "amount": 1333}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
    {"name": "B7 guests match by name across bills",
     "bills": [
       {"id": "b7", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "guest", "name": "Sam"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 500}], "claims": [{"line": "c1", "person": "a2", "parts": 720720}]},
       {"id": "b8", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "guest", "name": "sam"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 300}], "claims": [{"line": "c1", "person": "a2", "parts": 720720}]}
     ],
     "settlements": [],
     "expected": {"nets": {"GBP": {"g:Sam": -800, "m:e1": 800}}, "transfers": {"GBP": [{"from": "g:Sam", "to": "m:e1", "amount": 800}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
    {"name": "B8 former members stay out of the transfers",
     "bills": [
       {"id": "b9", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "former"}, {"id": "a3", "kind": "member", "user": "e2"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 700}, {"id": "c2", "position": 1, "quantity": 1, "total": 300}], "claims": [{"line": "c1", "person": "a2", "parts": 720720}, {"line": "c2", "person": "a3", "parts": 720720}]}
     ],
     "settlements": [],
     "expected": {"nets": {"GBP": {"m:e1": 300, "m:e2": -300}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 300}]}, "former": {"GBP": {"m:e1": 700}}, "unclaimed": {}, "noPayer": 0}},
    {"name": "B9 a credit makes the payer owe",
     "bills": [
       {"id": "b1", "currency": "GBP", "mode": "one_paid", "payer": "a2", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 100}, {"id": "c2", "position": 1, "quantity": 1, "total": 1000}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}, {"line": "c2", "person": "a2", "parts": 720720}], "extras": {"discount": {"amount": 400, "split": "equal"}}}
     ],
     "settlements": [],
     "expected": {"nets": {"GBP": {"m:e1": 100, "m:e2": -100}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 100}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
    {"name": "B10 a guest who paid, part settled",
     "bills": [
       {"id": "ba", "currency": "EUR", "mode": "one_paid", "payer": "a2", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "guest", "name": "Émile"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 2500}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}]}
     ],
     "settlements": [{"id": "f2", "from": {"kind": "member", "user": "e1"}, "to": {"kind": "guest", "name": "émile"}, "amount": 1000, "currency": "EUR"}],
     "expected": {"nets": {"EUR": {"g:Émile": 1500, "m:e1": -1500}}, "transfers": {"EUR": [{"from": "m:e1", "to": "g:Émile", "amount": 1500}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
    {"name": "B11 a pending payment leaves the debt and is reported",
     "bills": [
       {"id": "b1", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
     ],
     "settlements": [{"id": "f3", "from": {"kind": "member", "user": "e2"}, "to": {"kind": "member", "user": "e1"}, "amount": 1334, "currency": "GBP", "status": "pending"}],
     "expected": {"nets": {"GBP": {"m:e1": 2667, "m:e2": -1334, "m:e3": -1333}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 1334}, {"from": "m:e3", "to": "m:e1", "amount": 1333}]}, "former": {}, "unclaimed": {}, "noPayer": 0, "pending": [{"from": "m:e2", "to": "m:e1", "amount": 1334, "currency": "GBP"}]}},
    {"name": "B12 once confirmed it settles",
     "bills": [
       {"id": "b1", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
     ],
     "settlements": [{"id": "f3", "from": {"kind": "member", "user": "e2"}, "to": {"kind": "member", "user": "e1"}, "amount": 1334, "currency": "GBP", "status": "confirmed"}],
     "expected": {"nets": {"GBP": {"m:e1": 1333, "m:e3": -1333}}, "transfers": {"GBP": [{"from": "m:e3", "to": "m:e1", "amount": 1333}]}, "former": {}, "unclaimed": {}, "noPayer": 0, "pending": []}},
    {"name": "B13 pending payments add up per pair and currency; one to a guest is confirmed",
     "bills": [
       {"id": "b5", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}], "lines": [{"id": "c1", "position": 0, "quantity": 2, "total": 2000}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}, {"line": "c1", "person": "a2", "parts": 720720}]},
       {"id": "b6", "currency": "EUR", "mode": "one_paid", "payer": "a2", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 3, "total": 3000}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}, {"line": "c1", "person": "a2", "parts": 720720}, {"line": "c1", "person": "a3", "parts": 720720}]}
     ],
     "settlements": [{"id": "f4", "from": {"kind": "member", "user": "e2"}, "to": {"kind": "member", "user": "e1"}, "amount": 400, "currency": "GBP", "status": "pending"}, {"id": "f5", "from": {"kind": "member", "user": "e2"}, "to": {"kind": "member", "user": "e1"}, "amount": 600, "currency": "GBP", "status": "pending"}, {"id": "f6", "from": {"kind": "member", "user": "e1"}, "to": {"kind": "member", "user": "e2"}, "amount": 1000, "currency": "EUR", "status": "pending"}, {"id": "f7", "from": {"kind": "member", "user": "e1"}, "to": {"kind": "guest", "name": "Émile"}, "amount": 500, "currency": "EUR", "status": "pending"}],
     "expected": {"nets": {"GBP": {"m:e1": 1000, "m:e2": -1000}, "EUR": {"g:Émile": -500, "m:e1": -500, "m:e2": 2000, "m:e3": -1000}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 1000}], "EUR": [{"from": "m:e3", "to": "m:e2", "amount": 1000}, {"from": "g:Émile", "to": "m:e2", "amount": 500}, {"from": "m:e1", "to": "m:e2", "amount": 500}]}, "former": {}, "unclaimed": {}, "noPayer": 0, "pending": [{"from": "m:e1", "to": "m:e2", "amount": 1000, "currency": "EUR"}, {"from": "m:e2", "to": "m:e1", "amount": 1000, "currency": "GBP"}]}}
  ],
  "simplify": [
    {"name": "S1 one creditor", "nets": {"m:e1": 30, "m:e2": -10, "m:e3": -20}, "transfers": [{"from": "m:e3", "to": "m:e1", "amount": 20}, {"from": "m:e2", "to": "m:e1", "amount": 10}]},
    {"name": "S2 greedy alone isn't minimal", "nets": {"m:e1": 3000, "m:e2": 4000, "m:e3": -3000, "m:e4": -2000, "m:e5": -2000}, "transfers": [{"from": "m:e3", "to": "m:e1", "amount": 3000}, {"from": "m:e4", "to": "m:e2", "amount": 2000}, {"from": "m:e5", "to": "m:e2", "amount": 2000}], "greedyAlone": [{"from": "m:e3", "to": "m:e2", "amount": 3000}, {"from": "m:e4", "to": "m:e1", "amount": 2000}, {"from": "m:e5", "to": "m:e1", "amount": 1000}, {"from": "m:e5", "to": "m:e2", "amount": 1000}]},
    {"name": "S3 equal pairs", "nets": {"m:e1": 1000, "m:e2": 1000, "m:e3": -1000, "m:e4": -1000}, "transfers": [{"from": "m:e3", "to": "m:e1", "amount": 1000}, {"from": "m:e4", "to": "m:e2", "amount": 1000}]},
    {"name": "S4 zero nets take no part", "nets": {"m:e2": 500, "m:e1": -500, "m:e3": 0}, "transfers": [{"from": "m:e1", "to": "m:e2", "amount": 500}]},
    {"name": "S5 seventeen parties use the greedy match", "nets": {"m:e1": 100, "m:e2": 200, "m:e3": 300, "m:e4": 400, "m:e5": 500, "m:e6": 600, "m:e7": 700, "m:e8": 800, "m:e9": -400, "m:e10": -400, "m:e11": -400, "m:e12": -400, "m:e13": -400, "m:e14": -400, "m:e15": -400, "m:e16": -400, "m:e17": -400}, "transfers": [{"from": "m:e9", "to": "m:e8", "amount": 400}, {"from": "m:e10", "to": "m:e7", "amount": 400}, {"from": "m:e11", "to": "m:e6", "amount": 400}, {"from": "m:e12", "to": "m:e5", "amount": 400}, {"from": "m:e13", "to": "m:e4", "amount": 400}, {"from": "m:e14", "to": "m:e8", "amount": 400}, {"from": "m:e15", "to": "m:e3", "amount": 300}, {"from": "m:e16", "to": "m:e7", "amount": 300}, {"from": "m:e17", "to": "m:e2", "amount": 200}, {"from": "m:e17", "to": "m:e6", "amount": 200}, {"from": "m:e15", "to": "m:e1", "amount": 100}, {"from": "m:e16", "to": "m:e5", "amount": 100}]},
    {"name": "S6 beyond the settlement cap", "nets": {"m:e1": 2500000000, "m:e2": -1500000000, "m:e3": -1000000000}, "transfers": [{"from": "m:e2", "to": "m:e1", "amount": 1500000000}, {"from": "m:e3", "to": "m:e1", "amount": 1000000000}]},
    {"name": "S7 the walk back keeps the smallest index", "nets": {"m:e1": 100, "m:e2": 100, "m:e3": 100, "m:e4": -100, "m:e5": -200}, "transfers": [{"from": "m:e4", "to": "m:e3", "amount": 100}, {"from": "m:e5", "to": "m:e1", "amount": 100}, {"from": "m:e5", "to": "m:e2", "amount": 100}]}
  ],
  "property": {"seedBase": "0xBA1A0000", "trials": 1000, "parties": 5868, "exactTransfers": 3900, "greedyTransfers": 4192, "trialsWhereExactBeatsGreedy": 250},
  "fx": {
    "date": "2026-11-12",
    "rates": {"AUD": "1.6246", "BRL": "6.2241", "CAD": "1.5789", "CHF": "0.9232", "CNY": "7.3891", "CZK": "24.379", "DKK": "7.4754", "GBP": "0.83595", "HKD": "8.6928", "HUF": "364.98", "IDR": "20225.76", "ILS": "3.5495", "INR": "104.2118", "ISK": "136.6", "JPY": "176.96", "KRW": "1478.32", "MXN": "20.7113", "MYR": "4.5194", "NOK": "10.563", "NZD": "1.9942", "PHP": "70.616", "PLN": "4.4088", "RON": "5.3473", "SEK": "11.0628", "SGD": "1.4249", "THB": "37.47", "TRY": "55.6906", "USD": "1.1081", "ZAR": "18.5219"},
    "conversions": [
      {"amount": 1000, "from": "EUR", "to": "GBP", "result": 836},
      {"amount": 2340, "from": "GBP", "to": "EUR", "result": 2799},
      {"amount": 2340, "from": "GBP", "to": "JPY", "result": 4953},
      {"amount": 150000, "from": "JPY", "to": "GBP", "result": 70859},
      {"amount": -1000, "from": "EUR", "to": "GBP", "result": -836},
      {"amount": 10000, "from": "EUR", "to": "GBP", "result": 8360},
      {"amount": -10000, "from": "EUR", "to": "GBP", "result": -8360},
      {"amount": 1, "from": "ISK", "to": "EUR", "result": 1},
      {"amount": 500, "from": "USD", "to": "GBP", "result": 377},
      {"amount": 12345, "from": "KWD", "to": "GBP", "result": null},
      {"amount": 2340, "from": "GBP", "to": "GBP", "result": 2340},
      {"amount": 0, "from": "EUR", "to": "GBP", "result": 0},
      {"amount": 1000000000, "from": "GBP", "to": "IDR", "result": 24194939888749},
      {"amount": 1000000000000, "from": "IDR", "to": "GBP", "result": 41330956}
    ]
  },
  "converted": [
    {"name": "X1 three currencies, I pay", "home": "GBP", "me": "m:e1", "other": "m:e2", "transfers": [{"from": "m:e1", "to": "m:e2", "amount": 2340, "currency": "GBP"}, {"from": "m:e1", "to": "m:e2", "amount": 1000, "currency": "EUR"}, {"from": "m:e2", "to": "m:e1", "amount": 500, "currency": "USD"}], "parts": {"GBP": 2340, "EUR": 836, "USD": -377}, "payer": "m:e1", "paid": 2799, "paidCurrency": "GBP"},
    {"name": "X2 they pay", "home": "GBP", "me": "m:e1", "other": "m:e2", "transfers": [{"from": "m:e2", "to": "m:e1", "amount": 2340, "currency": "GBP"}, {"from": "m:e1", "to": "m:e2", "amount": 1000, "currency": "EUR"}], "parts": {"GBP": -2340, "EUR": 836}, "payer": "m:e2", "paid": 1504, "paidCurrency": "GBP"},
    {"name": "X3 no rate", "home": "GBP", "me": "m:e1", "other": "m:e2", "transfers": [{"from": "m:e1", "to": "m:e2", "amount": 2340, "currency": "GBP"}, {"from": "m:e1", "to": "m:e2", "amount": 1000, "currency": "AED"}], "plan": null}
  ],
  "chunks": [
    {"amount": 2500000000, "rows": [1000000000, 1000000000, 500000000]},
    {"amount": 1000000000, "rows": [1000000000]},
    {"amount": 1, "rows": [1]},
    {"amount": 20000000000, "rowCount": 20, "each": 1000000000},
    {"amount": 20000000001, "rows": null}
  ],
  "paymentLinks": {
    "normalise": [
      {"provider": "monzo", "input": "  @Sam ", "handle": "sam"},
      {"provider": "monzo", "input": "https://monzo.me/SamSmith/10?d=x", "handle": "samsmith"},
      {"provider": "monzo", "input": "monzo.me/sam-smith", "handle": "sam-smith"},
      {"provider": "monzo", "input": "https://evil.example/sam", "handle": "invalid"},
      {"provider": "monzo", "input": "sam smith", "handle": "invalid"},
      {"provider": "monzo", "input": "s", "handle": "invalid"},
      {"provider": "monzo", "input": "-sam", "handle": "invalid"},
      {"provider": "monzo", "input": "", "handle": null},
      {"provider": "paypal", "input": "https://www.paypal.com/paypalme/JohnSmith", "handle": "johnsmith"},
      {"provider": "paypal", "input": "paypal.me/John_Smith", "handle": "invalid"},
      {"provider": "paypal", "input": "abcdefghijklmnopqrstu", "handle": "invalid"},
      {"provider": "revolut", "input": "https://revolut.me/@sam123", "handle": "sam123"},
      {"provider": "revolut", "input": "sa", "handle": "invalid"},
      {"provider": "revolut", "input": "sám", "handle": "invalid"}
    ],
    "urls": [
      {"provider": "monzo", "handle": "sam", "amount": 2340, "currency": "GBP", "url": "https://monzo.me/sam/23.40"},
      {"provider": "monzo", "handle": "sam", "amount": 5, "currency": "GBP", "url": "https://monzo.me/sam/0.05"},
      {"provider": "monzo", "handle": "sam", "amount": 2340, "currency": "EUR", "url": null},
      {"provider": "paypal", "handle": "johnsmith", "amount": 2340, "currency": "GBP", "url": "https://paypal.me/johnsmith/23.40GBP"},
      {"provider": "paypal", "handle": "johnsmith", "amount": 1500, "currency": "JPY", "url": "https://paypal.me/johnsmith/1500JPY"},
      {"provider": "paypal", "handle": "johnsmith", "amount": 12345, "currency": "KWD", "url": "https://paypal.me/johnsmith/12.345KWD"},
      {"provider": "paypal", "handle": "johnsmith", "amount": 1000000000, "currency": "GBP", "url": "https://paypal.me/johnsmith/10000000.00GBP"},
      {"provider": "revolut", "handle": "sam123", "amount": 2340, "currency": "GBP", "url": "https://revolut.me/sam123"}
    ],
    "amountText": [
      {"amount": 2340, "currency": "GBP", "text": "23.40"},
      {"amount": 1500, "currency": "JPY", "text": "1500"},
      {"amount": 12345, "currency": "KWD", "text": "12.345"},
      {"amount": 5, "currency": "GBP", "text": "0.05"}
    ]
  },
  "recurrence": {
    "dates": [
      {"anchor": "2026-01-31", "repeats": "monthly", "index": 0, "date": "2026-01-31"},
      {"anchor": "2026-01-31", "repeats": "monthly", "index": 1, "date": "2026-02-28"},
      {"anchor": "2026-01-31", "repeats": "monthly", "index": 2, "date": "2026-03-31"},
      {"anchor": "2026-01-31", "repeats": "monthly", "index": 3, "date": "2026-04-30"},
      {"anchor": "2026-01-31", "repeats": "monthly", "index": 12, "date": "2027-01-31"},
      {"anchor": "2026-01-31", "repeats": "monthly", "index": 13, "date": "2027-02-28"},
      {"anchor": "2028-01-31", "repeats": "monthly", "index": 1, "date": "2028-02-29"},
      {"anchor": "2026-08-30", "repeats": "monthly", "index": 6, "date": "2027-02-28"},
      {"anchor": "2027-02-28", "repeats": "monthly", "index": 1, "date": "2027-03-28"},
      {"anchor": "2026-11-02", "repeats": "weekly", "index": 3, "date": "2026-11-23"},
      {"anchor": "2026-12-28", "repeats": "biweekly", "index": 1, "date": "2027-01-11"}
    ],
    "due": [
      {"nextDue": "2026-12-01", "today": "2026-11-30", "due": false},
      {"nextDue": "2026-12-01", "today": "2026-12-01", "due": true},
      {"nextDue": "2026-12-01", "today": "2027-01-05", "due": true}
    ],
    "parts": [
      {"weights": [1, 1, 1], "parts": [240240, 240240, 240240]},
      {"weights": [40, 30, 30], "parts": [288288, 216216, 216216]},
      {"weights": [33, 33, 34], "parts": [237838, 237837, 245045]},
      {"weights": [2, 1, 1], "parts": [360360, 180180, 180180]},
      {"weights": [3, 1], "parts": [540540, 180180]},
      {"weights": [1], "parts": [720720]},
      {"weights": [1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1], "parts": [42396, 42396, 42396, 42396, 42396, 42395, 42395, 42395, 42395, 42395, 42395, 42395, 42395, 42395, 42395, 42395, 42395]}
    ]
  }
}
```

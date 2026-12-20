# Smart Inbox Part 1: final security review (S2-18)

Batch S2-18, 18 December 2026, worktree `local/inbox-sec2` (from `claude/smart-inbox` at `e57514c9`: all of Part 1's backend and iOS work, plus Android A-01 to A-03). It is the release-gate review of BRIEF §5: no new high or critical findings, no cross-tenant reads or writes, no duplicated financial records, and no unauthorised external or shared actions. It starts where `SECURITY_REVIEW_S1.md` stopped and does not repeat it. Every critical and high finding is fixed here with a test that fails before its fix. The rest are fixed when cheap and safe, or listed with an owner.

- **Scope (what changed since S1-14):**
  - the migrations `20261218110000` to `20261218120300`;
  - `supabase/functions/{inbox-ingest,inbox-api,inbox-worker}` and `_shared/{inbox,safe-fetch,push.ts,ics.ts,json.ts}`, as changed since S1-14;
  - `supabase/scripts/inbox-*`;
  - iOS `ServicesInbox*`, `UtilitiesInbox*`, `ViewsInbox*`, `AppIntentsSaveToClearList*`, `ios/ClearlistShare/*` and `ios/ClearlistSafari/*`;
  - Android `android/**/inbox/**` (read only; findings go to the lead).
- **Method:**
  - The SQL of the rules, reconciliation, ops, domains, S1 fixes, notify, loose-ends and delete files was read for owner derivation, grants and gates.
  - Two independent reviewers covered:
    - **part A:** the parsers, regexes, push, the worker secrets and the deploy scripts;
    - **part B:** the iOS and Android clients.
  - A proof of concept was run wherever a finding says "executed". Timings are on this Mac under load, so they vary by about 2×.
- **Limits:** no production access, no deploy, no secret, no model call and no network. PGlite is the only database. The iOS simulator is still blocked (B1), so iOS changes are proven by a build only.

## Summary

| Severity | Count | Ids |
| --- | --- | --- |
| Critical | 0 | |
| High | 2 | P1-H1, P1-H2 |
| Medium | 3 | P1-M1 to P1-M3 |
| Low | 16 | P1-L1 to P1-L16 |
| Info | 11 | P1-I1 to P1-I11 |

- **Fixed in this batch** (commits below):
  - both high findings: P1-H1 and P1-H2;
  - two mediums: P1-M1 (both sides) and P1-M2 (the iOS half);
  - four lows whose fixes were a few lines with a clear test: P1-L9, P1-L10, P1-L11 (argument parsing) and P1-L2.
- **Commits:** the review `1226323c`; P1-H1 `d8dee72b`; P1-H2 `d72ae9ed`; P1-M1 `74945caf`; P1-L9, P1-L10 and P1-L11 `c3648046`; P1-M2 and P1-L2 (iOS) `a4cfed76`; the red-team tests and the document corrections in the final S2-18 commit.
- **Proof:** BE 1533/1533 (22 new: 21 in `inbox-redteam`, 1 shared vector); `deno check` clean on every entry point; iOS build-for-testing succeeds with `ClearlistSafari` and `ClearlistShare` (the iOS tests await B1).
- **No database change was needed in S2-18.** No finding in SQL was high or critical, and the cheap SQL fixes would have changed fixtures that many tests share (P1-L13). So there is no `20261218130000_inbox_security_p1.sql` and no ROLLOUT line; that name stays unused. The SQL lows went into `20261218130100_inbox_p1_lows.sql` (S2-22, below).
- **Follow-up batch S2-22** closes the open lows except P1-L4 and P1-L5 (Android, A-04), P1-L8 and P1-L14 (owner decisions) and P1-M3. Backend: `20261218130100_inbox_p1_lows.sql` (ROLLOUT step A, forty-fifth file), `inbox-worker` (`handler.ts`, `reconcile.ts`), `inbox-preflight.sh` and `inbox-rollout.md`; tests in `inbox-p1-lows.test.mjs`, `inbox-reconcile.test.mjs` and `inbox-deploy-scripts.test.mjs`. iOS: `ServicesInboxReconcile`, `ServicesInboxApplier`, `ServicesInboxUploader`, `ServicesInboxStore`, `ServicesInboxExport`, `ServicesInboxAppCapture`, `ViewsInboxCapture`, `AppIntentsSaveToClearListIntent`, `ServicesListAlerts`, `ServicesSupabaseManager`, `ServicesInboxOutbox` and the Safari, share and intent captures; tests in `InboxReconcileApplyTests`, `InboxUploaderTests`, `InboxStoreTests`, `InboxExportTests`, `InboxOCRTests`, `ListAlertsTests`, `SafariHandlerTests` and `SaveToClearListIntentTests` (awaiting B1).
- **The release gate's four conditions** (BRIEF §5) hold on the fixed code; see "The gate's four conditions".
- **Regression tests:** `supabase/tests/inbox-redteam.test.mjs`. It holds the cross-tenant, billing, injection, rule-bypass, reconcile-hijack, export and delete-scope, and parser-bomb cases, plus one test per fix.

| Id | Severity | Area | Title | Status |
| --- | --- | --- | --- | --- |
| P1-H1 | High | Worker, reconcile | Shared text full of whitespace stalls the worker before any model call (S1-H1's class) | Fixed (S2-18) |
| P1-H2 | High | Worker, adapters | A shared page's JSON-LD makes the adapters quadratic (S1-H1's class) | Fixed (S2-18) |
| P1-M1 | Medium | Notifier, checks | A trip with one far-future plan stalls the notifier (and the Heads Up sheet) | Fixed (S2-18), TS and Swift |
| P1-M2 | Medium | iOS, Android | The smart-filing switch is shared by every account on a device and survives sign-out | iOS fixed (S2-18); Android to the lead |
| P1-M3 | Medium | Retention | Extracted fields, quotes and action payloads survive the body purge | Open: owner decision (fact 3) |
| P1-L1 | Low | iOS, server | The reconcile writer trusts plan ids beyond the target's own | Fixed on iOS and the server (S2-22) and on Android (S2-19) |
| P1-L2 | Low | iOS | Titles are clipped by grapheme, but the server counts code points | Fixed (S2-18) |
| P1-L3 | Low | iOS | Delete and `forget` don't stop uploads already in flight | Fixed (S2-22) |
| P1-L4 | Low | Android | A previewed original can outlive the preview and the account | Open: Android (lead) |
| P1-L5 | Low | Android | A capture key is registered at every sign-in, Smart Inbox off or on | Open: Android (lead) |
| P1-L6 | Low | iOS | In-app capture checks sizes late and can leave temporary copies | Fixed (S2-22) |
| P1-L7 | Low | iOS, push | A push token stays with the old account after a forced or offline sign-out | Fixed (S2-22): re-keyed at the next signed-in launch or sign-in |
| P1-L8 | Low | iOS | "Save to ClearList" runs from the Lock Screen | Open: owner decision |
| P1-L9 | Low | ICS | A huge `DURATION` throws, and the calendar goes to the model, charged | Fixed (S2-18) |
| P1-L10 | Low | Model replies | The reply's fence strip is quadratic | Fixed (S2-18) |
| P1-L11 | Low | Deploy scripts | An option given last loops forever; credentials on argv; a Vault literal | Fixed (loop S2-18; argv and Vault S2-22) |
| P1-L12 | Low | Worker secrets | Nothing stops the cron secret equalling the kick secret | Fixed (S2-22) |
| P1-L13 | Low | SQL | A service-role writer can store `approved` with policy `review` | Fixed (S2-22), in the writer |
| P1-L14 | Low | Reconcile | The "keyed" reference hashes have no key | Fixed (20 Dec 2026, owner's choice): HMAC under `INBOX_REF_KEY` |
| P1-L15 | Low | Notifier | Only the first 200 owners by id are ever notified | Fixed (S2-22) |
| P1-L16 | Low | Safari, intents | Guest-mode captures are kept on the device and never sent | Fixed (S2-22): refused, and any left are purged |
| P1-I1 to P1-I11 | Info | | See "Information" | |

## High

### P1-H1. Shared text full of whitespace stalls the worker before any model call

- **Location:**
  - `_shared/inbox/prompts.ts:167`, the third `SUSPECT` pattern, `/^\s*[[(<]?\s*(?:system|…|ai)\s*[\])>]?\s*:/iu`. The two `\s*` on either side of an optional bracket split a run of whitespace every possible way.
  - `_shared/inbox/reconcile.ts:55`, `LABELLED_REF`, `…(?:[:#]|\bno\.)\s*#?\s*([A-Za-z0-9]…`. The same shape after the label.
- **Why it runs on raw text now:** S2-03 and S2-20 call `suspectLine` on raw, uncleaned lines: in `changeCues` (`schemas.ts:804`) and in `scanReferences` (`reconcile.ts:74`). Both run in reconciliation's preflight (`reconcile.ts:399`, `:405`). The worker calls that before the paid step (`pipeline.ts:599`), so before any model call, any charge and any consent-gated step. It runs again after extraction.
- **Proof (executed):**
  - The real `reconcile()` preflight on 99,999 spaces and an "x" took 12.8 to 15.0 s.
  - `changeCues` on 30,000 spaces took 3.6 s, `suspectLine` 4.1 s, and `printedReferences("booking:" + 30,000 tabs)` 4.4 s. The growth is quadratic: `suspectLine` took 65 ms at 10,000, 246 ms at 20,000 and 1.0 s at 40,000.
  - A 100 ms timer was starved while it ran: the event loop was blocked.
- **Amplifier:** a `text/plain` file with no sidecar becomes the input's text whole, up to 10 MB (`adapter.ts:63`). One line of 1 MB of whitespace extrapolates to about 11 minutes a call.
- **Why it matters:** as S1-H1. An instant pass runs 5 jobs side by side (`pipeline.ts:863`). The Edge limit kills the whole pass, the attempts are used, and the other users' jobs claimed with it are dead-lettered after 5 such passes. Any consenting account can share such a text, 60 an hour, at no cost. Cross-tenant availability and lost imports: high.
- **Fix:**
  - Each bracket and each `#` now owns the whitespace after it: `/^\s*(?:[[(<]\s*)?(?:system|…|ai)\s*(?:[\])>]\s*)?:/iu` and `\s*(?:#\s*)?`.
  - Both match exactly what the old patterns matched (reviewer A compared them on 200,000 random lines with no difference). The new patterns are linear: 1 MB takes about 2 ms.
- **Test:** `inbox-redteam.test.mjs`, "P1-H1":
  - the preflight on six hostile shapes of 100,000 characters (spaces, tabs, a label and tabs, `#` and spaces, a bracket and spaces, ten long lines) must finish within 1 s each, and so must `changeCues`, `printedReferences` and `suspectLine` alone. The old code failed: 4.7 s for the spaces at 60,000 characters;
  - the old and new patterns must agree on a corpus of edge cases (bracketed roles, `#` references, no-colon lines).

### P1-H2. A shared page's JSON-LD makes the adapters quadratic

- **Location:**
  - `_shared/inbox/adapters/jsonld.ts:33`: `clean()` runs `/<[^>]*>/g` over the whole value before cutting it at 300 characters. It is called on every node's `name` and on the booking, receipt, invoice and place fields.
  - `_shared/inbox/adapters/recipe.ts:11`: the same pattern, with no cut at all.
  - `_shared/inbox/recipe-jsonld.ts:58`, `formatISODuration`: `/(\d+)H/` and `/(\d+)M/`, unanchored, over a recipe's `prepTime` and `cookTime`.
  - S1-14 fixed the HTML scan (S1-H1), but these run after it, on the values the JSON-LD carries. `recipe.ts` and `formatISODuration` date from S1-09 and S1 missed them; `jsonld.ts` is S2-10.
- **When it runs:** the worker fetches a shared link's page, then the router runs every adapter on its JSON-LD before any model (`router.ts:132`), uncharged. The finaliser runs some of them again.
- **Proof (executed, the real `extractStructured` and `ALL_ADAPTERS`):**
  - A 64 KiB page took 2.1 s. One Event named `<` 262,144 times took 60.7 s. A 1 MiB page of four such blocks took 329.6 s.
  - `formatISODuration("PT" + "1" × 64,000)` took 18.8 s, and × 256,000 took 393 s.
  - Here: `clean("<" × 30,000)` took 2.3 s and `formatISODuration("PT" + "1" × 30,000)` 5.7 s.
- **Why it matters:** as P1-H1, and any user can share any link. Cross-tenant availability: high.
- **Fix:**
  - A linear `stripTags` (`jsonld.ts`, used by `recipe.ts` too) finds `<` and `>` with `indexOf`. An unclosed `<` ends the scan, as the regex left it.
  - `formatISODuration` reads each unit's digits by walking back from its letter.
  - Each gives exactly what its regex gave (checked against the old regexes on random strings in the test). A digit run longer than 15 digits (past a double's exact range) now reads as no value: the old code printed "1e+21h" for 22 digits, and iOS gives nil.
- **Test:** `inbox-redteam.test.mjs`, "P1-H2": hostile values of 256 KiB (`<` repeated, `<a` repeated, a duration of 256,000 digits) through `clean`, `formatISODuration` and every adapter (a Thing, a Recipe, an Event and a Restaurant) must each finish within 1 s, and the new functions must agree with the old regexes on 3,000 random strings each. The old code failed every timing test, already at 48 KiB.

## Medium

### P1-M1. A trip with one far-future plan stalls the notifier and the Heads Up sheet

- **Location:** `_shared/inbox/checks.ts:282-290`, and the same loop in `ios/Clearlist/UtilitiesInboxChecks.swift:394-405`. The "night with no stay" check walks every day from a trip's first plan to its last. It then finds the end of the first run with `nights.includes(runEnd + 1)` in a loop, which is quadratic in the number of empty nights.
- **Reachable:** a plan's `day_date` may be as late as 9999-12-31 (`trips.sql:56`). The check covers trips shared *with* the owner (`inbox_notify_context`), so any member of a shared trip can add the far plan.
- **Proof (executed, `proactiveForOwner`):** a hotel plus one far plan took 0.52 s for 200 years, 2.0 s for 400 and 8.1 s for 800. 2026 to 9999 extrapolates to about 13 minutes.
- **Impact:**
  - The notifier runs in every instant pass's notify step over up to 200 owners, in order. The pass is killed, so the owners after the attacker get no digest or urgent alert.
  - The jobs of the pass are already complete by then, which is why this is medium and not high.
  - On iOS the same loop runs on the main actor when the inbox sheet opens (`ViewsInboxHeadsUp.swift:45`). A shared trip can therefore freeze another member's app (not run on a device: B1).
- **Fix (both sides, the same rule):**
  - The nights check is skipped when the trip spans more than 366 days (`CHECK_LIMITS.nightsSpanDays`). A trip that long has a mistyped date, not a missing hotel.
  - The run's end is found by walking the sorted list.
  - A shared vector pins it: "arrival_gap: a trip over a year isn't walked night by night".
- **Test:** `inbox-redteam.test.mjs`, "P1-M1": a trip from 2026 to 9999 through `proactiveForOwner` must finish within 1 s, and the vector runs in `inbox-checks.test.mjs` and on iOS (`InboxChecksTests`, awaiting B1).

### P1-M2. The smart-filing switch is shared by every account on a device and survives sign-out

- **Location:**
  - **iOS:** `clearlist.inbox.smartFiling` sits in the App Group defaults (`ServicesInboxUploader.swift:25-34`). `InboxStore.forget` (`ServicesInboxStore.swift:197`) didn't clear it.
  - **Android:** `INBOX_SMART_FILING` is backed up (`AppSettings.kt:266`, `:321-325`), and `InboxAccountLifecycle.forget` (`:69-75`) doesn't clear it.
  - **Server:** `smart_filing` only gates auto-filing (`pipeline.ts:459`, `:669`); a submit doesn't need it.
- **Scenario:**
  1. Account A turns Smart Inbox on, then signs out. Account B signs in on the same phone and never opens the Smart Inbox settings.
  2. B shares a PDF, or uses Safari's "Save to ClearList", or runs the Shortcut. Each path saves to the outbox under B's scope (`ServicesInboxSafariCapture.swift:73-75`, `ServicesInboxIntentCapture.swift:70-71`, `ShareViewController.swift:22`).
  3. `foregroundIfEnabled` registers a capture key for B and uploads (`ServicesInboxSettings.swift:181-182`).
  4. If B consented, the model reads it; if not, it is stored on the server as `consent_held`.
- **Impact:** B's content leaves the device without B ever opting in. It stays B's own (no cross-account read), but it breaks the opt-in that BRIEF §5 asks for. The Android restore path carries the switch to a new phone in the same way.
- **Fix (iOS, this batch):** `forget(scope:)`, which runs on every sign-out, forced sign-out, deletion and account switch, now turns the device switch off. It comes back on only from the account's own server settings (`adopt`) or its own toggle.
- **Left (Android, for the lead):** clear `INBOX_SMART_FILING` in `InboxAccountLifecycle.forget`, and make it `backedUp = false`.
- **Recommended (server, later):** `inbox_submit_core` could hold an import whose owner has `smart_filing` off. That needs a wire change (CONTRACT §7 and `API_CONTRACT.md`), so it is not done here.
- **Test:** `InboxStoreTests.forgettingAnAccountTurnsTheDeviceSwitchOffUnlessItStaysSignedIn` (iOS; written, awaiting B1). The build proves it compiles. "Delete Smart Inbox Data" keeps the switch (`forget(scope:keepSwitch:)`): the account stays signed in and its server setting stays on.

### P1-M3. Extracted fields, quotes and action payloads survive the body purge

- **Location:** the body step of `clearlist_inbox_retention_purge` (`20261218120000:1112-1123`) blanks `text_body`, `url` and the names and links in `source`. It leaves:
  - `inbox_extractions.draft` (names, amounts, dates and references as read) and `evidence` (a verbatim quote of the printed line for every field kept);
  - `inbox_actions.payload` and `match` (a link's URL, a receipt's lines, a trip's plans and places);
  - `inbox_typed_drafts.draft`;
  - `inbox_entity_versions.snapshot` (legs, titles and places).
- **Impact:** the claim in `PRIVACY_REVIEW.md` §2 and CONTRACT §16.4 that "the body goes" is true of the import row only. A user's document survives in pieces, quotes included, until the account or "Delete Smart Inbox Data" removes it. Nothing crosses accounts, and deletion on request is complete. This is storage limitation, not access.
- **Why not fixed here:** some of it has a purpose after the import ends:
  - matching reads earlier imports' drafts (`inbox_worker_load`);
  - reconciliation reads the snapshots, for an amendment months later;
  - undo needs the payload.
  
  What to keep, and for how long, is the owner's decision (`PRIVACY_REVIEW.md` open question 8).
- **Recommended:** blank `evidence` and `validation` at the body step (nothing reads them after the import ends). Then decide a separate clock for drafts, payloads and snapshots (for example, the entity's last version plus a year). Fact 3 below states what is kept today.

## Low

- **P1-L1. The iOS reconcile writer trusts plan ids beyond the target's own.**
  - `InboxReconcileWriter.readiness` and `write` (`ServicesInboxReconcile.swift:508`, `:524`) change any `ListItem` or `Receipt` by id. The only gate is a marker for the target action (`ServicesInboxApplier.swift:841`).
  - Nothing checks that the ids are in the target's `new_ids`, or that the list is personal, in scope and not shared. The trip and list matchers do check this (`ServicesInboxApplier.swift:616`, `ServicesInboxApplierMore.swift:202`).
  - The server allows an automatic `trip.update_plans` of times and places when every auto-file gate is open (`reconcile.ts:753-755`). That would change a plan whose trip has since been shared, with no review. It would be an unauthorised shared action.
  - **Today it can't happen:** `thresholdMet` is never passed in production (`inbox-worker/index.ts`), so nothing is filed automatically in Part 1. A server fault, or the user's own `correct` (which pins only `new_ids`, `20261218100200:646-661`), can still repoint the ids.
  - **Fix before auto-file is enabled (iOS and A-05):** in `readiness`, require every id to be in the target's `new_ids` and on a personal, in-scope, unshared list; otherwise send it to review. On the server, `inbox_decide('correct')` should pin `target` and `plans[].id` as it pins `new_ids`.
  - **Fixed (S2-22), iOS and server; Android fixed in S2-19.** Android: `InboxReconcileWriter.readiness` and `write` take the ids the target action's own apply recorded (`InboxAppliedLedger`, through `allowedIds`); any other id, a target never recorded, or a plan on a shared trip goes to review (`NOT_THEIRS`, `NOT_PERSONAL`) and is skipped by the writer. Tests: `InboxReconcileApplyTest` (five new cases).
    - iOS: `readiness` and `write` take the ids the target action's own apply recorded here (`InboxAppliedLedger`, which holds only records this device inserted from the claimed `new_ids`). Any other id, a target this device never recorded, or a plan on a trip that is shared, deleted or another account's backup goes to review with a note, and the writer skips such a plan itself even if the claimed payload differs from the row that was checked.
    - Server: `inbox_worker_write` and `inbox_decide('correct')` refuse an update, a cancellation or a refund whose target is not the same owner's action or whose plan or receipt ids that action did not create (`inbox_action_target_error`); `inbox_reconcile_lookup` answers `origin_ids` and `reconcile.ts` flags `no_target` for any leg outside them. A correction also no longer stores a NULL payload for kinds with no ids to keep (a latent bug the new test found).
    - Tests: `inbox-p1-lows.test.mjs` (worker write, correction, lookup), `inbox-reconcile.test.mjs` (the `reconcile.ts` side) and `InboxReconcileApplyTests` (iOS).
- **P1-L2. Titles are clipped by grapheme on iOS, but the server counts code points.** `InboxSafariPage` takes `prefix(300)` (`ServicesInboxSafariCapture.swift:35`) and `clip500` takes `prefix(500)` (`UtilitiesInboxMultipart.swift:306-309`). 300 flag emoji are 600 code points. **Proof (executed, reviewer B):** the server answers 400 `invalid_envelope`, and the uploader marks both the link and the selection failed. A hostile page can make its own save fail, and so can a long title in emoji or an Indic script. **Fixed:** both clip by Unicode scalars, keeping whole characters (`InboxLimits.clip`, the same rule as `ServerBounds.text`, which the extensions don't build), as Android does (`ServerBounds.kt:392`). Test: `SafariHandlerTests.titlesAreCutByScalarsAsTheServerCountsThem` (awaiting B1).
- **P1-L3. Delete and `forget` don't stop uploads already in flight.**
  - `inbox_delete_my_data` keeps capture keys (`20261218120300:7-8`), and `forget` leaves the background tasks and their `uploads/*.body` files alone (`ServicesInboxUploader.swift:298-318`).
  - An upload that finishes after the delete creates an import holding the document the user just deleted. After sign-out, the body file stays in the App Group until the task ends or the 2-day sweep.
  - **Fix (iOS):** revoke the device's key before calling the delete RPC. In `forget`, cancel the scope's tasks and delete their body files.
  - **Fixed (S2-22):** `InboxUploader.cancelAll(scope:)` cancels the scope's tasks and removes their body files. `forget` calls it, and "Delete Smart Inbox Data" calls it before the server call. A send in a share extension's own session isn't reachable from the app; it ends with its session, and the server-side delete removes what it made once the key is revoked. Tests: `InboxUploaderTests`, `InboxStoreTests`, `InboxExportTests`.
- **P1-L4. Android: a previewed original can outlive the preview and the account.** `InboxOriginals.removeAll()` is never called (`InboxViewModel.kt:44-45`). `release` runs only from the viewer's close button (`InboxSheet.kt:450-453`), and `forget` (`InboxStore.kt:196-205`) leaves `cacheDir/inbox-original`. **Fix (for the lead):** call `removeAll` at launch and in `forget`.
- **P1-L5. Android registers a capture key at every sign-in, Smart Inbox off or on.** `InboxAccountLifecycle.follow` → `ensureRegistered` (`:41-53`); iOS registers only once smart filing is on. Every Android user gets a live submit credential and a `capture_key.registered` event without opting in. **Fix (for the lead):** gate it on `InboxSmartFiling`.
- **P1-L6. iOS in-app capture checks sizes late and can leave temporary copies.**
  - A second Add while photos still load drops them silently, and their temporary copies are never deleted (`ViewsInboxCapture.swift:62`, `:95`, `:172-183`).
  - The scanner makes a `UIImage` of every page before keeping 10 (`:191`, `:225`).
  - OCR runs before the 10 MB check (`ServicesInboxAppCapture.swift:42-44`).
  - The intent writes `IntentFile.data` to a file before any size check (`AppIntentsSaveToClearListIntent.swift:66-68`).
  - The temporary files have the default protection class, and nothing sweeps them at launch.
  - **Fix (iOS):** clean up on every early return, check the size before OCR and before writing, keep 10 pages in the delegate, and sweep `inbox-photo-*` and `inbox-scan-*` at launch.
  - **Fixed (S2-22):** a refused save removes its copies at once; the picker's capture is busy from the first copy (`beginLoading`), so a second Add can't drop files; the photo is size-checked before it is copied, the file before OCR, the intent's data before it is written; the delegate makes images of the first 10 pages only; the copies are written with complete file protection; and a launch sweep removes `inbox-photo-*` and `inbox-scan-*`. Tests: `InboxOCRTests`.
- **P1-L7. A push token stays with the old account after a forced or offline sign-out.**
  - `forgetDevice` runs only from Settings and gives up after 5 s (`ServicesListAlerts.swift:197-211`). The forced sign-out (`ServicesSupabaseManager.swift:905-913`) doesn't call it.
  - The row keeps `user_id = A` (`20261018120000:16-21`), and `inbox_notify_context` sends to it (`20261218120100:48-49`). A signed-out device keeps getting A's "N items need a look".
  - **Bounded:** the payload has no content. B's sign-in moves the token to B (`ON CONFLICT`, `:70-73`), so A's pushes never reach B.
  - **Fix (iOS):** keep a pending unregister and retry it at the next signed-in launch.
  - **Fixed (S2-22):** every sign-out notes the token (`ListAlerts.sessionEnded`) unless Settings already unregistered it; the next signed-in launch or sign-in registers it to whoever is signed in, which moves it, and clears the note (a failed registration keeps it). While nobody signs in the server can't be told, so the bounded exposure (content-free pushes to a signed-out phone) lasts until then. Tests: `ListAlertsTests`.
- **P1-L8. "Save to ClearList" runs from the Lock Screen.** `SaveToClearListIntent` sets no `authenticationPolicy` (`AppIntentsSaveToClearListIntent.swift:19-25`). Anyone holding the locked phone can add items to the owner's inbox through Siri or the Action Button. They go to review, and nothing is read back. **Owner decision:** `.requiresAuthentication` costs a Face ID prompt on a locked phone.
- **P1-L9. A huge ICS `DURATION` throws, and the calendar goes to the model, charged.** `DURATION:P99999999D` (`ics.ts:220`, `isoDay`) and `PT2400000000H` (`:172`) throw `RangeError: Invalid time value`. The router catches it (`router.ts:136`), but the calendar is then read by the model at the sharer's cost, and reconciliation stands down. PARSERS §0 says the parser never throws. **Fixed:** durations over 366 days are read as none, and an end that isn't a valid time is dropped.
- **P1-L10. The model reply's fence strip is quadratic.** `_shared/json.ts:7` strips a closing fence with `/\s*```$/`. **Proof (executed, reviewer A):** a reply holding 32,000 spaces took 3.0 s, and 64,000 (the reply cap) took 18.6 s. Only a model reply reaches it, and output tokens are capped. **Fixed:** `endsWith` plus `trimEnd`, the same result.
- **P1-L11. Deploy scripts.**
  - **Fixed:** `--project-ref`, `--also` or `--since` given last looped forever, because `shift 2` fails under macOS's bash 3.2 (confirmed with an alarm kill). It failed closed, but hung. Each now needs its value (exit 2).
  - **Open (ops):**
    - credentials appear on argv, visible in `ps`: `psql "$INBOX_PREFLIGHT_DB_URL"` (`inbox-preflight.sh:85`) and `secrets set ANTHROPIC_API_KEY=…` (`inbox-rollout.md:28-31`). Use `--env-file` from stdin for the key, and libpq environment variables or a service file for psql;
    - `vault.create_secret('<literal>')` puts the value in the statement, so a failing rerun logs it in the Postgres error log. Set Vault secrets in the dashboard, or with psql's `\bind`.
  - **Fixed (S2-22):** `inbox-preflight.sh` reads the libpq environment (`PGSERVICE`, or `PGHOST` and friends) and the query from stdin, and says that `INBOX_PREFLIGHT_DB_URL` is no longer read. `inbox-rollout.md` sets the Anthropic key through `--env-file /dev/stdin`, and the Vault secrets through `select vault.create_secret($1, '<name>') \bind :s \g` with the value taken from the environment (needs psql 16 or later), so no value is in an argument or a statement. Tests: `inbox-deploy-scripts.test.mjs`. `ROLLOUT.md`'s step B commands use `CLEARLIST_DB_URL` on argv; they are not an inbox script and stay as they are.
- **P1-L12. Nothing stops the cron secret equalling the kick secret.** The split (S2-20) only helps when the two differ: if `INBOX_CRON_SECRET` equals `INBOX_WORKER_SECRET`, the kick secret starts every mode (`handler.ts:103`). Until the cron secret is set, the worker secret starts every mode by design, and preflight only warns. **Fix (S2-16 follow-up):** preflight compares the two digests (never printing them) and blocks on equality. Make the cron secret a blocker before the live model.
  **Fixed (S2-22):** the worker refuses `batch-submit` and `batch-poll` with 503 (and logs the reason without any value) when both secrets are set and equal; instant passes still run. Preflight compares the digests, prints neither, and blocks on equality. The cron secret stays a warning until set, because the one-secret rollout order is still supported; make it a blocker by hand before the live model. Tests: `inbox-p1-lows.test.mjs`, `inbox-deploy-scripts.test.mjs`.
- **P1-L13. A service-role writer can store `approved` with policy `review`.**
  - `inbox_worker_write` accepts any state and policy pair (`20261218100300:209`). The auto-file gate only fires on `policy = 'auto'` (`20261218110200:398`), and the review-only CHECK only refuses `auto` for cancellations and refunds.
  - So `{state: approved, policy: review}` from the service role would reach a device with no person's decision, a cancellation or a refund included.
  - The worker never writes it (`pipeline.ts:541`, `:735` pair `approved` only with `auto`), so this is defence in depth.
  - **Fix (backend follow-up):** in the next `inbox_worker_write` replacement, refuse `approved` unless the policy is `auto`. A table trigger would also catch the many test fixtures that seed approvals as the service role, so the change is wider than it looks.
  - **Fixed (S2-22):** `inbox_worker_write` refuses `{approved, review}` (`invalid_request`). A trigger or CHECK on the table was not used: a person's approval through `inbox_decide` legitimately stores that pair, and so do the fixtures. Test: `inbox-p1-lows.test.mjs`.
- **P1-L14. The "keyed" reference hashes have no key.**
  - `keyedHash` is SHA-256 of a label, the owner id and the value (`reconcile.ts:40-45`). Two owners' hashes differ, so nothing crosses accounts.
  - A booking reference has about 31 bits (6 characters). Anyone with a database copy recovers it in seconds from the hash and the owner id. The same holds for a receipt's merchant, day and total.
  - So the hashes don't keep references private after the body purge, as the docs imply. They are service-role only and never exported.
  - **Fix (owner decision, with P1-M3):** an HMAC with a server secret (`INBOX_REF_KEY`). Every hash would change, so it must ship before the inbox does, or come with a re-key.
  **Fixed (20 Dec 2026, the owner chose to key them before launch):** `keyedHash` is HMAC-SHA256 under the function secret `INBOX_REF_KEY` (label `clearlist-inbox-ref-v2`, at least 32 characters). Without the key it refuses, and `inbox-worker` answers 503 to every call, so nothing is ever hashed the old way. The inbox held no data, so no re-key was needed. Tests: `inbox-ref-hmac.test.mjs` and the updated stored-hash check in `inbox-reconcile.test.mjs`.
- **P1-L15. Only the first 200 owners by id are ever notified.** `inbox_notify_owners` orders by `owner_id` and cuts at `p_limit` (200) before it filters (`20261218120100:62-71`). With more eligible accounts, those with later ids never get a digest or an urgent alert. It isn't a leak, but it does break alerts. **Fix (backend follow-up):** a cursor that rotates, or `ORDER BY` the last notification.
  **Fixed (S2-22):** `inbox_notify_owners` filters to accounts that want a digest or an alert before it cuts at `p_limit`, starts after the last account the previous call returned (`inbox_notify_cursor`, one row) and wraps around, so every eligible account is reached over successive passes. Tests: `inbox-p1-lows.test.mjs`.
- **P1-L16. Guest-mode captures are kept on the device and never sent.** In guest mode (sign-in skipped), the Safari extension, the intent and the share path save under `guest`. The popup says "Saved on device. ClearList sends it when it can.", but nothing ever sends or removes them (`forget` skips guest, `ServicesSupabaseManager.swift:913`). **Fix (iOS, with P1-M2):** refuse captures for `guest`, with a "Sign in to use Smart Inbox" answer.
  **Fixed (S2-22):** the outbox refuses to enqueue for `guest` (`signInRequired`), the Safari extension, the intent, the in-app capture and the share extension answer "Sign in to ClearList to use Smart Inbox. Nothing was saved." (the share extension's old flows for links, text and PDFs are unchanged), and the app removes any guest-scope item left in the outbox at launch. Tests: `SafariHandlerTests`, `SaveToClearListIntentTests`, `InboxOCRTests`.

## Information

- **P1-I1.** The Safari handler ignores unknown keys instead of refusing them (`ServicesInboxSafariCapture.swift:26-27`). Only the extension's own popup can message it.
- **P1-I2.** The page controls the selection, and can select hidden text before the click (`popup.js:9`). The popup doesn't show what it sends. The text still takes the untrusted-document path.
- **P1-I3.** Android applies through its readers, not `validate` (`InboxApplier.kt:556-565`). A receipt quantity is clamped to 1 to 99,999 rather than refused outside 1 to 999 (`InboxPayloads.kt:392-397`). Only a server fault reaches it; iOS refuses.
- **P1-I4.** The export signs a 600 s link for each original, and iOS throws it away (`inbox-api/handler.ts:106-117`). When the gate adds originals to the export (S2-14's decision), download them through the host-pinned fetcher. Old export folders are swept at the next export, not at launch.
- **P1-I5.** `InboxListChoices` and `InboxTripChoices` are global keys that `forget` doesn't clear (`ServicesInboxApplierMore.swift:169`, `ServicesInboxApplier.swift:569`).
- **P1-I6.** The 20 s OCR timeout isn't a hard limit: PDFKit and Vision ignore cancellation (`ServicesInboxOCR.swift:40-51`).
- **P1-I7.** `policy.ts:134` `set()` walks dotted paths without refusing `__proto__`, `constructor` or `prototype`. No caller passes `PolicyInput.edit` yet. Refuse those keys before a device edit path is wired.
- **P1-I8.** `rules.ts:142` `/^ +| +$/g` is quadratic (4.8 s at 100,000), but its input is capped at 200 characters.
- **P1-I9.** `booking.ts:46` `placeOf` recurses without a bound. A `location` nested 120,000 deep throws a stack overflow in 1.3 ms. The throw is caught and harms only the sharer. Add a depth limit of 4.
- **P1-I10.** The Vault kick URL check `^https?://` allows http (`20261218120200:245`). It is the owner's own setting.
- **P1-I11.** The iOS recipe importer has the same ISO duration regexes as P1-H2 (`ServicesRecipeImportService.swift:273`, `:277`). It runs on the device, on the user's own import, so it is not cross-tenant. Port the linear reader when the file is next touched.

## The four facts PRIVACY_REVIEW and RUNBOOKS left as "(check)"

Answered from the code; both documents are corrected in this batch.

1. **Which RPC records consent withdrawal?**
   - `public.inbox_revoke_consent()`, authenticated (`20261218100000:601-619`). It sets `inbox_settings.consent_revoked_at` and writes the event `consent.revoked`. `consent_at` stays as the record of when consent was given. The iOS Settings section calls it (`ServicesInboxSettings.swift:80`).
   - From then on, `clearlist_ai_call_begin` refuses every new model call (`consent_required`).
   - A batch already sent to the overnight lane can't be recalled from the provider. When its result is read, the worker finds no consent, so the import is held `consent_held` with no action and no charge. The call's cost still counts against the month (`batch.ts:resolve`, `pipeline.ts:675`, `policy.ts` `decide`).
2. **Does any model request carry the owner id, or any identifier?**
   - **No owner id, device id, capture key, import id or account detail.** The request body is built only from `buildPrompt` (`prompts.ts:286-293`) and the task's schema: the model name, a constant system prompt, one user turn, the output format and `max_tokens`. The headers carry the API key and the API version only (`model.ts:240-242`). No `metadata` field is sent.
   - **The one identifier:** in the overnight lane, each Message Batches request has `custom_id` = the job's id, a random server UUID that names nothing outside the database (`model.ts:273`, `batch.ts:70`).
   - **Content can still identify the person:** whatever the shared document prints (a name on a booking, an address on a receipt), and the share's title and URL.
3. **Do extracted fields survive the body purge?** Yes (P1-M3). The body step blanks the import's text, URL and source names and links only. It keeps:
   - the extraction (`draft`, and `evidence` with a verbatim quote per field);
   - the action payloads and `match`;
   - typed drafts and the entity snapshots;
   - the keyed hashes (P1-L14), the content hash, the events (365 days) and the ledger.

   They go with "Delete Smart Inbox Data" or account deletion.
4. **What exactly is sent to the AI provider?** Only after consent, and only for an item the rules could not read. A JSON-LD page, an ICS file, a plain link, a duplicate and a reconciliation the rules settle send nothing.
   - **Classification, when the rules can't tell the domain and there is no one-pass guess:** an excerpt of at most 2,000 characters. Suspect lines are removed, and contact details, links and ids are blanked (`minimalText`).
   - **Extraction or a one-pass read:** one `document` block titled "Shared content", marked untrusted. It holds:
     - "Title:" (the share's title);
     - "Link:" (the shared or source URL);
     - the item's cleaned text: a text item's body, a file's sidecar (the device's PDF text or OCR), a `text/plain` file's own text, or a fetched page's text.

     It is cut at a line boundary, at most 10 pages. When a file has no text, the file's bytes go instead, as a base64 PDF document or JPEG or PNG image, within the cost ceiling.
   - **Then a fixed instruction:** the capture's local date, its IANA time zone and the device locale, each validated before interpolation (`prompts.ts:273-284`).
   - **Before a large request:** a `count_tokens` call with the same model, system prompt and messages.
   - **A change notice the rules couldn't read:** one small `routeChange` call on the same item.
   - **The overnight lane:** the same parameters, as one request in a Message Batches call.
   - **Never sent:** the person's other imports, their trips, lists, receipts, rules, match results, shared trips, or anything from another account.

## The gate's four conditions (BRIEF §5)

### 1. No new high or critical findings

Two highs were found (P1-H1 and P1-H2), both the S1-H1 class of an event-loop stall that takes other users' jobs down with it. Both are fixed, and their tests fail on the old code. A sweep of every regex and parser added since S1-14 (reviewer A, executed) found no other super-linear pattern over attacker text. The ones that remain are bounded by a short cap (P1-I8), or need a model reply (P1-L10, now fixed).

### 2. No cross-tenant reads or writes

- **Owner derivation, re-checked for every new definer:**
  - client RPCs take the owner only from `auth.uid()`: the rules, the entity history, consent resume, dismiss, the export, notify preferences and `inbox_delete_my_data`;
  - service RPCs take it only from what the caller authenticated: the job under its lease (`inbox_reserve_for_job`, `inbox_worker_write_drafts`), the import row (`inbox_reconcile_*` check that the import is the owner's, `FOR UPDATE`), or the JWT in `inbox-api` (`inbox_export_for`, `inbox_import_original`, `inbox_kick_allowed`).
- **A catalog-wide test** (`inbox-redteam`, "every inbox function") pins:
  - `anon` executes none of the functions;
  - `authenticated` executes exactly the client list;
  - every `SECURITY DEFINER` function has an empty `search_path`;
  - every inbox table has RLS on and the restrictive "active account" policy.
- **The adversarial cases run on PGlite with two accounts:**
  - B's rules, history, dismiss, export and delete never touch A's rows;
  - B's import holding A's booking reference never finds A's entity;
  - a reconcile record naming A's entity under B is `not_found`.
- **Push:** devices are selected by `user_id = owner` (`inbox_notify_context`). The forced sign-out gap (P1-L7) sends A's content-free pushes to a signed-out device, never to B.

### 3. No duplicated financial records

- **The ledger's unit is the import** (`clearlist_ai_tasks` unique on `feature, unit_ref`). A replay, a rerun, a consent resume, a quota resume and an operator requeue all reserve the same row in place. The red-team test replays a capture, asks for a consent resume twice and requeues a finished job, and counts one task, one charge and one model read. The same content in two accounts is read and charged once in each, and is never a duplicate of the other's (which would be an oracle). The service role itself can't reserve one account's import for another (`invalid_request`).
- **On the device,** a receipt, expense or bill is made under the server's id and never overwritten. A reconciling repeat is a `duplicate` with no action. A refund line has its own server id and is applied once (`ServicesInboxReconcile.swift:557-562`).
- **Draining another user's quota** needs that user's credential. Tasks are reserved for the import's owner only, and the per-key daily cap (20) bounds a stolen key.

### 4. No unauthorised external or shared actions

- **External actions:** nothing books, pays, messages or invites. External items are suggestions only (`policy.ts`, `external_action`).
- **Cancellations and refunds** are never automatic. The worker always proposes them (`reconcile.ts`), the CHECK `inbox_actions_review_only` refuses `auto` for them, and the device asks before applying (`ViewsInboxReconcile.swift`). P1-L13 records the SQL gap a faulty service writer could use.
- **Rules can't lift a gate.** `decide` applies every hard gate before a rule is read, and a rule can only hold an item back or set a link's `list_hint`. A dismissal rule never dismisses. The red-team test drives `decide` with an automated explicit rule against each gate.
- **Shared targets** always go to review on the server (`shared_target`) and on the device (the matchers exclude shared lists). The one latent path is P1-L1, an automatic update of a since-shared trip. It is closed while `thresholdMet` is off, and must be fixed on both clients before auto-filing ships.

## Checked and sound

- **Learned rules:**
  - evidence comes only from the owner's own session (`inbox_rule_evidence_hook`: `auth.uid()` must be the action's owner). The worker, the policy, auto-approval, claims and acknowledgements never teach;
  - a dismissal teaches only from a deterministic reading, and an undo never supports;
  - every rule RPC locks by `(rule, owner)` (`clearlist_inbox_rule_lock`), and another account's rule is `not_found`;
  - the only learnable field is a link's `list_hint`, checked for length and control characters;
  - since S2-20 the URL scope reads `source_url` too (`20261218120200`), still from the owner's own import.
- **Reconciliation:**
  - the lookup and the record are owner-scoped in the query (`r.owner_id = p_owner`, `e.owner_id = p_owner`) and by same-owner foreign keys;
  - an action named in a record must be the import's own;
  - a numbered relation needs its base version (`stale_entity`), so two imports can't both move an entity;
  - the history RPC serves no hash, reference or snapshot;
  - the hashes include the owner id, so the same reference in two accounts never matches.
- **Lazy reservation and caps:**
  - `inbox_reserve_for_job` reserves under the job's lease for the import's owner only, with the per-account lock, the monthly tasks, the money cap and the lane fallback;
  - `clearlist_ai_call_begin` still refuses a call without a reserved task;
  - the per-key cap counts released tasks too;
  - `inbox_resume_consent_held` requires consent and queues without reserving;
  - S2-20's `inbox_requeue_dead` no longer reserves eagerly.
- **Ops:**
  - every operator function (`inbox_set_flag`, `inbox_set_breaker`, `inbox_recall_auto_approved`, `inbox_requeue_dead`, the dashboard, the purge pair, `inbox_export_for`, the notify functions) is service-role only, logs the actor and a reason code, and never content;
  - the auto-file gate trigger holds an automatic approval written under a lease whenever the flag, the opt-in or a domain pause says no;
  - **recall:** `more` is true when a call stopped at its 1,000-row cap; run it again until `more` is false (now stated in RUNBOOKS 4).
- **Retention, export and delete:**
  - `inbox_delete_my_data` deletes only `auth.uid()`'s rows and queues only objects under the caller's own prefix (`starts_with(name, uid || '/')`);
  - the export is built from `p_owner` in every subquery, and its signed links are built from the JWT's id, never from the page;
  - links live 600 s; the API logs only a status and a code, and the iOS file is written with complete protection and removed when the share sheet closes;
  - the retention pass, the purge claim and the orphan sweep act only on paths the server built (`<owner>/<import>/<attachment>`).
- **Notifications:**
  - the payload is a count from 1 to 999, the kind, and one import's UUID for a single urgent alert (`notify.ts:68-85`);
  - the device parses `importID` as a UUID and opens the inbox (`ServicesInboxNotify.swift:127-131`);
  - dead tokens are forgotten, and accounts being deleted are skipped;
  - the APNs key and JWT are never logged.
- **Safari:**
  - MV3 with `activeTab`, `scripting` and `nativeMessaging` only: no host permission, content script or `externally_connectable`;
  - the injected function runs on the click, in the isolated world of the main frame, and reads only `location.href`, `document.title` and the selection (`popup.js:8-10`);
  - the native handler type-checks each field, allows http or https URLs of at most 2,048 characters, a selection of at most 20,000 characters and a 400 KiB text, never logs, and never claims a server receipt.
- **App Intents and the in-app capture:**
  - at most 10 items, files streamed under a 10 MB cap with a type allow-list, the temporary copy removed in `defer`;
  - the OCR sidecar is at most 50,000 characters and 40,000 encoded bytes, checked again at upload, with at most 40 text pages and 5 scanned pages.
- **Parsers (reviewer A, executed):**
  - `ics.ts` has no recursion and caps text and lines before parsing. 697 events in 97 KiB took 8.5 to 24 ms, and 4,000 nested BEGINs 2.1 ms;
  - `structured.ts` is unchanged since S1-H1: a 1 MiB scan takes 20 ms;
  - the JSON-LD walk stops at depth 4 and 200 nodes; lookups use `Object.hasOwn`, and no prototype is polluted after a hostile page;
  - `prepareSource`, `classifyByRules`, `scanSensitive` and every text adapter take at most 65 ms on seven hostile 100,000-character shapes.
- **Worker secrets:**
  - both secrets are compared as SHA-256 digests with both comparisons always run (`handler.ts:57`, `:103`);
  - once the cron secret is set, the kick secret gets 403 for the batch modes;
  - `inbox-cron.sql` holds no value.
- **Batch results** are keyed by `custom_id` into a map and read only by the worker's own job ids. Nothing from a model reply becomes an id, a key or a path.
- **Deploy scripts:**
  - `bash -n` passes, and the default is a dry run;
  - `--apply` needs a valid ref, a clean tree, an expected branch and the ref typed back at `/dev/tty`; without a terminal it refuses, and no environment variable bypasses it;
  - there is no `set -x`, and no secret is echoed;
  - the staged copy is linked to the ref given, so an unlinked checkout can't push elsewhere.
- **Android (A-01 to A-03):**
  - **Capture key:** sealed with a Keystore AES-256-GCM key in `noBackupFilesDir`, with no plaintext fallback.
  - **Backup:** the outbox is excluded from backup.
  - **Logging:** no `Log` calls in the inbox code.
  - **`ShareActivity`:** takes only `content:` URIs, refuses the app's own authorities, and limits a share to 10 items.
  - **Payload check:** closes keys and checks owner keys to depth 8. The claim answer is checked.
  - **Forgetting:** sign-out, forced sign-out, account switch and deletion all forget (but see P1-M2, P1-L4 and P1-L5).
  - **Originals:** fetched over https from the project's own host only.

## Not verifiable here

These need staging or a device (B1, B2, B3, B6):
- real concurrent reservations, reconcile records and deletions;
- the Edge CPU limit that kills a stalled pass (P1-H1, P1-H2 argue from S1-H1's measured behaviour);
- APNs delivery and token moves between accounts (P1-L7);
- the Safari extension and the intents on a device;
- every iOS test added since S1-15b (B1).

## For the lead

- **Android (A-04, A-05):** P1-M2 (clear and stop backing up the smart-filing switch), P1-L4, P1-L5 and P1-I3. P1-L1 applies to A-05's reconcile writer too.
- **iOS follow-up:** P1-I4 to P1-I6 and P1-I11 (P1-L1, L3, L6, L7 and L16 were fixed in S2-22). P1-L8 needs the owner's decision.
- **Backend and ops:** nothing open (P1-L1 server half, L11, L12, L13 and L15 were fixed in S2-22).
- **Owner decisions:** P1-M3 and P1-L14 (what derived data to keep, and keyed hashes), and P1-L8.

# Smart Inbox Part 1: owner actions

Every action that needs the owner, in one list. None of them stopped Part 1 from being built: it uses recorded model replies, the defaults below, and compile-only iOS verification. Agents never ask for secrets in chat and never commit them.

**Status at the Part 1 gate (S2-19, 18 December 2026).** Every blocker is still open, and each is waiting on the owner. The full ordered list, with what each unblocks, is `OWNER_CHECKLIST.md`; the effect on each criterion is in `ACCEPTANCE.md`.

| # | Status | Waiting on |
| --- | --- | --- |
| B1 | open | `sudo xcodebuild -runFirstLaunch` at the Mac (checklist 1). 14 groups of iOS tests are written and have never run, and so are the S2-19 corrections (the 3.13 expectation) |
| B2 | open | ten device checks on an iPhone (checklist 4); nothing has run on a device |
| B3 | open, optional | a staging project (checklist 2) |
| B4 | open | the $20 benchmark budget and the key in the shell (checklist 3); `BENCHMARK.md` is simulated |
| B5 | open | Keychain sharing check, the Safari App ID, APNs production (checklist 5 to 7) |
| B6 | open | seven separate production approvals (checklist 19 to 27); nothing is deployed |
| B7 | open | privacy wording and labels (checklist 8); review material is `PRIVACY_REVIEW.md` |
| B8 | open | D1 to D8 (checklist 9 to 16); defaults apply meanwhile. The three security decisions P1-M3, P1-L14 and P1-L8 are in checklist E2 |

| # | Action needed | What it unblocks |
| --- | --- | --- |
| B1 | **Simulator first launch.** At the Mac, run `sudo xcodebuild -runFirstLaunch` (it needs the admin password; Xcode 27.3 needs CoreSimulator 1215.3). Then run `bash ios/scripts/check.sh` once with `SIMULATOR_UDID` set to an iPhone 17 Pro on iOS 26.5, and once with an iPhone 18 Pro on iOS 27.2 (`HANDOFF.md`). | Every iOS unit and UI test the batches write (listed in `PROGRESS.md`); `ACCEPTANCE.md` rows marked IOS-T. |
| B2 | **Physical-device checks** on an iPhone with a development build. The checks are listed below this table; record each result in `PROGRESS.md`. | `ACCEPTANCE.md` rows marked DEV; the release gate (brief §5). Simulator evidence never counts. |
| B3 | **Staging project (optional).** Create a Supabase staging project and run `supabase login` on the Mac, so an agent can deploy there; give no keys in chat. Without it, "staging" means PGlite tests plus `deno check`. | Real Storage, pg_cron and pg_net, the Edge runtime and real concurrency, and the signed-URL time limit, before production. |
| B4 | **Benchmark budget.** Approve a cap for real model calls (proposed: **$20**, enforced by the harness). Put `ANTHROPIC_API_KEY` in the Mac's shell environment yourself. Estimate, from 80 fixtures × 3 trials, with every call at the per-task ceiling: about $11 on Sonnet 5.5 (standard plus batch) and under $1 on Haiku 5.5. | S2-15 measured cost and quality; the typical (20-task) and worst-case (40-task) cost report; threshold calibration; enabling auto-filing (D6); confirming the model choice (D5). |
| B5 | **Apple Developer portal.** See the details below this table. | Installing the Safari extension on a device; Keychain sharing on a device. Builds don't need it, since they run with `CODE_SIGNING_ALLOWED=NO`. |
| B6 | **Production deploy approvals.** Each needs a separate yes; nothing is deployed until then. See the list below this table. | Production rollout only. |
| B7 | **Privacy wording review.** Approve the consent sheet text, the Privacy Policy update, the App Store privacy answers and the privacy manifests. S2-17 drafts all of these in `PRIVACY_REVIEW.md` as review material, not legal certification. | Turning AI processing on for anyone who isn't a tester; the brief §5 privacy gate. |
| B8 | **Commercial and product decisions.** Each has a default, so the build doesn't wait; the defaults change no existing charge. See the list below this table. | Shipping the ledger to users (D1–D4, D8); auto-filing (D6); model choice (D5); retention (D7). |

**B2 device checks:**
1. Share, then ClearList, in two taps, from Files (PDF), Photos (screenshot, several photos), Safari (URL) and Mail (PDF attachment).
2. Offline capture, then later upload.
3. Capture while locked (after first unlock).
4. An expired session or revoked key: the item stays "Saved on Device", then sends.
5. An upload that completes after the app has been force-quit.
6. App Intents through Siri, Shortcuts, the Action Button, Back Tap and the Lock Screen.
7. The Safari extension.
8. The VisionKit scanner.
9. APNs urgent alert and digest.
10. VoiceOver and the largest text size in the inbox sheet.

**B5 portal items:**
1. Keychain sharing should need no new entitlement: the capture key uses the existing App Group `group.com.mwbm.Clearlist` as its access group. If signing rejects that, add Keychain Sharing (`$(AppIdentifierPrefix)com.mwbm.Clearlist.shared`) to the app and to ClearlistShare.
2. For the Safari Web Extension (S2-08), register the App ID `com.mwbm.Clearlist.SafariExtension` with that App Group, or sign into Xcode once with automatic signing so it creates the ID. The target builds in the Part 1 gate with `CODE_SIGNING_ALLOWED=NO`.
3. Before release, use APNs production (`aps-environment` is `development` today).

**B6 deploys, each approved separately:**
1. The fourteen inbox migrations, `20261218100000_inbox_core` through `20261218130100_inbox_p1_lows`, through `supabase/ROLLOUT.md` (corrected at S2-19; the earlier range ended at `100500`, which was never the whole list).
2. The `inbox-private` bucket: no separate step, the core migration creates it; confirm it afterwards.
3. The Edge functions `inbox-ingest`, `inbox-api` and `inbox-worker`, and their secrets (including `INBOX_CRON_SECRET`, and the FCM secrets for Android pushes).
4. Enabling pg_net, a Vault secret and the worker cron schedules.
5. The ops caps values (`usd_per_gbp`, the daily and monthly global spend caps).
6. Tester grants.
7. Turning the flags on (`ingest`, `ai`, then per channel and domain; `auto_file` last).

No CloudKit schema deploy is expected, since Part 1 adds no SwiftData model.

**B8 decisions, with their defaults:**
- **D1, pool the meters:** should receipt scans and trip-ai share Pro's 40 tasks? Default: separate meters, with today's charges unchanged.
- **D2, what a task is:** default, one AI-processed item, charged only on success.
- **D3, Free tier:** default, 4 tasks in any lane, with a 12p spend cap.
- **D4, currency:** the `usd_per_gbp` rate used for caps.
- **D5, model:** Sonnet 5.5 only (default), or Haiku 5.5 first with escalation.
- **D6, auto-filing thresholds:** auto-filing stays off until they are set.
- **D7, retention of originals:** default 30 days, with 0, 30 or 90 offered.
- **D8, holding imports:** default 45 days, released at the month reset.

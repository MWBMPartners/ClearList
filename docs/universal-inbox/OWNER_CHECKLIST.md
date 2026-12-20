# Smart Inbox owner checklist

Status: updated by the Part 1 gate (S2-19; first draft S2-17). Built from `BLOCKERS.md` (B1 to B8, the owner's list) and `PROGRESS.md` (device checks, OWNER REVIEW strings, follow-ups). Order: unblock verification, device and portal checks, privacy, decisions, deploy approvals, flags, later work. Each item gives the action, why it matters, and what it unblocks. Agents never ask for secrets in chat and never commit them (`BLOCKERS.md`, preamble).

## A. Verification

1. **Unblock the simulator (B1). DONE on 19 Dec 2026:** the owner ran it, and `check.sh` now runs for real. On 20 Dec a full run on an iPhone Air with iOS 26.5 passed all 2470 unit tests and the UI suite; a run on an iPhone 18 Pro with iOS 27.2 is still to do (it was stopped when the disk filled on 20 Dec). Run `sudo xcodebuild -runFirstLaunch` at the Mac (it needs the admin password). Xcode 27.3 needs CoreSimulator 1215.3; PROGRESS records 1174.21 on this machine. Then run `SIMULATOR_UDID=<iPhone 17 Pro, iOS 26.5> bash ios/scripts/check.sh`, and again with an iPhone 18 Pro on iOS 27.2 (`HANDOFF.md`).
   - *Why:* no iOS test written in the Smart Inbox batches has run. PROGRESS lists 12 batches waiting on the simulator.
   - *Unblocks:* those unit and UI tests, and the IOS-T rows of `ACCEPTANCE.md`.

2. **Staging project (B3, optional).** Create a Supabase staging project and run `supabase login` on the Mac. No keys in chat.
   - *Why:* without it, "staging" means PGlite plus `deno check`. Nothing has yet run real Storage policies, pg_cron, pg_net, the Edge runtime, real concurrency or the signed-URL time limit (PROGRESS, "What the new tests prove" and "Risks"; SECURITY_REVIEW_S1, "Not verifiable here").
   - *Unblocks:* the storage policy check (SECURITY_REVIEW S1-I4), the storage headers check (S1-L3), the sweep deadlock check (S1-L10), a restore drill (RUNBOOKS 12), and staging tests before each production step (ROLLOUT).

3. **Approve the benchmark budget (B4).** Approve a $20 cap for real model calls (the proposed figure, enforced by the harness). Put `ANTHROPIC_API_KEY` in the Mac's shell yourself. Set a monthly spend limit on that key's own Anthropic workspace (ROLLOUT, "Anthropic spend limit"; `inbox-rollout.md`).
   - *Why:* the estimate is about $11 on Sonnet 5.5 (standard plus batch) and under $1 on Haiku 5.5, at the per-task ceiling for 80 fixtures times 3 trials.
   - *Unblocks:* the live run (`INBOX_BENCH_BUDGET_USD=20 ... --live --trials 3 --models sonnet`, BENCHMARK "Running the live benchmark"); measured cost and quality (S2-15); the threshold calibration; the model choice (D5); auto-filing (D6).

## B. Device checks (B2)

4. **Run the ten device checks on an iPhone with a development build, and record each result with its date in `PROGRESS.md`.** Simulator evidence never counts.
   1. Share, then ClearList, in two taps, from Files (PDF), Photos (a screenshot, then several photos), Safari (a URL) and Mail (a PDF attachment).
   2. Offline capture, then upload later.
   3. Capture while locked (after first unlock).
   4. An expired session or a revoked key: the item stays "Saved on Device", then sends.
   5. An upload that completes after the app has been force-quit.
   6. App Intents through Siri, Shortcuts, the Action Button, Back Tap and the Lock Screen.
   7. The Safari extension (see item 6).
   8. The VisionKit scanner.
   9. The APNs urgent alert and the digest.
   10. VoiceOver and the largest text size in the inbox sheet.
   - *Also in the S1-10 row:* the real share sheet and its activation rule, a background upload from the extension, relaunch through `handleEventsForBackgroundURLSession`, a send from a locked device, and the extension's memory and time limits.
   - *Unblocks:* the DEV rows of `ACCEPTANCE.md`, and the release gate (BRIEF §5: physical iPhone checks are mandatory before production).

## C. Apple Developer portal (B5)

5. **Keychain sharing.** First see whether signing accepts the App Group `group.com.mwbm.Clearlist` as the capture key's access group. No new entitlement should be needed. Only if signing rejects it, add Keychain Sharing `$(AppIdentifierPrefix)com.mwbm.Clearlist.shared` to the app and to ClearlistShare.
   - *Unblocks:* the capture key on a device (Keychain sharing between the app and the share extension).

6. **Safari extension App ID.** Register the App ID `com.mwbm.Clearlist.SafariExtension` (the bundle id in the Xcode project) with the App Group `group.com.mwbm.Clearlist`, or sign into Xcode once with automatic signing so it creates the ID. Sign the extension, then enable it in Safari settings on the device.
   - *Unblocks:* the Safari capture (S2-08) on a device, and device check 7.

7. **APNs production before release.** `aps-environment` is `development` today (B5 item 3). Switch to production before release.
   - *Unblocks:* the release build's push alerts (S2-13).

## D. Privacy wording (B7)

8. **Review and approve the privacy wording. DONE, 20 Dec 2026:** the owner approved the refined Smart Inbox section of the Privacy Policy (published, `web/src/pages/Legal.tsx` `#smart-inbox`) and the consent notice on both apps (it names Anthropic, says details may still be shared, asks explicitly about sensitive details, and says where to withdraw). Anthropic's terms, processor role, UK transfer safeguard and 30-day deletion were checked on Anthropic's own pages that day. A solicitor's review is still recommended, and the policy's general sections (rights, lawful basis, transfers, retention, children, controller details) are still drafts. Read `PRIVACY_REVIEW.md` (a draft, not legal certification). Approve or change: the consent sheet text, the Privacy Policy update, the App Store privacy answers and the privacy manifests. Review the strings marked OWNER REVIEW in `ViewsInboxSettingsSection.swift` and `UtilitiesInboxSheetModel.swift` (PROGRESS, S1-12 row).
   - *Unblocks:* turning AI processing on for anyone who is not a tester (the brief §5 privacy gate).

## E. Decisions (B8, and PLAN §0)

Each has a default, so the build does not wait. The defaults change no existing charge.

9. **D1, pool the meters.** Should receipt scans and trip-ai share Pro's 40 tasks? Default: separate meters, with today's charges unchanged (PLAN §0 #8).
   - *Unblocks:* shipping the ledger to users.

10. **D2, what a task is.** Default: one AI-processed item, charged only on success (PLAN §5).
    - *Unblocks:* the same as D1.

11. **D3, the Free tier.** Default: 4 tasks in any lane, with a 12p spend cap (PLAN §5; ROLLOUT, "Smart Inbox queue and ledger").
    - *Unblocks:* the same as D1. Free users see holds once their 4 tasks are used.

12. **D4, currency.** Set the `usd_per_gbp` rate used for the caps. There is no default: at 0 every model call is blocked (ROLLOUT, "Budget caps"). PLAN §5's 1.25 $/£ is illustrative only.
    - *Unblocks:* the caps and every cost figure in pence.

13. **D5, model.** Default: Sonnet 5.5 only. The alternative is Haiku 5.5 first, with escalation. The live benchmark compares them (`--models sonnet` and `--models haiku-first`).
    - *Unblocks:* the model choice (B4 and B8 both name D5).

14. **D6, auto-filing thresholds.** Auto-filing stays off until these are set. BENCHMARK proposes the seeds `precision_min` 0.99, `coverage_min` 0.90, `min_trials` 30, `max_wrong_auto` 0. None is measured yet.
    - *Unblocks:* auto-filing (flag stage 5, item 27).

15. **D7, retention of originals.** Default: 30 days after an import ends, with 0, 30 or 90 offered (PLAN §4; CONTRACT §16.4).
    - *Unblocks:* retention (B8 names D7 as blocking it).

16. **D8, holding imports.** Default: 45 days, released at the month reset (CONTRACT §11.8, `retain_until`).
    - *Unblocks:* shipping the ledger to users (B8 groups D8 with D1 to D4).

17. **Trip-ai redeploy (done).** `trip-ai` v2 was deployed on 17 December 2026 (commit `13b96e6b`, with your go-ahead); every id is blanked whole before text goes to the model (`supabase/ROLLOUT.md`, header). Nothing to do.
    - *Closed:* the data-minimisation gap in what the AI provider receives from trip planning.

18. **Set the separate cron secret (S1-M2 (3), built).** The split exists now: `INBOX_CRON_SECRET` (function secret on `inbox-worker`) and the Vault secret `inbox_cron_secret` belong to the pg_cron lanes, and the kick secret `INBOX_WORKER_SECRET` then starts `instant` passes only. Until both are set the one worker secret starts every mode, which still works. Set both with the recipe in `inbox-rollout.md`, with a value different from the worker secret (the worker refuses the batch lanes if they are equal, and `inbox-preflight.sh` blocks on it). Recommended before beta.
    - *Unblocks:* the production step for the cron jobs (item 22), with a leaked ingest secret unable to start the batch lanes.

## E2. Open owner decisions from the final security review (`SECURITY_REVIEW_P1.md`)

These three were left to you on purpose. None changes what is built today; each has a recommended answer.

- **P1-M3, derived data kept after the body purge.** The retention pass blanks an import's text, URL and source names, but keeps the extracted fields and their verbatim quotes (`inbox_extractions.draft` and `evidence`), the action payloads and `match`, the typed drafts and the entity snapshots until "Delete Smart Inbox Data" or account deletion. Some of it has a use later (matching reads earlier drafts, reconciliation reads snapshots months on, undo needs the payload). Decide what to keep and for how long. Recommended: blank `evidence` and `validation` at the body step (nothing reads them after the import ends), then a separate clock for drafts, payloads and snapshots (for example the entity's last version plus a year). Until you decide, the consent text and `PRIVACY_REVIEW.md` say what is kept (open question 8).
  - *Unblocks:* honest retention wording, and AI processing for non-testers (item 8).
- **P1-L14, unkeyed reference hashes. DECIDED AND FIXED, 20 Dec 2026:** the owner chose to key them before launch; HMAC under `INBOX_REF_KEY` (`SECURITY_REVIEW_P1.md`). The "keyed" hashes of booking references and receipts are plain SHA-256 of a label, the owner id and the value. A six-character reference has about 31 bits, so anyone holding a database copy can recover it from the hash. They are service-role only and never exported. The fix is an HMAC with a server secret (`INBOX_REF_KEY`), and it changes every hash, so it must ship before the inbox does or come with a re-key. Decide: key them before launch (recommended), or accept the weaker hashes for beta.
  - *Unblocks:* the first production push of the inbox migrations (item 19) without a later re-key.
- **P1-L8, Save to ClearList from the Lock Screen.** `SaveToClearListIntent` sets no `authenticationPolicy`, so anyone holding a locked phone can add an item to your inbox by Siri or the Action Button. The item goes to review and nothing is read back. Setting `.requiresAuthentication` costs a Face ID prompt on a locked phone and loses the capture-while-locked check (item 4, check 3). Decide which you want.
  - *Unblocks:* the Lock Screen device check, and the final intent behaviour.

## F. Production deploy approvals (B6, each a separate yes)

Nothing is deployed until each yes is given. Run `inbox-deploy.sh` dry-run first and approve the plan it shows (`inbox-rollout.md`, Order).

19. **Inbox migrations (B6 item 1). DONE on 18 Dec 2026 at 16:14 UTC** (owner's yes; `supabase/ROLLOUT.md`). Approve the list that the dry run shows. It is fourteen files, `20261218100000_inbox_core` through `20261218130100_inbox_p1_lows` (the thirty-second to the forty-fifth Step A files in `supabase/ROLLOUT.md`: core, queue_ledger, device_rpcs, worker, rules, reconcile, ops, domains, domains_more, s1_fixes, notify, loose_ends, delete_my_data, p1_lows). `BLOCKERS.md` B6 item 1 is corrected to match.
    - *Unblocks:* the Smart Inbox tables, RPCs, workers' SQL and the rest of production.

20. **`inbox-private` bucket (B6 item 2). DONE, and checked read-only on 20 Dec 2026:** private, 10,000,000 bytes, the six types, and its policy present. No separate step: `20261218100000_inbox_core` inserts the private bucket (10,000,000 bytes; PDF, JPEG, PNG, HEIC, HEIF and plain text) and its restrictive policy, so approving item 19 creates it. Confirm in the dashboard after the push that the bucket is private and the policy is present (SECURITY_REVIEW S1-I4).
    - *Unblocks:* original file storage.

21. **Edge functions and secrets (B6 item 3). PARTLY DONE:** the three functions were deployed on 18 Dec 2026 at 18:48 UTC, and the APNs and FCM secrets are set. **Still to set (owner):** `INBOX_WORKER_SECRET` and `INBOX_CRON_SECRET`; `inbox-worker` answers 503 until then. Deploy `inbox-ingest`, `inbox-api` and `inbox-worker` from the same commit. Set `INBOX_WORKER_SECRET` on all three (and `INBOX_CRON_SECRET`, item 18). Set `APNS_TEAM_ID`, `APNS_KEY_ID`, `APNS_PRIVATE_KEY` and `APNS_BUNDLE_ID` on `inbox-worker` before any notification flag is on. **For Android pushes, also set the FCM secrets `FCM_PROJECT_ID`, `FCM_CLIENT_EMAIL` and `FCM_PRIVATE_KEY` on `inbox-worker`** (from the Firebase project for `com.mwbm.clearlist`: Project settings, Service accounts, Generate new private key; `ROLLOUT.md`, "Push"). Without them Android devices are skipped and iPhones still get their alerts. The Android app also needs its own `google-services.json` for push (`android/docs/PUSH_SETUP.md`). Redeploy `list-notify` with the next release. Set `ANTHROPIC_API_KEY` and `INBOX_MODEL_MODE=live` only at flag stage 2.
    - *Unblocks:* ingest, the worker, the AI stage and notifications (ROLLOUT, "Smart Inbox digest and urgent alerts").

22. **pg_net, Vault and cron (B6 item 4).** pg_net is still not enabled (checked 20 Dec 2026). Enable pg_net. Create the Vault secrets `inbox_worker_url` and `inbox_worker_secret` (same value as item 21). Run `supabase/scripts/inbox-cron.sql`, and run `SELECT public.clearlist_inbox_schedule();` after enabling pg_net later (ROLLOUT, "Smart Inbox queue and ledger").
    - *Unblocks:* the scheduled worker kicks, the sweep, retention and the rules sweep.

23. **Ops caps (B6 item 5).** Set `usd_per_gbp`, `global_daily_cap_pence` and `global_monthly_cap_pence` on `clearlist_inbox_ops`, with the values you approve (item 12). Defaults are 0, which blocks every model call.
    - *Unblocks:* any model call, so flag stage 2.

24. **Tester grants (B6 item 6).** Add Pro grants in `clearlist_plan_grants` and the testers in `clearlist_inbox_beta_users`. Nobody is Pro until a grant exists (ROLLOUT, "Smart Inbox queue and ledger").
    - *Unblocks:* the beta stages.

25. **Not part of this push.** The step B legacy-table drop is a separate destructive file. Do not approve it together with the inbox push (ROLLOUT, "Step B").

## G. Flags, stage by stage (B6 item 7)

Each stage is its own approval. Keep the wait before the next stage (inbox-rollout.md, Stages). Blocks come from `supabase/scripts/inbox-flags.sql`.

26. **Stages 1 to 4.** Stage 1: capture for beta users, no AI. Stage 2: AI for beta users, once the key, the caps and `INBOX_MODEL_MODE=live` are set. Stage 3: more channels and domains for beta users. Stage 4: everyone. Each stage waits at least a day, with clean alerts.
    - *Also:* turn `notify:urgent` on for the beta first, with the APNs secrets set (ROLLOUT, "Smart Inbox digest and urgent alerts").
    - *Unblocks:* the rollout to users.

27. **Stage 5, auto-filing (last).** Set `auto_file` to `beta`, then `on` after a clean week. It needs the D6 thresholds (item 14) and each user's own opt-in.
    - *Unblocks:* automatic filing. Until then every item waits for a person.

## H. Later

28. **StoreKit subscription.** The server needs only to know who is Pro. Today that is a `clearlist_plan_grants` row (service-only writes; the owner reads their own), and `clearlist_profiles.tier` is ignored (PLAN §0 #9). When StoreKit ships, grants will need to come from it. **Owner question:** how should a StoreKit purchase become a grant (App Store Server Notifications into an Edge function, or another route)? No design exists in the repository.
    - *Also:* BRIEF §4 records the proposed current policy of £0.99 a month for Pro with 40 AI tasks. Do not change commercial rules without approval.
    - *Unblocks:* paid Pro without manual grants.

# ClearList team status

Team work queue; verdicts and owner steps live in [VERIFICATION.md](../VERIFICATION.md).
Last updated: 2026-12-14 (PR #12 and #14 merged; deep-link write gate in review as PR #15; #13 stays off the release-blocker queue).

## Rules
- Work happens on feature branches and goes in through PRs. Every PR needs QA, Lean and Compliance sign-off (and UX for UI changes) before Xavier reviews it.
- Every PR that changes status updates this file (set by Xavier, 28 Nov).
- Xavier alone approves releases, spending, pricing and outgoing messages.
- Only the Eng Lead contacts Xavier.

## Done
- 2026-11-28: main fast-forwarded from cba637b to dbbfe48 (feature/holiday-planning, 547 commits). Default branch is still main.
- 2026-11-28: release-blocker audit (website deploy, Android M14h, store setup, PR #6, PR #2).
- 2026-11-28: VERIFICATION.md refresh opened as PR #9 (docs only; verdict in [VERIFICATION.md](../VERIFICATION.md)).
- 2026-11-28: PR #9 merged (591e5a7).
- 2026-11-28: PR #10 merged (ffd70a3).
- 2026-11-28: PR #6 merged (d7d9770).
- 2026-12-07: PR #12 merged (f5f8d2b). Web deploy safety. Not deployed.
- 2026-12-07: PR #14 merged (592d49d). Web dependency bump: react-router 7.18.7, vite 7.3.8, vitest 4.1.12.

Decision (Xavier, 28 Nov): clearlist_api_usage kept 90 days, confirmed 28 Nov (relayed by Eng Lead). The Eng Lead reports the migration `supabase/migrations/20261128180000_clearlist_api_usage_retention.sql` was applied live on 28 Nov 2026 at about 18:40 UK time. Live history originally recorded it as `20261128183504` because the tool stamped its own time. The Eng Lead also reports he changed the live history row to `20261128180000` to match the file. The Eng Lead also reports the jobs are unchanged: `cleanup-api-usage` (03:00 UTC) and `cleanup-cron-run-details` (03:30 UTC) are active.
Decision (Xavier, 28 Nov): Background location: keep it, disclose it and complete the Play declaration (industry standard).
Decision (Xavier, 28 Nov): CI: GitHub Actions billing won't be fixed; PRs are verified by local test runs, with results recorded in the PR. Ruleset: not while CI can't run.
Known failures: Supabase suite 46 cancelledByParent cancellations (same on main); Android on Linux: 3 screenshot diffs, the LinkFlowTest flake, AccountSwitchGraphTest, the NetworkGuardTest DNS failure.
Decision (Xavier, 28 Nov): Merges: Eng Lead may merge PRs once QA, Lean and Compliance (and UX for UI) have signed off (Xavier, 28 Nov).

## In review
| Item | Owner | State |
|---|---|---|
| [PR #15](https://github.com/MWBMPartners/ClearList/pull/15) | Engineer | In review |

## In progress
| Item | Owner | State |
|---|---|---|
| Supporter pricing pack | Monetisation | lifetime, AI limits and margins |

## Engineer queue (release blockers, in order, from main 592d49d)
Draft [PR #13](https://github.com/MWBMPartners/ClearList/pull/13) is not scheduled and must not jump this release-blocker queue.
1. **PR #11, config approved by QA, parked as draft while Actions has no runners**
2. **PR #6 privacy/deletion**: merged (d7d9770).
3. **Web deploy safety**: merged ([PR #12](https://github.com/MWBMPartners/ClearList/pull/12), f5f8d2b). Not deployed. Policy wording stays hidden until Xavier approves it.
4. **Deep-link write gate (M14h), Android and iOS**: in review, [PR #15](https://github.com/MWBMPartners/ClearList/pull/15). Deviation, accepted by Compliance at 2f66ee0: clearlist:// stays exported, and every write is confirmed, instead of an https-only exported activity plus a non-exported ShortcutActivity. The manifest split waits on item 8. Also accepted at 2f66ee0: a list id may be either case of the 8-4-4-4-12 form, because widgets and alerts emit iOS's uppercase UUIDs, and the id is stored and compared in canonical lowercase. Booking inbox ids stay lowercase-only. A stored invite token is kept when the sheet is dropped, replaced only by a new join, and offered again only as a fresh Join sheet. It expires after 24 hours. It is not backed up and it is not logged. Follow-ups for this gate are on item 8.
5. **AI consent before first receipt scan or booking import (both platforms, pre-launch)**: confirmed open High, App Store 5.1.2(i). Receipt scans on iOS (ClaudeReceiptService) and Android (ReceiptScannerViewModel). The sheet names Anthropic and says what's sent (image and OCR text), and is shown before the first send in receipt, bill and booking modes on both platforms. Bills (Android BillScanner, iOS BillScanService) share the same AI allowance and must be covered by the consent sheet too. Both scans and booking import store a revocable consent record, with a settings toggle to withdraw. The existing booking footnote stays as an extra reminder. Required tests: no upload before consent, a decline sends nothing, withdrawing re-gates.
6. **iOS recipe-import SSRF** (residual Medium): port Android RecipePageFetcher/PublicAddress logic. Check the resolved IP, not just the hostname (to stop DNS rebinding or a public name resolving to a private IP), on every redirect. Enforce the 5 MB cap while streaming, not after buffering. Send the AsyncImage preview URL in the recipe import sheet through isPublicHost. Blocks iOS launch while Import Recipe ships.

## UX backlog (not to be built)
After queue items 4 to 6. Spec is in UX's re-check. Do not build these here.
- The share sheet opens automatically, 4 to 3 taps.
- Receipt scan opens the camera first and remembers the last source, 8 to 7 taps.
- A signed-out join after a skipped sign-in opens sign-in in place, 6 to 3 taps.

7. **Background location** (policy, declaration and video script): merged with PR #6 (d7d9770).
8. **assetlinks.json**: add once the owner supplies the real signing fingerprint (no placeholder). Once that fingerprint is published, split the manifest: https-only App Links, plus a non-exported ShortcutActivity. Not in PR #15. That non-exported ShortcutActivity would let the analytics-export confirmation be dropped, so the split has to keep the Export sheet. iOS App Intents, Shortcuts, the widget and the Watch still bypass the sheet. A new Android shortcut is confirmed unless it is marked read-only. iOS XCTest needs a green run before release. Follow-ups: an iPad outside tap on the confirmation popover should cancel, without also cancelling a link that replaced the sheet (the dialog's isPresented setter stays a no-op until that can be checked on a device); a composed test that an obscured Confirm touch is ignored; the Android cold-start repro (force-stop, then ten VIEW launches) still needs a device or an emulator.
- UX, optional: hold the re-offered Join sheet while a notice, display-name prompt, or other sheet is showing (ContentView.presentPendingInviteIfPossible, AppLinkRouter.presentStoredInvite), and re-offer the kept join right after a replacing sheet is confirmed or cancelled, so iOS and Android match.
- Lean: LinkListNames.name is unused; make access() the only method.
- iOS: PendingInviteStore file I/O off the main thread.
- linkedWrite runs up to three times per add-items link.
- iOS confirmation dialog VoiceOver and layout still need a device check.
- FirstLeaseGuard is not covered by a ViewModel wiring test, and a sign-out that clears the sheet is not tested there.
- filterTouchesWhenObscured was removed from the window. Only the Confirm button filters an obscured touch.
- A stored Join sheet is re-offered on every return to the foreground for 24 hours, and the sheet does not name the list.
- presentStoredInvite can replace a fresh Add Items sheet across a suspend.
- opensApp / openAppWhenRun parity is no longer tested.
- The writes classification test includes a tautological check that the read set union the write set is every intent.
- Lean: a Join sheet can be staged while one is already showing.
- Lean: ShareLinksTest still reads invite-token-vectors.json with a regex rather than a JSON decoder. The counts come from that file, not from hard-coded sizes.
- iOS LinkConfirmationCopy.shortcut is not called from a production shortcut sheet.

CI, deploy facts, test baseline and release verdict: see [VERIFICATION.md](../VERIFICATION.md). Today no PR gets automatic checks.

Roadmap (pricing approved, rest draft): [ROADMAP.md](ROADMAP.md).

## Backlog
- `web` `sftp-preflight.mjs`: the deploy-safety test sometimes sees `exit null` instead of a numeric exit. Predates PR #15 and is out of scope there.
- Exclude shared-list copies from Android Auto Backup (data minimisation), a small Android PR, post-launch unless Compliance escalates.
- Reconcile the `20261128180000` migration header, "nothing applied until Xavier runs the rollout", with the applied-live note. Later docs change. Do not edit the migration file in that pass.
- Migration history gap (needs a decision, no fix in PR #12): `main` at d7d9770 has 52 SQL files in `supabase/migrations/`, including `20261016120000_receipt_scan_allowance.sql`, `20261107150000_trips.sql` and `20261107160000_bills.sql`. There is no other migrations directory and no tags. Git history also has filenames that are not on this main: `002`–`014` (older names for the same early work), `20261016120000_receipt_scan_billing.sql` (replaced by the allowance migration), `20260926081115_guard_share_list_existing_ownership.sql`, and `20261022120000_ai_agents.sql` plus its two follow-ups, which still appear on the AI-agent commits. A report that main holds only five migration files does not match d7d9770. Whether the live project's applied list matches these 52 files stays open and is not a blocker.

## Waiting on Xavier
Detailed owner steps: [VERIFICATION.md](../VERIFICATION.md).
- SFTP credentials and redeploy
- App Store Connect App Privacy: enter by hand to match PrivacyInfo (Precise and Coarse Location)
- set Xavier as required reviewer on the production environment
- confirm Apple Maps and WeatherKit treated as service providers (location Collected, not Shared)
- Registered address and company number
- Company address and number
- Deletion-receipt retention
- Frankfurter hosting
- Approval of DRAFT wording
- The published-only privacy page is not a UK GDPR Art. 13 notice. It can't be the Play or App Store privacy URL until Xavier approves the drafts and they're shown. The AI consent sheet (item 5) is needed before launch.
- Per-provider transfer safeguards to confirm (Supabase, Anthropic, Apple, Google; Frankfurter receives no personal data; link previews are not a processor; CloudKit is the user's own iCloud)
- Supabase backup / PITR window
- Anthropic zero-data-retention status
- Whether booking email text needs a Messages row in the privacy labels
- Deactivate the Xcode Cloud workflow "Default" in App Store Connect (owner decision, 9 December 2026: it has never built, so it is switched off rather than repointed to `ios/`). Until it is, its failure on every push is expected and needs no comment.
- Apple distribution signing, App Store Connect API key, and `APPLE_*` secrets
- Android release signing, Play App Signing, Firebase/FCM, Google OAuth, and the assetlinks.json fingerprint
- Decide on PR #2 (stale draft with conflicts; Eng Lead recommends closing)
- Repo cleanup (LFS, stale branches): post-launch, owner decision
- Lifetime supporter: undecided

## Open PRs
[Open pull requests](https://github.com/MWBMPartners/ClearList/pulls)

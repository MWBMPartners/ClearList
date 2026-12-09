# ClearList team status

Team work queue; verdicts and owner steps live in [VERIFICATION.md](../VERIFICATION.md).
Last updated: 2026-12-07 (PR #14 web dependency bump in progress; #13 stays off the release-blocker queue).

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

Decision (Xavier, 28 Nov): clearlist_api_usage kept 90 days, confirmed 28 Nov (relayed by Eng Lead). The Eng Lead reports the migration `supabase/migrations/20261128180000_clearlist_api_usage_retention.sql` was applied live on 28 Nov 2026 at about 18:40 UK time. Live history originally recorded it as `20261128183504` because the tool stamped its own time. The Eng Lead also reports he changed the live history row to `20261128180000` to match the file. The Eng Lead also reports the jobs are unchanged: `cleanup-api-usage` (03:00 UTC) and `cleanup-cron-run-details` (03:30 UTC) are active.
Decision (Xavier, 28 Nov): Background location: keep it, disclose it and complete the Play declaration (industry standard).
Decision (Xavier, 28 Nov): CI: GitHub Actions billing won't be fixed; PRs are verified by local test runs, with results recorded in the PR. Ruleset: not while CI can't run.
Known failures: Supabase suite 46 cancelledByParent cancellations (same on main); Android on Linux: 3 screenshot diffs, the LinkFlowTest flake, AccountSwitchGraphTest, the NetworkGuardTest DNS failure.
Decision (Xavier, 28 Nov): Merges: Eng Lead may merge PRs once QA, Lean and Compliance (and UX for UI) have signed off (Xavier, 28 Nov).

## In review
| Item | Owner | State |
|---|---|---|
| [PR #12](https://github.com/MWBMPartners/ClearList/pull/12) Web deploy safety: no placeholder App Store link, real HTTP 404s, SFTP preflight, draft policy hidden | Engineer | Draft. Rebased onto d7d9770. Not deployed. |

## In progress
| Item | Owner | State |
|---|---|---|
| Supporter pricing pack | Monetisation | lifetime, AI limits and margins |
| [PR #14](https://github.com/MWBMPartners/ClearList/pull/14) Web dependency bump: react-router 7.18.7, vite 7.3.8, vitest 4.1.12 | Engineer | In progress |

## Engineer queue (release blockers, in order, from main d7d9770)
Draft [PR #13](https://github.com/MWBMPartners/ClearList/pull/13) is not scheduled and must not jump this release-blocker queue.
1. **PR #11, config approved by QA, parked as draft while Actions has no runners**
2. **PR #6 privacy/deletion**: merged (d7d9770).
3. **Web PR**: in review as draft [PR #12](https://github.com/MWBMPartners/ClearList/pull/12), rebased onto d7d9770. Not deployed. Draft wording stays hidden until Xavier approves it.
4. **Deep-link write gate (M14h), Android and iOS**: confirmation before any link write on both platforms. Android: MainActivity exported only for verified https App Links; a non-exported ShortcutActivity; a confirmation trampoline; Android BookingInboxStore.EXTRA_ID behind the same parser. iOS: one parser and a confirmation sheet before addItems, recipe?code, joinList, or https /join writes; the gate applies regardless of the AI setting.
5. **AI consent before first receipt scan or booking import (both platforms, pre-launch)**: confirmed open High, App Store 5.1.2(i). Receipt scans on iOS (ClaudeReceiptService) and Android (ReceiptScannerViewModel). The sheet names Anthropic and says what's sent (image and OCR text), and is shown before the first send in receipt, bill and booking modes on both platforms. Bills (Android BillScanner, iOS BillScanService) share the same AI allowance and must be covered by the consent sheet too. Both scans and booking import store a revocable consent record, with a settings toggle to withdraw. The existing booking footnote stays as an extra reminder. Required tests: no upload before consent, a decline sends nothing, withdrawing re-gates.
6. **iOS recipe-import SSRF** (residual Medium): port Android RecipePageFetcher/PublicAddress logic. Check the resolved IP, not just the hostname (to stop DNS rebinding or a public name resolving to a private IP), on every redirect. Enforce the 5 MB cap while streaming, not after buffering. Send the AsyncImage preview URL in the recipe import sheet through isPublicHost. Blocks iOS launch while Import Recipe ships.

## UX backlog (not to be built)
After queue items 4 to 6. Spec is in UX's re-check. Do not build these here.
- The share sheet opens automatically, 4 to 3 taps.
- Receipt scan opens the camera first and remembers the last source, 8 to 7 taps.
- A signed-out join after a skipped sign-in opens sign-in in place, 6 to 3 taps.

7. **Background location** (policy, declaration and video script): merged with PR #6 (d7d9770).
8. **assetlinks.json**: add once the owner supplies the real signing fingerprint (no placeholder).

CI, deploy facts, test baseline and release verdict: see [VERIFICATION.md](../VERIFICATION.md). Today no PR gets automatic checks.

Roadmap (pricing approved, rest draft): [ROADMAP.md](ROADMAP.md).

## Backlog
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

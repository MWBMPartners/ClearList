# ClearList team status

Team work queue; verdicts and owner steps live in [VERIFICATION.md](../VERIFICATION.md).
Last updated: 2026-12-04 (Engineer, PR #13).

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

Decision (Xavier, 28 Nov): clearlist_api_usage kept 90 days, confirmed 28 Nov (relayed by Eng Lead). The pg_cron api-usage retention migration is in [PR #6](https://github.com/MWBMPartners/ClearList/pull/6) and is not applied to the live project yet (to be applied after merge).
Decision (Xavier, 28 Nov): Background location: keep it, disclose it and complete the Play declaration (industry standard).
Decision (Xavier, 28 Nov): CI: GitHub Actions billing won't be fixed; PRs are verified by local test runs, with results recorded in the PR. Ruleset: not while CI can't run.
Known failures: Supabase suite 46 cancelledByParent cancellations (same on main); Android on Linux: 3 screenshot diffs, the LinkFlowTest flake, AccountSwitchGraphTest, the NetworkGuardTest DNS failure.
Decision (Xavier, 28 Nov): Merges: Eng Lead may merge PRs once QA, Lean and Compliance (and UX for UI) have signed off (Xavier, 28 Nov).

## In review
| Item | Owner | State |
|---|---|---|
| [PR #13](https://github.com/MWBMPartners/ClearList/pull/13) F2 fewer taps in itineraries (iOS + Android; design `docs/plans/designs/F2-fewer-taps-itineraries.md`) | Engineer | Draft. UI unverified: needs the owner's Mac gate (`bash ios/scripts/check.sh`, `cd android && ./gradlew check`) and the deliberate screenshot re-records. Follow-up Move to Today (§9.1) and two independent code reviews' fixes (§9.3) added. Awaiting QA, Lean, Compliance and UX; 3 open UX questions in the PR |
| [PR #6](https://github.com/MWBMPartners/ClearList/pull/6) item 2, privacy policy and account deletion; item 7, background-location policy, declaration and video script | Engineer | In review (PR #6, b56d0da+) |

## In progress
| Item | Owner | State |
|---|---|---|
| Supporter pricing pack | Monetisation | lifetime, AI limits and margins |

## Engineer queue (release blockers, in order, from main ffd70a3)
1. **PR #11, config approved by QA, parked as draft while Actions has no runners**
2. **PR #6 privacy/deletion**: In review (PR #6, b56d0da+).
3. **Web PR**: remove the placeholder App Store link, return real 404s, add an SFTP preflight check in deploy-website.yml. PR #6 hides unapproved DRAFT paragraphs in the production website build. No deploy of main before the remaining web fixes, and the draft wording stays hidden until Xavier approves it.
4. **Deep-link write gate (M14h), Android and iOS**: confirmation before any link write on both platforms. Android: MainActivity exported only for verified https App Links; a non-exported ShortcutActivity; a confirmation trampoline; Android BookingInboxStore.EXTRA_ID behind the same parser. iOS: one parser and a confirmation sheet before addItems, recipe?code, joinList, or https /join writes; the gate applies regardless of the AI setting.
5. **AI consent before first receipt scan or booking import (both platforms, pre-launch)**: confirmed open High, App Store 5.1.2(i). Receipt scans on iOS (ClaudeReceiptService) and Android (ReceiptScannerViewModel). The sheet names Anthropic and says what's sent (image and OCR text), and is shown before the first send in receipt, bill and booking modes on both platforms. Bills (Android BillScanner, iOS BillScanService) share the same AI allowance and must be covered by the consent sheet too. Both scans and booking import store a revocable consent record, with a settings toggle to withdraw. The existing booking footnote stays as an extra reminder. Required tests: no upload before consent, a decline sends nothing, withdrawing re-gates.
6. **iOS recipe-import SSRF** (residual Medium): port Android RecipePageFetcher/PublicAddress logic. Check the resolved IP, not just the hostname (to stop DNS rebinding or a public name resolving to a private IP), on every redirect. Enforce the 5 MB cap while streaming, not after buffering. Send the AsyncImage preview URL in the recipe import sheet through isPublicHost. Blocks iOS launch while Import Recipe ships.
7. **Background location** (policy, declaration and video script): In review (PR #6, b56d0da+).
8. **assetlinks.json**: add once the owner supplies the real signing fingerprint (no placeholder).

CI, deploy facts, test baseline and release verdict: see [VERIFICATION.md](../VERIFICATION.md). Today no PR gets automatic checks.

Roadmap (pricing approved, rest draft): [ROADMAP.md](ROADMAP.md).

## Backlog
- Exclude shared-list copies from Android Auto Backup (data minimisation), a small Android PR, post-launch unless Compliance escalates.

## Waiting on Xavier
Detailed owner steps: [VERIFICATION.md](../VERIFICATION.md).
- SFTP credentials and redeploy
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
- Repoint Xcode Cloud to `ios/`
- Apple distribution signing, App Store Connect API key, and `APPLE_*` secrets
- Android release signing, Play App Signing, Firebase/FCM, Google OAuth, and the assetlinks.json fingerprint
- Decide on PR #2 (stale draft with conflicts; Eng Lead recommends closing)
- Repo cleanup (LFS, stale branches): post-launch, owner decision
- Lifetime supporter: undecided

## Open PRs
[Open pull requests](https://github.com/MWBMPartners/ClearList/pulls). [#2](https://github.com/MWBMPartners/ClearList/pull/2), [#6](https://github.com/MWBMPartners/ClearList/pull/6), [#11](https://github.com/MWBMPartners/ClearList/pull/11) (draft, parked: config approved by QA, parked as draft while Actions has no runners), [#13](https://github.com/MWBMPartners/ClearList/pull/13) (draft, F2 fewer taps; UI unverified).

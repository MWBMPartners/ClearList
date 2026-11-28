# ClearList team status

Team work queue; verdicts and owner steps live in [VERIFICATION.md](../VERIFICATION.md).
Last updated: 2026-11-28 (Eng Lead).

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

Decision (Xavier, 28 Nov): clearlist_api_usage kept 90 days; implementation pending, see queue item 2.
Decision (Xavier, 28 Nov): Background location: keep it, disclose it and complete the Play declaration (industry standard).
Decision (Xavier, 28 Nov): CI: GitHub Actions billing won't be fixed; PRs are verified by local test runs, with results recorded in the PR. Ruleset stays off.
Decision (Xavier, 28 Nov): Merges: Eng Lead may merge PRs once QA, Lean and Compliance (and UX for UI) have signed off (Xavier, 28 Nov).

## In progress
| Item | Owner | State |
|---|---|---|
| PR #6 privacy policy, delete-account page and Play answers | Engineer | BLOCKED by Compliance + conflicts; policy/delete-account URLs can't go into Play until deployed and checked live |
| Supporter pricing pack | Monetisation | lifetime, AI limits and margins |

## Engineer queue (release blockers, in order, from main dbbfe48)
1. **CI PR**: pull_request trigger only, `permissions: contents: read`, actions pinned to SHAs, concurrency and caching. Aggregator job named exactly "Android gate", existing ci.yml job names unchanged. Spec: docs/plans/ci-test-plans.md (committed in the CI PR).
2. **PR #6 rebase plus privacy policy fixes**: PR #6 alone does not close the privacy gate. Controller details (company details stay placeholders until Xavier supplies them), Art. 6 lawful basis, international transfers including Anthropic (US), full rights plus ICO, children, localStorage, retention, refreshed PLAY_CONSOLE_ANSWERS.md, "ClearList" capitalisation. Name Apple Maps Server API, WeatherKit, Frankfurter/ECB and link-preview fetches; update Last updated; DRAFT paragraphs in Legal.tsx need owner wording approval. android:allowBackup=true: privacy-policy coverage; Data safety declaration per Compliance (see VERIFICATION.md). Disclose clearlist_api_usage per-scan records (time, endpoint, model, tokens, success; linked to account; retention) in Legal.tsx, and add the PrivacyInfo.xcprivacy Product Interaction row. Implement a real 90-day delete job for clearlist_api_usage (pg_cron; the 90-day purge is only a comment in supabase/migrations/001_clearlist_schema.sql) and disclose the 90-day retention in Legal.tsx.
3. **Web PR**: remove the placeholder App Store link, return real 404s, add an SFTP preflight check in deploy-website.yml; strip or hide the unapproved DRAFT paragraphs in web/src/pages/Legal.tsx until owner-approved wording lands via PR #6; no deploy of main before this.
4. **Deep-link write gate (M14h), Android and iOS**: confirmation before any link write on both platforms. Android: MainActivity exported only for verified https App Links; a non-exported ShortcutActivity; a confirmation trampoline; Android BookingInboxStore.EXTRA_ID behind the same parser. iOS: one parser and a confirmation sheet before addItems, recipe?code, joinList, or https /join writes; the gate applies regardless of the AI setting.
5. **AI consent before first receipt scan or booking import (both platforms, pre-launch)**: confirmed open High, App Store 5.1.2(i). Receipt scans on iOS (ClaudeReceiptService) and Android (ReceiptScannerViewModel). The sheet names Anthropic and says what's sent (image and OCR text), and is shown before the first send in receipt, bill and booking modes on both platforms. Bills (Android BillScanner, iOS BillScanService) share the same AI allowance and must be covered by the consent sheet too. Both scans and booking import store a revocable consent record, with a settings toggle to withdraw. The existing booking footnote stays as an extra reminder. Required tests: no upload before consent, a decline sends nothing, withdrawing re-gates.
6. **iOS recipe-import SSRF** (residual Medium): port Android RecipePageFetcher/PublicAddress logic. Check the resolved IP, not just the hostname (to stop DNS rebinding or a public name resolving to a private IP), on every redirect. Enforce the 5 MB cap while streaming, not after buffering. Send the AsyncImage preview URL in the recipe import sheet through isPublicHost. Blocks iOS launch while Import Recipe ships.
7. **Background location**: no longer blocked. It needs the policy paragraph, the Play background-location declaration and a demo video. The in-app disclosure already exists (BackgroundLocationDisclosure).
8. **assetlinks.json**: add once the owner supplies the real signing fingerprint (no placeholder).

CI, deploy facts, test baseline and release verdict: see [VERIFICATION.md](../VERIFICATION.md). Today no PR gets automatic checks.

Roadmap (pricing approved, rest draft): [ROADMAP.md](ROADMAP.md).

## Waiting on Xavier
Detailed owner steps: [VERIFICATION.md](../VERIFICATION.md).
- SFTP credentials and redeploy
- Registered address and company number
- Repoint Xcode Cloud to `ios/`
- Apple distribution signing, App Store Connect API key, and `APPLE_*` secrets
- Android release signing, Play App Signing, Firebase/FCM, Google OAuth, and the assetlinks.json fingerprint
- Decide on PR #2 (stale draft with conflicts; Eng Lead recommends closing)
- Repo cleanup (LFS, stale branches): post-launch, owner decision
- Lifetime supporter: undecided

## Open PRs
[#2](https://github.com/MWBMPartners/ClearList/pull/2), [#6](https://github.com/MWBMPartners/ClearList/pull/6), [#9](https://github.com/MWBMPartners/ClearList/pull/9), [#10](https://github.com/MWBMPartners/ClearList/pull/10)

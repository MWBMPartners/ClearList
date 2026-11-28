# ClearList team status

Team work queue; verdicts and owner steps live in [VERIFICATION.md](../VERIFICATION.md).
Last updated: 2026-11-28 (Eng Lead).

## Rules
- Work happens on feature branches and goes in through PRs. Every PR needs QA, Lean and Compliance sign-off (and UX for UI changes) before Xavier reviews it.
- Every PR that changes status updates this file (set by Xavier, 28 Nov).
- Xavier alone approves merges to main, releases, spending, pricing and outgoing messages.
- Only the Eng Lead contacts Xavier.

## Done
- 2026-11-28: main fast-forwarded from cba637b to dbbfe48 (feature/holiday-planning, 547 commits). Default branch is still main.
- 2026-11-28: release-blocker audit (website deploy, Android M14h, store setup, PR #6, PR #2).
- 2026-11-28: VERIFICATION.md refresh opened as PR #9 (docs only; verdict in [VERIFICATION.md](../VERIFICATION.md)).

## In progress
| Item | Owner | State |
|---|---|---|
| PR #6 privacy policy, delete-account page and Play answers | Engineer | BLOCKED by Compliance + conflicts; policy/delete-account URLs can't go into Play until deployed and checked live |
| PR #9 VERIFICATION.md refresh | Release | QA + Lean changes requested; being updated |
| Supporter pricing pack | Monetisation | Prices, lifetime option, free vs supporter AI limits, AI cost per scan, margins |

## Engineer queue (release blockers, in order, from main dbbfe48)
1. **CI PR**: pull_request trigger only, `permissions: contents: read`, actions pinned to SHAs, concurrency and caching. Aggregator job named exactly "Android gate", existing ci.yml job names unchanged. Spec: docs/plans/ci-test-plans.md (committed in the CI PR).
2. **PR #6 rebase plus privacy policy fixes**: PR #6 alone does not close the privacy gate. Controller details (company details stay placeholders until Xavier supplies them), Art. 6 lawful basis, international transfers including Anthropic (US), full rights plus ICO, children, localStorage, retention, refreshed PLAY_CONSOLE_ANSWERS.md, "ClearList" capitalisation. Name Apple Maps Server API, WeatherKit, Frankfurter/ECB and link-preview fetches; update Last updated; DRAFT paragraphs in Legal.tsx need owner wording approval.
3. **Web PR**: remove the placeholder App Store link, return real 404s, add an SFTP preflight check in deploy-website.yml; strip or hide the unapproved DRAFT paragraphs in web/src/pages/Legal.tsx until owner-approved wording lands via PR #6; no deploy of main before this.
4. **Deep-link write gate (M14h), Android and iOS**: confirmation before any link write on both platforms. Android: MainActivity exported only for verified https App Links; a non-exported ShortcutActivity; a confirmation trampoline; Android BookingInboxStore.EXTRA_ID behind the same parser. iOS: one parser and a confirmation sheet before addItems, recipe?code, joinList, or https /join writes; the gate applies regardless of the AI setting.
5. **AI consent before first receipt scan or booking import (both platforms, pre-launch)**: confirmed open High. One-time sheet naming Anthropic and what is sent; Allow or Not now (on-device OCR fallback); revocable in Settings; tests.
6. **iOS recipe-import SSRF**: port Android RecipePageFetcher/PublicAddress logic. Allow only public unicast addresses, rechecked on every redirect (IPv4-mapped and expanded IPv6, short IPv4, CGNAT, multicast); guard AsyncImage; enforce the 5 MB cap while streaming. Blocks iOS launch while Import Recipe ships.
7. **Background location**: disclosure is built (StoreLocations.kt); remaining work is the Play declaration and video, or dropping the permission (owner decision).
8. **assetlinks.json**: add once the owner supplies the real signing fingerprint (no placeholder).

CI, deploy facts, test baseline and release verdict: see [VERIFICATION.md](../VERIFICATION.md). Today no PR gets automatic checks.

Product roadmap (draft; pricing and limits not approved): [ROADMAP.md](ROADMAP.md).

## Waiting on Xavier
Detailed owner steps: [VERIFICATION.md](../VERIFICATION.md).
- SFTP credentials and redeploy
- Registered address and company number
- Repoint Xcode Cloud to `ios/`
- Background location: Play declaration and video, or drop the permission
- Apple distribution signing, App Store Connect API key, and `APPLE_*` secrets
- Android release signing, Play App Signing, Firebase/FCM, Google OAuth, and the assetlinks.json fingerprint
- Close stale PR #2
- Apply ruleset only after the CI PR lands (applying now blocks every PR)
- Repo cleanup (LFS, stale branches): post-launch, owner decision

## Open PRs
[Open pull requests](https://github.com/MWBMPartners/ClearList/pulls)

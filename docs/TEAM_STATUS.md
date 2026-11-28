# ClearList team status

Single source of truth for what is done, in progress, next, and waiting on Xavier.
Every PR that changes status updates this file. Last updated: 2026-11-28 (Eng Lead).

## Rules
- Work happens on feature branches and goes in through PRs. Every PR needs QA, Lean and Compliance sign-off (and UX for UI changes) before Xavier reviews it.
- Xavier alone approves merges to main, releases, spending, pricing and outgoing messages.
- Only the Eng Lead contacts Xavier.

## Done
- 2026-11-28: main fast-forwarded from cba637b to dbbfe48 (feature/holiday-planning, 547 commits). Default branch is still main.
- 2026-11-28: release-blocker audit (website deploy, Android M14h, store setup, PR #6, PR #2).
- 2026-11-28: VERIFICATION.md refresh opened as PR #9 (docs only; verdict FAIL, release blocked).

## In progress
| Item | Owner | State |
|---|---|---|
| PR #9 VERIFICATION.md refresh | Release | Awaiting QA/Lean/Compliance review; rebase onto dbbfe48 if needed |
| Compliance re-check of findings against dbbfe48 | Compliance | Includes whether the app asks permission (naming Anthropic) before the first AI receipt scan (Apple 5.1.2(i)) |
| Supporter pricing pack | Monetisation | Prices, lifetime option, free vs supporter AI limits, AI cost per scan, margins |

## Engineer queue (release blockers, in order, from main dbbfe48)
1. **CI PR**: pull_request trigger only, `permissions: contents: read`, actions pinned to SHAs, concurrency and caching. Aggregator job named exactly "Android gate", existing ci.yml job names unchanged. Spec: QA ci-test-plans.
2. **PR #6 rebase plus privacy policy fixes**: controller details (company details stay placeholders until Xavier supplies them), Art. 6 lawful basis, international transfers including Anthropic (US), full rights plus ICO, children, localStorage, retention, refreshed PLAY_CONSOLE_ANSWERS.md, "ClearList" capitalisation.
3. **Web PR**: remove the placeholder App Store link, return real 404s, add an SFTP preflight check in deploy-website.yml.
4. **Deep-link write gate (M14h), Android and iOS**:
   - Android: MainActivity exported only for verified https App Links; a non-exported ShortcutActivity; a confirmation trampoline.
   - iOS: one parser and confirmation sheet before any addItems, recipe?code, joinList or https /join write; pending join tokens wait for confirmation; joinToken https only; gate applies regardless of the AI setting.
   - Shared confirmation design across both. Tests per write path (Robolectric and iOS unit, plus nightly instrumented tests).
5. **iOS recipe-import SSRF**: port Android RecipePageFetcher/PublicAddress logic. Resolve DNS and allow only public unicast addresses, checked on every redirect hop. Cover IPv4-mapped and expanded IPv6, short IPv4 literals, CGNAT and multicast. Guard AsyncImage imageURL too. Enforce the 5 MB cap while streaming. Add tests. Blocks iOS launch while Import Recipe ships.

## Post-launch roadmap (in order)
1. Supporter subscription (StoreKit 2 and Play Billing, on-device entitlement), plus sending OCR text instead of the receipt photo for AI parsing.
2. UX tap cuts. #1 (share opens the system sheet directly) and #2 (receipt scan opens the camera directly) are one small PR right after the blockers; then quick-add from Home in every style, live camera, and auto check-off with Undo.
3. Last price paid (estimatedPrice per unit; total = price x quantity).
4. Aisle editor: reorder only first, routes saved per store, manual order beats learned order.
5. On-device-only receipt toggle; spike on an on-device AI parser.
- "Where your data lives" ships alongside launch once Compliance approves the wording.

## Supporter plan (draft, not approved)
- Optional "help keep ClearList ad-free" subscription. No ads, no badge in v1, core features stay free.
- Perks: extra icons and themes plus higher AI limits (list and receipt scanning, grocery splitting). More recipe sharing and meal planning only once those ship.
- Free tier has concrete AI limits (currently 4 AI receipt scans a month), with the remaining allowance shown in the app. Monthly, annual, lifetime and tips options.
- Optional prompt after the 20th check-off: shown once, easy to dismiss.
- Prices pending Monetisation's costed pack, then Compliance re-check, then Xavier.

## Waiting on Xavier
- SFTP fix: key-based deploy-only user, delete SFTP_PASSWORD, then redeploy dev and live (asked by Release).
- MWBM Partners Ltd registered address and company number (asked).
- Xcode Cloud: repoint to ios/ in App Store Connect (asked).
- Background-location decision (asked; Eng Lead recommends dropping it).
- Apple distribution certificate, App Store Connect API key, and APPLE_* Supabase secrets.
- Android release signing, Play App Signing, Firebase/FCM, Google OAuth, assetlinks.json.
- Close stale PR #2.
- Apply .github/rulesets/main.json to protect main (after CI lands).
- Later: move ~201 MiB of PNGs to LFS, delete stale branches (wip/m12j has unique commits).

## Open PRs
- #6 privacy policy, delete-account page and Play answers: needs a rebase plus Compliance fixes (Engineer item 2).
- #9 VERIFICATION.md refresh: in review.
- #2 stale: recommend closing.

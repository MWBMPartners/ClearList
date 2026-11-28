# Clearlist verification — 26 September 2026

Updated 28 November 2026 with a read-only status review. The 26 September local evidence is retained and was not re-executed.

**Production verdict: FAIL — release blocked. Local build 15 crash-fix verification complete within the recorded scope.** Account isolation/deletion, transactional queues, live combined shopping and reproducible database bootstrap are now implemented. Remaining gates concern distribution signing, deployed configuration and signed-device/cloud integrations; they must not be described as already completed.

Scope: the second implementation pass on `iterate/2026-09-26`, starting from `7dd0469`, plus the subsequent build 14 crash investigation. Current code/Swift verification reference: `f06cbfe`. Prior reviewed baseline: `f4ba6e0`; historical Swift-tested source: `389c5f0`; backend commits `7318062` / `db22629`, website `8de05b0`. Candidate build 15 changes Swift source and tests, so the earlier 117-test result and Apple builds do not validate the newest source.

**28 November 2026: production verdict remains FAIL — release blocked.**


## Status update — 28 November 2026

Read-only review of GitHub Actions, the live site at https://clearl1st.mwbm.io, and current repository state. This update does not re-run local Swift, backend, or website unit tests, does not apply migrations, does not change secrets or settings, and does not trigger deploys. Times below are Europe/London.

**Production verdict remains: FAIL — release blocked.**

### Website deploy

- Last successful live deploy: 25 September 2026, 22:47 BST (runs [36193372999](https://github.com/MWBMPartners/ClearList/actions/runs/36193372999) and [36193448620](https://github.com/MWBMPartners/ClearList/actions/runs/36193448620)). The public site still serves that build (`Last-Modified` 25 September 2026, 22:43–22:47 BST).
- 25 September and 18 October 2026: some deploy and CI jobs failed immediately with no runner assigned (`runner_id: 0`, no steps). Pull request [#2](https://github.com/MWBMPartners/ClearList/pull/2) records the 25 September message: "The job was not started because recent account payments have failed or your spending limit needs to be increased." The 18 October runs (Deploy [39120550961](https://github.com/MWBMPartners/ClearList/actions/runs/39120550961) and CI [39120550742](https://github.com/MWBMPartners/ClearList/actions/runs/39120550742), 11:46 BST) match that pattern; job logs were no longer available to re-read. That is a historical billing or spending-limit block, not the current deploy failure.
- 6 November 2026 deploy attempts (`workflow_dispatch` to the live channel, branch `web/android-play-policies`) did start and run. Billing was not the blocker:
  - 01:39 GMT, [42145317318](https://github.com/MWBMPartners/ClearList/actions/runs/42145317318): a website test assertion failed (`expected 'Make room for everyday life…' to contain 'Release link coming soon'`). Later commits on that branch appear to have addressed this; subsequent runs passed the test and build steps.
  - 01:43 GMT, [42145735938](https://github.com/MWBMPartners/ClearList/actions/runs/42145735938): `An explicit absolute SFTP docroot is required.`
  - 08:34, 08:39, 09:09 and 09:16 GMT, last run [42193812966](https://github.com/MWBMPartners/ClearList/actions/runs/42193812966): tests and build passed; upload failed with `mirror: Login failed: Login incorrect` (three retries) then `SFTP upload failed.` Host-key pinning succeeded. A password was presented; a key was not. The 6 November failures are an SFTP login rejection, not a billing limit.
- No deploy has been attempted since 6 November 2026.
- Observed in the 6 November job environment (secret and variable *values* are not recorded here): repository variable `CLEARLIST_RELEASE_URL` is now set to a TestFlight join URL, so the 26 September note that this variable was missing is out of date. Some SFTP secrets are now set (host, user, password, known hosts, and destination paths were present enough for the upload step to run). A deploy key was not presented.
- Planned fix (owner action only): replace password authentication with a key-based, deploy-only SFTP user; remove `SFTP_PASSWORD` once key login works. Do not commit keys or passwords to the repository.

### Live site (https://clearl1st.mwbm.io)

- `/`, `/join`, `/join/`, `/join?token=…`, `/get` and `/get/` return HTTP 200. `/join` and `/get` are the 25 September static pages (`invite.html` / `open-app.html` via Apache `.htaccess`). The earlier `/join` HTTP 404 reported in pull request #2 was from before that day's deploy succeeded.
- The live site is still the 25 September build: placeholder App Store link `id000000000` on `/get`; a stale "Use ClearList in the browser" link to `/auth` (browser signup was later withdrawn); no `/delete-account` page; `/privacy` and `/support` are served by the old single-page app; unknown paths (for example `/nonexistent`) return a soft HTTP 200 of the landing page rather than 404.
- Open pull request [#6](https://github.com/MWBMPartners/ClearList/pull/6) (`web/android-play-policies`) adds the Android-inclusive privacy policy, the `/delete-account` page required for Google Play, and related support, sitemap and rewrite updates. It has merge conflicts with `main` (`mergeable_state: dirty`) and must be rebased before it can land. Until it is merged and a successful live deploy runs, Play cannot be pointed at a live deletion URL.

### CI and distribution workflows

- Three workflows only: `deploy-website.yml`, `ci.yml` and `android.yml`. There is no TestFlight or Play Store upload workflow. iOS distribution automation present in the repository is the Xcode Cloud manifest at `ios/Clearlist.xcodeproj/xcshareddata/xcodecloud/manifest.json`.
- `ci.yml` is manual-only (`workflow_dispatch`). Its only run is 18 October 2026 ([39120550742](https://github.com/MWBMPartners/ClearList/actions/runs/39120550742)); all four jobs (Secret scan, Website tests and build, iOS tests and Apple builds, Backend security tests) failed immediately with no runner, consistent with the billing or spending-limit block above. A CI trigger change is reported as in progress separately from this docs update; no open pull request for that change was visible in this repository on 28 November 2026 (open pull requests remain #2 and #6).
- `android.yml` runs only on `workflow_dispatch` or a `run-ci` pull-request label. All listed runs (47 as of this review) concluded `skipped`; Gradle check has never executed in Actions.

### Claims

Local Swift, UI, backend and website test claims (V-001–V-017, V-021–V-023) were not re-executed on 28 November 2026. Their 26 September verdicts are retained below as historical record only; current status for those claims is **UNVERIFIED**. V-018 remains **FAILED** (the live download page still has no real App Store link and has not been redeployed). V-019 and V-020 remain **UNVERIFIABLE**.

## Crash investigation addendum — build 15 locally verified

The user's build 14 iPhone report is a main-thread SIGABRT caused by SwiftData's generic registered-model cast. UUID-matched archive symbolication resolves the application frame to `SharedListSyncEngine.handleDidSave`, source line 634 in that build. An isolated wrong-type reproduction exits -6; existential resolution followed by conditional casts exits 0. These focused results confirm the mechanism, not the complete application's readiness.

Build 15 adds typed/context-bound save dispatch, stale-view and reorder defenses, checked money/hash arithmetic, and async list lifecycle/identity checks after suspension, including reconciliation. Simulator test commands now use ad-hoc signing to retain App Group entitlements and 180-second per-test limits; unsigned device Release/Watch commands are unchanged. Independent source review is complete. **Build 15 unit tests passed: 133 tests in 25 suites, 0.385 seconds. All four final UI cases passed across the signed run and a focused rerun. The development-signed Release archive and all four bundle signature/App Group/privacy/version checks passed.** See [crash evidence and limits](docs/review/crash-fix-2026-09-26.md). External production gates below remain open.

## What the app does

Clearlist is a local-first household shopping app with grocery/general/packing lists, collaborative collection, reusable templates, receipts and spending history. SwiftData/CloudKit own personal device data; Supabase supplies authentication, account-owned backups, shared lists, invitations and receipt parsing. Widgets, Siri, share extension and Watch provide companion entry points. The restored website offers public landing/get/join/privacy/support pages; browser signup and editing are withdrawn.

## Current implementation

- Account scope and generation fence requests, models, journals, backups and companion snapshots. Sign-out preserves personal iCloud data and other accounts' queued work. Unknown legacy ownership remains quarantined with explicit recovery/export.
- Apple-confirmed account deletion persists the exact proof and bearer together with the session, resumes after session expiry/revocation and retains proof through failed local cleanup. A production single-flight helper rejects duplicate requests before token refresh; its suspended-call regression was added. Cleanup commits signed-out state only after fallible work succeeds.
- Cross-process inbox writes use a shared file lock plus atomic replacement; consumers save data and operation receipts before exact-ID acknowledgment. Unavailable/read-only import targets retain payloads and expose recovery. Watch source sequences persist with item mutations to reject reversed/duplicate delivery.
- Combined shopping tracks added/deleted items and permission revocation while retaining collected progress. Prior order, viewer, currency/unit, offline journal and welcome/shopping UI fixes remain. Photos scanning requires opt-in.
- The exact database schema/history is recovered with an empty-destination bootstrap. Backend deletion verifies Apple proof, revokes provider/session access, cleans Storage/Auth and retains nonidentifying retry receipts. Profiles are owner-readable. Receipt requests/responses are bounded and failed paid attempts capped. The legacy proxy and two unused Edge endpoints are retired locally.
- Public pages use bounded invite tokens and fixed native links without automatic redemption. App Store/TestFlight URLs are allowlisted and mandatory for live builds. SFTP requires pinned host keys and normalized docroots; same-destination deployments serialize.

The configuration-only privacy amendment adds App Group defaults reason `1C8F.1` to all four targets and linked, non-tracking User ID/Other User Content declarations to the main app. Actual Supabase account-ID/list-name/note payloads support the declarations. Apple distinguishes same-App-Group defaults from app-only defaults and defines these collected-data categories in its [required API reasons](https://developer.apple.com/documentation/bundleresources/app-privacy-configuration/nsprivacyaccessedapitypes/nsprivacyaccessedapitype) and [data-type reference](https://developer.apple.com/documentation/bundleresources/app-privacy-configuration/nsprivacycollecteddatatypes/nsprivacycollecteddatatype). That earlier amendment did not change Swift behavior; the later build 15 crash follow-up does. Build 15 now also passes the Release archive and four-bundle verification; see [current sanitized bundle evidence](docs/review/signed-bundle-verification-build-15.json). Historical signed package validation passed for all four bundles; the main Apple Sign In, CloudKit and associated-domain entitlements were also checked. See [sanitized bundle evidence](docs/review/signed-bundle-verification.json). This is a development archive, not an App Store distribution export or upload.

A final backend review found a SECURITY DEFINER bypass of restrictive active-account policies. The guard migration and executable prepatch/postpatch regression are independently reviewed and the final 23-test suite passed. The dry-run plan lists exactly the four reviewed pending migrations; none has been applied to the live project.

## Final local evidence

| Check | Current evidence |
| --- | --- |
| Build 15 Swift unit tests | 133 tests in 25 suites passed in 0.385 seconds with ad-hoc simulator signing |
| Build 15 core UI/runtime tests | Four final cases passed across signed run plus focused test-only correction rerun; see qualification below |
| iOS Release build | Build 15 signed Release archive at `f06cbfe` passed; no separate current unsigned Release run is claimed |
| Watch simulator build | Build 15 compiled for both simulator architectures as a signed-test dependency; physical pairing unverified |
| Signed development archive | Build 15 at `f06cbfe` passed: all four bundle signatures, provisioned/signed App Groups, privacy manifests and bundle version 15 verified |
| App Store distribution export | FAILED: no usable Xcode account/token or iOS Distribution certificate; no upload/install occurred |
| Privacy manifest amendment | All four source and signed-bundle declarations verified |
| iPad and app accessibility review | Not completed; website mobile/dark review is separate |
| Backend regression suite | 23 passed after the final definer-guard fix; targeted updated bootstrap/full-schema 5 also passed |
| Five complete Edge entrypoint Deno checks | All five passed with locked dependencies; final change was SQL only |
| Public website | 18 tests passed; TypeScript/Vite build passed; npm audit reported 0 vulnerabilities |
| Website browser review | 12 desktop/mobile/light/dark page checks passed; no horizontal overflow or JavaScript errors; screenshots inspected |
| Production App Group inbox | Four writer processes, 200 operations, concurrent exact-ID consumer: passed |
| Workflow review / secret scan | Website PR tests/build/release gate present; pinned Gitleaks checksum verified; final local scan reported 0 leaks |
| Diff whitespace for reviewed web/queue changes | Passed |

The historical pre-crash-follow-up summary records 118 results: 117 passing Swift tests and one synthetic UI-runner initialization failure, with zero UI test cases executed. This is a runner/infrastructure failure rather than an executed app-test failure. The shell script was updated while an earlier invocation was executing, producing a later EOF error; the checked-in script passes `bash -n`. The complete pipeline is not marked passed; the standalone unsigned iOS Release check passed, and the Watch/development archive checks are recorded separately. The final isolated iOS 26.4 boot still waited on BackBoard after heavy builds completed and timed out after 120 seconds (exit 124). No UI test ran in that baseline attempt. All four final UI cases passed across the ad-hoc signed run and a focused rerun. The original run had three passes and one test-input assertion failure; deterministic whole-field replacement corrected the UI test only, and the repeated open/share-prompt/edit/relaunch case then passed in 90.351 seconds. The original full run is not reported as exit 0. iPhone large-text/dark-mode coverage passed; iPad and VoiceOver checks remain outstanding.

[check-results.txt](docs/review/check-results.txt) records commands and local artifact paths. Tests use local mocks and embedded PostgreSQL; they do not call paid providers or change live data. Full-schema fixtures use recovered app DDL with minimal Supabase auth/storage stand-ins. They are not a hosted restore, realtime-delivery or actual Apple revocation test.

Current website screenshots: [desktop](docs/review/website-desktop.png), [phone](docs/review/website-phone.png), and [dark invitation](docs/review/website-invite-dark.png). The browser checks cover home, invitation, get and support layouts; they are not a hosting or native universal-link test.

Historical first-pass evidence: commit `b60b4d7` passed 92 unit tests in 19 suites, two core UI tests, unsigned iOS Release and Watch builds. The UI flow creates a list, adds Milk/Bread, collects Milk, enters shopping and confirms state after relaunch. Existing [welcome](docs/review/welcome-after.png), [home](docs/review/home-after.png), [shopping](docs/review/shopping-after.png) and [persisted-list](docs/review/persisted-list-after.png) screenshots document that run at standard text size. These results do not substitute for the current final run.

## Remaining release gates

1. **Distribution signing and device verification:** build 15 passed 133 unit tests, all four final core UI cases and the development-signed Release archive with all four bundle checks. Watch simulator compilation passed as a signed-test dependency. Local App Store export failed for missing Xcode account/token and iOS Distribution certificate; configure these before producing a TestFlight/App Store package. No upload/install occurred. The four UI passes span an initial run and a focused test-only correction rerun, not one successful original invocation.
   **28 November 2026:** not re-verified. No later App Store or TestFlight package, upload, or signed-device evidence was reviewed. This remains an owner-only item (Xcode account/token and iOS Distribution certificate).
2. **Staged backend rollout and hosted validation:** correct live-project CLI access and exact schema recovery are confirmed, with zero owner/membership audit violations. No fixes have been deployed. Apply reviewed migrations/functions to an isolated staging environment and check grants/RLS, expired/deleting accounts, owner/editor/viewer/revoked access, invite contention, deletion failure phases, Storage cleanup, secrets and recovery. Bootstrap tests do not configure hosted Auth, provider secrets, backups or CloudKit.
   **28 November 2026:** not re-verified. This review did not inspect the live Supabase project or apply migrations. Rollout and hosted validation remain owner-only.
3. **Signed/device/cloud checks:** validate a signed-device launch and Sign in with Apple/deletion, CloudKit schema and sync, two-account/offline/realtime transitions, real Watch pairing, widgets/Siri/share extension and universal links. Exercise permissions and receipt-provider failures without claiming simulator tests cover them. Complete iPad and VoiceOver checks and broader device accessibility review; the focused iPhone dark-mode/large-text test passed. `cktool get-teams` found no configured CloudKit management token, so production schema administration requires the owner’s credentials.
   **28 November 2026:** not re-verified. No new signed-device, CloudKit, Watch, widget, Siri, share-extension, universal-link, iPad or VoiceOver evidence was collected. CloudKit management authorization and physical-device checks remain owner-only.
   - **CloudKit schema for the holiday release:** before shipping, deploy the development schema to production and confirm these new optional fields exist there, and that a build without them still syncs with one that has them. On `CD_ListItem`: `CD_link` (M1, String), and `CD_crossedOutAt` (Date/Time) and `CD_crossedOutBy` (String) (M2). On `CD_ClearList` (M4): `CD_eventEndDate` (Date/Time), `CD_placeName`, `CD_placeAddress`, `CD_placeMapsID` and `CD_placeTimeZoneID` (String), and `CD_placeLatitude` and `CD_placeLongitude` (Double). Until a field is in the production schema, CloudKit refuses the exports that carry it, so those changes never reach the person's other devices.
4. **Distribution and hosting:** provide the actual App Store/TestFlight URL and verified hosting configuration, deploy the reviewed website/AASA, then smoke-test public links on a signed device. Current source fails closed without a live release URL; the old deployed placeholder has not been replaced by this review. Repository secrets currently contain only the three destination paths (`SFTP_LIVE_PATH`, `SFTP_BETA_PATH`, `SFTP_DEV_PATH`); host/user/key-or-password/known-host credentials and the `CLEARLIST_RELEASE_URL` variable are missing.
   **28 November 2026:** the 26 September secret inventory is out of date. `CLEARLIST_RELEASE_URL` is now set to a TestFlight join URL, and some SFTP secrets are set, but live deploy still fails with `mirror: Login failed: Login incorrect` (see Status update). The live site remains the 25 September build (placeholder App Store id `000000000`, stale `/auth` link, no `/delete-account`, soft-200 for unknown paths). Pull request #6 is required for the Play deletion page and is conflicting with `main`. Planned fix (owner action): a key-based, deploy-only SFTP user, then remove `SFTP_PASSWORD`. A public App Store URL is still required once the app is listed.
5. **Remote release controls:** push/run CI and obtain administrator enforcement for required checks `iOS tests and Apple builds`, `Backend security tests`, `Website tests and build`, and `Secret scan`. Repository write permission is reported, but OAuth push was rejected for missing workflow scope and SSH fallback failed public-key authentication. No remote CI started. Repository administration permission is unavailable and no branch rules are enabled. Confirm release signing/distribution separately.
   **28 November 2026:** `ci.yml` has still only the 18 October 2026 run, which failed immediately on all four jobs (historical billing or spending-limit block). `android.yml` runs have all been skipped. There is no TestFlight or Play upload workflow; an Xcode Cloud manifest is present. A CI trigger change is reported as in progress separately; no open pull request for it was visible on 28 November 2026. Applying the required-check ruleset remains an administrator (owner) action after jobs have run green.

The local App Store distribution export failed because Xcode has no usable account/token and no iOS Distribution certificate. The development-signed Release archive is valid, but a TestFlight/App Store package remains blocked until distribution signing is configured. No upload or device installation was performed.

Concrete owner/operator inputs still required:

### Owner-only items as of 28 November 2026

These cannot be completed in a documentation or application-code pull request. Secret *values* must not be committed or pasted into chat.

- Replace SFTP password authentication with a key-based, deploy-only SFTP user. Once key login works, remove `SFTP_PASSWORD` from the repository Actions secrets. Confirm `SFTP_HOST`, `SFTP_USER`, `SFTP_PORT`, `SFTP_KNOWN_HOSTS`, `SFTP_KEY` and the three destination path secrets against the live host.
- After login is fixed, and after pull request #6 is rebased and merged if the Play deletion page should go live, manually run Actions → Deploy website (dev, then live). The workflow is manual by design.
- Confirm GitHub organisation billing and the Actions spending limit remain healthy (jobs were blocked on 25 September and 18 October 2026; that was not the 6 November failure mode).
- Configure a usable Xcode account/token and iOS Distribution certificate for the intended team, then retry local App Store distribution export and validate the package before any upload.
- Configure or verify server-only Apple revocation credentials (`APPLE_CLIENT_ID` plus `APPLE_TEAM_ID`, `APPLE_KEY_ID` and `APPLE_PRIVATE_KEY`, or a valid matching `APPLE_CLIENT_SECRET`) in the deployment secret store, not in source files or chat, as documented in [delete-account/README.md](supabase/functions/delete-account/README.md).
- Supply CloudKit management authorization for the intended team/container.
- Android owner steps recorded in `android/STATUS.md`: Firebase (D3), Google OAuth clients (D4), and the Play account with Play App Signing (D7).
- Run remote CI once a trigger change is in place. A repository administrator must separately apply and verify required-check rules.
- Provide a public App Store URL when the app is listed. A TestFlight join URL is already configured as `CLEARLIST_RELEASE_URL`; the live site has not been rebuilt to use it.

The 26 September owner-input list is retained below for the historical record. Item 4 (SFTP credentials and `CLEARLIST_RELEASE_URL` described as missing) is partly superseded: some of those values are now set, but SFTP login still fails, as noted above.

As recorded 26 September 2026:


- Configure a usable Xcode account/token and iOS Distribution certificate for the intended team, then retry local App Store distribution export and validate the package before any upload.

- Configure or verify server-only Apple revocation credentials: `APPLE_CLIENT_ID` plus `APPLE_TEAM_ID`, `APPLE_KEY_ID` and `APPLE_PRIVATE_KEY`, or a valid matching `APPLE_CLIENT_SECRET` as documented in [delete-account/README.md](supabase/functions/delete-account/README.md). Supabase’s Apple provider is enabled, but the returned secret field did not yield a usable native client-secret JWT. The Edge `APPLE_*` secrets are missing; a valid revocation signing credential and actual provider test remain required. Enter secrets through the deployment secret store, not source files or chat.
- Supply CloudKit management authorization for the intended team/container so its production schema can be inspected and deployed where necessary.
- Configure `SFTP_HOST`, `SFTP_USER`, a key or password, independently verified `SFTP_KNOWN_HOSTS`, optional port, and the real `CLEARLIST_RELEASE_URL`; verify all three existing destination paths before upload.
- Refresh GitHub authorization with workflow scope (`gh auth refresh -h github.com -s workflow`) or provide an authorized SSH identity, then run remote CI. An administrator must separately apply and verify required-check rules.

The prepared administrator template is [.github/rulesets/main.json](.github/rulesets/main.json). After the exact named CI jobs have run green, a repository administrator can review and apply it with:

```sh
gh api --method POST repos/MWBMPartners/ClearList/rulesets --input .github/rulesets/main.json
```

This creates a rule; it was not executed by the review. Inspect existing rules first to avoid creating a duplicate, and verify enforcement after application.

No live deployment, production data mutation, paid provider call, App Store submission or remote CI pass is claimed. Source review and passing local tests establish only their stated scope; no guarantee of perfect operation or complete feature coverage is asserted. The 28 November 2026 update is a read-only status review and does not change that limit.

## Per-claim results

Checked: 23. Historical 26 September record: VERIFIED 20; FAILED 1; UNVERIFIABLE 2. Local build 15 execution claims were verified within their scope on that date; distribution export and the external release gates remain blocked. VERIFIED in the 26 September column applies to the precise local claim and evidence shown; it does not imply deployed or device-wide readiness.

**28 November 2026 status:** claims V-001–V-017 and V-021–V-023 were not re-executed and are **UNVERIFIED**. V-018 remains **FAILED**. V-019 and V-020 remain **UNVERIFIABLE**.

| ID | Claim | 26 Sep verdict | 28 Nov status | Evidence |
| --- | --- | --- | --- | --- |
| V-001 | Current Swift unit regressions pass | VERIFIED | UNVERIFIED | Build 15 passed 133 tests in 25 suites in 0.385 seconds with ad-hoc simulator signing. UI/build/archive checks remain separate. |
| V-002 | Current core create/add/collect/shop/relaunch UI flow passes | VERIFIED | UNVERIFIED | Four final UI cases passed across the signed run plus focused test-only correction rerun; repeated cycle case passed in 90.351 seconds. Original full invocation had one test-input assertion failure, not a clean exit. |
| V-003 | Current iOS Release builds | VERIFIED | UNVERIFIED | Development-signed Release archive at `f06cbfe`, build 15, passed. This establishes current Release build evidence, not a separate unsigned run or App Store distribution export. |
| V-004 | Current Watch simulator target builds | VERIFIED | UNVERIFIED | Build 15 Watch simulator compiled for both architectures as a dependency of signed tests. Physical pairing remains separate; this is not a standalone Watch test run. |
| V-005 | Shopping order and live membership changes are implemented | VERIFIED | UNVERIFIED | Production session recomputes membership and permissions, retaining collection progress; expanded Swift tests passed in the historical 117-test run. |
| V-006 | Offline item journal serializes revisions and deletes | VERIFIED | UNVERIFIED | Production coordinator and durable baseline/tombstone reversal/restart/upgrade/deletion regressions passed in the historical 117-test Swift suite. |
| V-007 | Metadata changes preserve explicit budget clearing | VERIFIED | UNVERIFIED | Durable metadata journal and NSNull PATCH regression passed in the historical 117-test Swift suite. |
| V-008 | Reviewed viewer mutation paths are guarded | VERIFIED | UNVERIFIED | Scoped model filters, extension mutation guards and read-only companion controls; historical Swift suite passed; current core UI passed; authenticated multi-user/device runtime remains separate. |
| V-009 | Watch outbox has durable per-source intent ordering | VERIFIED | UNVERIFIED | Sequences allocated under file lock, propagated over both transports, persisted with item mutation; reverse-delivery regression passed in the historical Swift suite; physical pairing remains separate. |
| V-010 | Currency and history-unit regressions are fixed | VERIFIED | UNVERIFIED | Decimal-comma and same-unit regression tests passed in the historical 117-test Swift suite. |
| V-011 | Welcome/shopping UI and Photos opt-in are refined | VERIFIED | UNVERIFIED | Historical screenshot inspection and fresh-install UI assertions; current core UI and focused iPhone dark-mode/large-text checks passed; iPad and VoiceOver remain unverified. |
| V-012 | Retired receipt proxy and unused Edge functions cannot call paid services locally | VERIFIED | UNVERIFIED | Actual retired entrypoint tests passed; replacements still require deployment. |
| V-013 | All reviewed backend authorization paths reject inactive/deleting accounts | VERIFIED | UNVERIFIED | Guarded definer replacements and executable prepatch/postpatch exploit regression passed in final 23 tests; active-account compatibility checked. |
| V-014 | Receipt validation and atomic failed-attempt ceiling are locally tested | VERIFIED | UNVERIFIED | Actual handler/validation/quota regressions passed within the 22-test backend run; final 23-test backend suite also passed. |
| V-015 | Recovered database baseline has a guarded bootstrap | VERIFIED | UNVERIFIED | Exact schema plus 22 historical migration records recovered; transactional empty-environment bootstrap and full app-schema fixtures passed; hosted restore drill remains. |
| V-016 | Account-scoped local lifecycle is implemented | VERIFIED | UNVERIFIED | Shared copies/journals/backups/requests/snapshots carry scope and generation; independent review closed stale proof/keychain/import loss defects; historical Swift suite and builds passed; real-device account transitions remain unverified. |
| V-017 | Resumable confirmed account deletion is implemented | VERIFIED | UNVERIFIED | Fresh Apple proof, exact-request retry ledger, session/storage/Auth cleanup, atomic client auth state and single-flight helper; local backend tests passed, final security follow-up passed; signed integration pending. |
| V-018 | Public download page points to an available real release | FAILED | FAILED | Website source now present and rejects invalid/missing live release URL; actual distribution URL and deployment remain unavailable. 28 Nov: live https://clearl1st.mwbm.io/get is still the 25 September build with placeholder App Store id `000000000`. `CLEARLIST_RELEASE_URL` is now a TestFlight join URL but has not been deployed. Pull request #6 (Play `/delete-account`) is open with conflicts and is not live. |
| V-019 | Live services and signed-device integrations are production-ready | UNVERIFIABLE | UNVERIFIABLE | Correct CLI project access and read-only owner audit confirmed; no deployment or final signed-device/cloud/provider integration evidence. 28 Nov: no new hosted or signed-device evidence was collected. |
| V-020 | Remote CI and repository release controls are green | UNVERIFIABLE | UNVERIFIABLE | Local workflow sources reviewed; OAuth workflow-scope rejection and SSH authentication failure prevented push; no remote jobs/rules established. 28 Nov: `ci.yml` has one run (18 October 2026; all four jobs failed immediately with no runner). `android.yml` runs were all skipped. No TestFlight or Play upload workflow exists; an Xcode Cloud manifest is present. The required-check ruleset is still not applied. |
| V-021 | Public website invitation and deployment guards work locally | VERIFIED | UNVERIFIED | 18 web tests, build and 12 browser page checks passed; audit 0; root-path and deployment concurrency defects fixed. 28 Nov: local web tests were not re-run. Live `/join` and `/get` return HTTP 200 from the 25 September deploy; unknown paths soft-200. This does not re-verify the local test claim. |
| V-022 | App Group inbox preserves concurrent process writes | VERIFIED | UNVERIFIED | Production file inbox harness: four writer processes, 200 operations, concurrent exact-ID consumer, no lost updates; device stress remains separate. |
| V-023 | Development archive signs all four bundles with correct App Group and privacy declarations | VERIFIED | UNVERIFIED | Build 15 at `f06cbfe` passed all four bundle signature, provisioned/signed App Group, privacy and version assertions. Development signing only; distribution export failed for missing Xcode account/token and distribution certificate. |


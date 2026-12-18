# Clearlist verification

Re-checked 28 November 2026 against `main` at `dbbfe48`. On 26 Sep the local build 15 record was written and is kept below as history. It was not re-executed.

**Production verdict: FAIL — release blocked.**

On 26 Sep, local build 15 crash-fix verification was complete within the recorded scope. Account isolation/deletion, transactional queues, live combined shopping and reproducible database bootstrap were implemented in that record. Remaining gates concern distribution signing, deployed configuration, signed-device and cloud integrations, and the open security, privacy and store blockers below. They must not be described as already completed.

Scope of the 26 Sep record: the second implementation pass on `iterate/2026-09-26`, starting from `7dd0469`, plus the subsequent build 14 crash investigation. Swift verification reference for that record: `f06cbfe`. Prior reviewed baseline: `f4ba6e0`; historical Swift-tested source: `389c5f0`; backend commits `7318062` / `db22629`, website `8de05b0`. On 26 Sep, build 15 had changed Swift source and tests, so the earlier 117-test result and Apple builds did not validate build 15. Current code is `dbbfe48`. The 26 Sep record does not validate it.


## Status update — 28 November 2026

Read-only review of GitHub Actions, the live site at https://clearl1st.mwbm.io, and current repository state. This update does not re-run local Swift, backend, or website unit tests, does not apply migrations, does not change secrets or settings, and does not trigger deploys. Times below are Europe/London.

### Re-check at `dbbfe48`

`origin/main` is `dbbfe48` (547 commits after `cba637b`). This pass read the tree, the workflow files, open pull requests, Actions run history and the live site. It did not re-run suites, apply migrations, or change secrets or settings. `docs/TEAM_STATUS.md` is not on `main` (open pull request #10 adds a tracker) and was left alone.

**Static counts at `dbbfe48`.** Checked against the tree. These are source counts, not CI results. **VERIFIED.**

| Count | Figure | Where |
| --- | --- | --- |
| iOS unit | 122 files, 1,806 cases | `@Test` in `ios/ClearlistTests`. Same figure as `android/docs/TEST_PORT_MAP.md`. |
| iOS UI | 21 classes | `ios/ClearlistUITests` (25 Swift files; 4 helpers declare no test class). |
| Watch | 12 | `@Test` in `ios/ClearlistWatch Watch AppTests`. |
| Web | 31 | `it(` in `web/src/App.test.tsx` (4) and `web/src/lib/public-pages.test.ts` (27). |
| Proxy | 3 | `test(` in `proxy/cloudflare-worker.test.mjs`. |
| Supabase | 58 test files | `supabase/tests/*.test.mjs`. |
| Android | 748 JVM test files, 2,893 screenshot goldens, 6 androidTest files | Kotlin under `android/**/src/test`, PNG files under `screenshots/`, Kotlin under `src/androidTest`. |

**Author-reported, no CI run.** The `dbbfe48` commit message reports Android check 7,824 tests with 0 failures or skips, and backend 556. It also reports iOS unit 1,806, Watch 12 and web 31, which match the static counts above. None of those pass numbers was re-run for this review.

**Workflows.** Still only `.github/workflows/ci.yml`, `android.yml` and `deploy-website.yml`. There is no TestFlight or Play upload workflow.

- `ci.yml` is still `workflow_dispatch` only. Its only run is still 18 October 2026 ([39120550742](https://github.com/MWBMPartners/ClearList/actions/runs/39120550742)); all four jobs failed with no runner. The backend job now type-checks `supabase/functions/*/index.ts` instead of five named files. That job has not run on `dbbfe48`. No open pull request changes this trigger. Open pull requests: https://github.com/MWBMPartners/ClearList/pulls
- `android.yml` is path-filtered (`android/**`, `ios/ClearlistTests/**`, and the workflow file), so a docs-only pull request gets no Android check. The Gradle job still runs only on `workflow_dispatch` or a pull request labeled `run-ci`. All 47 listed runs are still `skipped` (newest 7 November 2026). Gradle check has not executed in Actions.
- `deploy-website.yml` is still manual. The branch-name channel fallback is gone; the channel is only the dispatch input. Same-destination uploads still serialize. No deploy has run since 6 November 2026.
- The Xcode Cloud manifest is still `ios/Clearlist.xcodeproj/xcshareddata/xcodecloud/manifest.json`. On this branch and on `main` (16 November 2026) the Default archive action fails: `Project Clearlist.xcodeproj does not exist at Clearlist/Clearlist.xcodeproj`. The project is `ios/Clearlist.xcodeproj`.
  **9 December 2026:** the owner decided to deactivate the Xcode Cloud workflow rather than fix it (it has never built). Deactivating keeps its history and can be undone; the manifest stays so it can be reactivated. With it off, the repository has no automated iOS build or TestFlight upload: iOS builds and tests run with `bash ios/scripts/check.sh` on the Mac or the manual `ci.yml`, and uploads go through Xcode.

**Website source and the live site.** `web/public/.htaccess` rewrites `/join` and `/get` to `invite.html` and `open-app.html`, and `/privacy`, `/support` and `/delete-account` (with or without a trailing slash) to `index.html`. Unknown paths return HTTP 404 and `404.html`. Source also sets `AddType text/javascript .mjs`. Pull request #6 is merged (`d7d9770`). Its deletion page is in source. Draft wording is not rendered unless `VITE_SHOW_DRAFT_POLICY=true`, and nothing from this branch is deployed, so the live site is unchanged. Live https://clearl1st.mwbm.io/get was fetched again this pass: HTTP 200, `Last-Modified` Fri, 25 Sep 2026 21:47:08 GMT, placeholder App Store id `id000000000`, and the stale "Use ClearList in the browser" link to `/auth`. `/delete-account`, `/nonexistent` and `/.well-known/assetlinks.json` each return HTTP 200 HTML of the old page, so a status-code check alone would wrongly pass.

### Website deploy

- Last successful live deploy: 25 September 2026, 22:47 BST (runs [36193372999](https://github.com/MWBMPartners/ClearList/actions/runs/36193372999) and [36193448620](https://github.com/MWBMPartners/ClearList/actions/runs/36193448620)). The public site still serves that build (`Last-Modified` 25 September 2026, 22:43–22:47 BST).
- 25 September and 18 October 2026: some deploy and CI jobs failed immediately with no runner assigned (`runner_id: 0`, no steps). Pull request [#2](https://github.com/MWBMPartners/ClearList/pull/2) records the 25 September message: "The job was not started because recent account payments have failed or your spending limit needs to be increased." The 18 October runs (Deploy [39120550961](https://github.com/MWBMPartners/ClearList/actions/runs/39120550961) and CI [39120550742](https://github.com/MWBMPartners/ClearList/actions/runs/39120550742), 11:46 BST) match that pattern. Likely billing or a spending limit. The 18 October job annotations were not re-read; the logs were no longer available. That is not the 6 November deploy failure.
- 6 November 2026 deploy attempts (`workflow_dispatch` to the live channel, branch `web/android-play-policies`) did start and run. Billing was not the blocker:
  - 01:39 GMT, [42145317318](https://github.com/MWBMPartners/ClearList/actions/runs/42145317318): a website test assertion failed (`expected 'Make room for everyday life…' to contain 'Release link coming soon'`). Later commits on that branch appear to have addressed this; subsequent runs passed the test and build steps.
  - 01:43 GMT, [42145735938](https://github.com/MWBMPartners/ClearList/actions/runs/42145735938): `An explicit absolute SFTP docroot is required.`
  - 08:34, 08:39, 09:09 and 09:16 GMT, last run [42193812966](https://github.com/MWBMPartners/ClearList/actions/runs/42193812966): tests and build passed; upload failed with `mirror: Login failed: Login incorrect` (three retries) then `SFTP upload failed.` Host-key pinning succeeded. A password was presented; a key was not. The 6 November failures are an SFTP login rejection, not a billing limit.
- No deploy has been attempted since 6 November 2026.
- Observed in the 6 November job environment (secret and variable *values* are not recorded here): repository variable `CLEARLIST_RELEASE_URL` is now set to a TestFlight join URL, so the 26 September note that this variable was missing is out of date. Some SFTP secrets are now set (host, user, password, known hosts, and destination paths were present enough for the upload step to run). A deploy key was not presented.
- Planned fix (owner action only): replace password authentication with a key-based, deploy-only SFTP user; remove `SFTP_PASSWORD` once key login works. Do not commit keys or passwords to the repository.

### Live site (https://clearl1st.mwbm.io)

- `/`, `/join`, `/join/`, `/join?token=…`, `/get` and `/get/` return HTTP 200. `/join` and `/get` are the 25 September static pages (`invite.html` / `open-app.html` via Apache `.htaccess`). The earlier `/join` HTTP 404 reported in pull request #2 was from before that day's deploy succeeded.
- The live site is still the 25 September build: placeholder App Store link `id000000000` on `/get`; a stale "Use ClearList in the browser" link to `/auth` (browser signup was later withdrawn); `/privacy` and `/support` are served by the old single-page app.
- `/delete-account`, unknown paths (for example `/nonexistent`) and `/.well-known/assetlinks.json` all return HTTP 200 with the same old HTML page (`Content-Length` 1123, `Last-Modified` 25 September 2026, 21:43 GMT). A status-code check alone would wrongly pass. There is no `/delete-account` page and no Digital Asset Links file on that host.
- Open pull request [#6](https://github.com/MWBMPartners/ClearList/pull/6) (`web/android-play-policies`) is conflicting with `main` (`mergeable_state: dirty`) and is blocked by Compliance. It does not deliver a finished privacy policy: the policy stays incomplete even after a rebase, because `web/src/pages/Legal.tsx` on `main` still has unapproved draft paragraphs, a stale "Last updated 26 September 2026", and no company registered address or number. #6 also carries the `/delete-account` page Play needs, plus support, sitemap and rewrite updates. The deletion URL cannot go into Play until that pull request is merged, a live deploy has succeeded, and the page has been checked on the live site. The privacy policy cannot go into Play until the drafts are approved or removed and the missing disclosures are written.

### CI and distribution workflows

- Three workflows only: `deploy-website.yml`, `ci.yml` and `android.yml`. There is no TestFlight or Play Store upload workflow. iOS distribution automation present in the repository is the Xcode Cloud manifest at `ios/Clearlist.xcodeproj/xcshareddata/xcodecloud/manifest.json`.
- `ci.yml` is manual-only (`workflow_dispatch`). Its only run is 18 October 2026 ([39120550742](https://github.com/MWBMPartners/ClearList/actions/runs/39120550742)); all four jobs (Secret scan, Website tests and build, iOS tests and Apple builds, Backend security tests) failed immediately with no runner. Likely billing or a spending limit; those job annotations were not re-read. The four required checks in [.github/rulesets/main.json](.github/rulesets/main.json) are these `ci.yml` jobs. They do not run on pull requests. Applying that ruleset unchanged would block every pull request. The repository rulesets list is empty, so `main` is unprotected. No open pull request changes the `ci.yml` trigger. Open pull requests: https://github.com/MWBMPartners/ClearList/pulls
- `android.yml` is path-filtered (`android/**`, `ios/ClearlistTests/**`, and the workflow file), so a docs-only pull request gets no checks from it. The Gradle job runs only on `workflow_dispatch` or a `run-ci` label. All listed runs (47 as of this review) concluded `skipped`; Gradle check has never executed in Actions.

### Claims

Local Swift, UI, backend and website test claims (V-001–V-017, V-021–V-023) were not re-executed on 28 November 2026. Their 26 September verdicts are retained below as historical record only; current status for those claims is **UNVERIFIED**. V-018 remains **FAILED** (the live download page still has no real App Store link and has not been redeployed). V-019 and V-020 remain **UNVERIFIABLE**.

## Crash investigation addendum — build 15 locally verified

The user's build 14 iPhone report is a main-thread SIGABRT caused by SwiftData's generic registered-model cast. UUID-matched archive symbolication resolves the application frame to `SharedListSyncEngine.handleDidSave`, source line 634 in that build. An isolated wrong-type reproduction exits -6; existential resolution followed by conditional casts exits 0. These focused results confirm the mechanism, not the complete application's readiness.

Build 15 adds typed/context-bound save dispatch, stale-view and reorder defenses, checked money/hash arithmetic, and async list lifecycle/identity checks after suspension, including reconciliation. Simulator test commands now use ad-hoc signing to retain App Group entitlements and 180-second per-test limits; unsigned device Release/Watch commands are unchanged. Independent source review is complete. **On 26 Sep, build 15 unit tests passed: 133 tests in 25 suites, 0.385 seconds. All four final UI cases passed across the signed run and a focused rerun. The development-signed Release archive and all four bundle signature/App Group/privacy/version checks passed.** See [crash evidence and limits](docs/review/crash-fix-2026-09-26.md). External production gates below remain open.

## What the app does

Clearlist is a local-first household shopping app with grocery/general/packing lists, collaborative collection, reusable templates, receipts and spending history. SwiftData/CloudKit own personal device data; Supabase supplies authentication, account-owned backups, shared lists, invitations and receipt parsing. Widgets, Siri, share extension and Watch provide companion entry points. The restored website offers public landing/get/join/privacy/support pages; browser signup and editing are withdrawn.

## Current implementation

- Account scope and generation fence requests, models, journals, backups and companion snapshots. Sign-out preserves personal iCloud data and other accounts' queued work. Unknown legacy ownership remains quarantined with explicit recovery/export.
- Apple-confirmed account deletion persists the exact proof and bearer together with the session, resumes after session expiry/revocation and retains proof through failed local cleanup. A production single-flight helper rejects duplicate requests before token refresh; its suspended-call regression was added. Cleanup commits signed-out state only after fallible work succeeds.
- Cross-process inbox writes use a shared file lock plus atomic replacement; consumers save data and operation receipts before exact-ID acknowledgment. Unavailable/read-only import targets retain payloads and expose recovery. Watch source sequences persist with item mutations to reject reversed/duplicate delivery.
- Combined shopping tracks added/deleted items and permission revocation while retaining collected progress. Prior order, viewer, currency/unit, offline journal and welcome/shopping UI fixes remain. Photos scanning requires opt-in.
- The exact database schema/history is recovered with an empty-destination bootstrap. Backend deletion verifies Apple proof, revokes provider/session access, cleans Storage/Auth and retains nonidentifying retry receipts. Profiles are owner-readable. Receipt requests/responses are bounded and failed paid attempts capped. The legacy proxy and two unused Edge endpoints are retired locally.
- Public pages use bounded invite tokens and fixed native links. No automatic redemption is true of the website only. The iPhone and Android apps still redeem an invite automatically once the person is signed in (`ContentView.redeemPendingInviteIfPossible`, `AppLinks.redeemPendingIfPossible`). App Store/TestFlight URLs are allowlisted and mandatory for live builds. SFTP requires pinned host keys and normalized docroots; same-destination deployments serialize.

The configuration-only privacy amendment adds App Group defaults reason `1C8F.1` to all four targets and linked, non-tracking User ID/Other User Content declarations to the main app. Actual Supabase account-ID/list-name/note payloads support the declarations. Apple distinguishes same-App-Group defaults from app-only defaults and defines these collected-data categories in its [required API reasons](https://developer.apple.com/documentation/bundleresources/app-privacy-configuration/nsprivacyaccessedapitypes/nsprivacyaccessedapitype) and [data-type reference](https://developer.apple.com/documentation/bundleresources/app-privacy-configuration/nsprivacycollecteddatatypes/nsprivacycollecteddatatype). That earlier amendment did not change Swift behavior; the later build 15 crash follow-up does. Build 15 now also passes the Release archive and four-bundle verification; see [current sanitized bundle evidence](docs/review/signed-bundle-verification-build-15.json). Historical signed package validation passed for all four bundles; the main Apple Sign In, CloudKit and associated-domain entitlements were also checked. See [sanitized bundle evidence](docs/review/signed-bundle-verification.json). This is a development archive, not an App Store distribution export or upload.

A final backend review found a SECURITY DEFINER bypass of restrictive active-account policies. The guard migration and executable prepatch/postpatch regression are independently reviewed. On 26 Sep the final 23-test suite passed. The dry-run plan lists exactly the four reviewed pending migrations; none has been applied to the live project.

## Historical, 26 Sep

The table below is the 26 September build 15 record (`f06cbfe`: 133 Swift unit tests, 23 backend tests, 18 website tests). It is not the count or the result at `dbbfe48`.

| Check | 26 September historical evidence |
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

On 26 Sep, first-pass evidence at commit `b60b4d7` was 92 unit tests in 19 suites, two core UI tests, unsigned iOS Release and Watch builds. The UI flow creates a list, adds Milk/Bread, collects Milk, enters shopping and confirms state after relaunch. Existing [welcome](docs/review/welcome-after.png), [home](docs/review/home-after.png), [shopping](docs/review/shopping-after.png) and [persisted-list](docs/review/persisted-list-after.png) screenshots document that run at standard text size. These results do not substitute for the 26 September build 15 record above, which is itself historical relative to `dbbfe48`.

## Android blockers at `dbbfe48`

These are source and live-site findings. They are **FAIL** for a Play release. They were not exercised on a device.

- `MainActivity` is `android:exported="true"` and its `VIEW` filter accepts every `clearlist://` URL, including `addItems`, with no host restriction (`android/app/src/main/AndroidManifest.xml`).
- `ACCESS_BACKGROUND_LOCATION` is declared (`android/core/platform/src/main/AndroidManifest.xml`). Store Locations does show `BackgroundLocationDisclosure` before the system "Allow all the time" request. Pull request #6 adds a background-location paragraph (draft, not on the live site) and the Play declaration plus demo script in `android/docs/BACKGROUND_LOCATION_PLAY_DECLARATION.md`. The owner still records the video. The OpenFreeMap / Optimise Day paragraph is a separate draft in `web/src/pages/Legal.tsx`.
- No `assetlinks.json` is committed, and https://clearl1st.mwbm.io/.well-known/assetlinks.json returns HTTP 200 HTML (the old page), not JSON. App Links are unverified. A build emits that file only when a signing fingerprint is configured.
- `android:allowBackup="true"` is set, and the privacy policy says nothing about it. Whether the Data safety form must declare that backup is **Compliance to decide**: `android/docs/PLAY_DATA_SAFETY.md` treats Android backup as the platform's, not the app's collection, and still says the privacy policy should mention it.

## Open security, privacy and store blockers at `dbbfe48`

Checked against the tree. Not a device or store-review run.

- **High.** Unconfirmed deep-link writes on Android and iOS. `clearlist://addItems` appends names to the named list with no confirmation: iOS `ContentView.handleAddItemsLink` and Android `ListLinkImports.addItems`. On Android only `MainActivity` has the `clearlist://` intent filter. `ShareActivity` has only an `ACTION_SEND` filter (`android/feature/share/src/main/AndroidManifest.xml`). iOS cannot un-export a URL scheme (`CFBundleURLSchemes` is `clearlist`), so the iOS fix is a confirmation step only.
- **Medium.** iOS recipe import fetches a URL the person supplies (`RecipeImportService.importRecipe`). `isPublicHost` and `RecipeRedirectGuard` refuse a private or non-https host string, including on redirects. They do not check the address that name resolves to, so a public name that points at a private address is still fetched.
- **High.** No Anthropic consent is collected before the first AI receipt scan or booking import (App Store 5.1.2(i)). A scan sends the image once the person uses the scanner (`ClaudeReceiptService`). Booking import shows the sentence "What you share is sent to Anthropic to read it" on the import screen; there is no separate consent record before the first send.
- **Privacy.** `web/src/pages/Legal.tsx` publishes draft paragraphs marked not approved by the owner (booking import, balances and payment links, trip votes). "Last updated" is still 26 September 2026. Two further paragraphs (day map / OpenFreeMap, and link price check) are commented out and also unapproved.
- **Privacy.** The approved policy text does not name Apple Maps (`MKLocalSearch` / `MKMapItem`), WeatherKit, Frankfurter, or the link-preview service. Frankfurter appears only inside an unapproved draft paragraph.
- **Store.** Background location: the in-app disclosure is built (`BackgroundLocationDisclosure`). The Play Console location declaration and its video are still outstanding.
- **Privacy.** `allowBackup="true"` is not mentioned in the privacy policy.

## Remaining release gates

1. **Distribution signing and device verification:** On 26 Sep, build 15 passed 133 unit tests, all four final core UI cases and the development-signed Release archive with all four bundle checks. Watch simulator compilation passed as a signed-test dependency. Local App Store export failed for missing Xcode account/token and iOS Distribution certificate; configure these before producing a TestFlight/App Store package. No upload/install occurred. The four UI passes span an initial run and a focused test-only correction rerun, not one successful original invocation.
   **28 November 2026:** not re-verified. No later App Store or TestFlight package, upload, or signed-device evidence was reviewed. This remains an owner-only item (Xcode account/token and iOS Distribution certificate).
2. **Staged backend rollout and hosted validation:** correct live-project CLI access and exact schema recovery are confirmed, with zero owner/membership audit violations. No fixes have been deployed. Apply reviewed migrations/functions to an isolated staging environment and check grants/RLS, expired/deleting accounts, owner/editor/viewer/revoked access, invite contention, deletion failure phases, Storage cleanup, secrets and recovery. Bootstrap tests do not configure hosted Auth, provider secrets, backups or CloudKit.
   **28 November 2026:** not re-verified. This review did not inspect the live Supabase project or apply migrations. Rollout and hosted validation remain owner-only.
3. **Signed/device/cloud checks:** validate a signed-device launch and Sign in with Apple/deletion, CloudKit schema and sync, two-account/offline/realtime transitions, real Watch pairing, widgets/Siri/share extension and universal links. Exercise permissions and receipt-provider failures without claiming simulator tests cover them. Complete iPad and VoiceOver checks and broader device accessibility review; the focused iPhone dark-mode/large-text test passed. `cktool get-teams` found no configured CloudKit management token, so production schema administration requires the owner’s credentials.
   **28 November 2026:** not re-verified. No new signed-device, CloudKit, Watch, widget, Siri, share-extension, universal-link, iPad or VoiceOver evidence was collected. CloudKit management authorization and physical-device checks remain owner-only.
   - **CloudKit schema for the holiday release:** before shipping, deploy the development schema to production and confirm these new optional fields exist there, and that a build without them still syncs with one that has them. On `CD_ListItem`: `CD_link` (M1, String), and `CD_crossedOutAt` (Date/Time) and `CD_crossedOutBy` (String) (M2). On `CD_ClearList` (M4): `CD_eventEndDate` (Date/Time), `CD_placeName`, `CD_placeAddress`, `CD_placeMapsID` and `CD_placeTimeZoneID` (String), and `CD_placeLatitude` and `CD_placeLongitude` (Double). Until a field is in the production schema, CloudKit refuses the exports that carry it, so those changes never reach the person's other devices.
4. **Distribution and hosting:** provide the actual App Store/TestFlight URL and verified hosting configuration, deploy the reviewed website/AASA, then smoke-test public links on a signed device. Current source fails closed without a live release URL; the old deployed placeholder has not been replaced by this review. On 26 Sep the repository secrets were recorded as only the three destination paths (`SFTP_LIVE_PATH`, `SFTP_BETA_PATH`, `SFTP_DEV_PATH`), with host, user, key-or-password, known-host credentials and `CLEARLIST_RELEASE_URL` missing.
   **28 November 2026:** those credentials are not missing. `CLEARLIST_RELEASE_URL` is set to a TestFlight join URL, and some SFTP secrets are set. Since 6 November the server rejects the login (`mirror: Login failed: Login incorrect`). Replacing password authentication with a key-based, deploy-only SFTP user, then removing `SFTP_PASSWORD`, is an owner action. The live site remains the 25 September build (placeholder App Store id `000000000`, stale `/auth` link, no `/delete-account`, soft-200 for unknown paths). Pull request #6 is required for the Play deletion page. It is rebased onto `main` and in review, not conflicting. The deletion URL cannot go into Play until it is merged, deployed, and the live page is checked. The new policy wording stays draft until the owner approves it, so the published page is still incomplete. A public App Store URL is still required once the app is listed.
5. **Remote release controls:** push/run CI and obtain administrator enforcement for required checks `iOS tests and Apple builds`, `Backend security tests`, `Website tests and build`, and `Secret scan`. Repository write permission is reported, but OAuth push was rejected for missing workflow scope and SSH fallback failed public-key authentication. No remote CI started. Repository administration permission is unavailable and no branch rules are enabled. Confirm release signing/distribution separately.
   **28 November 2026:** `ci.yml` has still only the 18 October 2026 run, which failed immediately on all four jobs (likely billing or a spending limit; annotations not re-read). `android.yml` is path-filtered, so docs pull requests get no checks from it, and its listed runs were skipped. There is no TestFlight or Play upload workflow. Xcode Cloud in App Store Connect still points at `Clearlist/Clearlist.xcodeproj`. The four required checks exist only as manual `ci.yml` jobs, so applying the ruleset unchanged would block every pull request. `main` is unprotected.

The local App Store distribution export failed because Xcode has no usable account/token and no iOS Distribution certificate. The development-signed Release archive is valid, but a TestFlight/App Store package remains blocked until distribution signing is configured. No upload or device installation was performed.

Concrete owner/operator inputs still required:

### Owner-only items

These cannot be completed in a documentation pull request. Secret *values* must not be committed or pasted into chat. The 26 September list and the 28 November list are one list as of the `dbbfe48` re-check. The 26 September wording that SFTP credentials and `CLEARLIST_RELEASE_URL` were missing is superseded: some of those values are set, and SFTP login still fails.

- Replace SFTP password authentication with a key-based, deploy-only SFTP user. Once key login works, remove `SFTP_PASSWORD` from the repository Actions secrets. Confirm `SFTP_HOST`, `SFTP_USER`, `SFTP_PORT`, `SFTP_KNOWN_HOSTS`, `SFTP_KEY` and the three destination path secrets against the live host.
- Do not deploy current `main` to the website until the draft paragraphs in `web/src/pages/Legal.tsx` are approved or removed.
- After login works, merge pull request #6 once its draft wording is approved. It is rebased onto `main` and in review. The `/delete-account` URL cannot go into Play until that pull request is merged, a live deploy has succeeded, and the live page has been checked. Nothing in the draft policy deploys before that approval. Then manually run Actions → Deploy website (dev, then live). The workflow is `workflow_dispatch` only.
- Put the company's registered address and number in the privacy policy.
- Background location stays. The in-app disclosure is built, and pull request #6 has the policy paragraph plus the Play declaration and video script. The owner still records the video on an Android 11+ device.
- Confirm GitHub organisation billing and the Actions spending limit remain healthy (jobs were blocked on 25 September and 18 October 2026; that was not the 6 November failure mode).
- Configure a usable Xcode account/token and iOS Distribution certificate for the intended team, then retry local App Store distribution export and validate the package before any upload.
- Xcode Cloud in App Store Connect still points at `Clearlist/Clearlist.xcodeproj`. Owner decision, 9 December 2026: deactivate the Default workflow instead of repointing it to `ios/Clearlist.xcodeproj` (App Store Connect ▸ the app ▸ Xcode Cloud ▸ Manage Workflows ▸ ••• ▸ Deactivate). Repoint it only if Xcode Cloud is wanted again for TestFlight.
- Configure or verify server-only Apple revocation credentials (`APPLE_CLIENT_ID` plus `APPLE_TEAM_ID`, `APPLE_KEY_ID` and `APPLE_PRIVATE_KEY`, or a valid matching `APPLE_CLIENT_SECRET`) in the deployment secret store, not in source files or chat, as documented in [delete-account/README.md](supabase/functions/delete-account/README.md). On 26 September the Edge `APPLE_*` secrets were recorded as missing, and the returned provider secret did not yield a usable native client-secret JWT. That secret store was not re-read for this re-check.
- Supply CloudKit management authorization for the intended team/container, and deploy the holiday-release fields in gate 3 before a build that sends them ships. Production deployment of those fields is **UNVERIFIED**.
- Android owner steps recorded in `android/STATUS.md`: Firebase (D3), Google OAuth clients (D4), and the Play account with Play App Signing (D7).
- `ci.yml` is still manual-only. Run remote CI once a trigger change is in place, if one is still wanted. Refreshing GitHub authorization with workflow scope (`gh auth refresh -h github.com -s workflow`), or an authorized SSH identity, remains an owner step when a workflow file itself has to be pushed. A repository administrator must separately apply and verify required-check rules.
- Provide a public App Store URL when the app is listed. A TestFlight join URL is already configured as `CLEARLIST_RELEASE_URL`; the live site has not been rebuilt to use it.

The prepared administrator template is [.github/rulesets/main.json](.github/rulesets/main.json). Its four required checks come only from manual `ci.yml`, so applying it unchanged would block every pull request. `main` is unprotected (the rulesets list is empty). After those jobs have a way to run on pull requests and have gone green, a repository administrator can review and apply it with:

```sh
gh api --method POST repos/MWBMPartners/ClearList/rulesets --input .github/rulesets/main.json
```

This creates a rule; it was not executed by the review. Inspect existing rules first to avoid creating a duplicate, and verify enforcement after application.

No live deployment, production data mutation, paid provider call, App Store submission or remote CI pass is claimed. Source review and 26 Sep local tests establish only their stated scope; no guarantee of perfect operation or complete feature coverage is asserted. The 28 November 2026 update is a read-only status review and does not change that limit.

## Per-claim results

Checked: 23. Historical 26 September record: VERIFIED 20; FAILED 1; UNVERIFIABLE 2. The 133 Swift tests, 23 backend tests and 18 website tests cited in this table are that 26 September record, not the counts at `dbbfe48`. 117 was the Swift suite before the build 15 crash fix; the build 15 table records 133. Local build 15 execution claims were verified within their scope on that date; distribution export and the external release gates remain blocked. VERIFIED in the 26 September column applies to the precise local claim and evidence shown; it does not imply deployed or device-wide readiness.

**28 November 2026 status:** V-001, V-003 and V-021 are **SUPERSEDED** by the static counts at `dbbfe48` (those suites were not executed here). V-002, V-004–V-017, V-022 and V-023 were not re-executed and are **UNVERIFIED**. V-018 remains **FAILED**. V-019 and V-020 remain **UNVERIFIABLE**.

| ID | Claim | 26 Sep verdict | 28 Nov status | Evidence |
| --- | --- | --- | --- | --- |
| V-001 | Current Swift unit regressions pass | VERIFIED | SUPERSEDED | On 26 Sep, build 15 passed 133 tests in 25 suites in 0.385 seconds. Superseded at `dbbfe48` by the static count: 122 files, 1,806 cases. Those cases were not executed in this review. The commit message's 1,806 is author-reported, no CI run. |
| V-002 | Current core create/add/collect/shop/relaunch UI flow passes | VERIFIED | UNVERIFIED | On 26 Sep, four final UI cases passed across the signed run plus focused test-only correction rerun; repeated cycle case passed in 90.351 seconds. Original full invocation had one test-input assertion failure, not a clean exit. |
| V-003 | Current iOS Release builds | VERIFIED | SUPERSEDED | On 26 Sep, the development-signed Release archive at `f06cbfe`, build 15, passed. Superseded as a current result: no archive was produced for `dbbfe48` in this review, and it was not an App Store distribution export. |
| V-004 | Current Watch simulator target builds | VERIFIED | UNVERIFIED | Build 15 Watch simulator compiled for both architectures as a dependency of signed tests. Physical pairing remains separate; this is not a standalone Watch test run. |
| V-005 | Shopping order and live membership changes are implemented | VERIFIED | UNVERIFIED | On 26 Sep, the production session recomputes membership and permissions, retaining collection progress. Expanded Swift tests passed in the 117-test suite from before the build 15 crash fix. The build 15 table records 133. |
| V-006 | Offline item journal serializes revisions and deletes | VERIFIED | UNVERIFIED | On 26 Sep, the production coordinator and durable baseline/tombstone reversal/restart/upgrade/deletion regressions passed in the 117-test suite from before the build 15 crash fix. The build 15 table records 133. |
| V-007 | Metadata changes preserve explicit budget clearing | VERIFIED | UNVERIFIED | On 26 Sep, the durable metadata journal and NSNull PATCH regression passed in the 117-test suite from before the build 15 crash fix. The build 15 table records 133. |
| V-008 | Reviewed viewer mutation paths are guarded | VERIFIED | UNVERIFIED | On 26 Sep, scoped model filters, extension mutation guards and read-only companion controls were in place; the Swift suite passed and the core UI passed. Authenticated multi-user/device runtime remains separate. |
| V-009 | Watch outbox has durable per-source intent ordering | VERIFIED | UNVERIFIED | On 26 Sep, sequences were allocated under a file lock, propagated over both transports and persisted with the item mutation. The reverse-delivery regression passed in the Swift suite. Physical pairing remains separate. |
| V-010 | Currency and history-unit regressions are fixed | VERIFIED | UNVERIFIED | On 26 Sep, decimal-comma and same-unit regression tests passed in the 117-test suite from before the build 15 crash fix. The build 15 table records 133. |
| V-011 | Welcome/shopping UI and Photos opt-in are refined | VERIFIED | UNVERIFIED | On 26 Sep, screenshot inspection and fresh-install UI assertions were reviewed, and the core UI and focused iPhone dark-mode/large-text checks passed. iPad and VoiceOver remain unverified. |
| V-012 | Retired receipt proxy and unused Edge functions cannot call paid services locally | VERIFIED | UNVERIFIED | On 26 Sep, retired entrypoint tests passed. Replacements still require deployment. |
| V-013 | All reviewed backend authorization paths reject inactive/deleting accounts | VERIFIED | UNVERIFIED | On 26 Sep, guarded definer replacements and the executable prepatch/postpatch exploit regression passed in the final 23 tests. Active-account compatibility was checked. |
| V-014 | Receipt validation and atomic failed-attempt ceiling are locally tested | VERIFIED | UNVERIFIED | On 26 Sep, handler, validation and quota regressions passed within the 22-test backend run, and the final 23-test backend suite also passed. |
| V-015 | Recovered database baseline has a guarded bootstrap | VERIFIED | UNVERIFIED | On 26 Sep, the exact schema plus 22 historical migration records were recovered, and the transactional empty-environment bootstrap and full app-schema fixtures passed. The hosted restore drill remains. |
| V-016 | Account-scoped local lifecycle is implemented | VERIFIED | UNVERIFIED | On 26 Sep, shared copies, journals, backups, requests and snapshots carried scope and generation. Independent review closed stale proof, keychain and import-loss defects, and the Swift suite and builds passed. Real-device account transitions remain unverified. |
| V-017 | Resumable confirmed account deletion is implemented | VERIFIED | UNVERIFIED | On 26 Sep, fresh Apple proof, the exact-request retry ledger, session, storage and Auth cleanup, atomic client auth state and the single-flight helper were in place. Local backend tests passed, and the final security follow-up passed. Signed integration is pending. |
| V-018 | Public download page points to an available real release | FAILED | FAILED | On 26 Sep, website source rejected an invalid or missing live release URL, and no real distribution URL was deployed. 28 Nov: live https://clearl1st.mwbm.io/get is still the 25 September build with placeholder App Store id `000000000`. `/delete-account` and `/.well-known/assetlinks.json` return HTTP 200 HTML, so a status-code check would wrongly pass. Pull request #6 is rebased onto `main` and in review, with a background-location paragraph and a deletion page, and is not live. |
| V-019 | Live services and signed-device integrations are production-ready | UNVERIFIABLE | UNVERIFIABLE | Correct CLI project access and read-only owner audit confirmed; no deployment or final signed-device/cloud/provider integration evidence. 28 Nov: no new hosted or signed-device evidence was collected. |
| V-020 | Remote CI and repository release controls are green | UNVERIFIABLE | UNVERIFIABLE | Local workflow sources reviewed; OAuth workflow-scope rejection and SSH authentication failure prevented push; no remote jobs/rules established. 28 Nov: `ci.yml` has one run (18 October 2026; all four jobs failed immediately with no runner). `android.yml` runs were all skipped. No TestFlight or Play upload workflow exists; an Xcode Cloud manifest is present. The required-check ruleset is still not applied. |
| V-021 | Public website invitation and deployment guards work locally | VERIFIED | SUPERSEDED | On 26 Sep, 18 web tests, the build and 12 browser page checks passed. Superseded at `dbbfe48` by the static count of 31 `it` cases, which were not executed here. The commit message's 31 is author-reported, no CI run. Live `/delete-account`, unknown paths and `/.well-known/assetlinks.json` return HTTP 200 HTML. |
| V-022 | App Group inbox preserves concurrent process writes | VERIFIED | UNVERIFIED | On 26 Sep, the production file inbox harness passed: four writer processes, 200 operations, a concurrent exact-ID consumer, no lost updates. Device stress remains separate. |
| V-023 | Development archive signs all four bundles with correct App Group and privacy declarations | VERIFIED | UNVERIFIED | On 26 Sep, build 15 at `f06cbfe` passed all four bundle signature, provisioned/signed App Group, privacy and version assertions. Development signing only. Distribution export failed for a missing Xcode account/token and distribution certificate. |


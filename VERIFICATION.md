# Clearlist verification — 26 September 2026

**Production verdict: FAIL — release blocked. Final local review record.** Account isolation/deletion, transactional queues, live combined shopping and reproducible database bootstrap are now implemented. Remaining gates concern current UI/runtime verification, deployed configuration and signed/cloud integrations; they must not be described as already completed.

Scope: the second implementation pass on `iterate/2026-09-26`, starting from `7dd0469`. Final implementation source: `f4ba6e0`; Swift-tested source: `389c5f0`; backend commits `7318062` / `db22629`, website `8de05b0`. Swift source is unchanged after the 117-test unit pass. The only later implementation amendment updates four privacy manifests; source and signed-bundle validation passed.

## What the app does

Clearlist is a local-first household shopping app with grocery/general/packing lists, collaborative collection, reusable templates, receipts and spending history. SwiftData/CloudKit own personal device data; Supabase supplies authentication, account-owned backups, shared lists, invitations and receipt parsing. Widgets, Siri, share extension and Watch provide companion entry points. The restored website offers public landing/get/join/privacy/support pages; browser signup and editing are withdrawn.

## Current implementation

- Account scope and generation fence requests, models, journals, backups and companion snapshots. Sign-out preserves personal iCloud data and other accounts' queued work. Unknown legacy ownership remains quarantined with explicit recovery/export.
- Apple-confirmed account deletion persists the exact proof and bearer together with the session, resumes after session expiry/revocation and retains proof through failed local cleanup. A production single-flight helper rejects duplicate requests before token refresh; its suspended-call regression was added. Cleanup commits signed-out state only after fallible work succeeds.
- Cross-process inbox writes use a shared file lock plus atomic replacement; consumers save data and operation receipts before exact-ID acknowledgment. Unavailable/read-only import targets retain payloads and expose recovery. Watch source sequences persist with item mutations to reject reversed/duplicate delivery.
- Combined shopping tracks added/deleted items and permission revocation while retaining collected progress. Prior order, viewer, currency/unit, offline journal and welcome/shopping UI fixes remain. Photos scanning requires opt-in.
- The exact database schema/history is recovered with an empty-destination bootstrap. Backend deletion verifies Apple proof, revokes provider/session access, cleans Storage/Auth and retains nonidentifying retry receipts. Profiles are owner-readable. Receipt requests/responses are bounded and failed paid attempts capped. The legacy proxy and two unused Edge endpoints are retired locally.
- Public pages use bounded invite tokens and fixed native links without automatic redemption. App Store/TestFlight URLs are allowlisted and mandatory for live builds. SFTP requires pinned host keys and normalized docroots; same-destination deployments serialize.

The configuration-only privacy amendment adds App Group defaults reason `1C8F.1` to all four targets and linked, non-tracking User ID/Other User Content declarations to the main app. Actual Supabase account-ID/list-name/note payloads support the declarations. Apple distinguishes same-App-Group defaults from app-only defaults and defines these collected-data categories in its [required API reasons](https://developer.apple.com/documentation/bundleresources/app-privacy-configuration/nsprivacyaccessedapitypes/nsprivacyaccessedapitype) and [data-type reference](https://developer.apple.com/documentation/bundleresources/app-privacy-configuration/nsprivacycollecteddatatypes/nsprivacycollecteddatatype). Swift behavior and the passing Swift/backend/web results are unchanged. Signed package validation passed for all four bundles; the main Apple Sign In, CloudKit and associated-domain entitlements were also checked. See [sanitized bundle evidence](docs/review/signed-bundle-verification.json). This is a development archive, not an App Store distribution export or upload.

A final backend review found a SECURITY DEFINER bypass of restrictive active-account policies. The guard migration and executable prepatch/postpatch regression are independently reviewed and the final 23-test suite passed. The dry-run plan lists exactly the four reviewed pending migrations; none has been applied to the live project.

## Final local evidence

| Check | Current evidence |
| --- | --- |
| Current Swift unit tests | 117 tests in 21 suites passed in 20.755 seconds |
| Current core UI tests | UNVERIFIABLE: runner failed before any test with `AXDisableAccessibilityOnTermination` / `kAXErrorCannotComplete`; fresh iOS 26.4 simulator also could not start |
| Unsigned iOS Release | Passed at frozen source `389c5f0`; log/result bundle match |
| Watch simulator build | Passed at source `389c5f0`; standalone command exited 0 |
| Signed development archive | Passed at `f4ba6e0`; all four signatures/capabilities verified; development signing only |
| Privacy manifest amendment | All four source and signed-bundle declarations verified |
| iPad and app accessibility review | Not completed; website mobile/dark review is separate |
| Backend regression suite | 23 passed after the final definer-guard fix; targeted updated bootstrap/full-schema 5 also passed |
| Five complete Edge entrypoint Deno checks | All five passed with locked dependencies; final change was SQL only |
| Public website | 18 tests passed; TypeScript/Vite build passed; npm audit reported 0 vulnerabilities |
| Website browser review | 12 desktop/mobile/light/dark page checks passed; no horizontal overflow or JavaScript errors; screenshots inspected |
| Production App Group inbox | Four writer processes, 200 operations, concurrent exact-ID consumer: passed |
| Workflow review / secret scan | Website PR tests/build/release gate present; pinned Gitleaks checksum verified; final local scan reported 0 leaks |
| Diff whitespace for reviewed web/queue changes | Passed |

The finalized result summary records 118 results: 117 passing Swift tests and one synthetic UI-runner initialization failure, with zero UI test cases executed. This is a runner/infrastructure failure rather than an executed app-test failure. The shell script was updated while an earlier invocation was executing, producing a later EOF error; the checked-in script passes `bash -n`. The complete pipeline is not marked passed; the standalone unsigned iOS Release check passed, and the Watch/development archive checks are recorded separately. The final isolated iOS 26.4 boot still waited on BackBoard after heavy builds completed and timed out after 120 seconds (exit 124). No current UI test ran. Local UI, iPad and app accessibility runtime checks are blocked; no further local runs are planned for this pass.

[check-results.txt](docs/review/check-results.txt) records commands and local artifact paths. Tests use local mocks and embedded PostgreSQL; they do not call paid providers or change live data. Full-schema fixtures use recovered app DDL with minimal Supabase auth/storage stand-ins. They are not a hosted restore, realtime-delivery or actual Apple revocation test.

Current website screenshots: [desktop](docs/review/website-desktop.png), [phone](docs/review/website-phone.png), and [dark invitation](docs/review/website-invite-dark.png). The browser checks cover home, invitation, get and support layouts; they are not a hosting or native universal-link test.

Historical first-pass evidence: commit `b60b4d7` passed 92 unit tests in 19 suites, two core UI tests, unsigned iOS Release and Watch builds. The UI flow creates a list, adds Milk/Bread, collects Milk, enters shopping and confirms state after relaunch. Existing [welcome](docs/review/welcome-after.png), [home](docs/review/home-after.png), [shopping](docs/review/shopping-after.png) and [persisted-list](docs/review/persisted-list-after.png) screenshots document that run at standard text size. These results do not substitute for the current final run.

## Remaining release gates

1. **UI and device verification:** obtain current core UI evidence on a working runner. Current unit tests, unsigned Release, Watch and signed development archive checks passed; local UI startup remains unverifiable. Do not promote historical passes to current passes.
2. **Staged backend rollout and hosted validation:** correct live-project CLI access and exact schema recovery are confirmed, with zero owner/membership audit violations. No fixes have been deployed. Apply reviewed migrations/functions to an isolated staging environment and check grants/RLS, expired/deleting accounts, owner/editor/viewer/revoked access, invite contention, deletion failure phases, Storage cleanup, secrets and recovery. Bootstrap tests do not configure hosted Auth, provider secrets, backups or CloudKit.
3. **Signed/device/cloud checks:** validate a signed-device launch and Sign in with Apple/deletion, CloudKit schema and sync, two-account/offline/realtime transitions, real Watch pairing, widgets/Siri/share extension and universal links. Exercise permissions and receipt-provider failures without claiming simulator tests cover them. Complete iPad, dark mode, large text and VoiceOver checks. `cktool get-teams` found no configured CloudKit management token, so production schema administration requires the owner’s credentials.
4. **Distribution and hosting:** provide the actual App Store/TestFlight URL and verified hosting configuration, deploy the reviewed website/AASA, then smoke-test public links on a signed device. Current source fails closed without a live release URL; the old deployed placeholder has not been replaced by this review. Repository secrets currently contain only the three destination paths (`SFTP_LIVE_PATH`, `SFTP_BETA_PATH`, `SFTP_DEV_PATH`); host/user/key-or-password/known-host credentials and the `CLEARLIST_RELEASE_URL` variable are missing.
5. **Remote release controls:** push/run CI and obtain administrator enforcement for required checks `iOS tests and Apple builds`, `Backend security tests`, `Website tests and build`, and `Secret scan`. Repository write permission is reported, but OAuth push was rejected for missing workflow scope and SSH fallback failed public-key authentication. No remote CI started. Repository administration permission is unavailable and no branch rules are enabled. Confirm release signing/distribution separately.

Concrete owner/operator inputs still required:

- Configure or verify server-only Apple revocation credentials: `APPLE_CLIENT_ID` plus `APPLE_TEAM_ID`, `APPLE_KEY_ID` and `APPLE_PRIVATE_KEY`, or a valid matching `APPLE_CLIENT_SECRET` as documented in [delete-account/README.md](supabase/functions/delete-account/README.md). Supabase’s Apple provider is enabled, but the returned secret field did not yield a usable native client-secret JWT. The Edge `APPLE_*` secrets are missing; a valid revocation signing credential and actual provider test remain required. Enter secrets through the deployment secret store, not source files or chat.
- Supply CloudKit management authorization for the intended team/container so its production schema can be inspected and deployed where necessary.
- Configure `SFTP_HOST`, `SFTP_USER`, a key or password, independently verified `SFTP_KNOWN_HOSTS`, optional port, and the real `CLEARLIST_RELEASE_URL`; verify all three existing destination paths before upload.
- Refresh GitHub authorization with workflow scope (`gh auth refresh -h github.com -s workflow`) or provide an authorized SSH identity, then run remote CI. An administrator must separately apply and verify required-check rules.

The prepared administrator template is [.github/rulesets/main.json](.github/rulesets/main.json). After the exact named CI jobs have run green, a repository administrator can review and apply it with:

```sh
gh api --method POST repos/MWBMPartners/ClearList/rulesets --input .github/rulesets/main.json
```

This creates a rule; it was not executed by the review. Inspect existing rules first to avoid creating a duplicate, and verify enforcement after application.

No live deployment, production data mutation, paid provider call, App Store submission or remote CI pass is claimed. Source review and passing local tests establish only their stated scope; no guarantee of perfect operation or complete feature coverage is asserted.

## Per-claim results

Checked: 23. VERIFIED: 19; FAILED: 1; UNVERIFIABLE: 3. VERIFIED applies to the precise local claim and evidence shown; it does not imply deployed or device-wide readiness.

| ID | Claim | Verdict | Evidence |
| --- | --- | --- | --- |
| V-001 | Current Swift unit regressions pass | VERIFIED | Current Swift Testing run passed 117 tests in 21 suites in 20.755 seconds; UI/build checks remain separate. |
| V-002 | Current core create/add/collect/shop/relaunch UI flow passes | UNVERIFIABLE | Current UI runner failed before any test; fresh iOS 26.4 simulator also could not start. Current UI remains environment-blocked after the final 120-second retry; historical two-case pass is separate. |
| V-003 | Current unsigned iOS Release builds | VERIFIED | Unsigned iOS Release at frozen source `389c5f0` passed; log/result bundle match. |
| V-004 | Current Watch simulator target builds | VERIFIED | Watch simulator at source `389c5f0` passed; command exited 0. Physical pairing remains separate. |
| V-005 | Shopping order and live membership changes are implemented | VERIFIED | Production session recomputes membership and permissions, retaining collection progress; expanded Swift tests passed in the current 117-test run. |
| V-006 | Offline item journal serializes revisions and deletes | VERIFIED | Production coordinator and durable baseline/tombstone reversal/restart/upgrade/deletion regressions passed in the current 117-test Swift suite. |
| V-007 | Metadata changes preserve explicit budget clearing | VERIFIED | Durable metadata journal and NSNull PATCH regression passed in the current 117-test Swift suite. |
| V-008 | Reviewed viewer mutation paths are guarded | VERIFIED | Scoped model filters, extension mutation guards and read-only companion controls; current Swift suite passed; runtime UI remains environment-blocked. |
| V-009 | Watch outbox has durable per-source intent ordering | VERIFIED | Sequences allocated under file lock, propagated over both transports, persisted with item mutation; reverse-delivery regression passed in the current Swift suite; physical pairing remains separate. |
| V-010 | Currency and history-unit regressions are fixed | VERIFIED | Decimal-comma and same-unit regression tests passed in the current 117-test Swift suite. |
| V-011 | Welcome/shopping UI and Photos opt-in are refined | VERIFIED | Historical screenshot inspection and fresh-install UI assertions; current UI/iPad/accessibility runtime checks remain blocked. |
| V-012 | Retired receipt proxy and unused Edge functions cannot call paid services locally | VERIFIED | Actual retired entrypoint tests passed; replacements still require deployment. |
| V-013 | All reviewed backend authorization paths reject inactive/deleting accounts | VERIFIED | Guarded definer replacements and executable prepatch/postpatch exploit regression passed in final 23 tests; active-account compatibility checked. |
| V-014 | Receipt validation and atomic failed-attempt ceiling are locally tested | VERIFIED | Actual handler/validation/quota regressions passed within the 22-test backend run; final 23-test backend suite also passed. |
| V-015 | Recovered database baseline has a guarded bootstrap | VERIFIED | Exact schema plus 22 historical migration records recovered; transactional empty-environment bootstrap and full app-schema fixtures passed; hosted restore drill remains. |
| V-016 | Account-scoped local lifecycle is implemented | VERIFIED | Shared copies/journals/backups/requests/snapshots carry scope and generation; independent review closed stale proof/keychain/import loss defects; current Swift suite and builds passed; real-device account transitions remain unverified. |
| V-017 | Resumable confirmed account deletion is implemented | VERIFIED | Fresh Apple proof, exact-request retry ledger, session/storage/Auth cleanup, atomic client auth state and single-flight helper; local backend tests passed, final security follow-up passed; signed integration pending. |
| V-018 | Public download page points to an available real release | FAILED | Website source now present and rejects invalid/missing live release URL; actual distribution URL and deployment remain unavailable. |
| V-019 | Live services and signed-device integrations are production-ready | UNVERIFIABLE | Correct CLI project access and read-only owner audit confirmed; no deployment or final signed-device/cloud/provider integration evidence. |
| V-020 | Remote CI and repository release controls are green | UNVERIFIABLE | Local workflow sources reviewed; OAuth workflow-scope rejection and SSH authentication failure prevented push; no remote jobs/rules established. |
| V-021 | Public website invitation and deployment guards work locally | VERIFIED | 18 web tests, build and 12 browser page checks passed; audit 0; root-path and deployment concurrency defects fixed. |
| V-022 | App Group inbox preserves concurrent process writes | VERIFIED | Production file inbox harness: four writer processes, 200 operations, concurrent exact-ID consumer, no lost updates; device stress remains separate. |
| V-023 | Development archive signs all four bundles with correct App Group and privacy declarations | VERIFIED | Archive `f4ba6e0` passed; deep/strict signatures, signed/provisioned App Groups and bundled manifests verified. Main Apple Sign In/CloudKit/associated domains checked; development signing only. |

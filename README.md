# Clearlist

Clearlist is a local-first shopping and household-list app for iPhone, with an Apple Watch companion, widgets, Siri shortcuts, and a share extension. It supports shared shopping lists, reusable templates, receipt capture, purchase history, and spending insights.

## Build and test

Open `Clearlist/Clearlist.xcodeproj` in Xcode. The iPhone app requires iOS 26.2 or later; this review uses Xcode 26.6. There are no third-party Swift package dependencies.

For a simulator build:

```sh
xcodebuild -project Clearlist/Clearlist.xcodeproj \
  -scheme Clearlist -destination 'generic/platform=iOS Simulator' \
build CODE_SIGNING_ALLOWED=NO
```

Run the same Apple checks used in CI with `bash scripts/check.sh`. It selects an available iPhone running iOS 26.2 or newer, runs the unit and core UI tests, and builds iOS Release and the Watch app. Simulator tests use ad-hoc signing to preserve App Group entitlements; no paid signing identity is required. Each test has a 180-second execution timeout. Set `SIMULATOR_UDID` to choose a specific simulator and `CHECK_OUTPUT_DIR` to choose where logs and result bundles are retained. The GitHub workflow uses macOS 26 with Xcode 26.6 and does not deploy or sign releases.

Find an available iPhone simulator using `xcrun simctl list devices available`, then run the shared unit/UI test scheme with its UUID:

```sh
xcodebuild -project Clearlist/Clearlist.xcodeproj \
  -scheme Clearlist -destination 'platform=iOS Simulator,id=<SIMULATOR_UUID>' \
  -parallel-testing-enabled NO \
  -test-timeouts-enabled YES -default-test-execution-time-allowance 180 \
  -maximum-test-execution-time-allowance 180 \
  test CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES
```

Use `-only-testing:ClearlistTests` for the model/service suite. The Watch target can be built independently:

```sh
xcodebuild -project Clearlist/Clearlist.xcodeproj \
  -scheme 'ClearlistWatch Watch App' \
  -destination 'generic/platform=watchOS Simulator' \
  build CODE_SIGNING_ALLOWED=NO
```

## Configuration

- **Local use:** choose “Continue without signing in.” Lists remain usable without a Supabase account.
- **Apple capabilities:** device distribution needs matching provisioning for Sign in with Apple, CloudKit container `iCloud.com.mwbm.Clearlist`, App Group `group.com.mwbm.Clearlist`, notifications, and the app/extension bundle identifiers. Validate the signed archive, not just the simulator build.
- **CloudKit:** deploy the model schema to the intended CloudKit environment before distribution. The app records CloudKit container failures and falls back to local storage; fallback does not prove cloud sync works.
- **Supabase:** the client configuration lives in `ServicesSupabaseManager.swift`. Public client keys belong in the client; service-role and AI provider secrets must remain server-side. Verify the intended project before any CLI linking or deployment.
- **Account deletion:** deploying `supabase/functions/delete-account` requires server-only Apple revocation credentials matching the native client. Configure them through the secret store using [the endpoint instructions](supabase/functions/delete-account/README.md); tests with mock Apple responses do not establish real provider revocation.
- **Receipt parsing:** the supported shared service is `supabase/functions/parse-receipt`. Configure its server environment and authenticated quota backend before enabling it for users. Do not deploy the legacy `proxy/` worker as an unauthenticated alternative.
- **Invites:** the app declares `applinks:clearl1st.mwbm.io`. That host must serve the matching Apple App Site Association file and public join/get pages. The reviewed public site and AASA are in `web/`; configure a real release URL and verify signed-device handling after deployment.
- **Permissions:** camera, photos, microphone, speech, calendar, and location features require user consent. Exercise their denied-permission paths on a device.

## AI agents (bring your own)

People can let **their own** AI agent (Claude, ChatGPT/Dots, any MCP client)
work through lists they choose, one item at a time, in order. Clearlist runs no
AI model and holds no AI key for this. Spec: [docs/ai-agent-spec.md](docs/ai-agent-spec.md).
For people: [docs/connect-your-ai.md](docs/connect-your-ai.md). Rollout:
[supabase/ROLLOUT.md](supabase/ROLLOUT.md#ai-agents-bring-your-own).

```mermaid
flowchart LR
  subgraph Phone["iPhone app"]
    A["Robot on AI lists · ⋯ → AI Can See This List,<br/>Pause, AI Settings (consent, mode, brief, Slack)"]
    B["Item rows: queued · working · question · couldn't do<br/>· Done by AI (redo with feedback)"]
    C["Settings → Connect your AI ·<br/>Connected AI apps · AI activity"]
  end
  subgraph Supabase
    DB[("Postgres<br/>RLS + AI rules,<br/>claim queue, audit log")]
    RT["Realtime"]
    AUTH["Auth: OAuth 2.1 server<br/>(DCR, PKCE, refresh)"]
    MCP["Edge Function mcp<br/>(MCP, Streamable HTTP)"]
    SL["Edge Function notify-slack"]
    AN["Edge Function ai-notify"]
  end
  WEB["Website /oauth/consent<br/>(Sign in with Apple, Allow/Deny)"]
  AGENT["Person's AI agent<br/>(Claude, ChatGPT/Dots…)"]
  SLACK["Person's Slack channel"]
  APNS["Apple push → person's iPhone"]

  A -- "set_list_ai_settings, sync" --> DB
  DB -- "AI state, live" --> RT --> B
  AGENT -- "1. connect" --> AUTH --> WEB
  WEB -- "permissions, approve" --> AUTH
  AGENT -- "2. tools with the person's token" --> MCP
  MCP -- "ai_mcp_* (RLS applies)" --> DB
  DB -- "pg_net nudge" --> SL --> SLACK -.-> AGENT
  DB -- "pg_net nudge (question, done, couldn't do)" --> AN --> APNS
  C -- "grants, revoke, activity" --> AUTH & DB
```

- **Who can do what** is decided in the database (`20261022120000_ai_agents`).
  Tokens from Supabase's OAuth server carry a `client_id` claim. Such "AI
  tokens" may only call the `ai_mcp_*` functions (a PostgREST pre-request gate).
  RLS shows them only AI-enabled lists their person owns. A guard trigger lets
  them change only the item they claimed, within the list's mode and the
  permissions ticked on the consent page. Every check needs a live Auth
  session, so revoking is immediate.
- **Queue:** `claim_next_ai_item` hands out one item per list at a time, in
  list order, and pauses at a question. Abandoned claims go back after 30
  minutes, or fail after 3 tries (pg_cron every 10 minutes).
- **Sync:** turning AI on syncs a personal list two-way, like a shared list
  with nobody invited, so agent results arrive live through Realtime.
- **Notifications:** when an agent asks a question, finishes an item or can't
  do one, the database queues a push for the list's owner and wakes
  `ai-notify` (questions at once, the rest at most once a minute per list; a
  muted list stays quiet).
- **Environment variables:** [.env.example](.env.example) (mcp: optional
  `MCP_PUBLIC_URL`, `MCP_RATE_PER_MINUTE`, `MCP_RATE_PER_DAY`; ai-notify and
  notify-slack: `AI_WEBHOOK_SECRET` plus Vault `ai_functions_url` /
  `ai_webhook_secret`; ai-notify also uses the existing `APNS_*`).
- **Deploy:** push the migrations, then deploy `mcp`, `ai-notify` and
  `notify-slack` with `--no-verify-jwt` (full steps in ROLLOUT.md).
- **Tests:**
  ```sh
  npm test --prefix supabase/tests        # database rules, queue, notifications, Slack, tokens (Node + PGlite)
  deno test --config supabase/tests/deno/deno.json --allow-read --allow-env --allow-sys supabase/tests/deno/   # MCP end to end
  deno check --frozen --config supabase/functions/deno.json supabase/functions/*/index.ts
  npm test --prefix web                   # consent page rules
  ```
  iOS: `AIAgentsTests` (unit) and `AIAgentsUITests`. Debug builds accept
  `-ClearlistAIPreview` (AI screens with sample data, no server) and
  `-ClearlistGallery ai|ailist|aiitem|aidone|aipaused|aihome|aiconsent|aiconnect|aiapps|aiactivity`.
- **Later, not built:** a long-running background runner or built-in worker,
  a person's own API key, parallel work per list, push-style wake-ups.

## Backend reproducibility and release status

The historical SQL chain omitted manually created objects. The exact recovered baseline and 22 historical migration records are now in `supabase/bootstrap/`, with a guarded transactional fresh-environment restore. Follow [its instructions](supabase/bootstrap/README.md); do not replay the incomplete historical chain or overwrite live migration history. Embedded PostgreSQL regressions cover the recovered application schema, while hosted platform configuration still needs staging validation.

Account-scoped collaboration preserves personal device/iCloud data across sign-out. Account deletion uses fresh Apple authorization and resumable cleanup. Pending companion edits are durable, scope-bound and recoverable from Settings. Build 15 (`f06cbfe`) passed 133 Swift unit tests and all four final UI cases across the signed run and a focused test-only correction rerun; the original full run had one test-input assertion failure. Watch simulator compilation passed as a test dependency. The 23 backend and 18 website tests also passed. The build 15 development-signed Release archive passed all four bundle signature, App Group, privacy and version checks. Local App Store distribution export failed for missing Xcode account/token and distribution certificate; no upload or device install occurred. Real-device/cloud and deployment gates remain in [VERIFICATION.md](VERIFICATION.md). **Production release remains blocked.**

```sh
npm ci --prefix supabase/tests --ignore-scripts
node --test proxy/*.test.mjs supabase/tests/*.test.mjs
bash scripts/check-inbox.sh
npm ci --prefix web --ignore-scripts
npm test --prefix web
npm run build --prefix web
```

The [public website](web/README.md) provides invitation/get/privacy/support pages. Live builds require a validated `VITE_RELEASE_URL`; no placeholder destination is shipped by the new source. Browser signup/editing is withdrawn pending lifecycle verification. Deployment requires verified SFTP host keys and the correct docroot; this review has not deployed it.

See [PROJECT.md](PROJECT.md) for architecture and scope, [VERIFICATION.md](VERIFICATION.md) for evidence/release gates, and [supabase/BACKEND_REVIEW.md](supabase/BACKEND_REVIEW.md) for backend details. Local tests do not prove signed authentication, cloud sharing, receipt providers or App Store distribution.

## Repository layout

| Path | Purpose |
| --- | --- |
| `Clearlist/Clearlist/` | Main app, SwiftData models, views, services, App Intents |
| `Clearlist/ClearlistTests/` | Swift Testing regression suite |
| `Clearlist/ClearlistUITests/` | XCTest end-to-end tests |
| `Clearlist/ClearlistWidget/` | Widgets and Live Activities |
| `Clearlist/ClearlistShare/` | Incoming share extension |
| `Clearlist/ClearlistWatch Watch App/` | Watch companion |
| `supabase/` | Database migrations and edge functions |
| `proxy/` | Retired receipt proxy and regressions |
| `web/` | Public website, invitation handoff and guarded deployment |
| `supabase/bootstrap/` | Recovered authoritative schema and guarded fresh restore |

Follow `Clearlist/CLAUDE.md` for platform-safe SwiftUI conventions. Keep credentials and local tooling configuration out of commits.

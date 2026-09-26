# Backend release runbook

These are operator commands, not a record of actions already taken. The lead
verified the target project and read-only migration plan. Do not print secret
values, commit credential files, or use the bootstrap to repair production.

## Verify locally

```sh
npm ci --prefix supabase/tests --ignore-scripts
node --test --test-concurrency=1 supabase/tests/*.test.mjs
node --test proxy/*.test.mjs
deno check --frozen --config supabase/functions/deno.json supabase/functions/{parse-receipt,join,delete-account,parse-natural-language,collab-notify}/index.ts
python3 supabase/bootstrap/bootstrap.py --emit-sql /tmp/clearlist-bootstrap.sql
# On a separately initialized empty local Supabase platform, set the localhost
# URL in CLEARLIST_BOOTSTRAP_DATABASE_URL, then:
python3 supabase/bootstrap/bootstrap.py --apply-local
```

The snapshot includes no user data. A full local Supabase and hosted staging
restore drill remains separate from the passing embedded PostgreSQL fixture.

## Verify the managed PostgreSQL patch rollout

The observed live version was `17.6.1.084`. Before go-live, confirm Supabase's
17.11 rollout status and review its [compatibility notice](https://supabase.com/changelog/postgres-15-19-17-11-breaking-changes).
Its dashboard upgrade availability is scheduled for 28 September 2026. The
recorded version alone does not demonstrate an application exploit. Recovered
schema/extensions show no `ltree`, `btree_gist` or legacy PGP cipher usage;
the read-only custom-operator check returned zero unexpected operators. Review
the applicable notice detections again against the deployment-time state.
Empty detection results require no application compatibility changes. Coordinate
any managed upgrade and restore verification separately; none was performed here.

## Review and apply the migration plan

Verify CLI project identity is `awflqeelefizohkgcopn` and an appropriate backup
exists. Review the pending SQL and use `--include-all` because two new patch
filenames precede migrations already present in remote history.

```sh
supabase migration list --linked
supabase db push --linked --include-all --dry-run
# Expected: ownership, receipt-attempt, account-deletion and RPC-guard patches.
# After reviewing that concrete plan:
supabase db push --linked --include-all
```

Never rename or repair already-applied historical migrations. An unexpected
plan is a stop condition. The final read-only plan contained exactly those
four pending files. Test target-specific RLS/invite/deletion behavior in staging
before the production application step.

## Configure Apple and deploy

Set a protected local environment file outside the checkout with the server-only
values `APPLE_CLIENT_ID`, `APPLE_TEAM_ID`, `APPLE_KEY_ID`, `APPLE_PRIVATE_KEY`.
The private key is the Apple `.p8` contents. Native client ID must match the
configured Supabase Apple provider. As a rotation-sensitive fallback,
`APPLE_CLIENT_SECRET` may replace team/key/private key if it matches that client
ID and remains unexpired. Do not retrieve or echo a provider secret in logs.
The live Edge-function secret store currently lacks these Apple revocation
credentials. Apple sign-in itself is enabled; reading its provider configuration
did not recover a usable native client-secret JWT.

```sh
# CLEARLIST_APPLE_ENV_FILE points at that existing protected file; no values
# appear in shell history. CLI parsing must preserve multiline key contents.
supabase secrets set --project-ref awflqeelefizohkgcopn --env-file "$CLEARLIST_APPLE_ENV_FILE"
supabase functions deploy parse-receipt --project-ref awflqeelefizohkgcopn
supabase functions deploy join --project-ref awflqeelefizohkgcopn
supabase functions deploy delete-account --project-ref awflqeelefizohkgcopn
supabase functions deploy parse-natural-language --project-ref awflqeelefizohkgcopn
supabase functions deploy collab-notify --project-ref awflqeelefizohkgcopn
```

Use the checked-in gateway configuration: receipt and retired routes require
JWTs; public join and deletion retries do not use gateway JWT verification.
Deletion internally authorizes all new requests with server getUser and Apple
proof. Confirm deployed configuration matches; do not enable gateway checking
on deletion because expired original-bearer retries must reach the handler.

## Smoke and lifecycle checks

- An unauthenticated receipt request must fail 401 before a paid provider call.
- An unauthenticated deletion POST must fail 401 without removing data.
- A public join link must open the fixed native scheme, and private list rows
  must remain inaccessible before authentication/membership.
- Call retired Edge routes with a disposable valid staging JWT: expect 410 and
  no work. If the legacy Cloudflare Worker exists, deploy its retirement with
  the appropriate Worker account and confirm 410; remove obsolete provider
  secrets afterward. No configured live Worker identity was recovered here.
- In staging, verify Apple matching/wrong identity, revoked authorization,
  failed provider/storage cleanup, network-loss retry, expired original bearer,
  app relaunch recovery and eventual removal of Auth users/storage/owned rows.
  Test with disposable accounts and data only. Verify other accounts survive.
- Verify real simultaneous invite redemption yields one successful use, and
  editor/viewer/revoked access behaves as in embedded regression tests.
- Verify backups and a restore in an isolated environment, realtime publication
  delivery and app account-switch isolation on physical Apple devices.

Configure website release URL and pinned SFTP host keys separately per
[web/README.md](../web/README.md). Neither placeholder URLs nor absent Apple
credentials are release-ready. Repository branch-rule protection requires a
repository administrator; access for this session is not administrative.

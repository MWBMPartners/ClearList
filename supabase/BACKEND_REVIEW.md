# Backend production review — 26 September 2026

Local code and regression checks are complete for the scoped fixes below.
Release still requires the external configuration and rollout checks in
[ROLLOUT.md](ROLLOUT.md). No claim here implies a live deployment.

## Verified changes

- `share_list` now locks and verifies the actual list owner after an insert
  conflict and rejects tombstones. The original SECURITY DEFINER implementation
  permitted owner-membership takeover of another user's soft-deleted list.
  The regression executes the exploit before applying the fix. The lead's
  read-only live owner/membership inconsistency audit returned zero violations.
- The unauthenticated Cloudflare receipt worker now returns 410 without touching
  provider secrets, KV or network. Recovered unmaintained `parse-natural-language`
  and `collab-notify` Edge routes are also retired with no-work responses.
- Receipt parsing enforces a bounded streamed request and the actual Swift
  receipt contract. Limits chosen as policy: 7,021,024 JSON bytes; 6,900,000 base64
  JPEG characters; 20,000 OCR characters; 1–300 items; 500-character item names;
  integer quantity 1–10,000; finite money magnitude up to 9,999,999. Decimal prices
  and refunds remain valid. Bad provider results fail before success and are not
  logged. A service-only atomic RPC limits rolling 24-hour usage to 30 successful
  or pending scans and 60 paid attempts, including failed provider calls.
- Apple account deletion verifies the fresh signed identity, nonce, audience,
  issuer and linked subject, exchanges the fresh code, and revokes the provider
  grant before deleting app data. An exact original credential-tuple hash
  authorizes durable retries through revoked/expired sessions and lost success
  responses. Completed receipts contain no user UUID or raw credentials.
  Session revocation, owned Storage API cleanup and Auth deletion occur in order;
  a pending-ledger-gated service RPC handles session expiry. Live catalog evidence
  confirms session deletion cascades refresh tokens and MFA claims. Mocked tests
  exercise actual handler code and real signature verification without provider
  calls. See [the protocol](functions/delete-account/README.md).
- Restrictive active-account RLS rejects pending/deleted accounts even while old
  JWTs remain cryptographically valid. Profiles are owner-readable only; public
  legacy membership-helper grants are removed. Verified FK changes remove
  associated activity/device records and authored invites on deletion, while
  used-by references anonymize without resetting usage.
- A follow-up migration explicitly guards SECURITY DEFINER RPCs because table
  RLS alone does not constrain elevated function bodies. Three user mutators,
  five membership readers and three service receipt checks now require an active
  account; membership readers reject cross-user probing. The regression executes
  the pending-account bypass before the patch and checks denial afterward.
  Anonymous invitation-secret preview semantics remain unchanged.
- All active SDK imports are pinned and the Edge dependency lockfile is present.
  Complete Deno checks passed for all five entry points.

## Authoritative schema and tests

The correct app project `awflqeelefizohkgcopn` was recovered using the lead's
existing CLI credentials after the connector exposed only a different project.
Read-only export recovered its exact public schema, 22 original migration
records, auth trigger and realtime publication bindings. Historical migrations
alone omit manually created founding objects; they are preserved unmodified.
The guarded [bootstrap](bootstrap/README.md) restores an empty local environment
atomically from that authoritative snapshot, exact history and pending patches.
It refuses existing application data or migration history. It is not a live
migration-history repair.

```sh
npm ci --prefix supabase/tests --ignore-scripts
node --test supabase/tests/*.test.mjs
node --test proxy/*.test.mjs
deno check --config supabase/functions/deno.json supabase/functions/{parse-receipt,join,delete-account,parse-natural-language,collab-notify}/index.ts
```

The lead verified 22 backend regression tests and complete Edge typechecks before
the follow-up RPC guard. That guard adds an additional exploit/denial regression;
its complete suite must be rerun before rollout.
Tests cover actual recovered app RLS for owner/editor/viewer/revoked/stranger,
profile privacy, invitation hashing/expiry/single use, deletion FK cleanup,
exact-proof replay boundaries, quota and receipt validation, retired endpoints,
and bootstrap rollback/refusal. Platform Auth/Storage tables in PGlite are
explicit stand-ins, not the full Supabase service. Queued calls through one
embedded connection prove persisted invitation use semantics, not real
multi-connection lock contention. No test revokes a real Apple grant or removes
live user data. Hosted staging, physical-device lifecycle, backups/recovery and
actual Storage/provider behavior still require the rollout verification.

## Managed PostgreSQL patch check

Read-only project metadata recorded PostgreSQL `17.6.1.084`. Supabase's
[25 September notice](https://supabase.com/changelog/postgres-15-19-17-11-breaking-changes)
announces the managed 17.11 security update, with dashboard availability
scheduled for 28 September. Verify the provider's patch rollout before go-live.
The observed version is not proof of an exploitable application vulnerability.
Recovered schema/extensions showed no `ltree`, `btree_gist` or legacy PGP cipher
usage; the notice's custom-operator catalog check remains outstanding. Complete
applicable compatibility detection before scheduling an upgrade. No database
upgrade or automatic remediation was performed.

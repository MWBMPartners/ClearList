# Account deletion protocol

`POST /functions/v1/delete-account` uses the current Supabase bearer token and:

```json
{"authorizationCode":"fresh Apple code","identityToken":"fresh Apple JWT","nonce":"raw nonce used by the app"}
```

The iOS request sends SHA-256(raw nonce) to Apple. Do not exchange the returned
single-use code before calling this function.

Android sends the same Apple body when the account signs in with Apple there
(the code and token come from the Apple Services ID, and are exchanged and
revoked as that client), or, for a Google account:

```json
{"provider":"google","identityToken":"fresh Google ID token","nonce":"raw nonce used by the app"}
```

The Google token is requested through Credential Manager for the Web client
ID with SHA-256(raw nonce) as its nonce. It is verified against Google's keys
(`https://www.googleapis.com/oauth2/v3/certs`), issuer `accounts.google.com`,
an audience in `GOOGLE_CLIENT_IDS`, the same freshness and nonce rules, and a
subject matching the account's Supabase Google identity. Google has no grant
for this server to revoke, so no provider call follows. Its retry digest binds
`[bearer, "google", token, nonce]`; Apple's is unchanged. The ledger phase
`apple_revoked` predates Google and means "proof verified, cleanup pending" for
both. The `retryWithFreshAppleAuthorization` flag means "authorize again with
your provider". A successful response is
`200 {"deleted":true}`. Errors contain only a user-safe `error` string:
401 invalid/expired identity; 409 wrong Apple account/request; 502 provider or
storage retry; 500 configuration or incomplete cleanup. This endpoint is for
accounts linked to Sign in with Apple or (Android) Google.

Required deployment secrets (server only): `APPLE_CLIENT_ID` (native bundle
identifier accepted by the Apple provider), `APPLE_TEAM_ID`, `APPLE_KEY_ID`,
`APPLE_PRIVATE_KEY` (PKCS#8 `.p8` contents). For Android: `APPLE_SERVICES_ID`
(the Services ID grouped with that App ID; optional) and `GOOGLE_CLIENT_IDS`
(comma-separated OAuth client IDs; empty refuses Google proofs with 500). Supabase supplies `SUPABASE_URL` and
`SUPABASE_SERVICE_ROLE_KEY`. Never put these Apple credentials in the app.

The handler verifies Apple's signature against the fixed Apple JWKS endpoint
(memoized per isolate, honoring its `Cache-Control` max-age; an unknown key ID
refetches at most once a minute), issuer, audience, expiration, issuance within
ten minutes, hashed nonce, and subject matching a server-returned Supabase
Apple identity. Each Apple call times out after 8 s, so the three sequential
calls stay well inside the app's 60 s request timeout. It creates a
five-minute ES256 client secret, exchanges the code and verifies that token's
subject before revoking its refresh grant. Provider failure deletes no app data.

After successful revocation, a service-only ledger saves the SHA-256 digest of
the exact bearer/code/token/nonce tuple, account UUID, and phase. Raw proof and
Apple grants are never stored server-side or logged. Restrictive RLS denies
normal authenticated table access while cleanup is pending. The handler then
revokes Supabase sessions, removes owned storage through the Storage API, hands
items the user added to other owners' shared lists to those list owners
(`clearlist_handover_shared_items`, so other members keep them and their delta
pulls see the change), leaves the user's places on other people's shared bills
as unnamed former members and removes their name from settlements
(`clearlist_release_bills`, so co-members' splits still add up; bills on the
user's own lists go with those lists), and hard-deletes the Auth user. Verified FK cascades remove owned app data; activity
and receipt device logs now cascade, authored invitations cascade, and used-by
references are anonymized without resetting invite usage counts. Plan votes
(`plan_votes.user_id`, `20261107190000`) cascade at the Auth delete the same way, so
the person's votes go with the account; the handler needs no change for them.

**Retry:** retain and resend the exact original request/bearer even after long offline periods, including after session revocation. Do not refresh or replace it for
that retry. The saved phase skips a consumed code. If the Auth delete committed
but the response/checkpoint was lost, its ledger FK becomes null and the exact
retry returns success. After a failure before the checkpoint, obtain fresh
Apple authorization. Clear the local account and its data only after confirmed
success, and never apply an old account's response to a newly signed-in account.

Gateway JWT verification is disabled solely to support these completion
retries; first requests still require server `getUser` validation and verified
fresh Apple credentials. A hash lookup alone cannot initiate a new deletion.

Deploy `20260926182918_account_deletion_lifecycle.sql` first, and
`20261107160000_bills.sql` before this version: without `clearlist_release_bills`
every deletion stops before the Auth delete (retryable, nothing removed). An
older version deployed after the bills migration still anonymises through the
foreign keys (`ON DELETE SET NULL` and `bill_participants_guard`). Incomplete jobs
remain durable. Completed receipts retain only the proof hash, phase and timestamp,
with no user UUID or raw credentials, so a lost success response remains recoverable.
The service-only session fallback requires a pending verified ledger job and
removes Auth sessions with catalog-confirmed cascading refresh tokens.
Verify actual provider keys, storage ownership, auth deletion, and retry behavior
in staging before release.

For environments already using an Apple client secret JWT, `APPLE_CLIENT_SECRET`
may replace the team/key/private-key settings. It must match `APPLE_CLIENT_ID`
and remain unexpired; rotate before expiry. The managed signing-key path above
is preferred. Pre-checkpoint errors with `retryWithFreshAppleAuthorization: true`
allow the client to discard the old proof and request fresh authorization;
other failures retain the exact proof for safe completion.

Sources: [Apple authorization/revocation](https://developer.apple.com/videos/play/wwdc2022/10122/),
[Apple revocation endpoint](https://developer.apple.com/documentation/signinwithapplerestapi/revoke-tokens),
[Supabase user deletion and outstanding JWTs](https://supabase.com/docs/guides/auth/managing-user-data).

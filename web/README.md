# ClearList public website

This site provides the public landing page, `/get`, `/join?token=…`, privacy,
support and account deletion (`/delete-account`) pages. `/privacy` and
`/delete-account` are the URLs entered in Google Play's Data safety form
(`android/docs/PLAY_CONSOLE_ANSWERS.md`); the developer name they show is
`developerName` in `src/lib/config.ts`. Invitations open `clearlist://joinList?token=…` in the native app;
the website never redeems them or exposes private list contents. A folder's invite link adds `layout=group&lists=N` (the app writes it), and the page then says "You’re invited to join a folder" with the count; it makes no request for it, and shows nothing else about the folder (OWNER REVIEW). Browser
registration and editing are withdrawn pending verification of their complete
account lifecycle. Existing browser sessions retain sign-out and account-support
access, including a documented deletion route for legacy email accounts. The
**Sign out of browser** button appears only when a stored supabase-js session
key exists; supabase-js is a separate chunk loaded on click, so a normal visit
makes no Supabase request and does not download the SDK.

## Development and release configuration

```sh
npm ci --prefix web --ignore-scripts
npm test --prefix web
npm run dev --prefix web
npm run build --prefix web
```

Node 22 is used in CI. Direct dependencies and the lockfile are pinned. The
restored Vitest vulnerability is fixed at 4.1.11; the lead's npm audit reports
zero vulnerabilities after installation.

`VITE_RELEASE_URL` is optional for local/beta builds. If absent, both React and
static pages show a disabled **Release link coming soon** action. The shared
validator only permits HTTPS `apps.apple.com/.../id<real number>` or
`testflight.apple.com/join/<code>` URLs, with no credentials, ports, query or
fragment. `REQUIRE_RELEASE_URL=1` makes a missing destination a build error.
There is no external redirect controlled by a query parameter.

```sh
# Example shape only: use the actual release URL supplied by the app owner.
REQUIRE_RELEASE_URL=1 VITE_RELEASE_URL="$ACTUAL_CLEARLIST_RELEASE_URL" npm run build --prefix web
```

`VITE_ANDROID_RELEASE_URL` (optional) adds a **Get ClearList for Android**
button; only `https://play.google.com/store/apps/details?id=ltd.mwbmpartners.clearlist`
is accepted. `ANDROID_CERT_SHA256` (optional; the Play app-signing and upload
certificates' SHA-256 fingerprints, `AA:BB:…`, comma-separated) emits
`/.well-known/assetlinks.json` so the Android app opens `/join` and `/get`
links. Without it no file is published (a wrong one would make Android refuse
the links) and those links open this website, which hands off to the app.

Vite emits `release-config.js` for the standalone HTML pages from the same
validated build setting. Apache (`public/.htaccess`) maps `/join` to
`invite.html` and `/get` to `open-app.html`, names `/privacy`, `/support` and
`/delete-account` (with or without a trailing slash) as the app, and returns
404 for unknown paths. `vite dev` and `vite preview` rewrite the same `/join`
and `/get` paths, so the React app has no route for either. AASA remains a real JSON
file in `public/.well-known`; it binds the app team/bundle ID and `/join` paths.
The obsolete PHP router is removed.

## Deployment

`.github/workflows/deploy-website.yml` runs only by hand (Actions → Deploy
website → Run workflow) and asks for the docroot: dev (default), beta or live.
It tests and builds before upload. Set repository
variable `CLEARLIST_RELEASE_URL` to the real App Store or TestFlight URL. Live
build and upload independently reject a missing or invalid URL.

Connection secrets: `SFTP_HOST`, `SFTP_USER`, `SFTP_KEY` or `SFTP_PASSWORD`, optional
`SFTP_PORT` (default 22), and **`SFTP_KNOWN_HOSTS` with independently verified host
keys**. Obtain fingerprints from the hosting control panel or another trusted
channel; do not blindly trust a first network connection. Both key and password
modes use `StrictHostKeyChecking=yes`. Temporary keys are removed in a finally
block, and passwords only reach lftp through its documented `LFTP_PASSWORD`
environment variable, never command arguments or generated script files.

`SFTP_LIVE_PATH`, `SFTP_BETA_PATH`, `SFTP_DEV_PATH` must be explicit website
docroots: an absolute path, or a folder inside the SFTP login's home (such as
`clearl1st.mwbm.io`), never the home itself. Upload uses mirror/delete inside that selected docroot, so
verify it before running. No website deployment was performed by this review.

Tests exercise the real static-page controller, malicious tokens, release URL
validation, route files, unavailable state, native links and deployment guards.
The project still needs actual hosting credentials, an independently verified
host key, real release URL and a post-upload smoke test.

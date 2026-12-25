# App Links: the owner's step

Invites are sent as `https://clearl1st.mwbm.io/join?token=…` (API_CONTRACT §6). iOS opens them in the app through its
associated domain (`applinks:clearl1st.mwbm.io` in `ios/Clearlist/Clearlist.entitlements`, with the paths in
`web/public/.well-known/apple-app-site-association`). Android does the same with App Links: the app's manifest claims
the website's paths with `android:autoVerify="true"`, and Android opens them in the app only after it has checked a
file on the website that names the app and its signing certificate.

The app side is done (M5e, M8g):

| Link | Opens | Where |
|---|---|---|
| `https://clearl1st.mwbm.io/join?token=…`, `/join/?token=…`, `/join/…?token=…` | the join (`InviteRedemption`) | `app/src/main/AndroidManifest.xml`, the `autoVerify` filter |
| `https://clearl1st.mwbm.io/get` | the app (as iOS's `/get` does) | the same filter |
| `clearlist://joinList?token=…` and the other `clearlist://` routes | the join, or the route | the `clearlist` scheme filter (not verified: custom schemes can't be) |

`AppLinkFiltersTest` (`:app`) reads these filters from the manifest. What remains is publishing the file below, which
only the owner can do: it needs the release signing certificate, and the website is deployed by hand (`web/README.md`,
Deployment). Nothing in this repository has been changed on the website for it.

## 1. Find the release signing certificate's SHA-256

Use the certificate the installed app is signed with:

- **Play App Signing** (PLAN §9, D7): Play Console → the app → Test and release → Setup → App signing (or App
  integrity → App signing). Copy the **App signing key certificate** SHA-256 fingerprint. Play Console's
  "Digital Asset Links JSON" on that page produces the same statement as below.
- If builds signed with the **upload key** are also installed (internal testing outside Play, a release built
  locally), add its SHA-256 too: the same page's **Upload key certificate**, or
  `keytool -list -v -keystore <upload-keystore>.jks -alias <alias>`.
- For a local debug build only (never publish this one on the live site):
  `keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android`.

A fingerprint is 32 bytes as upper-case hex pairs separated by colons, like `14:6D:E9:…:8E` (95 characters).

## 2. Publish `assetlinks.json`

Add this file to the website as `web/public/.well-known/assetlinks.json` (beside `apple-app-site-association`), with
`<RELEASE_SIGNING_SHA256>` replaced by the fingerprint from step 1. For more than one certificate, list each as
another string in `sha256_cert_fingerprints`.

```json
[
  {
    "relation": ["delegate_permission/common.handle_all_urls"],
    "target": {
      "namespace": "android_app",
      "package_name": "ltd.mwbmpartners.clearlist",
      "sha256_cert_fingerprints": [
        "<RELEASE_SIGNING_SHA256>"
      ]
    }
  }
]
```

`ltd.mwbmpartners.clearlist` is the `applicationId` in `app/build.gradle.kts` (no suffix for debug or release builds).

Android fetches it from exactly `https://clearl1st.mwbm.io/.well-known/assetlinks.json` and needs:

- HTTP 200 over HTTPS, with **no redirect** (not to `www.`, not to a trailing slash) and no sign-in;
- `Content-Type: application/json`;
- valid JSON (Android ignores the whole file when it doesn't parse).

The website already serves `apple-app-site-association` from the same folder. Apache's `.htaccess` lets real files
through before its rewrites (`RewriteCond %{REQUEST_FILENAME} -f`), and Apache types `.json` as `application/json`
by default. For a host that reads `_headers` (Netlify, Cloudflare Pages), add a block beside the AASA one:

```
/.well-known/assetlinks.json
  Content-Type: application/json
  Cache-Control: public, max-age=3600
```

Then deploy the website as usual (Actions → Deploy website, dev, then beta, then live).

## 3. Check it

1. The file:
   `curl -sSI https://clearl1st.mwbm.io/.well-known/assetlinks.json` shows `HTTP/2 200` (no `301`/`302`) and
   `content-type: application/json`.
2. Google's view of it (what Android's verifier reads):
   `https://digitalassetlinks.googleapis.com/v1/statements:list?source.web.site=https://clearl1st.mwbm.io&relation=delegate_permission/common.handle_all_urls`
   lists one statement for `ltd.mwbmpartners.clearlist` with the fingerprint. For one certificate:
   `https://digitalassetlinks.googleapis.com/v1/assetlinks:check?source.web.site=https://clearl1st.mwbm.io&relation=delegate_permission/common.handle_all_urls&target.android_app.package_name=ltd.mwbmpartners.clearlist&target.android_app.certificate.sha256_fingerprint=<RELEASE_SIGNING_SHA256>`
   answers `"linked": true`.
3. On a phone with a build signed by that certificate (Android 12 or later):
   - `adb shell pm verify-app-links --re-verify ltd.mwbmpartners.clearlist`, wait a few seconds, then
     `adb shell pm get-app-links ltd.mwbmpartners.clearlist` shows `clearl1st.mwbm.io: verified`. (`legacy_failure` or
     `1024` means the file couldn't be fetched or doesn't match the certificate.)
   - Tap an invite link in Messages or Gmail: the app opens and joins (signed out it keeps the invite and says
     "Couldn't Join List" with iOS's sign-in message; on the sign-in screen it keeps it quietly and joins after
     sign-in). `adb shell am start -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d "https://clearl1st.mwbm.io/join?token=test"`
     does the same from a terminal.
   - `https://clearl1st.mwbm.io/get` opens the app.

Android verifies when the app is installed or updated, so after publishing the file reinstall the app (or run the
`--re-verify` command) on phones that already have it.

## Until it's published

An https invite opens in the browser, on the website's invite page, whose **Open ClearList** button is
`clearlist://joinList?token=…` (`web/public/release.mjs`), which the app handles. On a test phone the app can also be
allowed to open the links without verification: Settings → Apps → ClearList → Open by default → Add link, or
`adb shell pm set-app-links-user-selection --user cur --package ltd.mwbmpartners.clearlist true clearl1st.mwbm.io`
(how M5e and M8g checked them on the emulator).

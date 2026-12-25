# Releasing ClearList for Android to testers (Google Play internal testing)

Internal testing is Google Play's equivalent of TestFlight's internal group: up to 100 people you list by email
install from the Play Store. Builds are made on the Mac. GitHub Actions is the fallback and uses the same script.

**ClearList V2 is off in testing builds for now** (`offerV2=false` in `version.properties`), until the server has
V2's database changes (section 4). Testers still get the new tab layout. Once `offerV2=true`, testers find V2 at
Settings ▸ ClearList V2 Preview, and **no such build may be promoted to production:** Play ships the same file.

## 1. Every release

From `android/`:

```sh
scripts/play-testing.sh doctor        # what is set up and what is missing
scripts/play-testing.sh build phone   # signed .aab, in Build Infrastructure/Releases/ClearList/Android
scripts/play-testing.sh upload phone  # sends it to Play as a draft
```

Commit everything first: the script builds only committed code, and uploads only the build of the current commit.

Then in Play Console open **Testing ▸ Internal testing**, check the draft and press **Roll out**. Before the next
release run `scripts/play-testing.sh bump` and commit `version.properties`. Play refuses a build number it has seen.

Use `watch` in place of `phone` for the Wear OS app (only after its track exists, step 10).

## 2. One-time setup, in order

1. **Play Console** (organisation account): **Create app** ▸ ClearList, app, free. Accept the declarations and
   **Play App Signing**, and let Google generate the app signing key.
2. **Upload key.** This signs what you upload. Choose a strong password and keep it, with a copy of the file, in
   your password manager.

   ```sh
   mkdir -p "$HOME/Library/Application Support/ClearList"
   keytool -genkeypair -storetype PKCS12 -keystore "$HOME/Library/Application Support/ClearList/android-upload.p12" \
     -alias clearlist-upload -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=ClearList, O=MWBM Partners Ltd, C=GB"
   chmod 600 "$HOME/Library/Application Support/ClearList/android-upload.p12"
   security add-generic-password -a clearlist-android -s "ClearList Android upload key" -w   # asks for the password
   ```

   `keytool` is in `/opt/homebrew/opt/openjdk@21/bin`.
3. **Google sign-in.** In the Google Cloud project that already holds ClearList's **Web** OAuth client:
   - put the Web client ID in `android/local.properties` (never committed): `clearlist.googleWebClientId=…`
   - add an **Android** OAuth client for package `ltd.mwbmpartners.clearlist` with the upload key's SHA-1
     (`keytool -list -v -keystore <the .p12> -alias clearlist-upload`).
4. **First build and upload, by hand** (Play requires it for a new app): `scripts/play-testing.sh build phone`,
   then upload the `.aab` under **Testing ▸ Internal testing ▸ Create new release**.
5. **Background location.** If Play asks for the declaration, the wording and video script are in
   [BACKGROUND_LOCATION_PLAY_DECLARATION.md](BACKGROUND_LOCATION_PLAY_DECLARATION.md).
6. **Second Android OAuth client.** Copy the **app signing key's SHA-1** from Play Console's **App signing** page
   into another Android client in Google Cloud. **Without this, sign-in fails for everyone who installs from Play.**
7. **Sign-in on the server** (both required, in Supabase):
   - **Authentication ▸ Providers ▸ Google** is on, with the Web client ID first in **Client IDs** and
     **Skip nonce check** off.
   - The `delete-account` function has the secret `GOOGLE_CLIENT_IDS` (the Web client ID). Without it
     "Delete account" fails (`supabase/ROLLOUT.md` ▸ Android).

   Before inviting others, sign in and delete a throwaway account on a phone.
8. **Testers.** Add their Google account emails to the internal testing list, roll out, and send them the opt-in
   link. The first link can take a few hours.
9. **Automatic uploads.** Enable the **Google Play Android Developer API**, create a service account and a JSON key,
   invite it in Play Console (**Users and permissions**) for this app only, with "release to testing tracks". Save
   the key as `~/Library/Application Support/ClearList/play-service-account.json` and `chmod 600` it.
10. **Watch app (later).** In Play Console add the Wear OS form factor and its testing track, then
   `build watch` / `upload watch`.

Optional:

- **Shared-list alerts:** put Firebase's `google-services.json` in `android/app/`, and set `FCM_PROJECT_ID`,
  `FCM_CLIENT_EMAIL` and `FCM_PRIVATE_KEY` for Supabase ([PUSH_SETUP.md](PUSH_SETUP.md)).
- **Invite links that open the app directly:** the website needs `ANDROID_CERT_SHA256`, and
  `.github/workflows/deploy-website.yml` does not pass it yet.

## 3. GitHub fallback

`.github/workflows/android-play.yml`. In **Settings ▸ Environments** create `google-play`. **Before adding any
secret, set its "Deployment branches and tags" to "Selected branches"** and list only the branches you release from:
otherwise anyone who can push a branch can write one that reads the keys. If your GitHub plan doesn't offer that
on a private repository, don't add the secrets; build on the Mac. Then add:

| Name | Kind | Value | Command |
|---|---|---|---|
| `ANDROID_UPLOAD_KEYSTORE_BASE64` | Secret | The upload key file | `base64 -i <the .p12> \| gh secret set ANDROID_UPLOAD_KEYSTORE_BASE64 --env google-play` |
| `ANDROID_UPLOAD_KEYSTORE_PASSWORD` | Secret | Its password | `gh secret set ANDROID_UPLOAD_KEYSTORE_PASSWORD --env google-play` (it asks) |
| `PLAY_SERVICE_ACCOUNT_JSON` | Secret | The service account key | `gh secret set PLAY_SERVICE_ACCOUNT_JSON --env google-play < play-service-account.json` |
| `GOOGLE_SERVICES_JSON` | Secret, optional | Firebase's file | `gh secret set GOOGLE_SERVICES_JSON --env google-play < google-services.json` |
| `GOOGLE_WEB_CLIENT_ID` | Variable | The Web client ID (not secret) | `gh variable set GOOGLE_WEB_CLIENT_ID --env google-play` |

GitHub only shows the **Run workflow** button once the workflow file is also on `main`. After that:
`gh workflow run android-play.yml --ref <branch> -f app=phone -f upload=true`.

## 4. The server, before testers turn V2 on

The live database does not have V2's changes. With V2 offered, a tester could have **their backup stop**: the
server refuses a whole batch that names a column it doesn't know. So `offerV2` stays `false` until the steps below
are done. Then set it to `true`, run `bump`, commit, build and upload.

Nothing here has been run. It changes the live service, so it needs the owner's go-ahead at the time.

- **Project:** `awflqeelefizohkgcopn`. **Runbook:** `supabase/ROLLOUT.md` ▸ "Review and apply the migration plan",
  "Step A" and "Undoing the V2 migrations". Never include `20260927200000_drop_unused_legacy_schema`.
- **First:** run the runbook's `db push --linked --include-all --dry-run`. Its output is the true list.
- **Expected from the runbook's notes:** `20261221100000`, `20261223100000` to `20270101100000`, and
  `20270104100000` to `20270110100000`. `20270103100000` has no recorded state; the dry run will show it.
- **Order:** push one group at a time, saving the replaced functions first, as "Undoing the V2 migrations" says.
- **When:** just after the daily backup (about 03:22 UTC), with every new AI switch left off.
- **Still open:** the runbook asks for the current App Store iPhone app to be tried against a test copy first.

## 5. What testers should be told

- Once V2 is offered: it is under Settings ▸ ClearList V2 Preview ▸ Smart Features.
- The app uses the live service, so their lists are real.
- Place search, weather and AI trip drafts may say "not configured".

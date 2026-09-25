# ClearList website

Browser client for shared lists. It uses the same Supabase project as the iPhone app (`awflqeelefizohkgcopn`), so a list shared from either side is the same list.

## What it does

- Sign in with the ClearList account (email and password, or Apple once redirects are allowed)
- Create a list, add and check items, see the activity feed
- Invite someone with a single-use link (`/join?token=…`)
- Open that link in the browser or hand it to the iPhone app

**https://clearl1st.mwbm.io** is the share domain. A list invite is `/join?token=…` and sharing the app is `/get`. On an iPhone those pages open ClearList; otherwise they offer the App Store. The same host can still join a list in the browser.

## Run locally

```bash
cd web
npm install
npm test
npm run dev
```

Open http://localhost:5173.

## Publish

GitHub Actions builds `web/` and uploads `web/dist/` over SFTP, using the repository secrets:

| Branch | Secret |
|---|---|
| `main` | `SFTP_LIVE_PATH` |
| `beta` | `SFTP_BETA_PATH` |
| `alpha` (and a manual run) | `SFTP_DEV_PATH` |

Connection secrets are the same as the other MWBM sites: `SFTP_HOST`, `SFTP_USER`, and `SFTP_KEY` or `SFTP_PASSWORD`. `SFTP_PORT` is optional. The workflow is `.github/workflows/deploy-website.yml`. `public/.htaccess` is copied into the build so Apache serves `/join` and the Apple association file.

The live docroot behind `SFTP_LIVE_PATH` should be what `https://clearl1st.mwbm.io` serves. Universal Links need HTTPS.

In the Supabase dashboard for project `awflqeelefizohkgcopn`:

- Authentication → URL configuration → add `https://clearl1st.mwbm.io/**` to the redirect allow list (also in `supabase/config.toml`)
- SQL editor → run `supabase/migrations/014_web_invite_preview.sql` so a signed-out visitor can see the list name before joining
- `supabase functions deploy join --project-ref awflqeelefizohkgcopn` so the existing Messages link offers “Continue in the browser” and a JSON preview

Apple Developer → App ID `com.mwbm.Clearlist` → enable Associated Domains, then ship an app build. The entitlement is `applinks:clearl1st.mwbm.io`. The AASA file is `public/.well-known/apple-app-site-association` (team `Y5XK559SV9`).

Invite links from the iPhone app are `https://clearl1st.mwbm.io/join?token=…`. The website also offers the Supabase `join` function link, which opens the app directly.

## Keys

`VITE_SUPABASE_URL` and `VITE_SUPABASE_ANON_KEY` override the public client credentials checked into the iOS app. Do not put the service-role key in this site.

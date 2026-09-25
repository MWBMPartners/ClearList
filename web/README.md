# ClearList website

Browser client for shared lists. It uses the same Supabase project as the iPhone app (`awflqeelefizohkgcopn`), so a list shared from either side is the same list.

## What it does

- Sign in with the ClearList account (email and password, or Apple once redirects are allowed)
- Create a list, add and check items, see the activity feed
- Invite someone with a single-use link (`/join?token=…`)
- Open that link in the browser or hand it to the iPhone app

The public host is **clearlist.app**. Nameservers are already Google Domains; there is no A/CNAME record yet, so the domain does not serve this site until DNS is pointed at a host.

## Run locally

```bash
cd web
npm install
npm test
npm run dev
```

Open http://localhost:5173.

## Publish to clearlist.app

1. Build: `npm run build` (output is `web/dist`).
2. Host the `dist` folder on Cloudflare Pages, Netlify, or any static host. `public/_redirects` and `public/_headers` are included so `/join` and `/.well-known/apple-app-site-association` survive a refresh.
3. DNS at the Google Domains (Squarespace) zone for `clearlist.app`:
   - `A` / `CNAME` for `@` and `www` to that host
   - HTTPS required (Universal Links ignore HTTP)
4. In the Supabase dashboard for project `awflqeelefizohkgcopn`:
   - Authentication → URL configuration → add `https://clearlist.app/**` and `https://www.clearlist.app/**` to the redirect allow list (also in `supabase/config.toml`)
   - SQL editor → run `supabase/migrations/014_web_invite_preview.sql` so a signed-out visitor can see the list name before joining
   - `supabase functions deploy join --project-ref awflqeelefizohkgcopn` so the existing Messages link offers “Continue in the browser” and a JSON preview
5. Apple Developer → App ID `com.mwbm.Clearlist` → enable Associated Domains, then ship an app build. The entitlement is `applinks:clearlist.app`. The AASA file is `public/.well-known/apple-app-site-association` (team `Y5XK559SV9`).

Until step 3 is done, invite links sent from the iPhone app stay on the Supabase `join` function, which already opens the app. The website copies a link on whatever origin it is served from, plus a Messages link that uses that function.

## Keys

`VITE_SUPABASE_URL` and `VITE_SUPABASE_ANON_KEY` override the public client credentials checked into the iOS app. Do not put the service-role key in this site.

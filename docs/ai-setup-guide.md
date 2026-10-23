# Setting up AI agents: step by step

Everything you need to do by hand to switch on "bring your own AI" for
Clearlist. Written for someone who has never done any of it. Take it in order;
each part ends with a check, and you can stop between parts.

**Time:** about 1½–2 hours in total, spread over the parts.
**You'll need:** this Mac, your Supabase login, your Apple Developer login,
the `AuthKey_XXXXXXXXXX.p8` file for Sign in with Apple (the one you added
for account deletion), and Google Chrome (one Supabase tool doesn't work in Safari).

> **Order matters.** Do the parts in order: later parts rely on earlier ones.

Where you see `awflqeelefizohkgcopn`, that's your Supabase project's ID; type it exactly.

---

## Part 1: Install the Supabase command-line tool (10 min)

The "command line" is the Terminal app. Commands go in one line at a time:
paste, press Return, wait for it to finish.

1. Open **Terminal** (press ⌘ Space, type `Terminal`, press Return).
2. Install the tool (Homebrew is already on your Mac):
   ```sh
   brew install supabase/tap/supabase
   ```
3. Check it worked; it should print a version number:
   ```sh
   supabase --version
   ```
4. Log in. A browser window opens; approve it, then come back to Terminal:
   ```sh
   supabase login
   ```
5. Go to the project folder (keep this Terminal window for later parts):
   ```sh
   cd "/Users/xav/VS Code/Clearlist"
   ```

✅ **Check:** `supabase projects list` shows "Clearlist".

---

## Part 2: Let people sign in with Apple on the website (30 min)

Why: when someone connects Claude, their browser opens Clearlist's approval
page, and they must sign in there with the same Apple ID they use in the app.

### 2a. Create a "Services ID" (Apple's name for "a website that uses Sign in with Apple")

1. Go to https://developer.apple.com/account/resources/identifiers/list and sign in.
2. Click the blue **+** next to "Identifiers".
3. Choose **Services IDs**, click **Continue**.
4. Description: `Clearlist web sign-in`. Identifier: `com.mwbm.Clearlist.web`.
   Click **Continue**, then **Register**.
5. In the list, click the new **Clearlist web sign-in**.
6. Tick **Sign in with Apple**, then click **Configure** next to it.
7. **Primary App ID:** choose the Clearlist app (`com.mwbm.Clearlist`). This
   makes Apple treat the website and the app as the same person, so they get
   the same Clearlist account.
8. **Domains and Subdomains:** `awflqeelefizohkgcopn.supabase.co`
9. **Return URLs:** `https://awflqeelefizohkgcopn.supabase.co/auth/v1/callback`
10. Click **Next**, **Done**, **Continue**, **Save**.

### 2b. Note three codes

- **Team ID:** top right of the Apple Developer site, under your name (10 characters).
- **Key ID:** go to https://developer.apple.com/account/resources/authkeys/list,
  click the key you use for Sign in with Apple, copy its **Key ID** (10 characters).
  It must have **Sign in with Apple** ticked with the Clearlist App ID. If you
  don't have one: **+**, name it, tick Sign in with Apple → Configure → Clearlist,
  Continue, Register, **Download** the `.p8` file (you can only download it once;
  keep it safe and never send it to anyone).
- **Services ID:** `com.mwbm.Clearlist.web`

### 2c. Make the "secret key" Supabase needs

1. In **Chrome**, open https://supabase.com/docs/guides/auth/social-login/auth-apple
   and scroll to **"Use this tool to generate a new Apple client secret"**.
2. Fill in your Team ID, Key ID and Services ID, and choose your `.p8` file.
   (Nothing leaves your browser.)
3. Click **Generate**. Copy the long text it produces.

### 2d. Give it to Supabase

1. Go to https://supabase.com/dashboard/project/awflqeelefizohkgcopn/auth/providers
2. Click **Apple** (it's already on for the app).
3. **Client IDs:** change it to exactly
   `com.mwbm.Clearlist.web,com.mwbm.Clearlist`
   (website first, then the app, comma, no spaces. Supabase uses the first one
   for website sign-in and accepts both).
4. **Secret Key (for OAuth):** paste the long text from 2c.
5. Click **Save**.
6. **Put a reminder in your calendar for 5 months from today:** "Renew Apple
   secret for Clearlist". Apple makes these expire after 6 months; repeat 2c–2d.

✅ **Check:** sign in to the iPhone app still works (sign out and back in once).

---

## Part 3: Make a shared secret for the notification functions (10 min)

Why: the database "pokes" two small server programs (push notifications and
Slack). This secret proves the poke really came from your database.

1. In Terminal, make a long random password:
   ```sh
   openssl rand -hex 32
   ```
   Copy what it prints (64 letters/numbers). Don't save it in a file or send
   it anywhere; you'll paste it twice below, then you never need it again.
2. Give it to the server programs (replace `PASTE_HERE`):
   ```sh
   supabase secrets set AI_WEBHOOK_SECRET=PASTE_HERE --project-ref awflqeelefizohkgcopn
   ```
3. Give it to the database's safe ("Vault"):
   - Open https://supabase.com/dashboard/project/awflqeelefizohkgcopn/integrations/vault/secrets
     (or Dashboard → **Integrations** → **Vault**).
   - **Add new secret** → Name: `ai_webhook_secret` → Secret: paste the same
     value → **Save**.
   - **Add new secret** → Name: `ai_functions_url` → Secret:
     `https://awflqeelefizohkgcopn.supabase.co/functions/v1` → **Save**.

✅ **Check:** Dashboard → **Edge Functions** → **Secrets** lists
`AI_WEBHOOK_SECRET`, and also `APNS_TEAM_ID`, `APNS_KEY_ID`, `APNS_PRIVATE_KEY`,
`APNS_BUNDLE_ID` (from shared-list notifications; the AI notifications reuse them).
If any APNS one is missing, tell Claude.

---

## Part 4: Know your database password (5 min)

Part 5 asks for it.

1. Dashboard → **Project Settings** → **Database**.
2. If you don't know the database password, click **Reset database password**,
   choose a new one and store it in your password manager. (The app and the
   server programs don't use it, so resetting doesn't break anything.)

---

## Part 5: Update the database (15 min)

This adds the AI tables and rules. It changes no existing data. One older
change (a cleanup that deletes unused legacy tables) must **not** go up yet,
so we copy the migration files to a temporary folder without it.

1. In Terminal (in the project folder from Part 1), paste this whole block:
   ```sh
   STAGE="$(mktemp -d)"
   mkdir -p "$STAGE/supabase"
   cp supabase/config.toml "$STAGE/supabase/"
   cp -R supabase/migrations "$STAGE/supabase/"
   rm "$STAGE/supabase/migrations/20260927200000_drop_unused_legacy_schema.sql"
   supabase --workdir "$STAGE" link --project-ref awflqeelefizohkgcopn
   ```
   It asks for the database password (Part 4).
2. Do a **dry run** (shows what would happen, changes nothing):
   ```sh
   supabase --workdir "$STAGE" db push --dry-run
   ```
   It must list **exactly three** files:
   `20261022120000_ai_agents.sql`, `20261022120100_ai_agent_schedules.sql` and
   `20261022120200_apple_only_account_changes.sql`.
   If it lists anything else, stop and tell Claude.
3. Apply it:
   ```sh
   supabase --workdir "$STAGE" db push
   ```
   Answer `Y` when asked.
4. **Straight away**, open Clearlist on your iPhone, pull to refresh, open a
   shared list. If lists fail to load, go to Dashboard → **SQL Editor**, paste
   and **Run** this (it switches off the new gatekeeper), then tell Claude:
   ```sql
   ALTER ROLE authenticator RESET pgrst.db_pre_request; NOTIFY pgrst, 'reload config';
   ```

✅ **Check:** Dashboard → **SQL Editor** → run
`SELECT jobname, schedule FROM cron.job;` → shows `clearlist-ai-sweeper` and
`clearlist-ai-flush`. Then Dashboard → **Advisors** → **Security Advisor**:
new warnings named "Signed-In Users Can Execute SECURITY DEFINER Function" for
`ai_…` / `set_list_ai_…` functions are expected (each checks who's calling).
Anything else: tell Claude.

---

## Part 6: Put the server programs online (15 min)

1. In Terminal (project folder), run these one at a time; each ends with "Deployed":
   ```sh
   supabase functions deploy mcp --no-verify-jwt --use-api --project-ref awflqeelefizohkgcopn
   supabase functions deploy ai-notify --no-verify-jwt --use-api --project-ref awflqeelefizohkgcopn
   supabase functions deploy notify-slack --no-verify-jwt --use-api --project-ref awflqeelefizohkgcopn
   supabase functions deploy parse-receipt --use-api --project-ref awflqeelefizohkgcopn
   supabase functions deploy list-notify --use-api --project-ref awflqeelefizohkgcopn
   supabase functions deploy delete-account --no-verify-jwt --use-api --project-ref awflqeelefizohkgcopn
   ```
   (`--no-verify-jwt` is right for those four: they check visitors themselves.
   `--use-api` builds them on Supabase's side, so you don't need Docker. If
   Terminal says "unknown flag: --use-api", run the same lines without it.)

✅ **Check:**
```sh
curl -i https://awflqeelefizohkgcopn.supabase.co/functions/v1/mcp
```
The first line says `401`, and one line starts with `www-authenticate: Bearer resource_metadata=`.

---

## Part 7: Turn on Supabase's "connect an app" sign-in (10 min)

1. https://supabase.com/dashboard/project/awflqeelefizohkgcopn/auth/url-configuration
   - **Site URL:** `https://clearl1st.mwbm.io` → **Save**.
     (It was `clearlist://auth`. The app's Sign in with Apple doesn't use it.)
   - **Redirect URLs:** make sure these are in the list (**Add URL** if not):
     `https://clearl1st.mwbm.io/**` and `clearlist://auth/callback`.
2. **Switch off email sign-in** (do this before step 3). Nobody uses it:
   every ClearList account signs in with Apple. Left on, an AI app you
   connect could add a password to your account and sign in as you. The
   database change in Part 5 already blocks that; this closes the door twice.
   - Dashboard → **Authentication** → **Sign In / Providers** (on some
     dashboards: **Providers**).
   - Click **Email**, switch **Enable Email provider** off, then **Save**.
   - On the same page, check that **Apple** is still on.
   - If you see **Allow manual linking** or **Passkeys**, leave them off.
   - Tell Claude you've done it: Claude can check it from here.
3. Dashboard → **Authentication** → **OAuth Server**:
   - Switch **Enable OAuth server** on.
   - **Authorization path:** `/oauth/consent`
   - Switch **Allow dynamic client registration** on (Claude and ChatGPT
     register themselves; the approval page shows whether an app is verified).
   - **Save**.

✅ **Check:** open
https://awflqeelefizohkgcopn.supabase.co/.well-known/oauth-authorization-server/auth/v1
in a browser: you see text starting `{"issuer":` with `"registration_endpoint"` in it.

---

## Part 8: Update the website (15 min)

The approval page and the new privacy policy live on clearl1st.mwbm.io.

1. Build it (Terminal, project folder):
   ```sh
   npm ci --prefix web --ignore-scripts
   npm run build --prefix web
   ```
   It ends with "built in …". The finished site is the folder `web/dist`.
2. Upload: open the folder your live site is served from, the way you normally
   update the site (your host's file manager, or a free app such as
   **Cyberduck**). The folder's path is the one in your GitHub secret
   `SFTP_LIVE_PATH`.
   - Turn on **show hidden files** (the site needs `.htaccess` and `.well-known`).
   - Upload **everything inside** `web/dist` into that folder, replacing what's there.

✅ **Check:**
- https://clearl1st.mwbm.io/privacy shows "Connecting your own AI agent (optional)".
- https://clearl1st.mwbm.io/oauth/consent?authorization_id=test12345 shows
  "Connect an AI app · Sign in to continue".

---

## Part 9: Connect Claude and try everything (20 min)

Use a test list first. Needs a Claude plan with custom connectors (Pro or above).

1. **Make a list the AI can see.** Build the app from Xcode onto your iPhone
   (branch `feature/ai-agents`). Sign in, create a list called "AI test", tap
   **⋯ → AI Can See This List**, read the explanation, tap **Continue**. A
   little robot appears. Tap it → choose **Can tick off & add notes** → **Save**.
2. **Connect Claude.** On a computer, open https://claude.ai → **Settings** →
   **Connectors** → **Add custom connector**. Name: `Clearlist`. URL:
   `https://awflqeelefizohkgcopn.supabase.co/functions/v1/mcp` → **Add** →
   **Connect**. The Clearlist page opens: **Sign in with Apple** (same Apple
   ID as the app). The heading should read **"Claude wants to connect to your
   ClearList"** with a green **✓ Verified** and "You'll go back to claude.ai".
   Tick the permissions you want → **Allow**.
   - If it instead says **"An app ClearList doesn't recognise wants to
     connect"**, choose **Deny** and tell Claude what the page showed (the
     address in bold). That means the database couldn't confirm who's asking.
   - In the app, **Settings → Connected AI apps** should show Claude with a
     green **Verified** under its name.
3. In a Claude chat: "What Clearlist AI lists can you see?" → only "AI test".
4. Add three items to "AI test" on the phone, e.g. "Find a florist in Leeds",
   "Which day is the bank holiday in May?", "Book a table" (that last one should
   make it ask you a question). Ask Claude: *"Every hour, check my Clearlist AI
   lists…"* (copy it from the app: **Settings → Connect your AI**), or just
   "Work through my Clearlist AI test list now".
5. Watch the phone: items get a moving robot, then move to **Done by AI**
   with results; "Claude checked … ago" updates at the top; a question shows an
   orange **?** and you get a notification. Answer it in the item; Claude carries on.
6. Try **⋯ → Pause AI** (Claude is told the list is paused), then Resume.
7. **Settings → Connected AI apps → Revoke** Claude. Ask Claude to read the
   list again: it fails.
8. **Settings → AI activity** lists everything that happened.
9. Add the **AI questions** widget: long-press the Home Screen → **Edit** →
   **Add Widget** → search **Clearlist** → swipe to **AI questions**.

If anything doesn't match, tell Claude what you saw.

---

## Part 10: Ship the app (as you did for TestFlight)

1. **iCloud schema** (the app's lists now have new AI fields; production
   iCloud must know about them or syncing those lists fails):
   - In Xcode, choose your iPhone, then **Product → Scheme → Edit Scheme… →
     Run → Arguments → Arguments Passed On Launch**, add `-ClearlistAIPreview`
     and `-ClearlistGallery` `aiitem` (two lines). Run the app once (a sample
     "Wedding" list appears). In the item that opens, type an answer and tap
     **Send answer**. Stop the app and **remove those two arguments**.
   - Go to https://icloud.developer.apple.com → **CloudKit Console** →
     container `iCloud.com.mwbm.Clearlist` → **Schema** → check the Record Types
     `CD_ClearList` and `CD_ListItem` have fields starting `CD_ai…` →
     **Deploy Schema Changes…** → **Deploy** to Production.
   - Delete the sample "Wedding" list in the app.
2. **Archive and upload** as before (Product → Archive → Distribute → TestFlight).
   The build number is already 16 in your project.

---

## Part 11: App Store paperwork (20 min)

Everything to copy is in `docs/ai-privacy-and-app-store.md`.

1. **App Store Connect** → your app → **App Privacy** → **Edit**: make sure
   **User Content → Other User Content** is declared (App Functionality,
   linked to user) and add **Usage Data → Product Interaction** (App
   Functionality, linked, not tracking).
2. **App Review Information → Notes:** paste the "App Review note" section,
   and add a demo account the reviewer can sign in with.

---

## Things Claude can do for you instead (just ask)

- Run Part 5 (database) and Part 6 (functions) through the Supabase connector,
  and check Part 7's settings afterwards.
- Push the branch to GitHub and open a pull request.

## Every 6 months

Renew the Apple secret (Part 2c–2d). If it expires, website sign-in on the
approval page stops working (the app keeps working).

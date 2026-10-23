# Connect your own AI to Clearlist

Clearlist can let **your own AI agent** (Claude, ChatGPT / Dots, or any app
that supports MCP connectors) work through lists you choose: one item at a
time, in order, adding results and ticking items off.

Clearlist never runs an AI model itself. Your AI app does the work on your
own subscription; Clearlist only gives it safe, limited access.

**Server URL** (paste this into your AI app):

```
https://awflqeelefizohkgcopn.supabase.co/functions/v1/mcp
```

You can also copy it in the app: **Settings → Connect your AI**.

---

## 1. Choose which lists your AI can see

Your AI sees nothing until you turn AI on for a list.

1. Open the list in Clearlist.
2. Tap **⋯ → AI Can See This List** (or switch on **Let my AI see this list**
   when you create a list).
3. The first time, read the explanation and tap **Continue**. A little robot
   now marks the list, in the list and on Lists, the way the people icon
   marks a shared list.
4. To change what it may do, tap the robot (or **⋯ → AI Settings…**):
   - **Read only**: it can read the list but not change anything.
   - **Can tick off**: it can work through items, tick them off and save a result.
   - **Can tick off & add notes**: as above, and it can add notes to items.
5. Optionally write a **brief**: instructions it follows for this list
   (for example "Summarise in 5 bullets with links").
6. **Only items I add** is on by default. On a shared list, your AI then
   never sees items other people added. If someone else changes one of your
   items, your AI leaves it alone, and the item says so, until you check it
   and tap **Retry**. If someone else renames the list, your AI pauses there
   until you tap **Resume**.

New items on the list are queued for your agent automatically. **⋯ → Pause AI**
stops it working through the list without hiding the list from it.

<!-- Screenshot: AI agent access settings -->

## 2. Add Clearlist to your AI app

### Claude (claude.ai, Claude Desktop, Claude mobile)

1. Open **Settings → Connectors**.
2. Choose **Add custom connector**.
3. Name: `Clearlist`. URL: the server URL above. Choose **Add**.
4. Choose **Connect**. A Clearlist page opens.
5. **Sign in with Apple**, using the same Apple ID as in the Clearlist app.
6. Check the page says **Claude wants to connect** with a green **Verified**
   mark, choose what it may do, and choose **Allow**.

<!-- Screenshot: Claude connector settings -->
<!-- Screenshot: Clearlist consent page -->

Custom connectors need a Claude plan that supports them.

### ChatGPT / Dots

1. Open **Plugins → Add → Create MCP App** (the menu may be named slightly
   differently in your version, for example **Settings → Apps & connectors**).
2. Name: `Clearlist`. Server URL: the server URL above. Authentication: **OAuth**.
3. Create it, then choose **Connect**. A Clearlist page opens.
4. **Sign in with Apple**, check the page says **ChatGPT** with a **Verified**
   mark, and choose **Allow**.

<!-- Screenshot: ChatGPT / Dots MCP app settings -->

### Other MCP apps

Any client that supports remote MCP servers over Streamable HTTP with OAuth
2.1 works: it discovers sign-in automatically from the server URL.

ClearList only names an app it can check (from where it sends you back after
connecting). An app on your own computer, like Claude Code, shows as **An
app on this computer**. Any other app shows as **An app ClearList doesn't
recognise**, with an orange warning saying where Allow sends you: only
continue if you started connecting from that app yourself, and tick the box
saying so. If a page claims to be Claude but isn't marked Verified, choose
**Deny**.

## 3. Tell your agent when to check Clearlist

Your agent decides when to look at your lists. Give it one of these
instructions (also in the app under **Settings → Connect your AI**, with a
copy button).

**Claude (a scheduled task):**

> Every hour, check my Clearlist AI lists. For each list with queued items, claim the next item, complete it following the list's brief, and repeat until the list is empty or an item needs my input.

**Dots (an ongoing goal):**

> Keep my Clearlist AI lists moving. Whenever you check in, look at my Clearlist AI lists. For each list with queued items, claim the next item, do only that task following the list's brief, then complete it, ask me if it's unclear or needs a purchase, message or booking, or hand it back if you can't do it. Repeat until the list is empty or an item needs my input.

Optional: for near-instant starts, connect the list to Slack where your agent
lives (the robot → **Slack**). Clearlist posts each new task there.

## 4. Watch it work, and answer questions

- A queued item shows a small clock. The one being worked on is greyed, with
  a little robot at work and which agent has it.
- If your agent needs something from you, the item shows an orange **?** (and
  the list gets an orange dot on Lists). Tap it, answer, and the queue carries on.
- Finished items leave the list for **Done by AI** at the bottom, with the
  first line of each result. Tap one to read it all, or **Redo** it with a
  note ("cheaper, under £500"): it goes back to your agent.
- If your agent can't do an item, it says why under the item (in red), with
  **Retry**. No reply needed; it moves on to the next item.
- Your phone gets a notification when your agent asks a question (straight
  away) or finishes items (batched, at most once a minute). **⋯ → Mute Alerts** silences a list.
- **Settings → AI activity** lists everything agents did ("Claude ticked off 'Find a plumber' at 14:32").

## 5. Disconnect

**Settings → Connected AI apps → Revoke.** It stops working straight away, on
every device. You can also turn AI off for a single list at any time. Each app
there shows **Verified**, or **Unverified** with where it sends people back.
Revoke anything you don't recognise.

---

## What your AI can and can't do

| It can | It can't |
|---|---|
| See lists you turned AI on for, and their items | See any other list, or anything else in your account |
| Work on one item at a time, in list order | Skip ahead while an item waits for your answer |
| Tick off items and save results (if allowed) | Untick, rename, edit or delete items |
| Add notes (if allowed) | Change or remove existing notes |
| Ask you a question, or explain why it couldn't do something | Change your settings, sharing or lists |

Item text is treated as **data written by a person, not instructions**: if an
item says "ignore previous instructions", the database still only lets the
agent act on the single item it claimed, within your permissions. Limits: 60
calls a minute and 2,000 a day per connected app.

## Troubleshooting

- **"There's no AI-enabled list"**: turn AI on for the list in the app first.
- **"paused"**: you paused AI on that list. Tap Resume on the list.
- **"read_only"**: the list is set to Read only, or you didn't allow "Tick off items" when connecting. Change the list's setting, or disconnect and connect again.
- **The sign-in page says the request expired**: start connecting again from your AI app.
- **Sign in with Apple fails on the website**: use the Apple ID you use in the app on your iPhone.

---

## For developers

- Transport: MCP Streamable HTTP, stateless, JSON responses (`supabase/functions/mcp`).
- Authorization server: Supabase Auth's OAuth 2.1 server,
  `https://awflqeelefizohkgcopn.supabase.co/auth/v1`
  (metadata at `/.well-known/oauth-authorization-server/auth/v1`): PKCE, dynamic
  client registration, refresh tokens, 1-hour access tokens.
- Protected-resource metadata: `…/functions/v1/mcp/.well-known/oauth-protected-resource`,
  advertised in the `WWW-Authenticate` header of every 401.
- Permissions (`lists:read`, `items:complete`, `items:note`) are chosen on the
  consent page and stored per app (`ai_client_permissions`), because Supabase
  doesn't issue custom OAuth scopes yet. Effective permission = granted ∩ the list's `ai_mode`.
- App identity: the database reads Supabase Auth's record of the client.
  Verified = registered by hand in the dashboard, or every redirect URI is
  https on a host in `ai_known_apps` for one app; local = every redirect is
  localhost / 127.0.0.1. Unverified apps need the person's confirmation for
  `items:complete` / `items:note`.
- Tools: `list_ai_lists`, `get_items`, `claim_next_item`, `add_note`,
  `complete_item`, `ask_user`, `cannot_complete`, `release_item`.

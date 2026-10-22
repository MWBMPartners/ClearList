# AI agents: privacy policy, App Store privacy label and App Review note

Drafts for the bring-your-own AI agent feature (docs/ai-agent-spec.md, Phase 6).
Check them against the final build before submitting; App Store Connect is the
source of truth for the label.

## 1. Privacy policy

Updated on the website: `web/src/pages/Legal.tsx` (Privacy page, "Connecting
your own AI agent (optional)"). It goes live when the website is next deployed.
In short, it says that:

- People can let an AI app **they choose** (Claude, ChatGPT…) work on lists
  **they turn AI on for**. Clearlist doesn't send data to AI providers itself
  and runs no AI model for this. The person's AI app reads those lists through
  a connection they sign in to and approve, under the provider's own privacy policy.
- What it can see: only enabled lists (names, items, notes, the person's brief).
- What it can do: only what the person allows per list (read / tick off and
  save a result / add notes). It can't delete, change settings or see other lists.
- What we keep: a log of what connected apps did (shown in the app) and a
  record of each connection and its permissions while it's active.
- Slack (optional): new tasks (item text, up to 200 characters) are posted to
  the person's Slack channel; the webhook address is stored encrypted.
- Notifications: the person's own phone is told when their AI asks a
  question, finishes or can't do something (Apple push, as for shared lists).
- How to stop: Settings → Connected AI apps (immediate), or turn AI off per list.
  Account deletion removes all of these records.

Unchanged: receipt scanning still sends receipt images to Anthropic through our
server (an existing, separate feature with its own disclosure).

## 2. App Store privacy label (App Store Connect → App Privacy)

What changes is what **Clearlist** collects. Data a person's own AI app reads
at their direction, through a connection they approve, is not data Clearlist
sends to a partner. It is still disclosed in the app, on the consent page and
in the privacy policy, as Guideline 5.1.2(i) requires for third-party AI.

| Data type | Change | Use | Linked to user | Tracking |
|---|---|---|---|---|
| **User Content → Other User Content** (list names, items, notes, AI briefs, AI results) | Already declared for shared lists; confirm it covers lists synced for AI | App Functionality | Yes | No |
| **Usage Data → Product Interaction** (AI activity log: which connected app did what, when) | **Add** if not already declared | App Functionality | Yes | No |
| **Identifiers → User ID** | Already declared (account) | App Functionality | Yes | No |

Not collected by Clearlist: AI prompts or model output beyond the results an
agent saves to an item; the person's AI provider account or credentials.

If you'd rather be conservative, you can also add a short line to the App
Store description: "Optional: connect your own AI app (such as Claude) to
work through lists you choose."

## 3. App Review note

> **AI agent access (optional, off by default).** Clearlist doesn't use AI
> itself and contains no AI model or AI API key for this feature. A person can
> let **their own** AI app (for example Claude or ChatGPT, using their own
> account with that provider) work through lists they choose, through a
> standard MCP connector protected by OAuth 2.1.
>
> **Consent and control:**
> 1. AI is enabled **per list** (list ⋯ → AI Agent Access). The first time,
>    a full-screen explanation says plainly that the list's items will be
>    sent to the AI app the person connects, and links to our privacy
>    policy. Nothing is shared until they tap Continue.
> 2. Connecting an AI app happens in that app (e.g. Claude → Connectors). It
>    opens our consent page, where the person signs in with Apple, sees the
>    requesting app's name and the permissions in plain English ("Only lists
>    you've turned AI on for will be visible"), and taps Allow or Deny.
> 3. Settings → Connected AI apps lists every connected app with its
>    permissions and last use, with Revoke (immediate). Settings → AI activity
>    shows everything connected apps did.
>
> **What a connected app can do:** read only AI-enabled lists, and, if
> allowed, tick items off, save a result, add notes or ask the person a
> question. It can never delete anything, change settings or see other lists.
> This is enforced on our server, not just in the app.
>
> **To review:** sign in with the demo account below, open any list,
> tap ⋯ → AI Agent Access, read the explanation and turn it on. Settings →
> Connect your AI shows the connector URL and instructions. Connecting a real
> AI app needs an account with that provider; the in-app screens work without one.
>
> Demo account: *(add before submitting)*

## 4. Before submitting

- [ ] Website deployed with the updated privacy policy and the consent page.
- [ ] Label updated in App Store Connect as above.
- [ ] Review note pasted into App Review Information, with a demo account.
- [ ] CloudKit production schema deployed (the AI fields are new on `ClearList` and `ListItem`).

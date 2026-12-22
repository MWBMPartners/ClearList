# ClearList V2: architecture and decisions

Each decision says what was chosen, why, and what would change it.

## A1. One app, local flags
V2 is a set of flags in the same app (`clearlist.v2.*`, off by default). A build offers the switch only where `V2Flags.isOffered` is true: debug builds now, others when the owner says so. Metered or privileged V2 features also need a server gate that refuses by default; hiding a button is never the gate.

## A2. The shell
`ShellTab` replaces the integer tab index: `lists`, `analytics`, `home`, `groups`. V1 shows Lists and Analytics. V2 shows Home, Lists and Groups. The tab bar and side rail take the tabs as a parameter whose default is V1's two, so V1's screens and screenshots don't move.

- The Lists tab is V1's `HomeView`, unchanged. Its name in code is historical; V2's Home is `DashboardView` (Android `DashboardScreen`).
- Links, widgets, notifications and intents still write the keys they write today, and the Lists tab still consumes them. In V2 the shell selects Lists first, because that tab may not exist yet when the app starts on Home.
- Selecting `analytics` in V2 opens Insights. No route is dropped.
- The start screen is used only at launch and only when nothing has asked for another screen.
- Each tab has its own navigation. A list opened from Home or Groups is pushed there, so Back returns to where the person was.

## A3. Home is computed, not generated
`HomeFeed.make(facts, prefs, now, calendar)` is a pure function on both platforms, tested by `HomeFeedVectors.json`. It never calls a model. Its facts come from the widget snapshot the apps already build, trips, approvals, the inbox count and purchase history.

- Order: urgency, then date, then use, then a stable id. Section order never changes, and the tab bar never reorders.
- A card's id is its kind and subject. Dismissing stores the card's fingerprint, so it returns only when its facts change.
- Interaction counts stay on the device and are never sent anywhere.
- A card without its facts is not shown. There are no cards for meals, timers or cancel-by dates until those exist.

## A4. Insights
Insights is V1's Analytics screen with a starting section. Receipts, export, baskets and bills stay inside it, because Analytics is their only entrance today.

## A5. A project is a list
A project is a `ClearList` with layout `project`, as a group is one with layout `group`.

- Its items are its tasks, so assignees, due dates, ticking, approval, history, offline edits and merging already work.
- Put in a group, it inherits the group's members through the rules lists already follow. On its own, it shares like a list.
- An older app shows it as an ordinary list of tasks. Its edits keep the layout, the type, the budget and the links.
- `project_links` holds what it points to (a list, trip or recipe, with a role such as Shopping or Menu). A link grants no access: someone who can't open the target sees that a private item is linked, not its name.
- `parent_list_id` is never used for this: older apps would file the project as a trip stop.

This would change if a project ever needs members different from both its group's and its own.

**Tested on 22 December 2026; the decision holds** (migration `20261223100000_projects`, not applied; contract: `android/docs/API_CONTRACT.md` §14). What testing it against the released apps and the live rules showed:

- **An older app can un-make a project, but loses nothing.** Its owner still sees "Make This a Trip", and outside a group the server allows it: it's their list. The type, budget and links stay. A list with a `project_type` but another layout was a project, so V2 can suggest making it one again. In a group the server refuses, as for any list.
- **Turning a shared list into a project removed its admins.** The rule that drops trip admins ran on any change of layout. The migration limits it: a list keeps its admins when it becomes a project, or stops being one.
- **What a list lacked:** a type and a budget with a currency. The list's own `budget` has none, so each phone reads it in its own. The due date is the list's `event_at`.
- **Links are closed to clients.** A row holds the target's id, so reading one would reveal a private target. Three server functions check edit on the project and read on the target at each write, and answer per reader. For the same reason the table isn't in the realtime feed: a change to a link touches the project's row, which everyone on it already hears.
- **Links are added or removed, never edited**, so two people can't conflict. They need a connection; nothing is queued.
- **As for any list:** a project with bills can't join or leave a group, it counts towards the group's 50 lists, and ownership, succession and account deletion hand it over. Stops can't go under it.
- **Personal projects** live on the device and in the owner's iCloud, so their links do too, until the project is shared. A personal list must be uploaded before a shared project can link to it.
- **For V2 clients to handle:** a project looks like an everyday list to code that picks a default list (quick add, the inbox); and clearing ticked items removes finished tasks from its progress.

## A6. Meals and cooking (decided in outline; checked again in Phase 6)
CloudKit can't serve shared cooking, because Android has no access to it. The same idea as A5 applies: a week plan and a cooking session are lists, whose items (meals, steps) use the shared-list sync. A timer is stored as the moment it ends, never as a running count.

## A7. One AI boundary
V1 has three functions that build their own Anthropic requests, and only the inbox has a money ledger. V2 adds one boundary, `supabase/functions/_shared/ai/`. The inbox is behind it. New purposes can only be added there.

| File | What it does |
| --- | --- |
| `purposes.ts` | The allowlist: each purpose's provider, models, effort, output limit, calls, timeout, body size and the content classes it may send |
| `egress.ts` | The check on the finished request body, and the placeholder step for text |
| `provider.ts`, `anthropic.ts`, `mock.ts`, `openai.ts` | The adapter interface, the one real adapter, the test adapter, and a named provider that always refuses |
| `contract.ts`, `gateway.ts`, `ledger.ts` | The versioned request and result, and one function, `ask`: read, look up, seal, check, reserve, call, settle |
| `assistant.ts` | The Ask ClearList prompt and reply schema |
| `proposals.ts` | The allowlist of 11 actions, their exact fields, and the approval token |

- **An unknown purpose, model or price is refused before any call.** So is a body that isn't exactly the shape its purpose declares. The check runs inside the client, so retries, token counts and batches pass through it too.
- **The inbox didn't move.** `supabase/tests/ai-inbox-wire.json` holds a hash of 894 raw requests recorded from the code before the boundary. The test compares method, URL, headers and body. One thing changes on purpose: where one pass of placeholders left a card, an email address or an IBAN in the text, V1 sent it, and now it is taken out (`ai-residual.test.mjs`). The inbox keeps its own worker and its own `reserve` function; it shares only the client, the allowlist and the check.
- **The model never decides.** A proposal is rejected if it has an unknown action or field, such as an owner, a role or an approval. An approval is an HMAC over the user, the target, its revision and the payload hash, and lasts 10 minutes. A changed payload needs a new approval. It also covers the request and the place in the answer, so one approval can be carried out only once.
- **The assistant is built and off.** The Edge function `assistant` calls `ask`. It reads the named records as the caller, through `SECURITY INVOKER` functions, so row-level security and the List Rules decide. Approved changes to shared lists go the same way. It isn't deployed (P5-1; contract: `android/docs/API_CONTRACT.md` §17).

The server can't read personal lists (they live on the device and in the person's iCloud). So the device chooses the context for Ask ClearList, trims it to what the question needs, and applies the approved action. The server checks shared targets again.

### What moving receipts and trips would need
Neither has moved. For both:
1. **A recorded baseline first**, as for the inbox: hash the raw requests of every mode and retry from today's code, then compare after the move.
2. **A purpose per prompt.** `receipt.grocery`, `receipt.bill`, `receipt.booking` and `trip.plan`, each with its prompt, schema, instruction pattern and content classes. The egress check compares the whole prompt, so none can share an entry.
3. **Their real limits.** Both use Sonnet 5.5 with a server-side fallback. Receipts allow 8,000 output tokens and 75 seconds. Trips allow 16,000 at medium effort, 90 seconds for the model and 140 for the whole run.
4. **Money as well as counts.** Both are limited by number of uses. They need the feature added to the ledger's CHECK, a worst case that includes the fallback model's price, and a reservation beside today's count. Today's counts, messages and refusal codes must not change.
5. **A decision from the owner.** Once in the ledger, they would share the global caps and the breaker. Today neither stops a receipt scan. After the move, a low global cap would.

Receipts also need:
- a content class for the photo, whose pixels the check can't read, and for the text that goes with it
- their existing booking consent kept as it is, not replaced by the ledger's consent
- the retired-client and signed-in paths kept, since released apps call this endpoint

Trips also need:
- a content class for preferences and place names, tested against the check's stricter identifier rules, because addresses and opening hours contain long numbers
- its own consent, switch and per-trip limits kept, with one ledger task per generation and one spend row per model call
- its candidate reader (`readCandidates`) kept as the check on the reply; `readReply` in the gateway fits only the assistant

The apps' own-key path sends straight from the device to Anthropic, so no server boundary can cover it (`audit/intelligence.md`).

## A8. Data changes
Only additions: new columns are optional or defaulted, and nothing is renamed or dropped. SwiftData has no versioned schema, so a V2 field must load in a V1 store. New CloudKit fields need the owner to deploy the CloudKit schema to Production. Room gets one explicit, tested migration per step. New Supabase tables come with access rules, grants, account deletion, the data export, realtime and tests in the same migration.

## A9. Adding to the phone's calendar
The app opens the system's own event editor, filled in: on iOS `EKEventEditViewController`, on Android an insert intent. That is the preview, and it needs no calendar permission.

- The app can't find or remove the event afterwards. No Undo is offered; the text says it can be deleted in Calendar.
- iOS reports saved or cancelled. Android reports nothing, so the app says the calendar was opened, never that the event was added.
- An Undo inside ClearList would need full calendar access. That is the owner's choice (B13).

What a person usually chooses is remembered on the device only, because it holds senders and list ids. It only reorders suggestions. It is kept per account and cleared on sign-out. The server's own merchant and host rules stay as they are.

## Failure modes
| Failure | Behaviour |
| --- | --- |
| AI off, unavailable or over budget | Home, Lists, Groups and quick add are unaffected; none of them call it |
| Offline | Everything above works on local data; shared edits queue as today |
| A V2 flag turned off again | V1's tabs return and data stays. A project shows as a list |
| Access removed | The existing revocation path removes the list. Its links show as private |

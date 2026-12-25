# ClearList V2: architecture and decisions

Each decision says what was chosen, why, and what would change it.

## A1. One app, local flags
V2 is a set of flags in the same app (`clearlist.v2.*`, off by default). A build offers the switch only where `V2Flags.isOffered` is true: debug builds now, others when the owner says so. Metered or privileged V2 features also need a server gate that refuses by default; hiding a button is never the gate.

## A2. The shell
`ShellTab` replaces the integer tab index. The tabs are Home, Lists and Folders, with the V2 switch on or off (the owner, 24 December 2026; `docs/groups/DESIGN.md` D47, D48). `analytics` stays a case for links and widgets that name it.

- The Lists tab is `HomeView`. Its name in code is historical; Home is `DashboardView` (Android `DashboardScreen`). It shows the lists in no folder and keeps itself tidy (D49).
- Links, widgets, notifications and intents still write the keys they write today, and the Lists tab still consumes them. The shell selects Lists first (Folders for a folder), because that tab may not exist yet when the app starts on Home.
- Selecting `analytics` opens Insights. No route is dropped.
- The start screen is used only at launch and only when nothing has asked for another screen.
- Each tab has its own navigation. A list opened from Home or Folders is pushed there, so Back returns to where the person was.

## A3. Home is computed, not generated
`HomeFeed.make(facts, prefs, now, calendar)` is a pure function on both platforms, tested by `HomeFeedVectors.json`. It never calls a model. Its facts come from the widget snapshot the apps already build, trips, approvals, the inbox count and purchase history.

- Order: urgency, then date, then use, then a stable id. Section order never changes, and the tab bar never reorders.
- A card's id is its kind and subject. Dismissing stores the card's fingerprint, so it returns only when its facts change.
- Interaction counts stay on the device and are never sent anywhere.
- A card without its facts is not shown. There are no timer or "reuse a recipe" cards yet.
- **Cancel-by** (Needs attention): within 3 days of the moment, first within 24 hours. The fingerprint is the moment, so a changed date brings a dismissed card back. An assumed zone says so.
- **Unassigned** (Needs attention): one card per shared project or shared dated list with unticked items due in 0 to 3 days and no assignee. An item due today that a shown card counts is not repeated under Today. Overdue items keep their own card and are not counted. Someone who can only view gets no card.
- **Meals**: today's from meal plans, in slot order; a meal plan counts as current with a meal today or in the next 30 days. "Meal shopping" counts the plan's unticked shopping (the whole plan, not one meal); for a shared plan it is known only once the plan page has loaded its links in this run, because Home makes no requests.
- **Plan cards** show done of total and one next step (the trip hub's for a trip; otherwise the earliest due unticked item, else the first). Dated plans come before undated ones.
- **Running low** also shows on a grocery list's own screen, two at most, sharing Home's dismissals. Only lists Home reads have it, so not a list inside a trip or project.
- A card new to Needs attention while Home is open is announced; nothing on first load or for a changed card.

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

**Tested on 22 December 2026; the decision holds** (migration `20261223100000_projects`, applied 25 December 2026; contract: `android/docs/API_CONTRACT.md` §14). What testing it against the released apps and the live rules showed:

- **An older app can un-make a project, but loses nothing.** Its owner still sees "Make This a Trip", and outside a group the server allows it: it's their list. The type, budget and links stay. A list with a `project_type` but another layout was a project, so V2 can suggest making it one again. In a group the server refuses, as for any list.
- **Turning a shared list into a project removed its admins.** The rule that drops trip admins ran on any change of layout. The migration limits it: a list keeps its admins when it becomes a project, or stops being one.
- **What a list lacked:** a type and a budget with a currency. The list's own `budget` has none, so each phone reads it in its own. The due date is the list's `event_at`.
- **Links are closed to clients.** A row holds the target's id, so reading one would reveal a private target. Three server functions check edit on the project and read on the target at each write, and answer per reader. For the same reason the table isn't in the realtime feed: a change to a link touches the project's row, which everyone on it already hears.
- **Links are added or removed, never edited**, so two people can't conflict. They need a connection; nothing is queued.
- **As for any list:** a project with bills can't join or leave a group, it counts towards the group's 50 lists, and ownership, succession and account deletion hand it over. Stops can't go under it.
- **Personal projects** live on the device and in the owner's iCloud, so their links do too, until the project is shared. A personal list must be uploaded before a shared project can link to it.
- **For V2 clients to handle:** a project looks like an everyday list to code that picks a default list (quick add, the inbox); and clearing ticked items removes finished tasks from its progress.

## A6. Meals and cooking
CloudKit can't serve shared cooking, because Android has no access to it. The outline said that a week plan and a cooking session are both lists. **Tested on 22 December 2026: it holds for the week plan and fails for the session** (migrations `20261226100000_recipes_and_meals` and `20261226110000_cooking_sessions`, applied 25 December 2026; contract: `android/docs/API_CONTRACT.md` §16).

**The week's plan is a project** of type `meal_plan` (A5), and a planned meal is one of its items. Two people editing a week is ordinary list editing: names, ticks, assignees, history, offline edits and merging already work. An item lacks two values, both optional JSON text that merges whole:

- `meal`: the day, the slot, the servings and **which of the project's links** is its recipe. It never holds a recipe's id: everyone on the plan reads the item, and only the link's rule may say what it points to.
- `meal_shopping`: on a shopping item, what the plan put there. A changed plan can then tell its own untouched line from one a person edited.

**A recipe stays its author's.** It is on their device and iCloud, and reaches the server only when they put it on a shared plan. Linking shares nothing. The author then chooses what the plan's members may read: nothing, the recipe, or the recipe with their own dietary notes. The document is closed to clients, because `recipes` is readable by anyone while a recipe is public. Edits carry a revision, so a second device can't overwrite the first silently.

**A cooking session is a log of taps, not a list.** The server keeps the plan, who cooks, and each tap once, in order. It stores no step state and no timer. Every phone runs `CookPlan` over the same log and reaches the same answer.

| Case | What happens |
| --- | --- |
| Several cooks tapping, repeats, any order | Each tap has an id and is stored once; the replay gives one answer |
| Offline | Taps queue with how long ago they were; timers go on, on the phone |
| A wrong clock | A phone sends "seconds ago", never its time. The server stamps the tap, after whatever its sender had seen of that step |
| The app is closed | A timer follows from the log, so the phone works out its end again and has a notification set |
| Someone is removed in the middle | Refused at the next call, with what they had queued. Earlier taps stay |
| A viewer | Watches; can't tap |
| Who sees it | Everyone on the project, and it says so: the steps' text is in the plan. Dietary notes can't be, because any key off the allowed list is refused |
| When it ends | Someone who can edit ends it, or 12 hours after the serving time |
| Deleting | A day after it ends, with the project, or with the account of whoever started it |
| Released apps | See an ordinary list of meals and no session |

A personal plan cooks on the device with the same rules and no server.

**Rejected:**

- **The session as a list whose items are steps.** A tick keeps only the last writer, so a late "not done" undoes a real "done". It has no pause, resume or reopen; its times come from the phones' clocks. List Rules, approval, notifications and history would act on steps. Released apps would show it as a list anyone could edit.
- **Storing a timer as the moment it ends** (the outline's rule). Pausing would rewrite it, and two phones would compete to. The end is worked out from the taps instead.
- **Publishing the session's tables in realtime.** Access would then rest on the feed's own rules. A tap touches the project's row, as a link does.
- **Several sessions at once on one project.** Two people who press Start would cook apart. The second joins the first.
- **A recipe id on the meal**, or the recipe's text on the plan: either shows a private recipe to everyone.

**Cooking on iOS** (P6-4, P6-5; `ServicesCookingEngine.swift`, `UtilitiesCookSession.swift`):

- **One session a device**, kept per account in a file in Application Support: the plan, the taps, the unsent queue and a clock anchor. Signing out or changing account removes it. Alone, the plan never leaves the phone.
- **Time** is the anchor plus a clock that ignores changes to the phone's time. After the phone restarts, the difference in its own time is used.
- **A missing time or "needs a cook"** means no schedule: the steps are ticked off in order, and only a step with a time has a timer. The review screen can answer them for that time only; the recipe isn't changed. Cooking together needs them all, because the server's plan does.
- **Claiming a step is starting it.** The wire has no hand-over of a started step: another cook can pause or finish it, after confirming.
- **Serving time** can be changed while cooking alone. A shared plan is fixed when it starts; to change it, end and start again.
- **A timer has the length the recipe gives its step** (25 December): the time saved on the step, else the one its words mention, the upper end of a range. It runs on while the person reads other steps, and several can run at once.
- **Alerts** say what the timer was for: "Time's up: Simmer the sauce", then the dish and "Check the food." The owner asked for this on 25 December; until then an alert never named the recipe or step, because a locked phone shows it. Everyone who can tap gets them; only a person's own first timer asks permission. A viewer gets none.
- **No Live Activity.** The existing ones are built for shopping, countdowns and trips; cooking needs its own widget views.
- **Siri.** Start Cooking and Next Step are actions in Shortcuts without phrases: the ten App Shortcuts are taken. Next Step reads only, on an unlocked phone.

**The delete rule.** V1 ties an imported recipe to its list and deletes it with the list; an inbox recipe has no list. In V2 the library takes each recipe off its list and keeps both (`RecipeLibrary.adopt` on iOS, `RecipeStore.adopt()` on Android). This changes data, not the schema: the cascade rule stays, V1 behaves as before, and neither store needs a migration for it. Changing the rule itself was rejected: with the flag off, V1 would leave recipes behind that it has no screen for.

- iOS does it at launch, on coming to the foreground and before a list is deleted, with V2 on only. A recipe imported in V2 never joins a list.
- **An iCloud device still on V1** that deletes a list before the change reaches it deletes that list's recipes everywhere, as it does today.
- **V2 turned off again:** the recipes stay, without a list. V1 shows them nowhere, and an inbox recipe with the same address is still seen as a repeat.
- **The inbox** offers "Open" on a filed recipe in V1 only while it has a list. In V2 it opens the recipe's page.
- Android calls `adopt()` as iOS does, with V2 on only: when the app starts and before a list is deleted (`RecipeAdoption`).

**The plan as a list, for V2 clients to handle:** clearing ticked items removes eaten meals, as in A5, and a personal plan's links get new ids when it is shared, so its meals must follow.

**The iPhone screens** (decided while building them; Android should match):

- **The library** opens from the Lists header, beside Inbox and Archive: nothing above gave it a place. A meal plan opens from there or from Groups.
- **Favourites, tags and private notes** are fields on `Recipe` (`isFavourite`, `tagsJSON`, `notes`), not part of the document, so they never go to a plan's members. Cuisine and category are tags. Android has no such fields yet; CloudKit needs the three deployed.
- **Naming a meal on a shared plan.** The item is named "Private recipe" until its author shares the recipe, then its title; taking the share back restores "Private recipe". A name someone typed stays. **A personal plan that is later shared keeps the names its meals have**: the person chose to share that list. The recipes stay private.
- **Adding a recipe.** A link uses V1's import and pasted text is read on the device. **Pictures are read by Haiku** (25 December, the owner; API_CONTRACT §21): text recognition on the phone loses the columns of a recipe card, so the amounts and the steps come apart. Up to six pictures are one recipe and go in one request, painted over first like any scan. It has its own switch, limit and consent (the AI scan notice). The phone's own reading stays for when the AI is off, refused, out of readings or offline. A dish whose name isn't on the pages gets a suggested one, and says so. Nothing is saved until Save.
- **A recipe in the Smart Inbox** always becomes a recipe to review, never a thing to put on a list, even when its reader finds nothing.
- **The shopping list** is a proposal: additions and changes start ticked; removals, anything taken off before and anything likely at home start unticked; a person's own items are never changed. A new list is made only on the tap. A range is bought at its upper end.
- **Adding one recipe to a list** writes no `meal_shopping`: those items are the person's own.

**Step order and the pantry (22 December).** The recipe editor sets `after`. A step only waits for steps above it, and a move that would break that is refused, never repaired by changing what was chosen (`StepOrder`, `StepOrderVectors.json`). The pantry is what a person typed: name, quantity as written, the day noted. It is one value per account on the device (UserDefaults, preferences): no table, no iCloud record, so it doesn't sync between devices. An entry older than 7 days says it may be gone. (`Pantry`, `PantryVectors.json`).

**What's at Home (25 December, the owner).** Worked out on the phone from how often a person ticks things off their grocery lists, with the same habit as "may be running low". Nothing is said until five things have a steady gap between purchases; until then there is no page, unless the person noted something themselves. What they noted comes first and holds until they next buy it. When a recipe or a week goes on a grocery list, what they likely have enough of is grey, says why ("Bought 3 days ago, usually lasts 14 days") and starts unticked, so it is added only once they have checked and tapped it (`AtHome`, `AtHomeVectors.json`).

**The pages (25 December, the owner).** A recipe page is for reading: the pencil opens the editor, and ingredients and steps are added, removed and moved inside their own sections there. Cooking step by step shows one step at a time with its timer. Every recipe, meal and cooking page is built from the same parts, which take the five styles (`ViewsComponentsPageKit.swift`, Android `PageKit.kt`).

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
3. **Their real limits.** Both use Haiku 5.5, which has no server-side refusal fallback. Receipts allow 8,000 output tokens and 75 seconds. Trips allow 16,000 at medium effort, 90 seconds for the model and 140 for the whole run.
4. **Money as well as counts.** Both are limited by number of uses. They need the feature added to the ledger's CHECK, a worst case, and a reservation beside today's count. Today's counts, messages and refusal codes must not change.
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
The app opens the system's own event editor, filled in: on iOS `EKEventEditViewController`, on Android an insert intent. That is the preview, and the person saves there. ClearList never adds an event by itself and never invites anyone.

**Full calendar access (the owner said yes on 23 December, B13)** adds two things: an Undo, and a warning about clashes. Everything still works without it.

- **When it is asked:** the first time the person taps Add to Calendar, by the system's own prompt. Never at launch, never to show a warning. Refused: exactly as before, with no Undo and no warnings, and the app doesn't ask again.
- **Calendar Scanning stays a separate choice.** Access given here must not turn it on, and turning it off must not stop Undo.
- **Clashes** (`CalendarClash`, pure, both phones on `CalendarClashVectors.json`):
  - *Already there:* same name (spaces, marks and capitals aside) and the same start. For an all-day thing, the same first day. A thing with no name is never already there. One event in two calendars counts once, and its copies are no clash.
  - *Clash:* a timed event overlaps a timed thing. Touching ends don't count. An event with no length counts from the thing's start up to, not at, its end.
  - *Ignored:* cancelled and declined events in both rules. For clashes also events shown as free, all-day events, and timed ones of 24 hours or longer.
  - An all-day thing clashes with nothing. At most three clashes are named: the earliest first, then by name, then by id.
- **Where it shows:** with access already given, a line on the suggestion ("At the same time: Swimming, 10:30" or "Already in your calendar"), marked by an icon and words, not by colour alone. It never blocks. After the tap, when something is already there or clashes and the line hasn't been seen, one question: Add Anyway or Don't Add.
- **Undo:** the phone keeps the added event's id, and its name and times as saved, beside the capture's action. Undo removes that one event and nothing else.
  - Changed since: ask before removing.
  - Repeating, or with other people invited: don't remove it, because that would reach further than what ClearList added. Say it can be deleted in Calendar.
  - Gone already: say so. Access taken away since: say it can be deleted in Calendar.
- **Android reports nothing after the editor closes,** so the app compares the calendar before and after: one new event with the thing's name or start is the one added. None or several: the old wording, "Calendar opened", and no Undo.
- **Privacy:** events are read on the phone, for the time of the thing being added only. They are never sent, logged, stored or given to the AI. The kept id and copy go on sign-out, account deletion and consent withdrawal, like the rest of the inbox's device data.

What a person usually chooses is remembered on the device only, because it holds senders and list ids. It only reorders suggestions. It is kept per account and cleared on sign-out. The server's own merchant and host rules stay as they are.

## A10. Choosing where an item is saved
**Released apps must not notice.** They file any `approved` action as its kind says, on whichever device sees it first. So the stored action doesn't change: a concert is still `trip.add_plans` underneath. The choice, the item's type and what the source said are kept in tables beside it, and only `inbox_state_v2` shows them. It calls a concert `event.create`. Choosing confirms and claims in one transaction, so an older app never sees a chosen item as free to file. The contract is `android/docs/API_CONTRACT.md` §15.

**Nothing makes a new trip but the person's tap on "New trip".** The server refuses an acknowledgement that made one on the side. With the flag on, only travel files by itself, and only into a trip an earlier item made that nobody else can see.

**The target is checked when it is filed.** Deleted, unshared, archived, view-only or the wrong kind: the item goes back to be asked, with its details and the reason. The server can't see personal lists and trips, so it marks those unchecked and the device checks them.

**One learner for each question, so there is one reason on screen.** Two things learn, and they must not answer the same question:

| Question | Learned by | Offered after |
| --- | --- | --- |
| Where does it go? | The device (`DestinationLearning`). It holds sender words and list ids, which stay there | 3 choices |
| What is it, and may it be filed without asking? | The server's rules (`clearlist_inbox_rules`), by site and merchant | 3; acts at 5, where every other gate allows |

A choice with a destination gives the server's rules no evidence. Without this, both would count the same tap, and the server would learn the hint the person had just not used. Rules people already have keep working.

The review screen shows the first of these that applies, and only that one:
1. A rule the person wrote ("You told ClearList to…"): `match.rule.origin` is `explicit`.
2. What they usually choose, from the device.
3. A rule the server learned: `match.rule.origin` is `learned`.
4. A trip on those dates, or the item's length (`BookingShape`'s reason).
5. A list whose name matches.
6. The type or the provider.

**Levels.** No level set is V1's behaviour. "Always ask" and "suggest" only hold back. "File by itself" is a limit, not a switch: `auto_file` and every gate behind it still decide. An event, a restaurant table, a shared target, a change and a cancellation always ask.

**Who it is from.** A provider is known by the site the item was shared from, compared by whole domain. A "From:" line is only a claim and is labelled as one. Neither files anything or lifts a gate.

**Undo**
| Saved to | Undo removes | It can't remove |
| --- | --- | --- |
| List, group or project | The item it added, if unchanged since | |
| Trip | The plan it added, if unchanged since | |
| New trip | The plan, and the trip if nothing else is in it | |
| Phone's calendar | With calendar access: the one event ClearList added | Without access, or when it repeats or has guests: the entry. The person deletes it in Calendar (A9) |

**No new prompt yet** (superseded by A12, 22 December). The page's own markup, the provider table and plain words name most types without AI. A new prompt and schema could add the kinds the reader lacks (hire car, coach, ferry, restaurant, appointment, delivery), a quoted cancel-by date and the type of an unknown document. It would go behind its own flag. A live test would first need to show, on the evaluation set, that types improve while dates, references and amounts are no worse, sensitive items are still held, and the cost per item stays within the present ceiling.

## A11. What a trip stores
The trip hub needed five things. Three small columns hold what nothing did (migration `20261228100000_trip_hub`, applied 25 December 2026; contract: `android/docs/API_CONTRACT.md` §18).

| Fact | Where it is | Personal trip | Shared trip |
| --- | --- | --- | --- |
| Cancel-by date | New: `list_items.cancel_by` | Device, iCloud, own backup | Server, for everyone on the trip |
| What the last confirmation said | The inbox's own record (A10). For a booking added without the inbox, a field that stays on that person's devices | As stated | Only the person who filed it can read it |
| Packing list | A list of type Packing inside the trip | Device, iCloud, own backup | Server |
| Budget | The project's budget (A5), on the trip's row | Device, iCloud, own backup | Server |
| Travellers | New: `grocery_lists.travellers` | Device, iCloud, own backup | Server |
| Draft of where to stay | New: `grocery_lists.stay_draft` | Device, iCloud, own backup | Server |

**Cancel-by is one value**, `2027-05-01 18:00 Europe/Rome assumed`: the date, the zone, and whether the zone was assumed because the message printed none. In separate columns, two people's edits could merge into a date nobody gave.

**What the last confirmation said is not put on the plan.** The server already keeps it for bookings filed from the inbox, and a second copy could disagree. On a shared plan it would also show everyone a price or a place that someone had removed. When nothing holds it, the app can't tell a hand edit from the old message, so it asks.

**A change is offered, field by field.** Each carries the value it replaces. If the plan no longer has that value when the person accepts, the field is kept and the app says so. A cancellation crosses the plan out and never deletes it.

**A packing list needs no link.** A list moved into a trip keeps its type, and the trip's copy rule already reads it that way. A trip that is itself of type Packing can't have one, because its stops look the same. A private list outside the trip isn't counted.

**Travellers is a number people type**, not the number of members: a child has no account, and a member may stay at home.

**The copy of a finished trip is always personal**, even from a shared one. Its ids come from a code made when the preview opens, so tapping twice, or after a crash, finds the trip already made. It is one save. The writer returns the names that still hold a booking reference, because the rule can remove a field but not part of a name.

**The draft of where to stay is one value, so the last editor wins whole.** It holds only what the person chose or typed. Bookings and days come from the trip each time; an estimated or missing travel time is never stored, so it can't later pass for a known one. An app that meets a newer version shows nothing and doesn't write.

**Accepting a draft adds a check-in and a check-out plan for each stay, not stops.** Only the owner may change a trip's stops, and the person may have none. It writes no price and no reference, since nothing is booked. It never moves an activity that has a day. The plans' ids come from the draft, so two people who accept it make one pair.

**Rejected:** a table for bookings (a second place for facts the plan holds); a `packing_list_id` (it can point outside the trip, or at a deleted list); a stay draft on the device only (people plan a trip together).

**For later:** an app from before V2 that moves a plan to another stop makes a new row, and the cancel-by date is lost with the old one, as for every later field.

## A12. Understanding anything
From the owner's addendum (UNI-01 to UNI-10). One general path takes any capture; the specialist readers become helpers on it. A new kind of thing needs no code.

**One reading, then a helper if it is worth it.** When the page's own markup, the provider or plain rules settle an item, nothing changes and no model is asked. Otherwise one `understand` call replaces today's "which of six kinds is it?" call. Its answer describes up to five subjects and may name a helper (booking, receipt, recipe, shopping list, invoice, link). Only then does the helper's own reading run, so the limit stays at two calls, as today. An answer that names no helper is saved from the description alone. One exception: when it prints the reference of a booking the same person saved from an earlier capture, the booking reader runs as if it had been named, because a change to a booking often says nothing else that reads like one. The same capture, schema, model and policy version reuse the stored answer.

As built (22 December, `_shared/inbox/understand.ts`, `router.ts`):

- It runs only while both server flags, `universal` and `destinations`, are on: a saved item always needs a chosen place.
- When rules already know the kind but still need a model to read it, that reader goes first, as today. If it finds nothing, the general reading is the second call.
- When a reader succeeds, its proposal is the only one. The description is still there to show and to save by hand, so one booking never brings two proposals.
- The second model's check runs only if one of the two calls is unused.
- What a paid call settled is kept on the job, so a retry makes only the call that failed: a reader that found nothing isn't run again, and a reading in hand is used even if the model changes meanwhile. The capture that paid for a reading counts as one, whichever attempt finishes it; one that reuses another capture's doesn't.
- If the reader is paused or there is no money for it, the description stands.
- A value whose quote is real but whose wording isn't in it is marked `guessed`. "Tomorrow" stays words, never a worked-out date.
- What the words support is kept as far as they support it: a date without the time, year or day they don't print, a price without the "per" they don't print, a range without an end they don't print. A part that says something else than the words still drops the value.
- Months, weekdays, clock words, numerals, day order and currency names come from the runtime's own calendar data in every language it has (`printed.ts`), whatever the phone's language. There is no word list to keep.
- A date in numbers with two readings is settled by its weekday, another date in the content, or the country the content shows. Otherwise both are kept and the person is asked; the phone's region only says which comes first, and the server works that out, not the model.
- A sign several countries share is settled the same way, else by the phone's own country. When nothing settles it the amount stays as printed with no currency.
- A long number or code is replaced by a placeholder for its shape alone (seven digits, or six with letters), whatever its label says, and put back in the answer. Dates, times, prices, seats, sizes and short references go as they are.
- The person's language is all the model is told about them. It is for `belongs`: the few words by which the phone chooses a list.
- Nothing recognised means nothing described: a name the model made up for a blurred picture isn't a subject. Anything it can recognise and name is one, drawn or photographed, with or without words, and words about no one thing are one subject as a whole.
- A photo's text arrives in blocks: the phone puts the lines that stand together on the page together, keeps a table's rows whole, and leaves a blank line between blocks (`TextBlocks`, one rule on both phones, by where the text stands and never by what it says). Side-by-side cards of plain words, all one size and lined up row by row, can't be told from a table by position and are read as one; larger titles, prices or dates set them apart. Only this path sees the blank lines, and a phone writes text this way only while the server says `universal`; otherwise it is V1's order.
- Coordinates in the text are blanked before anything is sent on this path: pairs, map-link markers, degrees and minutes, plus codes and three-word addresses. What a picture or a PDF shows can't be blanked, nor can a national grid reference or a pair with only two decimals and no label.
- A link the phone read from a code is marked `code` by the phone; the server only says `printed` or `shared`.
- Where a capture was started is kept in a table of its own, because released apps read every column of the imports table.
- A capture started on an item proposes `item.set_details` for that item: each new detail beside the one it would replace. Nothing new gives an empty proposal that says so.

**The answer is data and has no power.** It carries words, typed values, dates, places and quotes. It can't name an owner, a list, a permission or an approval, and its suggested actions are limited to the fixed list. Every printed value needs a quote found in the text. What was only seen in a picture is marked as seen, never as printed. The model's own confidence is not used.

**Item details are one optional value on the item** (`facts`, at most 16 KB, versioned), like the cancel-by date. Unknown versions are left alone and never overwritten.

| Part | Holds | Limits |
| --- | --- | --- |
| `type` | What it is, in open words ("ceramic tile sample") | 60 characters |
| `look` | Which icon to show, from a fixed set: place, event, product, document, plant, vehicle, home, food, media, person's note, other | Never used to decide anything |
| `concepts` | Words for search and matching | 12, 40 characters each |
| `summary` | One line | 280 characters |
| `fields` | An open label and a typed value: text, number with unit, money, yes or no, date, link, place, status | 24 |
| `dates` | A role, a start, an end, how exact it is, the zone or none, a repeat only if printed | 8 |
| `places` | A role: where the photo was taken, what it shows, or where it happens | 4 |
| `links` | An address and where it came from (printed, code, shared). Never opened by itself | 5 |
| `status` | saved, to do, confirmed, done, cancelled | Set by the person or by a confirmation |

Each field, date and place says how it is known: `printed`, `seen`, `checked` (a second source agrees), `guessed`, or `you`. `you` is never replaced.

**The item's page makes room for what it has** (the owner, 22 December). One Details section, the same code for every item:

- It shows only what the item holds. No empty boxes, and an item with nothing extra looks as it does today.
- Order: what matters next (a coming date, a status, a place), then the other details in the order they were found or arranged, then links and the original. Short values sit two to a row where they fit, one at large text. Long ones take the full width. More than eight are folded under "Show all".
- Each kind of value has one fitting display: money as money, a date with how far off it is, a place that opens a map, a link, a tick for yes or no.
- **Add Detail** is always there on an item the person can edit. It suggests names first from other items in the same list ("Size", "Price"), then from the capture's own missing details, and takes any name the person types. The person picks the kind of value; the app guesses it from what they type.
- **Add from Photo or File** on an item reads a new capture for that item. What it finds is offered line by line. A detail that already has a value shows both, and what the person typed stays unless they choose the new one.
- A detail the app already has a place for (price, link, date, place, notes) goes there, not into a second copy.
- In a list, a row may show up to two details, chosen once for the list, so similar items line up and can be compared, sorted and filtered.
- Names are the person's own words. Nothing in the app lists which details a kind of thing should have.

**Dates have roles:** starts, ends, book by, cancel by, expires, delivery, renews, service due, issued, made, past, unknown. Only the first eight can cause a reminder, and only when printed, checked or `you`. A missing year stays missing. An expiry more than a year off, or with no day, gets a reminder only if the person asks for it on that item: it is something to know, not something to do.

**Passed and expired are worked out, never stored.** They come from the last date and today, so every device agrees and nothing needs undoing. Passed never means attended or done. A list may tuck passed items into a closed section; that only changes what is shown.

**Reminders are worked out too.** A pure rule takes the item's dates, the list's settings and now, and returns the exact reminders that should exist, each with a stable id. The app makes the phone match. An edit, a changed booking, a restart or a second run gives the same set, never a second copy. A reminder whose time has gone is dropped; one is shown soon only if there is still something to do. Settings are per person, never on the shared list, and off until the person accepts them.

**What a list is for** is worked out on the phone from its name, a purpose the person may write, its contents and what they confirmed there. Capture words from the reading (concepts, near-synonyms) are matched against it. No list name, purpose or history is sent anywhere, unless the person turns on the setting below. The order is fixed: where the capture was started, a rule the person wrote, a rule they accepted, a proven relation, then ranking. If two are close, both are shown and none is chosen. A list is chosen for the person only on a word that three of its items have, or on two words of which one is in that list's own name or purpose and no other's, and is what the reading says the thing would be kept under; never when the capture names another list. What a filed thing was kept under stays on the device with the list it went to, so a list called "Quacks" is found for the next health thing after one choice, and may be chosen after three. Measured on saved readings (22 December): this, not better word matching, is what serves people whose lists have names of their own; the rest of the gap needs word knowledge the phone does not have.

**Reading the lists themselves** (the owner, 22 December; an optional setting, off by default, V2 only). A list's name often doesn't say what it is for. When the person turns it on, Haiku reads each list's name and up to 12 of its item names once and answers with a few general words, the same shape as a reading's `belongs`. They are one more, weaker source for the ranking above:

- They help order the lists and offer one that nothing else would. They never choose a list, never count as a second sign, never move a list above one that the name, the purpose or what was filed has settled, and never take a list away. A word the person's own filing has taught to another list counts for nothing here. (`ListPurpose`, one set of cases for both phones.)
- The words live on the phone with what filing has learned, are shown there, and can be removed one by one or all together. A removed one isn't asked for again.
- **Once per list.** Editing a list doesn't read it again. The words belong to the name they were read under: after a rename they stop counting and the list is read once more, at most 3 times in all, and not if the person had removed them.
- **Which lists:** the person's own that are backed up to their account, and shared ones by name and the items they added themselves. Never a list kept only on the phone, "Kept for later", an archived list, a template, a group, a trip's stop, or one with sensitive content. An empty list goes by its name, unless the person wrote what it is for.
- Lists that filing already knows well are read too: leaving them out made one case in 329 worse at every threshold tried and saved one call at most.
- **On an iPhone with Apple's on-device model, the phone reads the lists instead** (the owner, 22 December): on by default, with a switch, and nothing is sent, so it needs no consent and takes in lists kept only on the phone. It looks at a list once it has 3 items, ticked or not, again at 8 and at 12, and after a rename; only while the app is in front and nothing has changed for 15 seconds, one list at a time. A refusal isn't repeated until the list reaches the next of those. Its answer may not have a word of any item, a name, a number or a health, identity, bank or legal word: the phone checks that in code (`ListDescription`) and drops what does. It also writes one general line, which the person sees and nothing is ranked by. Haiku is offered only where the phone can't: an unsupported phone or language, or Apple Intelligence off. How good its words are isn't measured yet: `supabase/eval/live/describe.mjs` does it on a Mac with Apple Intelligence on.
- One call for up to 10 lists, through the gateway, the ledger and the caps, under a feature of its own (`lists`). A refusal stops the round: nothing repeats by itself until the next day. Nothing waits for it.

**One item in several lists.** The item lives in one private place. Another list holds an ordinary row that points to it and carries no price, reminder or details of its own that count. So an older app shows it as a plain item and nothing is counted twice. Adding it to a shared list makes a copy of the parts the person sees and approves; where the photo was taken, the original and private notes are never among them. Removing one place leaves the others.

**Fits nowhere?** It is kept in one private list, "Kept for later", made once per person with an id worked out from theirs so two devices can't make two. A group of three or more confirmed related things may bring one suggestion of a list, with a preview and Undo.

**Location** is asked for only when the person turns it on for the camera, is read once, and stays on the device with its accuracy and time. It is never in a request to a model. A photo from the library has only what its own file says, if the person allows it. A place is `checked` only when a sign's words and a nearby search result agree and no other result is close; otherwise the person picks, drops a pin or leaves it.

**Released apps see what they see today.** The new kind of proposal and the description appear only in `inbox_state_v2`.

**Rejected:** a table per kind of thing; a separate items database (search, sync, sharing and Undo would be built twice); storing "passed"; sending list names with each capture to be ranked; word-vector search (iPhone has one built in and Android doesn't, so the two would disagree; look again if measurements call for it).

## Failure modes
| Failure | Behaviour |
| --- | --- |
| AI off, unavailable or over budget | Home, Lists, Groups and quick add are unaffected; none of them call it |
| Offline | Everything above works on local data; shared edits queue as today |
| A V2 flag turned off again | V1's tabs return and data stays. A project shows as a list |
| Access removed | The existing revocation path removes the list. Its links show as private |
| A capture nobody can name | Kept privately with its original and an honest "Not sure what this is"; the person can name it, file it or leave it |
| The general reading is off or out of budget | The capture is saved and can be filed by hand |

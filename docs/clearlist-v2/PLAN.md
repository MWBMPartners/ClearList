# ClearList V2: implementation plan

The specification is [BRIEF.md](BRIEF.md) (the owner's plan of 22 December 2026, unchanged) and [ADDENDUM_UNIVERSAL.md](ADDENDUM_UNIVERSAL.md) (the owner's addition of the same day, unchanged). The addendum wins only on how things are understood, classified, filed and reminded. This file maps it to the code. Status and evidence live in [PROGRESS.md](PROGRESS.md). What exists today, with file and line, is in [audit/](audit/).

Baseline: `origin/main` at `83d935562`. Branch: `claude/clearlist-v2`. V1 stays on `main`.

## Rules for this work

1. Every V2 feature is behind a flag that is off by default. The layout isn't: Home, Lists and Folders are everyone's (the owner, 24 December; `docs/groups/DESIGN.md` D48).
2. Nothing is deployed, no live model is called and no price or entitlement changes without the owner's approval.
3. iOS is built first; Android ports it in the same phase. The repository contains a full Android app, so the brief's "Android is future scope" doesn't apply (BRIEF §9 allows for this).
4. Logic that both apps need is pure and tested by one shared vector file in `ios/ClearlistTests/`.
5. "Suggest, don't decide" (CLAUDE.md) applies to every suggestion.
6. No new item category, list name, screen, prompt or action per kind of thing (UNI-09). A new kind of thing goes through the general path (ARCHITECTURE A12). The specialist readers for bookings, receipts, recipes and links stay, as helpers.

## Where the brief and the code differ

| The brief assumes | The code has | What V2 does |
| --- | --- | --- |
| Folders on Lists | No folders. Groups show as expandable cards | Groups are called folders and have a tab of their own; Lists has the lists in none (the owner, 24 December; `docs/groups/DESIGN.md` D45 to D49) |
| A quick-add destination picker | In the Compact style only | Home gets one in every style; Lists is unchanged |
| A monthly grocery budget | A budget per list, against the list's estimated total | Show the list's own budget. No monthly figure is invented |
| Insights scoped to a list | Receipts carry no list or group id | Scope by section and period. Per-list spend is not claimed |
| Android is future scope | Android is a full app | Port each phase |
| No provider key in clients | V1 lets a person use their own Anthropic key on the device | V1 unchanged; V2 features never use it (BLOCKERS B4) |
| Trips can sit in groups | Refused by design: trip trees already use three levels | Projects link to trips instead of containing them |

## Phases and requirements

| ID | Requirement (BRIEF section) | Path |
| --- | --- | --- |
| **P0** | Audit, baseline, records (§12) | This folder |
| P1-1 | V2 flag and start-screen preference (§0, §2.1) | `V2Flags`, Settings |
| P1-2 | Home, Lists, Groups tabs in all five styles and on the side rail (§2.1) | `ShellTab`, `StyleTabBar`, `StyleRail` |
| P1-3 | Every existing link, widget, notification and intent still lands (§2.1) | `ContentView`, `ShellRoutes.kt` |
| P1-4 | Deterministic Home feed with ranking, caps and stable ids (§2.2, §6) | `HomeFeed` with `HomeFeedVectors.json` |
| P1-5 | Hide, dismiss, snooze, reset, "Why am I seeing this?" (§2.2, §6) | `HomeFeedPrefs` |
| P1-6 | Home quick add without AI (§2.2) | Existing add path |
| P1-7 | Likely-low groceries from purchase intervals (§2.3, §6) | `StockEstimate`, same vectors |
| P1-8 | Insights: the Analytics screen, reached from Home, Settings and grocery lists (§2.3) | `AnalyticsView`, old routes resolve |
| P1-9 | Groups index (§2.4) | `GroupsHomeView`, existing `GroupPage` |
| P2-1 | Projects: general, trip, dinner party, meal plan (§2.4) | A list with layout `project` (ARCHITECTURE A5) |
| P2-2 | Typed links from a project to lists, trips and recipes (§2.4) | `project_links` |
| P2-3 | Tasks, assignments, next step, progress, budget roll-up (§2.4) | Existing items, assignees, bills |
| P2-4 | Role, revocation, stale-write and old-client tests (§2.4, §3) | PGlite tests |
| P3-1 | One provider boundary with typed requests and mock providers (§4.1, §4.3) | `_shared/ai/` |
| P3-2 | One spend ledger for every purpose, with burst and concurrency caps (§7) | Widen `clearlist_ai_reserve` |
| P3-3 | Egress policy at that boundary (§8) | Reuse the inbox placeholders |
| P3-4 | Native commands with no model (§4.1) | `NativeCommand`, shared vectors |
| P3-5 | Action proposals bound to user, target and revision (§4.3) | Extend the inbox proposal contract |
| P4-1 | Item types and destinations: list, group, project, trip, calendar (§2.6, §5; the owner's notes of 21 December) | Inbox contract |
| P4-2 | An event is not a trip: multi-day makes a trip, an hour or two makes an event (the owner's rule) | Pure `BookingShape`, shared vectors |
| P4-3 | Add to the phone's calendar with name, date, time and place (§5) | EventKit, CalendarContract |
| P4-4 | Three autonomy levels per type (§5) | Inbox settings; the server backstop stays |
| P4-5 | Learned rules after 2 to 3 choices, with reset and a weekly card (§5) | Extend `clearlist_inbox_rules` |
| P5-1 | Ask ClearList: scoped context, typed cards, approve and undo (§2.5) | New function, both apps |
| P6-1 | Recipe library, structured ingredients and steps, manual entry (§2.7) | Extend `Recipe` |
| P6-2 | Exact scaling, unit conversion, combining (§2.7) | Pure `RecipeMath`, shared vectors |
| P6-3 | Week plan and its shopping list (§2.7) | ARCHITECTURE A6 |
| P6-4 | Preparation schedule from the serving time (§2.7) | Pure `CookPlan`, shared vectors |
| P6-5 | Start cooking, timers, Cooking together (§2.7) | ARCHITECTURE A6 |
| P7-1 | Trip hub: next step, budget, bookings (§2.8) | Extend the trip overview |
| P7-2 | Where to stay: one, two or three bases (§2.8) | Pure `StayPlanner`, shared vectors |
| P7-3 | Amendments, cancellations, cancel-by dates (§2.8) | Inbox reconcile plus one column |
| P7-4 | Copy a finished trip (§2.8) | `TripTree` copy with a date shift |
| P8-1 | Evaluation bank of 1,200 or more cases (§10) | `supabase/eval/` |
| P8-2 | Security, privacy, accessibility and cost review (§8, §13) | Independent reviews |
| P9 | Email forwarding (§12) | Out of the core. Off |

## The addendum: any kind of capture (UNI-01 to UNI-10)
Audited against the code on 22 December, 12:00. The design is [ARCHITECTURE.md](ARCHITECTURE.md) A12. Nothing finished is redone.

| ID | Already there, and kept | Missing | Path |
| --- | --- | --- | --- |
| **UNI-01** One capture for anything | Photo, file, scan, text, link, share sheet, Safari and Shortcuts capture (`ServicesInbox*Capture`, `ViewsInboxCapture`), a queue that survives a restart (`ServicesInboxOutbox`), text reading on the phone (`ServicesInboxOCR`) | One camera button in Home's add bar. Codes read on the phone for any photo. "Captured from this list" sent with the item. Several subjects in one photo. Today an item the reader can't name ends as `unknown_domain` with nothing to save | U1, U3 |
| **UNI-02** Open-ended understanding | One gateway, schemas, evidence checks, a fixed list of allowed actions (`_shared/ai`, `_shared/inbox`) | The reader must choose one of six kinds or "unknown". The item type is a closed list of nine. An item has no general details | U1, U2, U3 |
| **UNI-03** What each list is for | Name matching, choices learned after three times, reset and "learned places" (`DestinationSuggest`, `DestinationLearning`) | It matches names and nine fixed type hints. It doesn't use a list's contents, a purpose the person wrote, or what was confirmed there before | U2, U4 |
| **UNI-04** Details on an item, and several lists | Items, notes, links, places, dates, photos | General details; one item shown in several lists without counting twice; a private place for things that fit nowhere; suggesting a list for a group of related things | U1, U3, U4 |
| **UNI-05** Location at capture | Place search, plan places, one-shot location for stores (`ServicesPlaceSearch`, `ServicesLocationService`) | Location with a capture, its accuracy, and matching a sign to a nearby place | U5 |
| **UNI-06** Dates, reminders, passed | Due and cancel-by reminders, a limit on pending notifications, quiet handling of lists (`ServicesNotificationService`) | What a date means; reminder settings for a list; "passed" worked out from dates; a changed booking replacing its old reminders | U2, U6 |
| **UNI-07** General actions and screens | Proposals bound to a target and version, review sheet, "Added to … · Undo", Home's feed | Save, set a detail, link, propose a list or reminder; a details section any item can show; filter by detail, status and date | U1, U3, U6 |
| **UNI-08** Cost, privacy, failure | Reservations, caps, breaker, placeholders, egress check, batch, retention | A row for the new reading, reuse of an earlier answer for the same capture, limits on subjects, location kept out of every request | U1, U8 |
| **UNI-09** Proof that it generalises | 1,357 made-up cases, a scorer, a pinned holdout | A separate open-ended holdout written by someone who hasn't seen the prompts; a test that fails if a category is hardcoded | U7, U8 |
| **UNI-10** Order | - | - | Below |

### Work packages, in order
| Package | What | Starts when |
| --- | --- | --- |
| U1 | Server: the understanding contract, prompt and schema, the general path in the worker, `item.save`, the details columns, tests | Now |
| U7 | The open-ended holdout, by a separate author who is not shown U1's prompt | Now |
| U2 | Shared rules with one set of test cases for both phones: item details, ranking lists by purpose, dates and reminders, matching a place | Now, against A12 |
| U3 | iPhone: camera button, the Details section that adapts to each item (A12), adding details by hand or from a new capture, review of any capture, two details on a list's rows, filters | U1, U2 |
| U4 | iPhone: purpose of a list, learning, one item in several lists, "Kept for later", suggested lists | U2, U3 |
| U5 | iPhone: location at capture, place card | U2, U3 |
| U6 | iPhone: reminder settings for a list, passed, reminders that follow a changed booking | U2 |
| UA | Android: U3 to U6 | Each iPhone package |
| U9 | The owner's test, 22 December: hundreds of made-up images of every quality, a made-up account with its own lists, and the whole Smart Inbox run on them with the real AI. The images and account now; the live run after U1 to U4 are merged | Now, then U4 |
| U8 | Measures, security and privacy review, cost, the guard against hardcoded categories | All |

### Where the addendum and the first plan differ
| First plan | Addendum | What V2 does |
| --- | --- | --- |
| P4-1: a closed list of item types | No closed list | The nine types stay as icons and defaults for old apps. The open description beside them decides what is shown and where it could go |
| P4-4: autonomy by type | Autonomy by evidence and risk | Things saved by the general path are never filed without a tap until measured (B1). The per-type levels stay for travel, receipts and recipes |
| P4-3: a dated thing suggests the calendar | Interest isn't a commitment | A poster suggests a reminder first and the calendar second. A confirmed booking still suggests the calendar |
| A10: "No new prompt yet" | One general reading | One new prompt behind its own switch. With the switch off, the present reading is unchanged |

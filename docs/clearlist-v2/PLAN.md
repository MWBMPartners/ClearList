# ClearList V2: implementation plan

The specification is [BRIEF.md](BRIEF.md) (the owner's plan of 22 December 2026, unchanged). This file maps it to the code. Status and evidence live in [PROGRESS.md](PROGRESS.md). What exists today, with file and line, is in [audit/](audit/).

Baseline: `origin/main` at `83d935562`. Branch: `claude/clearlist-v2`. V1 stays on `main`.

## Rules for this work

1. Every V2 surface is behind a flag that is off by default. With the flags off, V1 looks and behaves as it does on `main`, and V1's tests run unchanged.
2. Nothing is deployed, no live model is called and no price or entitlement changes without the owner's approval.
3. iOS is built first; Android ports it in the same phase. The repository contains a full Android app, so the brief's "Android is future scope" doesn't apply (BRIEF §9 allows for this).
4. Logic that both apps need is pure and tested by one shared vector file in `ios/ClearlistTests/`.
5. "Suggest, don't decide" (CLAUDE.md) applies to every suggestion.

## Where the brief and the code differ

| The brief assumes | The code has | What V2 does |
| --- | --- | --- |
| Folders on Lists | No folders. Groups show as expandable cards | Keep the group cards |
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

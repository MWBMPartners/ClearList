# ClearList V2: progress

**To resume:** read this file, then [PLAN.md](PLAN.md) for the requirement and [ARCHITECTURE.md](ARCHITECTURE.md) for the decision behind it. Take the first unfinished row.

## Now
Phase 1, iOS shell.

## Phase 0
| Task | Status | Evidence |
| --- | --- | --- |
| Read the brief and the Part 1 inbox brief | Done | The Part 2 brief and the design images were not supplied (B10) |
| Audit shell, domains, intelligence | Done | [audit/](audit/) |
| V1 baseline: backend, Deno, website | Pass | At `83d935562`, 22 Dec: 1,988 of 1,988 backend tests; Deno check, website tests and website build exit 0 |
| V1 baseline: iOS `check.sh` | Everything passes except the tests, which **don't compile on `main`** | Widget logic, widget debug build, Release build, Watch builds and Watch tests pass. `ios-tests` fails to build: `AIScanNoticeTests.swift:122` calls a main-actor function off the main actor (came in with PR #39). Fixed here in `e2ff4e833`; `main` still has it. No V1 iOS test result exists for this commit. |
| V1 baseline: Android `check` | Running | |

## Work in parallel (22 Dec)
| Branch | Work | State |
| --- | --- | --- |
| `v2/stay-planner` | Phase 7 and P4-2 engines: `StayPlanner`, `BookingShape` | Merged `e54deb2b8`. 63 and 102 shared cases pass on Swift and Kotlin; 102 on the server. No screens yet |
| `v2/recipe-engines` | P6-2 and P6-4 engines: `RecipeMath`, `CookPlan` | Merged `4b684433d`. 289, 50 and 29 shared cases pass on Swift and Kotlin. No screens yet. A step marked done can't be undone yet: the cooking screens need a "reopened" event |
| `v2/gateway` | Phase 3 server | Running |
| `v2/projects` | Phase 2 backend and rules | Running |
| `v2/eval-bank` | P8-1 cases | Running |
| `v2/destinations` | P4-1, P4-3, P4-5 on the device | Merged `29bfcdc2f`. 51, 26 and 20 shared cases pass on Swift and Kotlin. No screens yet; the inbox contract still needs to store the chosen destination |
| `v2/recipe-document` | P6-1 structured recipe and its shopping proposal | Running |
| `v2/commands` | P3-4 native commands | Running |
| `v2/trip-tools` | P7-1, P7-3, P7-4 rules: `TripCopy`, `TripHub`, `BookingChange` | Merged. 18, 13 and 27 shared cases pass on Swift and Kotlin. No screens or writer yet. P7-3 needs `cancel_by` and a second field: what the last confirmation said and when it was sent |

## Phase 1
| ID | iOS | Android | Evidence |
| --- | --- | --- | --- |
| P1-1 | In progress | Not started | |
| P1-2 | In progress | Not started | |
| P1-3 | In progress | Not started | |
| P1-4 | In progress | Not started | |
| P1-5 | Not started | Not started | |
| P1-6 | Not started | Not started | |
| P1-7 | Not started | Not started | |
| P1-8 | Not started | Not started | |
| P1-9 | Not started | Not started | |

Phases 2 to 8: not started.

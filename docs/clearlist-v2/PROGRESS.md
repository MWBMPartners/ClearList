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
| V1 baseline: iOS `check.sh` | Running; **tests don't compile on `main`** | Widget logic and widget debug build pass. `ios-tests` fails to build: `AIScanNoticeTests.swift:122` calls a main-actor function off the main actor (came in with PR #39). Fixed here in `e2ff4e833`; `main` still has it. No V1 iOS test result exists for this commit. |
| V1 baseline: Android `check` | Waiting for the iOS run | |

## Work in parallel (22 Dec)
Branches from `890d56b02`, to be reviewed and merged here: `v2/gateway` (Phase 3), `v2/projects` (Phase 2 backend and rules), `v2/recipe-engines` (Phase 6 engines), `v2/stay-planner` (Phase 7 and booking-shape engines), `v2/eval-bank` (Phase 8 cases).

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

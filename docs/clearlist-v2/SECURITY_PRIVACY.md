# ClearList V2: security and privacy

This is a working record. It is not a compliance certificate, and no independent reviewer has seen V2 yet.

## Data flows by phase

| Phase | New data leaving the device | Processor |
| --- | --- | --- |
| 1 Shell | None. The Home feed, its preferences and its use counts stay on the device | None |
| 2 Projects | Shared projects and their links, to the existing backend | Supabase, as for shared lists |
| 3 onwards | Recorded here before each feature is built | Anthropic only, once approved |

## Threats and controls

| Threat | Control | Evidence |
| --- | --- | --- |
| A link reveals a private item to a group | Links carry an id and a role, never a name; the target's own access rule decides | Phase 2 tests |
| Someone removed from a group keeps access | The existing revocation path, plus stale-write tests | Phase 2 tests |
| A document tells the model what to do | Documents are evidence only; actions come from an allowlist and are checked outside the model | Inbox tests exist; extended in Phase 3 |
| Runaway spending | Reserve before each call; refuse when the price, model or purpose is unknown | Inbox ledger exists; extended in Phase 3 |
| Home shows private details on the Lock Screen | Home adds no notifications or widgets | Phase 1 review |

## Known gaps inherited from V1
See the end of [audit/intelligence.md](audit/intelligence.md). In particular, receipt scans and trip AI are limited by count, not by money, and the inbox's spending breaker doesn't stop them.

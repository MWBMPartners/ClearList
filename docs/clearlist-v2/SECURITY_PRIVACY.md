# ClearList V2: security and privacy

This is a working record. It is not a compliance certificate, and no independent reviewer has seen V2 yet.

## Data flows by phase

| Phase | New data leaving the device | Processor |
| --- | --- | --- |
| 1 Shell | None. The Home feed, its preferences and its use counts stay on the device | None |
| 2 Projects | Shared projects and their links, to the existing backend | Supabase, as for shared lists |
| 3 AI boundary | Nothing new yet: the inbox sends the same bytes as before, and no app or function can reach the assistant | Anthropic, as for the inbox |
| Later phases | Recorded here before each feature is built | Anthropic only, once approved |

## Threats and controls

| Threat | Control | Evidence |
| --- | --- | --- |
| A link reveals a private item to a group | Links carry an id and a role, never a name; the target's own access rule decides | Phase 2 tests |
| Someone removed from a group keeps access | The existing revocation path, plus stale-write tests | Phase 2 tests |
| A document or a shared list tells the model what to do | Both are labelled as content, not instructions. Actions come from an allowlist and are checked outside the model | `ai-gateway`, `ai-proposals` and the inbox's injection tests |
| A model claims an owner, a role, an approval or success | Unknown fields reject the whole reply. Approval is a server-signed token bound to user, target, revision and payload | `ai-proposals.test.mjs` |
| Someone asks about a record they can't open | The server looks up every record as the caller. If one isn't theirs, nothing is sent | `ai-gateway.test.mjs`, with a stand-in lookup |
| A code path sends more than its purpose allows | The check reads the finished body just before it leaves, on every call, retry, count and batch | `ai-egress.test.mjs` reads the raw outgoing body |
| Runaway spending | Reserve the worst case before each call; refuse when the price, model or purpose is unknown; limits start at 0 | `ai-ledger.test.mjs`, `ai-gateway.test.mjs` |
| Home shows private details on the Lock Screen | Home adds no notifications or widgets | Phase 1 review |

## What the assistant would send
Recorded before the feature is built. For one question: the typed request, the records the device chose (title and lines, after the server has looked them up), any shared document's text, the day, the time zone and the language. The user's id and the records' ids are not sent; records are called `L1`, `L2` and so on.

Before sending, phone numbers, email addresses, card and bank numbers, and recognised names become placeholders such as `⟦EMAIL_1⟧`. The server puts the real values back in the answer. The map stays in memory for that one request. If a card, bank account, email address or similar is still in the text, the request is refused.

The ledger stores the user, the model, token counts, cost and times. It stores no question, answer or document. Logs hold the purpose, the outcome, the number of calls and the time taken. Consent is separate from the inbox's, has a version, and can be withdrawn. Consents are deleted with the account and included in the data export (`ai_consents`).

## Known gaps
- **Some names get through.** Names are found by the words around them. "Call Maria Lopez" can be sent as written unless the server passes that name as known. A known first name on its own, in lower case, is also left, because it may be an ordinary word. Privacy wording must not promise that names are removed.
- **Photos and PDFs aren't read.** The check confirms their type and size, not what they show. The assistant accepts neither.
- **Inbox identifiers.** For the inbox, the final check refuses only certain identifiers (cards, email addresses, bank accounts), so that no request that worked before is now refused for a lookalike number.

## Known gaps inherited from V1
See the end of [audit/intelligence.md](audit/intelligence.md). In particular, receipt scans and trip AI are limited by count, not by money, and the inbox's spending breaker doesn't stop them.

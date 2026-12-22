# ClearList V2: security and privacy

This is a working record. It is not a compliance certificate, and no independent reviewer has seen V2 yet.

## Data flows by phase

| Phase | New data leaving the device | Processor |
| --- | --- | --- |
| 1 Shell | None. The Home feed, its preferences and its use counts stay on the device | None |
| 2 Projects | Shared projects and their links, to the existing backend | Supabase, as for shared lists |
| 3 AI boundary | Nothing new yet. The inbox sends the same bytes as before, except where V1 let a card, an email address or an IBAN through (below). No app or function can reach the assistant | Anthropic, as for the inbox |
| Later phases | Recorded here before each feature is built | Anthropic only, once approved |

## Threats and controls

| Threat | Control | Evidence |
| --- | --- | --- |
| Deleting a recipe reveals who deleted it to a project that linked it | The project's row names only people who have a role on it | `projects-links.test.mjs` |
| Two people's changes block each other (a new link while its target is deleted for good) | Both take the target first, then the project | The race was run on a real Postgres 18 on 22 December 2026: a deadlock before the change, none after. `projects-links.test.mjs` checks the order |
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

Before sending, the phone numbers, email addresses, card and bank numbers and names that the detector recognises become placeholders such as `⟦EMAIL_1⟧`. A card becomes its last four digits, for good. The server puts the other values back in the answer. The map stays in memory for that one request. The text is read again until nothing of these kinds is found. If the final check still finds one, the request is refused. Both are only as good as the detector: see "Known gaps".

For the assistant, the detector also reads digits of any script, percent and HTML escapes, and cards, phones and IBANs whose groups are split by slashes, underscores, dots or dashes. Records are cleaned of hidden characters as documents are. The time zone must be a real one, and only a locale's language, script and region are sent, because both are written into the instruction.

The ledger stores the user, the model, token counts, cost and times. It stores no question, answer or document. Logs hold the purpose, the outcome, the number of calls and the time taken. Consent is separate from the inbox's, has a version, and can be withdrawn. Consents are deleted with the account and included in the data export (`ai_consents`).

## Known gaps
- **Some names get through.** Names are found by the words around them. "Call Maria Lopez" can be sent as written unless the server passes that name as known. A known first name on its own, in lower case, is also left, because it may be an ordinary word. Privacy wording must not promise that names are removed.
- **Encoded or spelled-out values get through.** Text in base64 is sent as it is, for the assistant and the inbox alike. So is a number written in words, or split by words ("4111 x 1111").
- **Photos and PDFs aren't read.** The check confirms their type and size, not what they show. The assistant accepts neither.
- **The inbox reads less widely than the assistant.** Its final check refuses only cards, email addresses and IBANs with valid check digits, so that lookalike numbers don't stop an import. It doesn't find cards and phones in other scripts' digits, a card split by slashes, `ana%40example.org`, or a card straight after a word such as "Shop" or "Office", which it takes for a business's own number. V1 has the same gaps. Closing them changes what the live inbox sends, so it is a separate decision.
- **A time range can look like a phone number.** The assistant sees "0800/1600/2400" as a placeholder. It comes back in the answer.

## Known gaps inherited from V1
See the end of [audit/intelligence.md](audit/intelligence.md). In particular, receipt scans and trip AI are limited by count, not by money, and the inbox's spending breaker doesn't stop them.

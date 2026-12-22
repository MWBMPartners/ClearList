# ClearList V2: security and privacy

This is a working record. It is not a compliance certificate, and no independent reviewer has seen V2 yet.

## Data flows by phase

| Phase | New data leaving the device | Processor |
| --- | --- | --- |
| 1 Shell | None. The Home feed, its preferences and its use counts stay on the device | None |
| 2 Projects | Shared projects and their links, to the existing backend | Supabase, as for shared lists |
| 3 AI boundary | Nothing new yet: the inbox sends the same bytes as before, and no app or function can reach the assistant | Anthropic, as for the inbox |
| 5 Ask ClearList | The question, and the records shown to the person first. Built, off, not deployed | Anthropic, once the owner turns it on and the person agrees |
| Later phases | Recorded here before each feature is built | Anthropic only, once approved |

## Threats and controls

| Threat | Control | Evidence |
| --- | --- | --- |
| A link reveals a private item to a group | Links carry an id and a role, never a name; the target's own access rule decides | Phase 2 tests |
| Someone removed from a group keeps access | The existing revocation path, plus stale-write tests | Phase 2 tests |
| A document or a shared list tells the model what to do | Both are labelled as content, not instructions. Actions come from an allowlist and are checked outside the model | `ai-gateway`, `ai-proposals` and the inbox's injection tests |
| A model claims an owner, a role, an approval or success | Unknown fields reject the whole reply. Approval is a server-signed token bound to user, target, revision and payload | `ai-proposals.test.mjs` |
| Someone asks about a record they can't open | The server looks up every record as the caller. If one isn't theirs, nothing is sent | `assistant.test.mjs` and `assistant-records.test.mjs`: strangers, former members and deleted lists, on every endpoint |
| A shared record is faked, or a private one passed off as shared | The server rewrites a shared record's words from the database. A private record stays private and never touches a server row | `assistant.test.mjs` |
| An approval is replayed, edited, or used by someone else | The token covers the person, the request, the place in the answer, the target, its revision and every field. One approval has one key | `ai-proposals.test.mjs`, `assistant.test.mjs` |
| Access or rules change between the proposal and the approval | The change is written as the person, in the transaction that reads the target again | `assistant-records.test.mjs` |
| Oversized text ties up the server | The body is capped before parsing. Flag, consent, rate and size are checked before any text work | `ai-gateway.test.mjs`, `assistant.test.mjs` |
| A code path sends more than its purpose allows | The check reads the finished body just before it leaves, on every call, retry, count and batch | `ai-egress.test.mjs` reads the raw outgoing body |
| Runaway spending | Reserve the worst case before each call; refuse when the price, model or purpose is unknown; limits start at 0 | `ai-ledger.test.mjs`, `ai-gateway.test.mjs` |
| Home shows private details on the Lock Screen | Home adds no notifications or widgets | Phase 1 review |

## Ask ClearList
Built and switched off. For one question it sends: the typed request, the records the device chose (title and lines, after the server has looked them up), any shared document's text, the day, the time zone and the language. The user's id and the records' ids are not sent; records are called `L1`, `L2` and so on.

Before sending, phone numbers, email addresses, card and bank numbers, and recognised names become placeholders such as `⟦EMAIL_1⟧`. The server puts the real values back in the answer. The map stays in memory for that one request. If a card, bank account, email address or similar is still in the text, the request is refused.

The ledger stores the user, the model, token counts, cost and times. It stores no question, answer or document. Logs hold the purpose, the outcome, the number of calls and the time taken. Consent is separate from the inbox's, has a version, and can be withdrawn. Consents are deleted with the account and included in the data export (`ai_consents`).

### Other people's words
A shared list holds what other members wrote, and they haven't agreed to anything. The person asking has. The default is therefore cautious:

- A shared list, group, project or trip goes only when the person chose it for this question. One that is merely on screen is asked about first, and the server refuses one that wasn't chosen.
- Only the items and kinds of detail the person was shown are sent. Nothing is added on the server.
- The names of everyone on the person's lists are looked for and replaced with placeholders where they are found.
- Notes, booking references, prices, addresses and who has what are left out unless the question is about them.
- Text from a document is sent as the person gave it. The server can't tell whose words it holds.

Whether one person's agreement is enough for a shared list is a question for the owner (BLOCKERS B14).

**Wording.** Never say that names or details are removed before they reach Anthropic. Say that the question and what is shown may be shared with Anthropic, and that continuing means agreeing to that.

### What an approval does and doesn't prove
For a shared target the server makes the change itself, as the person, once. For anything only on the device it proves that the person was shown exactly this proposal within the last 10 minutes and that the shared records it names still stand. It doesn't prove that the private record is unchanged or that the app applied it once: the app checks both. No action deletes, shares, invites, pays or sends a message.

### What is stored
No question, answer, proposal or approval. An approved change is an ordinary edit, with the usual activity line. The undo token holds what is needed to put it back and stays on the device.

## Known gaps
- **Short and ordinary names get through.** The name finder skips a known name of fewer than four letters ("Leo"), and one that is also a common word.
- **Some names get through.** Names are found by the words around them. "Call Maria Lopez" can be sent as written unless the server passes that name as known. A known first name on its own, in lower case, is also left, because it may be an ordinary word. Privacy wording must not promise that names are removed.
- **Photos and PDFs aren't read.** The check confirms their type and size, not what they show. The assistant accepts neither.
- **Inbox identifiers.** For the inbox, the final check refuses only certain identifiers (cards, email addresses, bank accounts), so that no request that worked before is now refused for a lookalike number.

## Known gaps inherited from V1
See the end of [audit/intelligence.md](audit/intelligence.md). In particular, receipt scans and trip AI are limited by count, not by money, and the inbox's spending breaker doesn't stop them.

# ClearList V2: security and privacy

This is a working record. It is not a compliance certificate, and no independent reviewer has seen V2 yet.

## Data flows by phase

| Phase | New data leaving the device | Processor |
| --- | --- | --- |
| 1 Shell | None. The Home feed, its preferences and its use counts stay on the device | None |
| 2 Projects | Shared projects and their links, to the existing backend | Supabase, as for shared lists |
| 3 AI boundary | Nothing new yet. The inbox sends the same bytes as before, except where V1 let a card, an email address or an IBAN through (below). The assistant is built and switched off (step 5) | Anthropic, as for the inbox |
| 5 Ask ClearList | The question, and the records shown to the person first. Built, off, not deployed | Anthropic, once the owner turns it on and the person agrees |
| 6 Recipes, meals, cooking | A recipe, once its author puts it on a shared plan; planned meals; a cooking session's plan, cooks and taps | Supabase, as for shared lists. Nothing goes to Anthropic |
| 7 Trips | A trip's number of travellers and its draft of where to stay (places, dates, prices the person typed); a booking's cancel-by date. For a shared trip, everyone on it reads them. What a confirmation said stays with the person who added it | Supabase, as for shared lists. Nothing new goes to Anthropic |
| Later phases | Recorded here before each feature is built | Anthropic only, once approved |

## Threats and controls

| Threat | Control | Evidence |
| --- | --- | --- |
| Deleting a recipe reveals who deleted it to a project that linked it | The project's row names only people who have a role on it | `projects-links.test.mjs` |
| Two people's changes block each other (a new link while its target is deleted for good) | Both take the target first, then the project | The race was run on a real Postgres 18 on 22 December 2026: a deadlock before the change, none after. `projects-links.test.mjs` checks the order |
| A link reveals a private item to a group | Links carry an id and a role, never a name; the target's own access rule decides | Phase 2 tests |
| Someone removed from a group keeps access | The existing revocation path, plus stale-write tests | Phase 2 tests |
| A shared plan reveals a private recipe | A meal holds a link's id, never a recipe's. The document is closed to clients; one function answers per reader. Linking shares nothing until the author says so | `recipes-meals.test.mjs` |
| Dietary notes reach the wrong people | See below | `recipes-meals.test.mjs`, `cooking.test.mjs` |
| A removed cook goes on tapping, or sends taps queued before | The role is read again under a lock at every write; the whole call is refused | `cooking.test.mjs` |
| A phone with a wrong clock moves everyone's timers | The phone's time is never sent. The server stamps each tap within the session | `cooking.test.mjs` |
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

## Dietary and allergen notes
They can say something about a person's health, so they have their own rule (`20261226100000`, `20261226110000`; neither is applied).

- **Who sees them.** A recipe's author sees everything. A shared plan's members see what the recipe itself states. The author's own notes are shared only by a second, separate choice. Otherwise members are told that there are notes they can't see: silence could be read as "safe to eat".
- **Not in cooking sessions.** The server refuses a session plan with any key it doesn't know, and none is for notes.
- **Not in logs or notifications.** Refusals never quote a recipe, usage rows hold no content, and no notification is sent for any of this.
- **Not sent to AI.** No Edge function reads the recipe documents; a test searches them all. Allowing it later needs its own consent.
- **Export and deletion.** They are in their author's export and nobody else's, and go with the recipe or the account.

**What this can't stop:** someone typing an allergy into a meal's name, an item's note, a recipe step or an ingredient. Everyone on the list or in the session reads that, and an item's text can appear where any item's does.

## Ask ClearList
Built and switched off. For one question it sends: the typed request, the records the device chose (title and lines, after the server has looked them up), any shared document's text, the day, the time zone and the language. The user's id and the records' ids are not sent; records are called `L1`, `L2` and so on.

Before sending, the phone numbers, email addresses, card and bank numbers and names that the detector recognises become placeholders such as `⟦EMAIL_1⟧`. A card becomes its last four digits, for good. The server puts the other values back in the answer. The map stays in memory for that one request. The text is read again until nothing of these kinds is found. If the final check still finds one, the request is refused. Both are only as good as the detector: see "Known gaps".

For the assistant, the detector also reads digits of any script, percent and HTML escapes, and cards, phones and IBANs whose groups are split by slashes, underscores, dots or dashes. Records are cleaned of hidden characters as documents are. The time zone must be a real one, and only a locale's language, script and region are sent, because both are written into the instruction.

The ledger stores the user, the model, token counts, cost and times. It stores no question, answer or document. Logs hold the purpose, the outcome, the number of calls and the time taken. Consent is separate from the inbox's, has a version, and can be withdrawn. Consents are deleted with the account and included in the data export (`ai_consents`).

### Other people's words
A shared list holds what other members wrote, and they haven't agreed to anything. The person asking has. The default is therefore cautious:

- A shared list, group, project or trip goes only when the person chose it for this question. One that is merely on screen is asked about first, and the server refuses one that wasn't chosen.
- Only the items and kinds of detail the person was shown are sent. Nothing is added on the server.
- The names of everyone on the person's lists are looked for and replaced with placeholders where they are found.
- Notes, booking references, prices, addresses and who has what are left out unless the question is about them.
- Text from a document is sent as the person gave it. The server can't tell whose words it holds.

Whether one person's agreement is enough for a shared list is a question for the owner (BLOCKERS B15).

**Wording.** Never say that names or details are removed before they reach Anthropic. Say that the question and what is shown may be shared with Anthropic, and that continuing means agreeing to that.

### What an approval does and doesn't prove
For a shared target the server makes the change itself, as the person, once. For anything only on the device it proves that the person was shown exactly this proposal within the last 10 minutes and that the shared records it names still stand. It doesn't prove that the private record is unchanged or that the app applied it once: the app checks both. No action deletes, shares, invites, pays or sends a message.

### What is stored
No question, answer, proposal or approval. An approved change is an ordinary edit, with the usual activity line. The undo token holds what is needed to put it back and stays on the device.

## Known gaps
- **Short and ordinary names get through.** The name finder skips a known name of fewer than four letters ("Leo"), and one that is also a common word.
- **Some names get through.** Names are found by the words around them. "Call Maria Lopez" can be sent as written unless the server passes that name as known. A known first name on its own, in lower case, is also left, because it may be an ordinary word. Privacy wording must not promise that names are removed.
- **Encoded or spelled-out values get through.** Text in base64 is sent as it is, for the assistant and the inbox alike. So is a number written in words, or split by words ("4111 x 1111").
- **Photos and PDFs aren't read.** The check confirms their type and size, not what they show. The assistant accepts neither.
- **The inbox reads less widely than the assistant.** Its final check refuses only cards, email addresses and IBANs with valid check digits, so that lookalike numbers don't stop an import. It doesn't find cards and phones in other scripts' digits, a card split by slashes, `ana%40example.org`, or a card straight after a word such as "Shop" or "Office", which it takes for a business's own number. V1 has the same gaps. Closing them changes what the live inbox sends, so it is a separate decision.
- **A time range can look like a phone number.** The assistant sees "0800/1600/2400" as a placeholder. It comes back in the answer.

## Known gaps inherited from V1
See the end of [audit/intelligence.md](audit/intelligence.md). In particular, receipt scans and trip AI are limited by count, not by money, and the inbox's spending breaker doesn't stop them.

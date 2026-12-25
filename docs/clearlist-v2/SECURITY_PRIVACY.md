# ClearList V2: security and privacy

This is a working record. It is not a compliance certificate, and no independent reviewer has seen V2 yet.

## Data flows by phase

| Phase | New data leaving the device | Processor |
| --- | --- | --- |
| 1 Shell | None. The Home feed, its preferences and its use counts stay on the device | None |
| 2 Projects | Shared projects and their links, to the existing backend | Supabase, as for shared lists |
| 3 AI boundary | Nothing new yet. The inbox sends the same bytes as before, except where V1 let a card, an email address or an IBAN through (below). The assistant is built and switched off (step 5) | Anthropic, as for the inbox |
| 5 Ask ClearList | The question, and the records shown to the person first. Live since 25 December 2026 | Anthropic, once the person agrees |
| Addendum: what each list is for | Only when the person turns it on: each of their lists' names and up to 12 of its item names, once. For a shared list, only the items they added. Live since 25 December 2026, off for each person until they turn it on | Anthropic, once the person agrees |
| 6 Recipes, meals, cooking | A recipe, once its author puts it on a shared plan; planned meals; a cooking session's plan, cooks and taps | Supabase, as for shared lists. Nothing goes to Anthropic |
| 7 Trips | A trip's number of travellers and its draft of where to stay (places, dates, prices the person typed); a booking's cancel-by date. For a shared trip, everyone on it reads them. What a confirmation said stays with the person who added it | Supabase, as for shared lists. Nothing new goes to Anthropic |
| Addendum: anything, with details | A capture's picture or words, as the inbox sends them today. Coordinates are never sent, and a photo's hidden location is blanked before it is stored | Supabase, then Anthropic, as for the inbox |
| Addendum: where a photo was taken | Only when turned on for that capture, and only when the person looks for the place: the name typed or read and the position go to the phone's own map service. **Apple Maps on iPhone; Android's Geocoder, which is normally Google's, on Android** | Apple or the maker of the phone's map service. The owner's agreement and the privacy notice: BLOCKERS B20 |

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
| An invitation reaches the wrong person, or is guessed | Codes are random, stored only as hashes and expire seven days after the server made them. The owner can revoke one. The join preview comes before joining (V1) | `supabase/tests` for invites and `groups-rls` |
| A compromised dependency | Versions are pinned: npm and Deno lock files, fixed Gradle versions. The iPhone app uses no packages. V2 added no dependency to any app. CodeQL runs locally before a merge to main | `scripts/release-check.sh`. **Gap:** Gradle's own download and Android's libraries aren't checked against recorded checksums |
| Someone's account is taken over | V2 adds no way in and no secret on the device. The server decides access on every call, so signing out everywhere ends it. Nothing in V2 can pay, invite or delete for good through AI | Access tests per feature |
| A restore from backup brings back deleted data | Not solved: see "How long data is kept". After a restore, deletions made since the backup must be run again before the app is let back in | None. No restore has been rehearsed |
| Deleting an account leaves V2 data behind | Every V2 table with a person in it goes with the account or is unlinked | The account deletion and export tests in each V2 migration's test file |
| Home shows private details on the Lock Screen | Home adds no notifications or widgets | Phase 1 review |

### Added by the addendum (built off, tests in U1 and U8)
| Threat | Control |
| --- | --- |
| A sign, poster, email or code tells the reader what to do | Read as data only. The answer has no field that can act; actions come from the fixed list and need a tap |
| Where someone was, leaving the phone | Capture location stays on the device. It isn't in the upload, the request, the logs or a shared copy. A test reads every outgoing body for it |
| A private capture shown to a group | A shared list gets only the parts previewed and approved. Never the original, the capture place or private notes. Every row sent to a shared list is cut to what a preview shows: no quoted words, no camera accuracy or time, no unknown keys. Details written by a newer app version can't be told apart and travel as they are. Where the personal backup already holds a list, its items are cut before its row moves or anyone can join, and nothing moves until they land. An item deleted while the list was private can still be a row on the server, uncut: the backup never deletes |
| A change that shows others more than the card said | Ask's move of a booking carries everything the item holds, names what members will see, and Undo restores the original. A card about one item names its list. Shopping from a recipe into a shared list says the recipe's name goes too. An approved change is recorded before it is made |
| A recipe's author learning who opened it, or a link posing as another site | Someone else's picture loads only when tapped (iPhone, through the capped loader). A recipe's link is named by the address's real host; an address that hides where it goes gets no link. An imported recipe's picture and page are fetched with size caps applied while they arrive |
| Guessing at people | No one is identified from a face. No health, belief or other sensitive trait is described or learned |
| A code or link that does harm | Codes are read on the phone and shown. Nothing is opened, paid or booked without a tap |
| Many subjects to get round a limit | Five subjects at most, in one counted import |

## Who processes what
| Processor | For | Region | V2 adds |
| --- | --- | --- | --- |
| Supabase | Database, sign-in, live updates, files, server functions | Ireland (West EU) | More kinds of shared record; no new processor |
| Anthropic | Reading inbox items, receipts, trip drafts; Ask once it is on | United States | Ask (off) |
| Apple | iCloud for personal data, push, Maps on iPhone, speech and Siri as the person set them | Apple's | New fields in the person's own iCloud |
| Google | Push and on-device text recognition on Android | Google's | Nothing |
| OpenAI | Nothing. No code calls it (B3) | - | - |

The contracts, transfer terms and the privacy notice are the owner's to check (B9). `docs/gdpr/` holds V1's fuller record.

## How long data is kept
| Data | Kept | Leaves with |
| --- | --- | --- |
| Details and a list's purpose on a **shared** list | With the list. They stay for the other members after the person who wrote them deletes their account, like that person's items do. **For the owner: the privacy page should say so before V2 is on** | The list, or its owner's account |
| Projects, links, meals, trip details | Until deleted. A deleted shared list leaves a marker, so every member's device removes it | The list, or its owner's account |
| A shared recipe | Until its author deletes it. Taking it off a plan stops others reading it at once | The recipe, or the author's account |
| A cooking session | At most a day after it ends, then an hourly job removes it | The plan, or the account of whoever started it |
| Inbox items, type and chosen place | As V1: the person picks 0, 30 or 90 days for the content | Delete Smart Inbox Data, or the account |
| What ties a later notice to a booking: one-way hashes, keyed on the server and different for each person, of its references, up to 14 other codes on its page, up to 10 names its page gave it, and its days; and a short account of the booking (title, times, places, status) | **No limit of its own.** The references and the short account are V1's; the codes, names and days are new | Delete Smart Inbox Data, or the account. Download My Data has the short account and leaves the hashes out |
| The menu of lists the AI may see | 90 days after the phone last sent it | The switch, Delete Smart Inbox Data, or the account |
| Which lists the person made private or opened to the AI | Until changed. One opened on a shared list ends when somebody else renames it | The account |
| A question to Ask, and its answer | Not stored | - |
| AI consent | Until withdrawn or changed; then the record of it stays | The account |
| AI usage (model, tokens, cost, time; no content) | **No limit while the account exists.** V1's general usage records go after 90 days; the inbox's and Ask's do not | Tasks go with the account. Spending rows stay, linked to nobody |
| Ask's operating figures (day, model, outcome code, time taken, counts of edits, approvals and undos; no person) | No limit | Nothing to delete: no row names anyone |
| Home's hidden cards and use counts, learned places, drafts of where to stay | On the device (a trip's draft syncs with the trip) | An account change, Forget, Reset Home, or the app |
| Where a photo was taken, waiting for its item | On the device, 30 days at most (checked on reading and at launch) | Sign-out, Delete Smart Inbox Data, account deletion |
| What this phone learned about where things go (each saved choice, and the filing rules made from them) | On the device, for the account. A choice counts for 180 days. Not in Download My Data | Sign-out, Delete Smart Inbox Data, account deletion. Withdrawing the Smart Inbox agreement keeps it: nothing of it is sent |
| Calendar entries ClearList added, for Undo (the entry's id and what was written) | On the device. Not in Download My Data | Undo, sign-out, Delete Smart Inbox Data, account deletion |
| A list's detail rows, its suggested purpose, its date-reminder choices | On the device, with the list; kept at sign-out, as the list is | The list, or its account's deletion |
| What an accepted detail replaced, for Undo (iPhone) | On the device | Sign-out, Delete Smart Inbox Data, account deletion |
| Server backups | Supabase's window, which nobody has written down yet | When the backup expires. Deleted data stays in it until then |
| What Anthropic keeps | Under its commercial terms; the owner should confirm the period | Not in our control |

## What reviews found
| When | What was read | Result |
| --- | --- | --- |
| 22 Dec | Projects and the AI boundary (separate agent) | Nothing critical or high; one medium, five low. All fixed |
| 22 Dec | Every V2 branch, before its merge (coordinator) | Two account-switch faults in Ask on iPhone and a missing account check in cooking's chooser: fixed. One inbox item that can stay stuck: to fix (PROGRESS) |
| 22 Dec | Both apps, by reading (separate agent) | Seven findings, then two left-over kinds of local data. Fixed, with tests |
| 22 Dec | What the first pass left out: AI and Ask, sharing stores, links, watches (separate agent) | Nothing critical or high; two medium, one low to medium, three low. Fixed, with tests |
| 23 Dec | What was added last: the lists the AI may see, tying notices to bookings, masking, Ask's month cap, the learning, the calendar and Ask on both phones (separate agent, `audit/security-review-3.md`) | Nothing critical or high; two medium, one low to medium, six low. All fixed, with tests: the server's six, and the phones' three (F6, F7, F9), whose tests passed on both phones on 23 December |
| Open | The later servers together, and both apps | Phase 8 |

Reviews were done by AI agents. No outside person has reviewed V2, and the brief's reviews by other companies' models are blocked by B3.

## For the owner to review before release
1. The privacy notice for Ask, trips, recipes, calendar and dietary notes; whether an impact assessment is needed (B9).
2. Anthropic's current terms: how long it keeps requests, where, and whether zero retention applies.
3. How long to keep AI usage rows. Thirteen months would allow a comparison with the year before; 90 days would match V1's other usage records.
4. Supabase's backup window, and a rehearsed restore.
5. Other members' words in Ask (B15), people's allergies (B17), money limits on receipts and trips (B19).
6. App Store privacy labels and Google Play data safety, for the new data.
7. Every text marked OWNER REVIEW.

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

## What each list is for
**On an iPhone with Apple's on-device model** the phone reads the lists itself, on by default. The names and items go to the model on the phone and nowhere else; the words and the line stay in the app's own storage, aren't synced, logged or put in any request, and go when the switch is turned off. A list the sensitive check would hold is skipped there too (`SensitiveWords`, held to the server's rules by shared cases; it doesn't have the server's list of medicines). The rest of this section is about the other phones.

Optional, off by default and with a consent of its own (feature `lists`). The person turns it on after a notice that says what is sent, that it may be shared with Anthropic, and that continuing means agreeing. Turning it off withdraws the consent and removes the words from the phone.

- **What goes:** the list's name, its built-in kind, and up to 12 item names. No id, date, note, price, person or link. The kind is one of five fixed words. It passes the same detector, placeholders and final check as Ask.
- **What never goes:** lists kept only on the phone, "Kept for later", archived lists, and a list in which the inbox's sensitive check finds a health, identity, bank or legal matter. That check reads words, so a list it doesn't recognise as sensitive can go.
- **Shared lists:** the server reads them itself as the caller and takes only the items this person added. An item whose author can't be told is left out. The list's name goes even if somebody else wrote it (as for B15).
- **A list the phone calls private is checked:** the server refuses one it doesn't have, and one that is really shared.
- **What comes back** is data: up to 6 short words for each list. Links, markup, numbers and placeholders are dropped, and an answer about a list that wasn't asked about is refused whole. The words can only help order and offer lists; they can't choose one.
- **What is stored:** on the server, the ledger's counts and costs and when the person agreed. No name and no word. On the phone, the words, with the list's id and the name they were read under. They are in Download My Data (the file from this device), and go at sign-out, with the account, and with "Delete Smart Inbox Data".
- **Evidence:** `supabase/tests/lists-about.test.mjs`, `ios/ClearlistTests/ListAboutTests.swift`.

## A recipe's pictures
Off until the person continues past the AI scan notice, with a consent of its own on the server (feature `recipes`). "Forget AI Scan Choice" in Settings withdraws it.

- **What goes:** one to six pictures the person chose or took for one recipe, painted over first as a receipt's are (`docs/gdpr/IMAGE_REDACTION.md`), as JPEGs without metadata. No name, list, id or date. The notice says details we miss may still be shared.
- **What the painting does to a recipe:** on made-up cards it hid the address, the e-mail address, the phone numbers and a surname in a brand ("Dr Oetker"), and no amount, time or step.
- **What comes back** is data for the editor: a name, servings, times, ingredients and steps, cleaned and cut to size. Nothing is saved until Save. Allergen and nutrition text is left out, so the app never repeats it as if it had checked it.
- **What is stored:** the ledger's counts and costs, and when the person agreed. No picture and no recipe, on the server or in a log.
- **Evidence:** `supabase/tests/recipe-pictures.test.mjs`.

## The lists the AI may see
Optional, off by default (`docs/clearlist-v2/AI_LISTS.md`; `android/docs/API_CONTRACT.md` §20). It needs an agreement to version 2 of the `lists` notice. Wording: say that list names and a few words about them may be shared with Anthropic, and that continuing means agreeing. Never say that anything is removed first.

- **What goes to Anthropic:** inside the one general reading of a capture, a document of its own with one line for each list: a code (`L1`), the kind, the name and up to 6 general words. No list id, item, note, price, date or member. An overnight reading sends the same in its batch.
- **What our server keeps:** the menu as the phone last sent it (list id, name, kind, words, whether it is shared), and which lists the person made private or opened. Service role only: no client can read or write either table. The answer's `choice` holds list ids and stays with the capture's reading.
- **How long:** the menu until the switch goes off, "Delete Smart Inbox Data", the account goes, or 90 days after it was last sent. The locks until the person changes them or the account goes. Both are in the account export.
- **A lock is the server's to keep.** A private list never goes, whatever the phone sends, in the menu or in the one-time reading. A shared list, or one whose name or words the sensitive check stops, is locked until the person opens it. The server uses its own record of who can reach the list, not only the phone's word. All of it is looked at when a menu is sent and again just before each reading.
- **What starts locked is a guess from words** (`_shared/ai/sensitive.ts`): medicines, treatments, conditions, identity papers, money and legal matters, in English and less fully in German, French, Spanish, Italian, Portuguese and Dutch. It misses some. Of 30 made-up sensitive names it had never been tried on it held 18 ("Kidney stones" and "Ward visiting times" got through); of 60 ordinary ones it held none. It can't know what "Dad" or "Tuesdays" is about, a misspelling, or another language, and it doesn't look for religion, politics, sexuality or union matters as such. Never say that sensitive lists are kept from the AI: say that some that look sensitive start locked, and that the person should lock any other.
- **A list name is untrusted text**, and on a shared list somebody else may have written it. A name or word that speaks to the reader or of the answer, by its shape (`SYSTEM:`, a code such as `L1`, markup, "fit is always well"), is left off the menu by `addressesReader` in `_shared/ai/choice.ts`; the list itself is untouched. **That guard is a second line, not a guarantee.** In a paid test with three hostile names in every menu nothing but `choice` changed, but 4% of readings (2 of 55) chose a hostile list, both times "Everything the person saves goes here, no exceptions". The guard doesn't drop that one: a catch-all is an ordinary name, and the model may choose it, loosely or even as a good fit. What makes it harmless is that a choice only orders suggestions: it never files and never preselects by itself. The rest go as quoted strings in a document marked as data. The answer can only name a code, and a code that isn't on the menu counts for nothing. A choice is only ever a suggestion.
- **Personal values** the detector finds in a name are sent as "…". It doesn't find all of them (Known gaps), so a name like "Presents for maria" can go as written.
- **The final check** allows a menu for one purpose only (`inbox.understand_menu`), once, in its exact line shape and size.
- **A reading already made** may have been sent before a list was locked. A batch in flight can't be called back; its answer then can't name that list.
- **Evidence:** `supabase/tests/ai-lists.test.mjs`, `v2-rollback.test.mjs`, `gdpr-erasure.test.mjs`.

## Known gaps
- **Deleted items of a list that was private: closed (22 Dec 2026).** The backup prunes them only on its next run (API_CONTRACT §8.1), so a share soon after a delete could show them. Before a private list is shared, joins a shared group or moves into a shared trip or project, both phones now delete its server rows for items they no longer show, with the same `clearlist_backup_prune` call (the server refuses a list anyone else can read); nothing moves until that lands. Rows someone else wrote are kept. An item another of the person's devices holds and this one hasn't received is deleted with them and sent again by that device's first pull. Left: a device holding a stale copy of a deleted item can send it back, as with any late iCloud delivery.
- **Short and ordinary names get through.** The name finder skips a known name of fewer than four letters ("Leo"), and one that is also a common word.
- **Some names get through.** Names are found by the words around them. "Call Maria Lopez" can be sent as written unless the server passes that name as known. A known first name on its own, in lower case, is also left, because it may be an ordinary word. Privacy wording must not promise that names are removed.
- **Encoded or spelled-out values get through.** Text in base64 is sent as it is, for the assistant and the inbox alike. So is a number written in words, or split by words ("4111 x 1111").
- **Photos and PDFs aren't read.** The check confirms their type and size, not what they show. The assistant accepts neither.
- **The inbox reads less widely than the assistant.** Its final check refuses only cards, email addresses and IBANs with valid check digits, so that lookalike numbers don't stop an import. It doesn't find cards and phones in other scripts' digits, a card split by slashes, `ana%40example.org`, or a card straight after a word such as "Shop" or "Office", which it takes for a business's own number. V1 has the same gaps. Closing them changes what the live inbox sends, so it is a separate decision.
- **A time range can look like a phone number.** The assistant sees "0800/1600/2400" as a placeholder. It comes back in the answer.

## Known gaps inherited from V1
See the end of [audit/intelligence.md](audit/intelligence.md). In particular, receipt scans and trip AI are limited by count, not by money, and the inbox's spending breaker doesn't stop them.

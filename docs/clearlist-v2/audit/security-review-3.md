# V2 security and privacy review 3 (23 December 2026)

Branch `v2/security-3`, from b03612f2d: what came after review 2 (`git diff 1347e3c0e..b03612f2d`), in `supabase/functions`, `supabase/migrations` and the phone code that goes with them. It covers the lists the AI may see, tying notices to bookings, masking over line breaks, Ask's month cap, what the phones learn, and calendar access.

**Result: nothing critical or high. Two medium, one low to medium, six low.** The two medium ones, the low to medium one and two of the low ones were on the server, and are fixed here with tests. The four that are left are in the phones' code, or need it to change too. No route was found from a notice, a list's name or a model's answer to a change nobody tapped for, except the one kind of change that is meant to go by itself, and that one held.

Method: each path read whole on the server and on both phones. Then throwaway checks: PGlite with every migration, about fifty hostile texts of 100,000 characters each, and the old and new masking run side by side on made-up pages. Nothing was run on a device or simulator.

I = `ios/Clearlist/`, D = `android/core/data/src/main/kotlin/com/mwbm/clearlist/core/data/`, S = `supabase/functions/`. Line numbers are at b03612f2d.

| | Severity | Finding | Fixed? | Fix before the owner tests? |
| --- | --- | --- | --- | --- |
| F1 | Medium | A list made private while a night's requests are being prepared is still sent | Yes, f2d115da9 | Done |
| F2 | Medium | A phone, bank account or NHS number, or a birth date, right above an e-mail address is no longer masked whole | Yes, 875f5870d | Done |
| F3 | Low to medium | A long page that repeats a short quote takes minutes to read | Yes, 0f5f2918e | Done |
| F4 | Low | A phone, passport or account number can be kept as what a booking goes by | Yes, 0773835ef | Done |
| F5 | Low | A booking reference takes the first number of the line under it | Yes, 5c7d5237e | Done |
| F6 | Low | Ask knows which lists are private only on a phone where the AI switch is on | No, phones | Advisable, small |
| F7 | Low | Naming a stop gets round a private trip's lock in Ask | No, phones | Advisable, small |
| F8 | Low | A shared list stays unlocked on the server after another member renames it | No, server and phones | No |
| F9 | Low | iPhone's Undo can remove the person's own copy of a calendar event | No, iPhone | Advisable, small |

## Findings

### F1. Medium: a list made private during the night's preparation is still sent

**Where.** `S/inbox-worker/batch.ts:105` `submitOvernight` and :74 `submitEntries`.

**What happens.** The overnight lane prepares up to 200 requests one after another, each with the menu as it was then, and sends them together at the end. The locks, the agreement and who can reach a list were looked at only during preparation. The instant lane looks just before each request, which is what `SECURITY_PRIVACY.md` promises for every reading.

**Example.** The worker prepares a person's capture at 02:00 and goes on with others for some minutes. At 02:01 the person makes "Clinic visits" private, and the server answers that it is. At 02:04 the batch leaves with the list's name and words in it.

**Shown.** In PGlite, with the lock set between preparing and sending, the batch's body held the locked list's name and words.

**Fix (f2d115da9).** The menu is asked for again just before the batch is sent. A list that may no longer go comes off its request, with its code, and if the question can't be answered no list goes. What is left is the time of the sending itself; `SECURITY_PRIVACY.md` already says a batch in flight can't be called back.

### F2. Medium: a value right above an e-mail address is no longer masked whole

**Where.** `S/_shared/pii/detect.ts:2318` `emailEnd`, :2280 `tightMarks`, and the choice between overlapping finds in `detect` (:2490).

**What happens.** Addresses broken over two lines are now read with the lines joined. An address whole on its own line could then begin with the end of the line above. The joined find beat the number above it, and the rest of that number was sent as it was. The second masking pass and the last check before sending didn't catch it, since a piece of a number has no shape of its own.

**Example.** A signature block:

    07700 900 456
    anna.smith@example.test

V1 masked both. V2 sent `07700 900 ` followed by a masked address. The same happened to an IBAN (all but its last two digits sent), a birth date, an NHS number and a `+44` number. It touched every purpose that uses the shared detector: the inbox, receipts, trips and Ask.

**Shown.** By running it. On 4,000 made-up pages, against the detector before the change, the letters and digits masked fell from 99.7% to 98.3% for IBANs, 98.9% to 98.1% for phones, and 100% to 98.6% for birth dates.

**Fix (875f5870d).** An address that is whole on its line doesn't begin on the line above. In general, when a find read across lines wins over another, what is left of the other is masked too. Afterwards no page in 10,500 was masked less than before the change, and none in 6,000 more on the final code. Lines that belong to one value are still joined.

### F3. Low to medium: a long page that repeats a short quote takes minutes

**Where.** `S/_shared/inbox/quotes.ts:51` `wider`.

**What happens.** For each value the model gives, `wider` looked at every place where its quote stands, and compared each new text with all those it already had. That is quadratic, and the page's author controls both sides.

**Example.** A 100,000-character page with the same short words on every line. One value gave 28,963 candidates and took 4.5 seconds; a reading has dozens of values. The worker would run out of time after the paid call, try again and pay again, while the other captures in that pass wait.

**Fix (0f5f2918e).** Only a quote's first 40 places are looked at. The same page takes 16 ms.

### F4. Low: a personal number kept as a booking's reference

**Where.** `S/_shared/inbox/happened.ts:34` `toldOf`.

**What happens.** What a notice says happened to a booking carries the reference it names. The other references are refused when they stand for a phone, passport or account number or an e-mail address. This one wasn't: the real value was put back, kept in clear with the reading, and hashed as a reference to match by.

**Example.** "Your booking under 07700 900 456 is cancelled". The phone number is kept as the booking's reference. It stays inside the person's own data and goes with it, but the schema says such values are never kept there, and two notices with the same phone number would count as the same booking.

**Fix (0773835ef).** It now goes through the same check as every other reference.

### F5. Low: a reference takes the first number of the line under it

**Where.** `S/_shared/pii/detect.ts:2176` `codeEnd`.

**What happens.** Nothing leaks; too much is masked. "Booking reference: QX7RTZ" over "12 January 2027" was read as one reference, `QX7RTZ 12`. The model then got a date without its day, and the reference put back afterwards had two digits too many. The same happened over a flight, a seat or a phone number. The wrong reference also keeps later notices from finding the booking.

**Fix (5c7d5237e).** Six characters, the length of most booking references, count as a whole one. A line that begins with a day and a month is never the rest of a value.

### F6. Low: Ask knows private lists only where the AI switch is on

**Where.** Android `D/inbox/ListAboutReader.kt:267` `leftOutIds`. iPhone `I/ServicesListAbout.swift:413` `isPrivate`. Server `S/assistant/handler.ts` `answer`, which never looks at `clearlist_ai_list_locks`.

**What happens.** Ask asks "that list is private, send it?" before it uses a private list. Both phones answer "nothing is private" when the switch is off, and the switch is per device while the locks belong to the account. So on a second phone, or after turning the switch off, Ask includes a private list like any other when a question names it.

**Example.** A person locks "Clinic visits" on their iPhone. On their Android tablet, where the switch was never turned on, they ask "what's next for clinic visits?". The list and its items go to the AI. The preview names the list before they tap Send, but nothing says it is the private one. The owner's rule is that these are never seen by AI.

**Smallest general fix.** Read the locks from `lists_status` whatever the switch says, and keep honouring those already saved after it is turned off. Test it with the switch off and a saved lock. Later, let Ask's request carry the list ids, so that the server can refuse a private one that wasn't picked by hand; that is a change of the wire contract.

### F7. Low: a private trip's stop isn't private in Ask

**Where.** Android `AskContext.kt:187` and :327. iPhone `I/UtilitiesAskContext.swift:155` and :245.

**What happens.** A trip goes with its stops, and only the places that were named are checked for a lock. A stop is looked at by its own lock, and nothing in the app lets a person lock a stop. So naming the trip gives the question, and naming its stop doesn't.

**Example.** "Lisbon and Porto" is private. "What have I booked in Porto?" sends the Porto stop with its bookings and no question.

**Smallest general fix.** A stop is private when its trip is, on both phones, where the places are made (`place.isPrivate`). One shared test vector.

### F8. Low: a shared list stays unlocked on the server after another member renames it

**Where.** `supabase/migrations/20270108100000_ai_lists.sql:114` `clearlist_ai_list_held`. Phones: `checkNames` in `I/ServicesListAbout.swift:389` and `D/inbox/ListAboutReader.kt:323`.

**What happens.** A shared list starts locked. Once the person unlocks it, the server lets it through before it looks at whether it is shared or sensitive. Locking it again after a rename is done only by the phone, at its next look. Until then, readings from the share sheet's queue or overnight carry the new name. A second phone that first sees the list after the rename takes the new name as the one that was unlocked, so it never locks it.

**Example.** A person unlocks the shared "Quokka Club". Another member renames it "Dad chemotherapy rota". Shown in PGlite: the next menu held `L1 (general) "Dad chemotherapy rota": hospital`.

**Smallest general fix.** Keep, with an `open` lock on the server, the name the list had when it was unlocked (a new nullable column in a later migration), and treat a list with another name as not unlocked. The phone must then send `open` again when its own user renames the list, or their own rename would lock it. That is why this isn't fixed here.

**Fixed** on 23 December, on the server alone and more simply: `20270110100000_ai_list_renamed`. When somebody else renames the list, every other person's `open` goes back to `auto`, so it is held as shared, and it leaves their menu. The one who renames it keeps their own `open`, so no phone has to send anything. Test: `ai-lists.test.mjs`, "a shared list somebody else renames is locked again".

### F9. Low: iPhone's Undo can remove the person's own copy

**Where.** `I/ServicesInboxCalendar.swift:246`, `remove`, where the event isn't found by its id.

**What happens.** An event's id can change, so when it isn't found the one other event with the same title, start, end and all-day setting is taken for it and removed without a question. That is also what the person's own entry looks like after "Already in your calendar" and Add Anyway. Found by reading only.

**Example.** "Dentist, 10:00" is in the calendar. The person adds it again from the inbox, sees two, and deletes the new one in Calendar. Undo in ClearList then removes the one they made themselves.

**Smallest general fix.** When the event is found by its looks and not by its id, ask first, as for a changed one (`.changed`). Better still, also keep the ids of the same events that were there before adding, and never take those. Android looks an entry up by its id only, and has nothing to fix.

## Notes, no action needed now

- **A switch turned off without a connection** shows Off at once, but the server keeps the menu and the agreement until the message gets through. An overnight reading before that still carries the menu. A second phone can show Off while the account's agreement is in force.
- **Some lines are still masked together that aren't one value**: a `+44` number with the "12" of "12/01/2027" under it, a password with whatever stands alone on the next line, eight digits and the start of a phone number that happen to pass a card's check. Nothing leaks, but a value put back can have too much in it, and a "card" is never put back.
- **Not in Download My Data, nor in the table "How long data is kept"**: the habits and filing rules a phone learned, and the calendar events it remembers for Undo. Both do go at sign-out, with the account and with Delete Smart Inbox Data.
- **The hashed references and the short account of a booking** have no time limit of their own. They go with Delete Smart Inbox Data or the account, and are in the account export without the hash. The same table should say so.
- Withdrawing the Smart Inbox agreement keeps the learned habits. They are made and used on the phone alone.
- **For the owner:** on an iPhone with Apple's on-device model, that model also describes lists the person made private (`toDescribe`, `I/ServicesListAbout.swift:184`). Nothing leaves the phone. But `AI_LISTS.md` says only lists that aren't private are described, and the rule was "never be seen by AI". Either leave locked lists out there too, or say it in the notice.
- Drafting a private trip with AI (`trip-ai`) isn't stopped by the lock. The person starts it on that trip, with its own agreement.
- While its calendar app is open, Android keeps the ids and start times of the clashing events, and no titles.

## Checked and found sound

**Lists the AI may see**
- Every instant reading and every retry asks again for the locks, who can reach the list, the agreement and the two flags. A phone that sends a private, shared or sensitive list as an ordinary one is overruled. So is one that says a shared list isn't shared.
- An agreement to version 1 gives no menu. Withdrawing deletes the menu and keeps the locks.
- The one-time description by Haiku refuses a private list, a shared one and one the sensitive check holds.
- Names written as instructions stay quoted strings in a document marked as data. They can influence only `choice`, which orders suggestions. A code that isn't on the menu counts for nothing.
- Logs and the ledger hold counts and codes. A job carried over holds list ids, no names.

**Tying notices to bookings**
- Every lookup and every hash is bound to its owner. The same number under two people gives two hashes, and without the server's key a short code can't be tried out. Different kinds of value can't collide.
- A notice changes a booking without a tap in one place (`reconcile.ts:1153`), behind all its conditions: a labelled reference, checked against the page, that belongs to one booking of that person. Everything else asks.
- On about fifty hostile texts, masking, reference reading, tying and checking quotes grew in step with the length.

**Ask's month cap and the ledger**
- The cap is checked under the same lock as the daily and shared ones, and counts calls still running at their highest price. Retries reserve again. Deleting an account doesn't free the money.
- An empty cap means no month limit, while the daily and shared limits still hold. `OPERATIONS.md` sets 1,000 pence before Ask is switched on; that step mustn't be skipped.
- Only the service role can call it. That two calls at once can't both pass was checked by reading: PGlite has one connection.

**The learning, on both phones**
- It is stored by account, and is removed at sign-out, forced sign-out, account deletion and Delete Smart Inbox Data. Work that ends after an account change checks the account before it writes. Android's backup leaves it out.

**Calendar**
- Events are read on the phone, only around the time of the thing to be added. Nothing is logged or sent, and titles stay in memory.
- Undo leaves an event that repeats or has guests, and asks when it was changed. It removes only the entry ClearList kept, apart from F9.

**SQL of the three migrations** (all migrations in PGlite)
- Both new tables have row security on, grants for the service role only and a restrictive policy.
- Each new function has an empty `search_path`, and neither `anon` nor `PUBLIC` can run any. `authenticated` can run only `clearlist_lists_to_read`, which runs with the caller's own rights.
- They only add, and lock only small tables, briefly. A second run stops with an error and changes nothing.

## Not checked

- Nothing on a device or simulator, no Gradle or Xcode build, and nothing on the live services or with a model.
- Real concurrency on the server: the races above were made by hand or read.
- How many notices are tied, or tied to the right booking: another agent has that work.
- The word lists behind the masking and the currency table were looked through, not checked entry by entry.
- V1's own code, except where the new code calls it.

## What was run

One file at a time, on the final code; every test passed. No whole suite was run.

| Tests | Passed |
| --- | --- |
| `gdpr-pii` (the long hostile-text test on its own, 6 minutes) | 57 and 1 |
| `gdpr-holdout`, `gdpr-holdout2` | 55, 57 |
| `gdpr-ai-egress`, `ai-egress`, `ai-inbox-wire` | 46, 10, 1 |
| `gdpr-booking-strict`, `gdpr-known-names`, `gdpr-redact-plan` | 5, 6, 17 |
| `inbox-understand`, `inbox-reconcile`, `inbox-same`, `inbox-batch` | 56, 32, 50, 13 |
| `ai-lists`, `lists-about`, `ai-ledger`, `v2-rollback` | 20, 14, 14, 11 |

`deno check inbox-worker/index.ts` is clean. Each new test was seen to fail with its fix taken out. The throwaway scripts aren't in the repository.

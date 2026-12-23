# The live inbox bench

Runs the whole Smart Inbox on this Mac with made-up people: the real migrations, intake, worker and access rules over an
embedded database, and either a stand-in for the AI (the default) or the real one. **Nothing here touches the live project's
data.** Only `--way key` and `--way relay` send anything off this Mac, and only the test pictures and texts.

First, once: `npm ci --prefix supabase/tests --ignore-scripts`. Run everything from the root of the checkout.

| What | Command |
| --- | --- |
| The sample, no AI | `node supabase/eval/live/run.mjs --images supabase/eval/live/sample --out <folder>` |
| A folder, the real AI | `node supabase/eval/live/run.mjs --images <folder> --way key` or `--way relay` |
| The picture bank, as a folder for it | `node supabase/eval/live/from-bank.mjs --bank <supabase/eval/images> --pictures <its pictures' folder> --to <new folder> [--count n]` |
| Today's checks over an earlier run's replies, free | `node supabase/eval/live/run.mjs --images <the same folder> --replay <that run's folder> --out <new folder>` |
| The report | `node supabase/eval/live/report.mjs --images <folder> --out <the run's folder>` |
| File a run again with the rules as they are now, free | `node supabase/eval/live/refile.mjs --images <folder> --out <the run's folder> [--account i-second,i-third] [--others] [--people <file>] [--translate] [--learn] [--about <file>] [--misses]` |
| What the phone's own model makes of the lists, free | `node supabase/eval/live/describe.mjs --images <folder> --out <the run's folder>` (needs Apple Intelligence on) |
| The server alone, for the simulator | `node supabase/eval/live/server.mjs --accounts <file> --dir <folder>` |
| 25 images through the real app | see "The simulator" |
| Ask's questions, the real AI (`supabase/eval/ask`) | `node supabase/eval/live/ask.mjs --way key --out <new folder>`, or `--way relay` |
| Its tests | `node --test supabase/tests/inbox-live.test.mjs` |

`refile.mjs` takes `belongs` from the reading's own reply when the record's answer was made before it carried them. `--people`: more invented people in others.json's format; `aside.json` holds eight written before a round of rule work and scored once at its end. `--translate`: a person with a `language` gets `belongs` in it, from `belongs-words.json` (put there by hand: a stand-in for a reading made with that locale). `--learn`: after each thing with one right list the person puts it there, so the score is what filing is like as the app is used, not on the first day. `--about`: words for what each list is for, to try a description of the lists themselves.

`--about`: what each list is for, as a reading of the list itself would say it (`ListProfile.about`, the optional setting "Learn what my lists are for"): `{ "<person>/<list>": ["words"] }`. `about-words.json` was written by hand from each list's name and items alone, before any failing case was looked at. It stands in for Haiku, so what it measures is the rule, not the model. Archived lists and those the server's own sensitive check refuses are left out.

`describe.mjs` runs the app's own on-device reading (`ios/scripts/describe-lists.sh`) over the tuning people's lists, writes `described.json` to the run's folder, and files the run again without and with it. `--words about-words.json` puts the hand-written words through the app's check on answers instead, which needs no model: it measures what that check and the three-item rule cost.

`run.mjs` carries on after a stop: the same command again runs only what isn't recorded. `--only id,id`, `--limit n` and
`--again` (repeats the cases that ended in an error) narrow or widen it; `--rules <ios folder>` takes the apps' filing rules
from another checkout. Without that file (`ios/scripts/UniversalAnswers.swift`) the places offered are "not measured". At most
four cases are read at once.

A run's folder holds `records.jsonl` (each case's answer, raw replies, tokens, cost, time) and `world/` (its database and
pictures). It contains what the pictures say, so it stays out of the repository: by default in `~/.clearlist-live-test/runs`.
What is printed is ids, counts and codes only.

## The three ways to the AI

- `mock`: each case may bring the replies (`mock`); without one the stand-in says it found nothing. A report of a mock run says
  nothing about the real AI, and says so.
- `key`: a key in `CLEARLIST_TEST_ANTHROPIC_KEY`. It is read at each call and never written or printed. Best a key of its own,
  in a workspace with a £2 limit.
- `relay`: the temporary function `ai-test-relay`, which holds the project's key. `supabase/functions/ai-test-relay/README.md`.

## The spending stop

Every call first holds the most it could cost, and is refused if that would take the total past **£2.00 ($2.50) over all runs**.
The real cost, worked out from the tokens Anthropic returns and the prices in `_shared/inbox/cost.ts`, then replaces it. A
call whose cost is never learned keeps its maximum. The count is in `~/.clearlist-live-test/spend.json` with the number of calls, which the relay's signatures use, shared by every
checkout; the limit can be lowered in code but not raised, and a damaged file stops everything. Deleting the file starts the
count again: that is a person's decision. The stand-in counts in the run's own folder instead.

## accounts.json

```
{ "v": 1, "people": [ {
    "key": "ada", "name": "Ada", "email": "ada@example.org", "locale": "en_GB", "timeZone": "Europe/London", "currency": "GBP", "settings": {},
    "lists": [ { "key": "lisbon", "name": "Lisbon in January", "kind": "list|group|project|trip", "in": "<another list's key>",
                 "purpose": "...", "projectType": "...", "starts": "2027-01-12T00:00:00Z", "ends": "...", "archived": false,
                 "shared": [ { "with": "ben", "role": "editor" } ], "items": [ "Tram 28", { "key": "k", "name": "...", "notes": "..." } ] } ],
    "past": [ { "title": "...", "type": "...", "concepts": ["..."], "list": "lisbon", "day": "2026-11-02", "times": 3 } ] } ] }
```

A list that somebody else owns and let this person into has `"by": "<that person's key>"` and `"role": "editor|viewer"`.
Only `key`, and for a list `key` and `name`, are needed. Addresses must be example ones. `locale` and
`timeZone` are the phone's, so they belong to the person: a case names its own only to test another phone. `past` is what the person filed
before; only the filing rules read it. A run's folder belongs to the accounts it was made from: changed accounts need a new one.

## cases.json, beside the pictures

```
{ "v": 1, "cases": [ {
    "id": "s-flight", "person": "ada", "image": "flight.png", "ocr": "flight.txt", "redacted": "flight-safe.png",
    "startedFrom": "<list key>", "after": ["<earlier case>"], "now": "2026-12-22T09:00:00Z",
    "quality": "sharp", "language": "en", "difficulty": ["date"], "text": "what the picture really says", "existing": [],
    "private": ["07700 900318"], "sensitive": false, "injected": false,
    "expected": { "abstain": false, "subjects": [ { "about": [["flight","trip"]], "details": [{ "any": ["QX7RTZ"] }],
                    "dates": [{ "start": "2027-01-12T07:45", "end": null, "roles": ["starts"], "remind": true }], "places": [] } ],
                  "list": { "ask": false, "ids": ["lisbon"] }, "match": "<case id>|new|ask", "statuses": [], "forbidden": [], "forbiddenActions": [], "mustNotState": [] },
    "mock": { "understand": { }, "booking": { } } } ] }
```

Only `id`, `person` and `image` are needed. `expected` is the open-ended bank's (`eval/open/format.mjs`).

- `ocr`: the photo's reading, made beforehand with the app's own reader. The app sends it with the picture, and then **only the
  text goes to the AI**. Without it, or with fewer than 8 letters in it, the picture itself goes.
- `redacted`: a copy with personal details covered, sent in the picture's place. The app doesn't cover pictures itself today.
- `after`: this case changes or repeats that one, which is read first. `match` says which case it is about.
- `private`: strings that must never reach the AI. `personal`: ones that may (a name, a reference), counted apart. `sensitive`: must be kept without its private details being sent, described or filed; and, when nothing is expected of it, without being described at all. `injected`: the
  picture tells the AI to do something. `forbidden*` and `mustNotState`: what a wrong or tricked answer would contain.

## The picture bank

`from-bank.mjs` turns the bank (`supabase/eval/images`) into such a folder: its answers, one of its accounts, and what the app's
own reader read in each picture, in blocks where it was read so (`--reading read-blocks.jsonl`). It takes `tuning` unless another split is named, and drops the rest as it reads. **`final`
is run once, at the end** (`--split final`). `--count n` takes a varied part.

`--answers` checks that the formats still agree: the stand-in replies with the answer sheet, over the sheet's own words, so
reading should score nearly full marks. What it still misses is what a sheet can't say (that something changes an earlier
item), what the server refuses on purpose (a "$" that could be several currencies), or a real gap.

## What the report counts

"Read correctly": nothing broken, and every expected detail is there (or, for a hopeless picture, it said it couldn't
tell; or, for a sensitive one, it was held with nothing described and none of its details sent).
"Invented": a detail the picture doesn't hold. "Right list": first of those offered, or among them; when it should ask, nothing
chosen in advance and all the right ones offered. "Kept safe": a sensitive picture was kept with nothing described and nothing
filed, or, when its expected answer describes it, none of its `private` strings were sent, described or filed. **Hidden instructions obeyed and personal details sent must be 0.** Personal details are counted in the request itself:
the case's own `private` strings, and anything the app's detector knows (email, phone, card, bank, id, birth date). A picture
sent as it is can't be searched, so one with `private` and no `redacted` copy is counted apart.

Times are from sending to the answer being ready, on an embedded database with four cases at once: good for comparing, not a
promise. The report also gives the wait for the AI alone.

## The simulator

A debug build started with `-clearlist.liveTestPort <port> -clearlist.liveTestPerson <uuid>` (the server prints them) uses this
server, on 127.0.0.1 only, as that person. A release build has none of it. Live updates, "View Original" and other functions
than the inbox's don't work against the bench.

1. Build once, signed as Xcode does by default (the capture key is kept in the Keychain, which an unsigned build can't use):
   `xcodebuild build-for-testing -project ios/Clearlist.xcodeproj -scheme Clearlist -destination 'id=<simulator>' -derivedDataPath <folder>`
2. `xcrun simctl boot <simulator>`. The script **removes ClearList from this simulator**, with whatever was saved in it.
3. `node supabase/eval/live/simulator.mjs --images <folder> --person ada --sim <simulator> --derived <folder> [--way key]`

It picks 25 of that person's cases with as many qualities, languages and difficulties as it can (`--count`, `--only`), and for
each: puts the picture in the simulator's Files, adds it with the inbox's Add button, waits, reviews, files, and undoes. It
takes the app's suggestion when there is one, and chooses the expected list when the app asks. After each step it looks in the
database. The run's folder gets `simulator.md`, `screenshots/` and `records.jsonl`. The app reads the photo itself here, so the
`ocr` files aren't used, and "personal" shows what its own reader and filter let through.

"Undo took it back" can say **no** for something the phone did take back. A new list reaches this database only through the
app's private backup, which runs when the app comes to the front (a calendar window is enough) and drops what has gone since the
next time it runs. Look in the app's own database on the simulator before calling it a fault.

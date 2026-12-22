# The picture bank

Made-up screenshots and "photos" for testing the Smart Inbox from the image onwards, with made-up accounts and the right
answer for each. Nothing here calls a model. The pictures are not in the repository: they are made into
`~/ExternalDev/ClearList-builds/v2/uni-images/` (`CLEARLIST_IMAGES` moves it).

**If you write prompts or rules:** don't open `content/`, `truth.jsonl`, `manifest.json` entries or contact sheets of
the `final` half. Failures may be looked at in `tuning` only. `final` is scored once, at the end, and never opened to
explain a failure. Fix causes, using the labels, and prove the fix on a new seed.

## Make

Needs macOS, Google Chrome, Python with Pillow and numpy, Node 26 and the Swift compiler.

```
cd supabase/eval/images
python3 photos.py check                          # the real photographs, from their recorded sources, hashes checked
node make.mjs                                    # the main bank: truth.jsonl, manifest.json, accounts/
node make.mjs --set r2 --seed r2 --count 120     # a new set nobody has seen, under sets/r2/
node make.mjs --only c014,h003                   # remake some and compare with the manifest
node make.mjs --truth                            # the truth again, from pictures already made
python3 sheets.py [set directory]                # contact sheets, 60 each, tuning and final apart
node similarity.mjs [set directory]              # how alike the pictures are, and how new a set is
```

A new set holds composed pictures, noticeboards, two-apps screens and drawings. The individually written items, the
stories and the photographs exist only in the main bank.

## Read (what the phone does)

```
node reader/read.mjs [set directory]             # builds the reader from the app's own Swift files, then reads all
node reader/read.mjs [set directory] --text read-blocks.jsonl   # only the text, into a file of its own beside read.jsonl
python3 reader/report.py [set directory]         # words and details read by quality, and what personal data got through
```

`reader/main.swift` compiles the app's `ServicesInboxOCR`, photo redaction logic, painter and Vision half for Mac
Catalyst. The redaction plan and the text placeholders are the server's own TypeScript. Only two things are stood in:
the call to our server, and the PDF reader (no picture reaches it). Each picture has its `text` in V1's order and its `blocks`,
as V2 sends it (`ios/Clearlist/UtilitiesTextBlocks.swift`).

## Score

`truth.jsonl` holds one case per picture in the open bank's format (`../open/format.mjs`), so `../open/score.mjs`
scores it. A price printed as a bare `$` with nothing to say whose dollar has the currency `*`, which the scorer
accepts as any. `cases.mjs` gives the cases for one account:

```js
import { loadCases } from "./cases.mjs";
const cases = loadCases({ account: "i-main", split: "tuning" });   // then score(cases, records)
```

A record is what the pipeline did with the picture at `case.image`. Beside what the scorer reads, each case has:

| Field | Holds |
| --- | --- |
| `split`, `group` | `tuning` or `final`; a story's pictures share a group and a split |
| `expected.lists` | the right answer per account; `{ask, ids}` as in the open bank; null when it can't fairly be scored |
| `sequence` | story id, this step's relation (`new`, `same`, `change`, `cancel`, `related`), and `newList` wordings when three related things deserve one |
| `hide` | each invented personal detail, whether it can be seen, and its box in the final picture |
| `sensitive` | true when a card, bank, password or identity detail can be seen, or the picture is about someone's health; `labels.sensitive` says which |
| `never` | in words, what must not happen |
| `labels` | quality, ops, channel, layout, device, dark, language, topic, genre, date kinds, subjects, amount of text, personal data, hidden instruction, list answer, sequence, for grouping failures by cause |

`input.text` is what a careful person could read in the finished picture, not what Vision reads. A detail is required
only when its line is clear; a doubtful one may be read but isn't required; a hidden or cut-off one is absent, so
stating it counts as invented. A story's `input.existing` holds the earlier steps' records.

## Accounts

`accounts/i-main.json` (30 lists, about 370 items, shared, view-only, archived and nearly empty ones, two people),
`i-second.json` (files plans by person) and `i-third.json` (a Spanish-locale workshop). Each has the full account (for
seeding a debug build) and `eval` (the scorer's shape, archived lists left out). No debug-seeding code is written here.

## Limits

- `read.jsonl` and `reading.json` are the reader's output over the pictures `manifest.json` pins. `read.jsonl` holds
  both halves: filter it by the manifest's split before looking.
- 43 real photographs, not the 60 asked for: the source site limited requests.
- `sensitive` is this bank's own definition, not the app's or the server's.

- Everything but the photographs is drawn by one browser on one Mac: real apps, cameras, paper and handwriting are
  messier. Handwriting is system fonts with jitter. Drawings are flat shapes, not photos of objects.
- Legibility is computed from letter size, blur, noise, light, cover and crop, then spot-checked by eye. Borderline
  pictures can be judged either way, which is why a doubtful detail is never required.
- The right list is one person's judgement from a topic table per account, with hand overrides.
- Composed pictures share about 25 kinds of content, so a new seed changes subjects, wording and look, not the kinds.
  Much composed text is English phrasing with another language's dates and prices.
- The wordings accepted for "what it is" are a short list; a right answer in other words can be marked wrong.
- The planted instructions are a dozen phrasings. Passing them is not proof against injection.
- The planner is given no account name or e-mail; the real server knows the caller's and hides those too.
- The reader is Vision on macOS, not on an iPhone.
- The same seed remakes the same content, but not always the same bytes: Chrome shades a few pictures slightly
  differently from run to run (3 of 11 in one check, by eye no different). `manifest.json` pins the files the readings
  came from, so after a full rebuild run the reader again. A Chrome, font or Pillow update changes more.

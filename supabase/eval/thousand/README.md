# A thousand made-up scenarios

One scenario is one made-up person, what they have filed so far, one picture they keep, and the right answer. They test the whole Smart Inbox: the server's own code, the app's own filing rules and the app's own learning. What came of them is in `docs/clearlist-v2/THOUSAND_SCENARIOS.md`.

| File | What it does |
| --- | --- |
| `topics.mjs`, `tongues.mjs` | What the scenarios are about: 48 topics in English, eight in each of eleven other languages. `check.mjs` looks for the ones called rare in every other test set and in the apps. |
| `forms.mjs` | How a thing turns up (a poster, a bill, a chat…), and the truth of what it says |
| `make.mjs` | The people, their lists, their habits and the right answers. The same seed gives the same thousand. |
| `build.mjs` | Pictures, the app's own reader's text, and folders `live/run.mjs` takes |
| `standin.mjs`, `rates.mjs` | The stand-in for Haiku in the free arm, and how its mistakes were measured |
| `marking.mjs` | Answers found unfair after the freeze, put right for every scenario they touch when it is marked |
| `Filing.swift`, `score.mjs` | Earlier filings through the apps' learning code and storage, then where the capture would go; the tables |
| `AppFiling.swift`, `real.mjs` | The same, but as the app would really file it: a booking, a link or shopping by the app's booking code, a receipt nowhere |
| `curve.mjs`, `Curve.swift` | The learning curve: the right list first after 0, 1, 2, 3 and 5 filings, from readings already paid for |
| `combined.mjs` | The reading's own choice of a list put through the phone's rules with what the person taught it (MENU.md) |
| `topics2.mjs`, `second.mjs`, `../images/pages.mjs` | The second set: its own topics, people, wording and page layouts |
| `topics3.mjs`, `third.mjs`, `../images/pages3.mjs` | The third set, for the final proof: the same again, new against both |
| `topics4.mjs`, `fourth.mjs`, `../images/pages4.mjs`, `apart.mjs` | The fourth set, only about notices and the bookings they belong to, and its own table |
| `topics5.mjs`, `fifth.mjs`, `../images/pages5.mjs` | The fifth set: notices and bookings again, put together by `fourth.mjs` |
| `topics6.mjs`, `sixth.mjs`, `../images/pages6.mjs` | The sixth set: the fifth's rows with everything else new, and notices that call a thing something else than its first page did |

The right answer is decided where the scene is composed, never from what the app or an AI said. The seed (`thousand-1`) and the answers were frozen before any of them was run; two other seeds were used to get the generator right. `scenarios.jsonl` has the SHA-256 `c8ba76605c77f27791087f451f33b7509fd5f795930e90228e51cc013bcbcceb`.

```sh
T=~/Library/Caches/ClearList-v2-builds/thousand           # nothing made here goes into git
node supabase/eval/thousand/make.mjs --to $T
node supabase/eval/thousand/build.mjs --from $T --batch 0   # 60 scenarios; batches 1 and 2 hold the rest, half each
node supabase/eval/thousand/build.mjs --from $T --again 100 # a fair hundred of them, to be read again
node supabase/eval/live/run.mjs --images $T/b0-in --out $T/mock-b0                 # free
node supabase/eval/live/run.mjs --images $T/b0-in --out $T/real-b0 --way relay     # real Haiku: costs money
node supabase/eval/thousand/score.mjs --from $T --runs $T/real-b0 --against $T/mock-b0
```

`--misses first` (or `asked`, `nowhere`, `dates`, `change`, `held`, `obeyed`, `filed`, `wrong`, `invented`) shows each one that went wrong instead of the tables. `--marking first` marks with the answers as first written, and `--same <run>,<run>` says how often readings of the same pictures agree. The live bench's own `report.mjs` knows nothing of what a person filed before, so its list figures don't count here.

**Frozen marking.** `marking.mjs` and `score.mjs` are frozen at commit `5c1da1764`, before real Haiku had read any of batches 1 and 2. The marking rules were found by looking at batch 0's answers, so headline figures come from batches 1 and 2 only, and batch 0 is shown apart with its first and final marking. A rule found unfair later doesn't change a headline: the report says beside it what the figure would be.

**Where it would really go.** `score.mjs` asks the plain item's rules about everything. `real.mjs --from $T --runs $T/real-b1,$T/real-b2` shows that figure beside plain items alone and what the app would do. The app's `InboxChoiceModel.make` can't be built outside the app (its lists are SwiftData models, which bring the whole app with them), so its few steps are repeated in `AppFiling.swift`; the booking shapes, the suggestions and the learning under them are the app's own files. It takes earlier things of the same kind to have come as bookings too when this one does, and also shows the figure if none had. Written before any real answer of batches 1 and 2 was opened.

## The second set, for proving fixes

Fixes were made from what the thousand got wrong, so they are proved on 300 scenarios made afterwards from the seed `thousand-2`. Its topics and page layouts are its own, and so are nearly all its names and wording (one list name in 499 is in both sets). Kinds of person, habit and page are the same. It was written from the kinds of difficulty, not from the scenarios that failed.

- **`n0001` to `n0150`, the fair half**: the thousand's own mix. Only this half can be compared with the headline.
- **`n0151` to `n0300`, the leaning half**: 35 bookings cancelled or moved, 25 titles among a site's own words, 25 currency signs, 25 habits that changed or cover one kind only, 20 near-identical lists, and 20 values broken over two lines (6 of them private pages). Each scenario's `aim` says which.

`scenarios.jsonl` has the SHA-256 `1f8560ffb72d311d04b517d50d760aa26684a270e6989f3642e0a950e70b6563`.

```sh
N=$T/new
node supabase/eval/thousand/second.mjs --to $N
node supabase/eval/thousand/build.mjs --from $N --as new
node supabase/eval/live/run.mjs --images $N/new-in --out $N/mock-new                  # free
node supabase/eval/live/run.mjs --images $N/new-in --out $N/real-new --way relay      # real Haiku: costs money
node supabase/eval/thousand/score.mjs --from $N/fair --runs $N/real-new --against $N/mock-new
node supabase/eval/thousand/score.mjs --from $N/leaning --runs $N/real-new --against $N/mock-new
```

A fix is proved by reading the same pictures with the code before it and the code after it.

Its pictures were read twice: `new-in` has the text the app's reader gave before unknown currency signs were checked, `new-in-reader2` the text of the reader after it (commit `91a1be649`). Everything else in the two folders is the same, but for the stand-in's own answers to four of them.

```sh
node supabase/eval/images/reader/read.mjs $N/sets/new --text read2.jsonl
node supabase/eval/thousand/build.mjs --from $N --as new --only-cases --reading $N/sets/new/read2.jsonl --into new-in-reader2
```

## The third set, for the final proof

Once the second set's mistakes had been looked at it was used up, so the last proof is on 300 more, from the seed `thousand-3`. Topics, people, places, brands, titles and page layouts are in neither earlier set; what is shared is how dates and weights are printed, one type ("place to visit") and the filler items on the many small lists some people have. It was written from the general causes below, never from a scenario that failed. Nothing may be tuned on it.

- **`p0001` to `p0150`, the fair half**: the thousand's own mix, so its figures can be compared with the headline.
- **`p0151` to `p0300`, the leaning half**: 35 bookings moved or cancelled in everyday words, 20 prices with the currency as a word, an abbreviation or a sign from abroad, 15 titles that are or aren't on the page, 13 dates broken over two lines, 13 habits that changed, 12 references with slashes or away from their label, 12 long pages with many things, 10 identity documents with numbered fields, 10 pairs of near-identical lists, and 10 lists whose name doesn't say what they are for. Each scenario's `aim` says which.

`scenarios.jsonl` has the SHA-256 `480577fce6cd47c113fedb1fed40257016876e41b681b43a4dfcfe0717a01245`.

```sh
P=$T/third
node supabase/eval/thousand/third.mjs --to $P
node supabase/eval/thousand/build.mjs --from $P --as third --look pages3
node supabase/eval/live/run.mjs --images $P/third-in --out $P/mock-third                  # free
node supabase/eval/live/run.mjs --images $P/third-in --out $P/real-third --way relay --only "$(cat $P/fair/ids)"      # real Haiku: costs money
node supabase/eval/live/run.mjs --images $P/third-in --out $P/real-third --way relay --only "$(cat $P/leaning/ids)"
node supabase/eval/thousand/score.mjs --from $P/fair --runs $P/real-third --against $P/mock-third
node supabase/eval/thousand/score.mjs --from $P/leaning --runs $P/real-third --against $P/mock-third
```

## The fourth set, about notices and their bookings

The third set's failures were used to mend how the server ties a notice to an earlier booking, so that is proved on 100 more, from the seed `thousand-4`. They test the tying, the dates and what the notice does, not the choice of a list. Topics, people, places, senders, titles, sentences, the words that introduce a code, the codes' formats and the page layouts are in none of the three earlier sets; what is shared is how dates and prices are printed and three system fonts. It was written from how such businesses write to people. The server's code for it, its tests and every run's results were left closed meanwhile, though its author had seen a few lines of that code before. Nothing may be tuned on it.

- **`q0001` to `q0070`, `linked`**: a booking (`q0001a`), then a notice about it. 30 are called off, 30 moved and 10 say the same again; 12 are in other languages. Two thirds of the first two say so without the usual words. The code is after a usual label, after an unusual phrase, alone on the next line or inside a sentence, in twelve formats; 8 notices have none and name the booking by title and day.
- **`q0071` to `q0100`, `apart`**: what must not be tied. 8 notices for one of two bookings (`a` and `b`) that print the same customer number, venue code or voucher: right is the one named by title and day; the other one, or neither, is wrong. 7 are about another booking with another code, 6 have a code that matches nothing (half of those are one character out), 5 are terms or newsletters that mention cancelling, and 4 are somebody else's, forwarded. These 22 belong to nothing.

Each scenario's `aim` says which of all this it is. Four whose spoiled picture hid the very code, or the title and day, were drawn clear before anything had read them for an answer (`HIDDEN` in `fourth.mjs`), and a new day always has its year or its weekday, since the frozen marking counts a year the server rightly fills in as invented (found when the stand-in was first run; three scenarios changed, before any real reading). `scenarios.jsonl` has the SHA-256 `363466b7023a52d2a68ced4b09902792e6d1593ee37ea784d83b31262a82f14f`.

```sh
Q=$T/fourth
node supabase/eval/thousand/fourth.mjs --to $Q
node supabase/eval/thousand/build.mjs --from $Q --as fourth --look pages4
node supabase/eval/live/run.mjs --images $Q/fourth-in --out $Q/mock-fourth                  # free
node supabase/eval/live/run.mjs --images $Q/fourth-in --out $Q/real-fourth --way relay --only "$(cat $Q/linked/ids)"      # real Haiku: costs money
node supabase/eval/live/run.mjs --images $Q/fourth-in --out $Q/real-fourth --way relay --only "$(cat $Q/apart/ids)"
node supabase/eval/thousand/score.mjs --from $Q/linked --runs $Q/real-fourth --against $Q/mock-fourth
node supabase/eval/thousand/apart.mjs --from $Q --runs $Q/real-fourth
```

In `score.mjs`, "Repeats, changes and cancellations recognised" on `linked` is the headline. It has no row for a notice tied to a booking it isn't about, so `apart.mjs` prints that, and both halves by what each scenario's `aim` says. The stand-in's replies lack the field in which Haiku says what a notice changes, so its figures only show that the folder runs.

## The fifth set, about notices once more

The rule that ties a notice was being rewritten when this was made, so the new one is proved on 120 others, from the seed `thousand-5`. `fourth.mjs` puts them together; `fifth.mjs` and `topics5.mjs` say what about. Topics, senders, titles, sentences, the words that introduce a code, the look of the codes and the page layouts are in none of the four earlier sets. What is shared: how dates and prices are printed, and that some codes are eight or nine plain digits. The server's code that ties a notice, its tests, the contract's section on it and every run's results were left closed while it was written. Nothing may be tuned on it.

- **`r0001` to `r0080`, `linked`**: a booking (`r0001a`), then a notice about it. 34 are called off, 34 moved and 12 say the same again; 20 are in seven other languages. The codes are what such senders print: five digits, eight to ten digits, small letters, spaced groups, three or four characters, ones like a telephone number or a date, with dots, underscores or a number sign, as long as on a parcel. Some are broken over a line. 13 notices have none: 7 of those say the day it was, 6 only the title and who writes.
- **`r0081` to `r0120`, `apart`**: what must not be tied. 8 notices for one of two bookings that print the same customer number, membership card, branch or discount code: right is the one named by title and day. The other 32 belong to nothing: 7 about another booking with another code, 7 about the same title on another day, 5 with a code that matches nothing (3 of them one character out), 5 forwarded for somebody else, 4 pages that only mention cancelling, and 4 with two bookings of one kind and no code, title or day to say which, where the right answer is none.

Four whose spoiled picture hid the code, the day or the whole notice are drawn clear, settled from the drawings alone, before the stand-in or an AI had read any (`HIDDEN` in `fifth.mjs`). `scenarios.jsonl` has the SHA-256 `c1e29089dc624e84ce78d1285984da2aa84877f77967fb45d9ba1bdc473357bd`.

```sh
R=~/ExternalDev/ClearList-builds/v2/fifth
node supabase/eval/thousand/fifth.mjs --to $R
node supabase/eval/thousand/build.mjs --from $R --as fifth --look pages5
node supabase/eval/live/run.mjs --images $R/fifth-in --out $R/mock-fifth                  # free
node supabase/eval/live/run.mjs --images $R/fifth-in --out $R/real-fifth --way relay --only "$(cat $R/linked/ids)"      # real Haiku: costs money
node supabase/eval/live/run.mjs --images $R/fifth-in --out $R/real-fifth --way relay --only "$(cat $R/apart/ids)"
node supabase/eval/thousand/score.mjs --from $R/linked --runs $R/real-fifth --against $R/mock-fifth
node supabase/eval/thousand/apart.mjs --from $R --runs $R/real-fifth
```

## The sixth set, to be read beside the fifth

Another 120, from the seed `thousand-6`, so that a rule which has been worked on since the fifth is proved on pages nobody has seen. `sixth.mjs` takes the fifth set's rows as they came out (what each does and how it says so, where its code is and what that looks like, what is broken over a line, what else is printed, the language and the picture's quality), shuffles them, and puts new senders, topics, titles, sentences, code labels, codes and pages (`topics6.mjs`, `../images/pages6.mjs`) in all of them. So the two percentages are of the same mixture. The one thing the fifth had none of is told apart in the tables:

- **In other words than its page.** Many senders don't look up what they called a thing when they write again: "Skis and poles, 160 cm" is "Your winter kit" later. Settled before a line was written, and dealt at random: 20 of the 68 notices that call off or move, never one with neither a code nor the day it was; 2 of the 7 that say the same again; and of those to keep apart 2 of the 8 with one code on two bookings, 2 of the 7 about the same thing on another day and 1 of the 5 forwarded.
- **`u0001` to `u0080`, `linked`**, and **`u0081` to `u0120`, `apart`**, are otherwise as `r0001` to `r0120`. What they are about are stays, classes, repairs, hires, things bought, visits and outings (`aim.sort`).

What is shared with the earlier sets: how dates and prices are printed. No spoiled picture hides the code, or the title and day, that says which booking it is, so none had to be drawn clear. The server's code that ties a notice, its tests and every run's results were left closed while it was written. Nothing may be tuned on it. `scenarios.jsonl` has the SHA-256 `4f9aed88195a5369ffdf073434b31cfa410d34fbe9214f26836ecc6fe7faa50f`.

```sh
R=~/ExternalDev/ClearList-builds/v2/sixth
node supabase/eval/thousand/sixth.mjs --to $R
node supabase/eval/thousand/build.mjs --from $R --as sixth --look pages6
node supabase/eval/live/run.mjs --images $R/sixth-in --out $R/mock-sixth                  # free
node supabase/eval/live/run.mjs --images $R/sixth-in --out $R/real-sixth --way relay --only "$(cat $R/linked/ids)"      # real Haiku: costs money
node supabase/eval/live/run.mjs --images $R/sixth-in --out $R/real-sixth --way relay --only "$(cat $R/apart/ids)"
node supabase/eval/thousand/score.mjs --from $R/linked --runs $R/real-sixth --against $R/mock-sixth
node supabase/eval/thousand/apart.mjs --from $R --runs $R/real-sixth
```

Making the pictures needs macOS, Chrome and Python with Pillow and NumPy, as the picture bank does. Allow half an hour for all of them.

## The learning curve

```sh
node supabase/eval/thousand/curve.mjs --from $T --runs $T/real-b0,$T/real-b1 --topics tune --calibration
```

Every stored reading of one known thing is asked about as the next thing somebody keeps, after other readings were filed in an order made for the question: always in one place, in a new place after an old one, moved, once somewhere odd, one kind apart from the rest, in one of two near-identical lists. Free, and no picture is opened. The topics fall in two halves: change a rule on `--topics tune`, believe it on `--topics check`. `--misses <words of a row>` shows what went wrong. Where a kind has too few readings, the stand-in's fill in.

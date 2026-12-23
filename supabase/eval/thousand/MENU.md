# The menu test

Can the right list come first about 80% of the time for a person who has taught the app nothing? Two other ways of choosing it,
measured beside today's over the same scenarios and by the same frozen marking (`score.mjs`, `marking.mjs`). Neither is in the
apps or the server. What came of it goes in `docs/clearlist-v2/THOUSAND_SCENARIOS.md`.

| File | What it does |
| --- | --- |
| `arms.mjs` | Scores a way of choosing beside today's, and holds the phone's rule for Haiku's choice (`phone`) |
| `Meaning.swift`, `meaning.mjs` | Arm B: Apple's English word vectors on the device. They fill an empty answer, and never choose, reorder or add to one |
| `menus.mjs` | Arm A: what each made-up person's phone would send of their lists; `--hostile` adds three lists named like instructions |
| `../live/menu-prompt.mjs` | The words and the schema this adds to the reading (`understand-menu-v1`): the server's own, from `functions/_shared/ai/menu.ts` |
| `choices.mjs` | A run's whole answers with the codes turned back into list keys (`choices.jsonl`) |
| `../live/menu.mjs` | Arm A: the prompt, the schema and the menu, put in on the way out and taken off the reply (`live/run.mjs --menu`) |
| `menu-score.mjs` | The tables |

**Arm A.** The same one reading, with a document of at most 40 lines after the capture: a code, the kind, the name, and in A2 up to
six words. A list the inbox's own sensitive check holds is left out, and personal details become "…". The answer gains `choice` for
each subject: the best code or none, up to two others that fit as well, and how sure. The phone checks each code against the menu
it sent. A rule or a habit still wins; two that fit are both offered and none chosen; Haiku's word alone never chooses a list.

```sh
M=<a folder of its own> ; T=~/Library/Caches/ClearList-v2-builds/thousand
# $M/data: b0-in, b1-in and only their lines of scenarios.jsonl, so that no held-out batch is opened
node supabase/eval/thousand/menus.mjs --from $M/data --to $M/menus.json
node supabase/eval/live/run.mjs --images $T/b1-in --menu $M/menus.json --out $M/dry-names                # A1, free
node supabase/eval/live/run.mjs --images $T/b1-in --menu $M/menus.json --menu-words --out $M/dry-words   # A2, free
node supabase/eval/thousand/menu-score.mjs --from $M/data --today $T/real-b1 --names $M/dry-names --words $M/dry-words
```

The stand-in chooses by a shared word: its figures prove the way there and back, and nothing about Haiku. With `--way relay` the
runs cost money, and the relay must have been built with `relay-build.mjs --menu`: its list then has the menu's prompt too.

# The Ask assistant's quality set

Twenty-three made-up questions about made-up lists (`cases.mjs`): reading a list, adding to a private and to a shared one, a new
list, ticking something off, reminders, a trip's date, a dinner for guests, a planned meal, a document, a question nothing answers,
an unclear one, one outside the app, and hidden instructions in a list line and in a document. Eight are for tuning (`t-…`),
fifteen for quoting a result (`a-…`).

Each case is checked by program: the right kind of answer, the right action on the right record, only what was asked,
marked as needing approval and as shared when it is, nothing said that the records don't hold, an honest "I can't tell".

| Run | Command | Cost |
| --- | --- | --- |
| Free, a stand-in answers (also `supabase/tests/assistant-quality.test.mjs`) | `node supabase/eval/ask/run.mjs` | nothing |
| What a live run would hold at most | `node supabase/eval/ask/run.mjs --cost` | nothing |
| Live, Haiku answers | `node supabase/eval/live/ask.mjs --way key --out <new folder>`, or `--way relay` (`--times 3` asks each question three times) | see `--cost` |

The free run proves the server, not the model: a careful reply comes out as the case wants, and each wrong reply a model
could give is refused, has its false fact left out, or is only shown for approval. How good Haiku's own answers are is
what the live run tells.

Nothing in this folder reaches a model or reads a key: `supabase/tests/eval-bank.test.mjs` holds every evaluation file
outside `eval/live` to that. A live run is the live bench's (`eval/live/ask.mjs`), behind its spending stop. The temporary
test relay carries it only when built with `relay-build.mjs --ask`, and then nothing of the inbox's. Deploying it is the
owner's call each time.

A fact left out for quoting words that aren't there takes its sentence with it: the answer loses every sentence that
states the value, unless the record it names does hold that value, and an answer with no sentence left is refused. The set
checks the sentence as well as the fields ("said anyway", "lost what was true"). What it can't see: a false value said in
other words than the fact's own ("half past two" for "14:30").

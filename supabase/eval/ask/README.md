# The Ask assistant's quality set

Seventeen made-up questions about made-up lists (`cases.mjs`): reading a list, adding to a private and to a shared one,
ticking something off, a reminder, a document, a question nothing answers, an unclear one, one outside the app, and hidden
instructions in a list line and in a document. Six are for tuning (`t-…`), eleven for quoting a result (`a-…`).

Each case is checked by program: the right kind of answer, the right action on the right record, only what was asked,
marked as needing approval and as shared when it is, nothing said that the records don't hold, an honest "I can't tell".

| Run | Command | Cost |
| --- | --- | --- |
| Free, a stand-in answers (also `supabase/tests/assistant-quality.test.mjs`) | `node supabase/eval/ask/run.mjs` | nothing |
| What a live run would hold at most | `node supabase/eval/ask/run.mjs --cost` | nothing |
| Live, Haiku answers | not wired: `liveRun(cases, client)` in `run.mjs` is ready for it | see `--cost` |

The free run proves the server, not the model: a careful reply comes out as the case wants, and each wrong reply a model
could give is refused, has its false fact left out, or is only shown for approval. How good Haiku's own answers are is
what the live run tells.

Nothing in this folder reaches a model or reads a key: `supabase/tests/eval-bank.test.mjs` holds every evaluation file
outside `eval/live` to that. A live run therefore belongs in the live bench, behind its spending stop, calling `liveRun`
with the bench's client. The temporary test relay accepts only the inbox's prompts: to carry this, the assistant's prompt,
schema and output allowance go into `allowedPrompts()` in `supabase/eval/live/relay-key.mjs` and the relay is built and
deployed again. That changes what the relay accepts, so it is the owner's call.

A fact left out for quoting words that aren't there takes its sentence with it: the answer loses every sentence that
states the value, unless the record it names does hold that value, and an answer with no sentence left is refused. The set
checks the sentence as well as the fields ("said anyway", "lost what was true"). What it can't see: a false value said in
other words than the fact's own ("half past two" for "14:30").

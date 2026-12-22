# ai-test-relay: the temporary way to the real AI

The project's Anthropic key exists only as a secret of the live Supabase project and can't be read back. This small function
runs beside that secret and forwards the test bench's requests (`supabase/eval/live`). **It is not part of any release. It is
deployed for a test and deleted straight after.** It touches the live project, so deploying it needs the owner's word.

If the owner can make a new key in Anthropic's console, in a workspace of its own with a £2 spend limit, use
`--way key` instead and skip all of this: Anthropic then holds the limit and nothing is deployed.

## Deploy

Run from the root of the checkout whose prompts are to be tested (the list below is made from them). `$REF` is the project's ref.

1. `node supabase/eval/live/relay-build.mjs --hours 24`
   Writes the allowed prompts and the end date into `allowed.ts`, and three private files into `~/.clearlist-live-test`. Don't commit `allowed.ts`.
2. Run `~/.clearlist-live-test/relay-counter.sql` in the project's SQL editor. It makes one schema (`ai_test_relay`) and two
   functions (`ai_test_relay_take`, `ai_test_relay_settle`), and touches nothing else.
3. `supabase secrets set --project-ref $REF --env-file ~/.clearlist-live-test/relay-secrets.env`
4. `supabase functions deploy ai-test-relay --project-ref $REF`
   Always with the name: without it the CLI deploys every function.

## Check before using it

`URL=https://$REF.supabase.co/functions/v1/ai-test-relay`, `ANON` is the project's public anon key.

| Command | Must answer |
| --- | --- |
| `curl -s -o /dev/null -w '%{http_code}\n' -X POST $URL` | 401 (the gateway) |
| `curl -s -w '%{http_code}\n' -X POST $URL -H "Authorization: Bearer $ANON" -d '{}'` | `{"error":"not_found"}` 404 |
| SQL: `SELECT calls, micro_usd, until FROM ai_test_relay.counter` | 0, 0 and the right date |

Then one case, and look at the counter again: one or a few calls, and a cost below £0.01.

```
export CLEARLIST_RELAY_URL=$URL CLEARLIST_RELAY_ANON_KEY=$ANON
set -a; . ~/.clearlist-live-test/relay-runner.env; set +a
node supabase/eval/live/run.mjs --images <folder> --way relay --limit 1
```

## Delete, the same day

1. `supabase functions delete ai-test-relay --project-ref $REF`
2. `supabase secrets unset --project-ref $REF AI_TEST_RELAY_TOKEN AI_TEST_RELAY_COUNTER`
3. Run `counter-drop.sql` in the SQL editor.
4. `node supabase/eval/live/relay-build.mjs --off`
5. Check: `supabase functions list --project-ref $REF` doesn't name it, `$URL` answers 404 from the gateway, and
   `git status` shows no change to `allowed.ts`.

To stop it at once, step 2 alone is enough: without its token it refuses everything.

## What it allows

One POST with the token, before the end date (at most 72 hours after the build): one standard Messages call to the one
address in the code, for Haiku 5.5 alone, with a system prompt and schema on the list, no more output than that prompt's
limit (4,000 tokens for the general reading, 1,500 or less for every other; 4,000 is also fixed in the code), no tools, and
exactly one picture (JPEG or PNG, 5 MB) or one text (60 KB), which must also pass the inbox's own check for personal
details. Every refusal is the same empty 404. It logs nothing, and neither reads nor could read ClearList's data: it has no
service key, only the public one.

## What holds the limit

`ai_test_relay.counter` is one row. Taking room for a call is one `UPDATE` of it that adds the call and the most it could
cost, and only succeeds while both totals stay within their limits. Postgres locks the row, so any number of requests at the
same moment are counted one after the other and **the limits can't be raced past**. The real cost replaces the maximum
afterwards; if that never arrives, the maximum stays. If the counter doesn't answer, nothing is sent.

What isn't guaranteed: the cost is worked out from the tokens Anthropic reports and the prices in `cost.ts`, so a price
change since then would shift it; and £2.00 is $2.50 at the ledger's 1.25, whatever the day's rate. The bench's own stop
(`spend.mjs`) counts separately, on the Mac, over every run and every way.

## The worst case if the token leaked

Someone with the token and the public anon key could, until the end date or the deletion, send their own pictures and text
through ClearList's inbox prompts and read the answers. They would spend at most what is left of **3,000 calls and £2.00 in
all**, and could use that up so the test stops. They could not reach another model, prompt, address or feature of the API, see
the key, read or change anything of ClearList's or its people's, or see what the test sent. What they send would be sent under
ClearList's Anthropic account, so a picture against Anthropic's rules would count against it: that is the reason to keep it
short-lived. The counter's secret alone lets nobody call the AI; it could only be used to spoil the count, and it never leaves
the project and the private file.

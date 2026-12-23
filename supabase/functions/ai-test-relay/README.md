# ai-test-relay: the temporary way to the real AI

The project's Anthropic key exists only as a secret of the live Supabase project and can't be read back. This small function
runs beside that secret and forwards the test bench's requests (`supabase/eval/live`). **It is not part of any release. It is
deployed for a test and deleted straight after.** It changes nothing else in the project: no database change, no new secret.

Who may use it is settled by a key pair made on the Mac that runs the bench. The function holds the public half, which can
only check a signature. The private half stays in `~/.clearlist-live-test/relay-key.json`, readable by that user alone.

## Deploy

From the root of the checkout whose prompts are to be tested, because the list is made from them. `REF` is the project's ref.

1. `node supabase/eval/live/relay-build.mjs`
   Makes a new key pair and fills in `allowed.ts`: the public key, the end date (24 hours; `--hours` up to 72), 3,000 calls and
   the prompts. With `--ask` the list is Ask's one prompt and none of the inbox's. **Don't commit `allowed.ts`.** Look at it: only the first line of the list is a key, and it is the public one.
2. `supabase functions deploy ai-test-relay --project-ref $REF --use-api`
   Always with the name: without it the CLI deploys every function.

## Check, before using it

```
export CLEARLIST_RELAY_URL=https://$REF.supabase.co/functions/v1/ai-test-relay
export CLEARLIST_RELAY_ANON_KEY=<the project's public anon key, as in ios/Clearlist/ServicesSupabaseManager.swift>
```

| Command | Must answer |
| --- | --- |
| `curl -s -o /dev/null -w '%{http_code}\n' -X POST $CLEARLIST_RELAY_URL` | 401, from the gateway |
| `curl -s -w ' %{http_code}\n' -X POST $CLEARLIST_RELAY_URL -H "Authorization: Bearer $CLEARLIST_RELAY_ANON_KEY" -d '{}'` | `{"error":"not_found"} 404`: not signed |

Then one case. It costs well under a penny, and must be recorded without an error and with a cost:

```
node supabase/eval/live/run.mjs --images supabase/eval/live/sample --only s-letter --way relay --out <new folder>
```

A build with `--ask` is tried with one question instead: `node supabase/eval/live/ask.mjs --only t-read --way relay --out <new folder>`.

"The relay refused" means it was built from other prompts, its time is over, or the function is an older build.

## Delete, the same day

1. `supabase functions delete ai-test-relay --project-ref $REF`
2. `node supabase/eval/live/relay-build.mjs --off`
   Empties `allowed.ts` and deletes the private key.
3. Check: `supabase functions list --project-ref $REF` doesn't name it, the second `curl` above answers 404 with another text
   than `not_found`, and `git status` shows no change to `allowed.ts`.

If it is ever forgotten, it refuses everything from its end date on. A new build makes a new key, so requests signed before it
stop working once it is deployed.

## What it allows

One signed POST: one standard Messages call to the one address in the code, for Haiku 5.5 alone, with a system prompt and
schema on the list, no more output than that prompt's limit (4,000 tokens for the general reading, 1,500 or less for every
other; 4,000 is also fixed in the code), no tools, and exactly one picture (JPEG or PNG, 5 MB) or one text (60 KB), which must
also pass the inbox's own check for personal details.

Built with `--ask`, it allows Ask's requests and none of the inbox's: Ask's own system prompt and schema, at most 4,000 tokens of
output, and only the texts Ask sends (one request, one set of the app's records, at most four shared documents; 60 KB together, no
picture), which must pass Ask's own, stricter check for personal details.

The signature (Ed25519) covers the body's exact bytes, the run, the call's number and the time it ends at. It is checked first:
until then the request has only been read, up to 7.2 MB. Then the time (at most 5 minutes ahead; the bench gives 3), the end
date, the number (3,000 at most), and the body. Everything refused gets the same 404, and no call is made.

It logs nothing. It can't reach ClearList's data: it uses no database and reads one secret, the Anthropic key, which goes only
to Anthropic. Supabase's own log keeps each request's time, address and status, as for every function.

## What holds the spending

**The bench does, not the relay.** Only the bench can sign, and it takes every call from its £2.00 stop first
(`eval/live/spend.mjs`), over all runs. The number it signs is that file's own count of calls, so no two are the same and none
passes 3,000. The relay itself keeps no count of money: it has nowhere to.

## The worst that can happen

- **A captured request** (someone reads it on its way, which needs breaking HTTPS, or copies it off the Mac) can be sent again,
  **unchanged**, until its time is over: 3 minutes. The answer would go to them, and each repeat costs what the first did,
  about £0.001 and never more than £0.01. They can't change a byte of it. The relay refuses a repeat it remembers, but
  only within one running copy of the function: Supabase may run several, and a new one remembers nothing. So this makes repeats
  hard, not impossible, and the £2.00 stop doesn't see them.
- **The private key** (someone has this user's files on this Mac) allows new requests until the end date or the deletion: their
  own pictures and text, through ClearList's inbox prompts, at Haiku's price. **Nothing in the relay then limits the total**:
  they could use any number again in another copy. Delete the function at once. What they sent would count as ClearList's with
  Anthropic.
- In neither case could they see the Anthropic key, use another model, prompt or feature, or see or change anything of
  ClearList's or its people's.
- An unsigned request costs a moment of the function's time and nothing else.

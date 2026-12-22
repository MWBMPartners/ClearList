# ClearList V2: operations

**Nothing from V2 is deployed.**

## Flags

| Flag | Where | Default | Effect |
| --- | --- | --- | --- |
| `clearlist.v2.shell` | On the device | Off | Home, Lists and Groups tabs, and Insights |
| `clearlist.v2.startScreen` | On the device | `lists` | Which tab opens at launch in V2 |

| `purpose:assistant` | Server, `clearlist_inbox_flags` | Absent, so off | Lets the assistant reserve AI spending |
| `destinations` | Server, `clearlist_inbox_flags` | Off | Lets people choose where a captured item is saved, stores each item's type, and stops a booking making a trip without asking |

Server flags are added with the features that need them, and refuse by default.

## AI spending
Migration `20261224100000_ai_gateway_ledger.sql` adds a second feature, `assistant`, to the inbox's ledger. It changes no inbox tier, cap or price. How to apply and check it: `supabase/ROLLOUT.md`, "AI gateway ledger".

**The assistant needs all of these to run:** the flag on, the person's consent to the current version, limits above 0 in `clearlist_ai_feature_limits`, room under the shared daily and monthly caps, and the breaker closed. The limits ship as 0. Their values are the owner's decision.

**Shared with the inbox:** the global caps and the breaker. The inbox's `pause:*` flags don't affect the assistant; its own flag does. Assistant spending uses up the same caps, and when one is reached the inbox stops reading too. So set the assistant's own `daily_cap_pence` well below the shared daily cap before turning it on, for example at a quarter, and keep 31 times it below the shared monthly cap. The daily cost report counts every feature.

**A stuck request** ends by itself after 10 minutes. The person gets the use back. The money stays counted at its worst case, because the call may have been billed.

**An error starting `model_egress_`** on an inbox job means the check refused the request before it left. Nothing was sent or charged. It is a bug in our request, not an outage, and retrying won't help. The part after the prefix says what failed: shape, purpose, model, budget, prompt, content, size or identifier.

**Changing an inbox prompt on purpose** makes `ai-inbox-wire.test.mjs` fail. Check the difference, then record it again with `AI_WIRE_UPDATE=1 node --test supabase/tests/ai-inbox-wire.test.mjs`.

**Before the assistant can be exposed:** an Edge function that calls `ask` with a real record lookup, and a secret of at least 32 characters for signing approvals. Neither exists yet.

## Smart Inbox destinations
Migration `20261225100000_inbox_destinations.sql`. How to apply, check and undo it: `supabase/ROLLOUT.md`, "Smart Inbox destinations".

**Turn it on** with `inbox_set_flag('destinations', 'beta', …)` first. Released apps don't show the choice; they see a chosen item as being filed by another device, then as filed.

**An item stuck on "being filed"** was chosen on a device that never finished. After 24 hours another device with a V2 app can take it over. A released app can't, on purpose: it would make a new trip.

**A known provider changes its domain:** edit the table in `supabase/functions/_shared/inbox/providers.ts` and deploy the worker. Only add a company's own domain, never one where its users publish pages.

## Rollback
Turning `clearlist.v2.shell` off restores V1's tabs at once. Phase 1 stores only preferences, so there is no data to roll back.

Turning `purpose:assistant` off stops new assistant calls at once. The inbox carries on. To undo the inbox's move behind the boundary, redeploy the previous `inbox-worker`; it needs no database change, and the migration can stay. To undo the two migrations as well, follow `supabase/ROLLOUT.md`, "Undoing the two V2 migrations". Its first steps run before the migrations are applied.

Turning `destinations` off stops new choices at once. Items already chosen can still be finished, so leave its migration in place.

## Local checks
The commands are in the repository's CLAUDE.md. Build output goes outside the repository.

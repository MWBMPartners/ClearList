# ClearList V2: operations

**Nothing from V2 is deployed.**

## Flags

| Flag | Where | Default | Effect |
| --- | --- | --- | --- |
| `clearlist.v2.shell` | On the device | Off | Home, Lists and Groups tabs, and Insights |
| `clearlist.v2.startScreen` | On the device | `lists` | Which tab opens at launch in V2 |

| `purpose:assistant` | Server, `clearlist_inbox_flags` | Absent, so off | Lets the assistant reserve AI spending |

Server flags are added with the features that need them, and refuse by default.

## AI spending
Migration `20261224100000_ai_gateway_ledger.sql` adds a second feature, `assistant`, to the inbox's ledger. It changes no inbox tier, cap or price. How to apply and check it: `supabase/ROLLOUT.md`, "AI gateway ledger".

**The assistant needs all of these to run:** the flag on, the person's consent to the current version, limits above 0 in `clearlist_ai_feature_limits`, room under the shared daily and monthly caps, and the breaker closed. The limits ship as 0. Their values are the owner's decision.

**Shared with the inbox:** the global caps and the breaker. The inbox's `pause:*` flags don't affect the assistant; its own flag does. Assistant spending uses up the same caps, and when one is reached the inbox stops reading too. So set the assistant's own `daily_cap_pence` well below the shared daily cap before turning it on, for example at a quarter, and keep 31 times it below the shared monthly cap. The daily cost report counts every feature.

**A stuck request** ends by itself after 10 minutes. The person gets the use back. The money stays counted at its worst case, because the call may have been billed.

**An error starting `model_egress_`** on an inbox job means the check refused the request before it left. Nothing was sent or charged. It is a bug in our request, not an outage, and retrying won't help. The part after the prefix says what failed: shape, purpose, model, budget, prompt, content, size or identifier.

**Changing an inbox prompt on purpose** makes `ai-inbox-wire.test.mjs` fail. Check the difference, then record it again with `AI_WIRE_UPDATE=1 node --test supabase/tests/ai-inbox-wire.test.mjs`.

**Before the assistant can be exposed:** an Edge function that calls `ask` with a real record lookup, and a secret of at least 32 characters for signing approvals. Neither exists yet.

## Rollback
Turning `clearlist.v2.shell` off restores V1's tabs at once. Phase 1 stores only preferences, so there is no data to roll back.

Turning `purpose:assistant` off stops new assistant calls at once. The inbox carries on. To undo the inbox's move behind the boundary, redeploy the previous `inbox-worker`; it needs no database change, and the migration can stay. To undo the two migrations as well, follow `supabase/ROLLOUT.md`, "Undoing the two V2 migrations". Its first steps run before the migrations are applied.

## Local checks
The commands are in the repository's CLAUDE.md. Build output goes outside the repository.

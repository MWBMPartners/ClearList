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

## Ask ClearList
The Edge function `assistant` and migration `20261227100000_assistant_records.sql` are built. Neither is deployed or applied. Every step below is the owner's (B2).

### Order of release
1. Settle B9 (privacy notice) and B15 (other members' words). Run the model evaluation (B1).
2. Apply `20261224100000`, then `20261227100000`. Set the secrets and deploy the function: `supabase/ROLLOUT.md`, "Ask ClearList".
3. Check that `status` answers `available: false`.
4. Release the apps. They show Ask only while `status` says it is available.
5. Turn it on for testers, then for everyone.

### Turn it on
Run as the service role. The capitals stand for the owner's own numbers; this document recommends none. `MONTHLY` times `CEILING` may not exceed `SPEND`.

```sql
UPDATE public.clearlist_ai_feature_limits SET monthly_tasks = MONTHLY, task_ceiling_pence = CEILING, monthly_spend_cap_pence = SPEND,
  daily_cap_pence = DAILY, max_concurrent = CONCURRENT, tasks_per_minute = PER_MINUTE, calls_per_task = CALLS WHERE feature = 'assistant';
SELECT public.inbox_set_flag('purpose:assistant', 'beta', 'operator', 'ask_beta');
```

`beta` means the accounts in `clearlist_inbox_beta_users`, the inbox's testers too. `on` means everyone. Each person still has to agree.

### Turn it off
```sql
SELECT public.inbox_set_flag('purpose:assistant', 'off', 'operator', 'ask_off');
```

Asking, editing and approving stop at the next call. An answer already being written may finish. Undo and withdrawing consent keep working. Apps hide Ask when they next read `status`. The breaker (`inbox_set_breaker`) stops all AI, the inbox's too; people then see that Ask is resting.

### Other changes
- **New consent wording:** raise `consent_version` in `clearlist_ai_feature_limits`. Everyone is asked again. Release the wording first.
- **Changing `ASSISTANT_APPROVAL_KEY`** cancels every approval and undo already given out. Do it if the key may have leaked.
- **Logs** hold the purpose, the outcome, the number of calls and the time. `cannot_send` and `no_answer` in quantity point to our request or prompt, not to an outage.

## Smart Inbox destinations
Migration `20261225100000_inbox_destinations.sql`. How to apply, check and undo it: `supabase/ROLLOUT.md`, "Smart Inbox destinations".

**Turn it on** with `inbox_set_flag('destinations', 'beta', …)` first. Released apps don't show the choice; they see a chosen item as being filed by another device, then as filed.

**An item stuck on "being filed"** was chosen on a device that never finished. After 24 hours another device with a V2 app can take it over. A released app can't, on purpose: it would make a new trip.

**A known provider changes its domain:** edit the table in `supabase/functions/_shared/inbox/providers.ts` and deploy the worker. Only add a company's own domain, never one where its users publish pages.

## Rollback
Turning `clearlist.v2.shell` off restores V1's tabs at once. Phase 1 stores only preferences, so there is no data to roll back.

Turning `purpose:assistant` off stops new assistant calls at once. The inbox carries on. To undo the inbox's move behind the boundary, redeploy the previous `inbox-worker`; it needs no database change, and the migration can stay. To undo the two migrations as well, follow `supabase/ROLLOUT.md`, "Undoing the V2 migrations". Its first steps run before the migrations are applied.

Turning `destinations` off stops new choices at once. Items already chosen can still be finished, so leave its migration in place.

## Local checks
`bash scripts/release-check.sh <output dir>` runs every check a release needs, on this Mac, and ends with "All of the above passed" or "NOT READY". It needs a clean checkout, and `CODEQL_SCAN` set to the CodeQL script. A step that can't run counts as failed. `ONLY="backend web"` runs some of them and says that the result is partial. It deploys nothing and calls no live service.

The single commands are in the repository's CLAUDE.md. Build output goes outside the repository.

## CloudKit fields to deploy (B6)

Before V2 is turned on for anyone, deploy these from Development to Production in the CloudKit console. This is every stored field added since V1 (`83d935562`), read from the model files; no record types were added. Without them, iCloud refuses the records that carry them.

| Record type | Fields |
| --- | --- |
| `CD_ClearList` | `CD_projectType`, `CD_projectBudgetMinor`, `CD_projectBudgetCurrency`, `CD_projectLinksData` (with its `_ckAsset` field if the console shows one), `CD_travellers`, `CD_stayDraftJSON` |
| `CD_ListItem` | `CD_mealJSON`, `CD_mealShoppingJSON`, `CD_cancelByText`, `CD_bookingSaidJSON` |
| `CD_Recipe` | `CD_documentJSON`, `CD_sharedRevision` |

A field exists in Development only after a debug build has saved a record that uses it. Repeat the list when a branch adds a stored field.

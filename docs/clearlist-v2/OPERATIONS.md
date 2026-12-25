# ClearList V2: operations

**V2's database changes are live since 25 December 2026** (`supabase/ROLLOUT.md`). The Smart Inbox's functions are V2's, with `destinations` and `universal` on for everyone. `lanes:task` is off: all 40 readings a month are instant, at most 1.5p each. Ask ClearList (`assistant`, `purpose:assistant`) is on for everyone who agrees. "Let the AI See My Lists" (`purpose:lists`, `lists_menu`) is on for everyone who turns it on in Settings, 30 readings a person a month.

## Flags

| Flag | Where | Default | Effect |
| --- | --- | --- | --- |
| `clearlist.v2.shell` | On the device | Off | What V2 adds: asking, capture, projects, trip extras (the tabs, Home and Folders are everyone's: docs/groups/DESIGN.md D48) |
| `clearlist.v2.startScreen` | On the device | `lists` | Which tab opens at launch in V2 |
| `purpose:assistant` | Server, `clearlist_inbox_flags` | Absent, so off; **on in production** since 25 December 2026 | Lets the assistant reserve AI spending |
| `purpose:lists` | Server, `clearlist_inbox_flags` | Absent, so off; **on in production** since 25 December 2026 | Lets the setting "Learn what my lists are for" be offered and reserve AI spending |
| `purpose:recipes` | Server, `clearlist_inbox_flags` | Absent, so off; **on in production** since 25 December 2026 | Lets a recipe be read from its pictures ("Recipe pictures" below) |
| `lists_menu` | Server, `clearlist_inbox_flags` | Off; **on in production** since 25 December 2026 | Lets the general reading be made with the person's menu of lists, so it can say which one fits. Works only while `purpose:lists` and `universal` are on too |
| `destinations` | Server, `clearlist_inbox_flags` | Off; **on in production** since 25 December 2026 | Lets people choose where a captured item is saved, stores each item's type, and stops a booking making a trip without asking |
| `universal` | Server, `clearlist_inbox_flags` | Off; **on in production** since 25 December 2026 | Reads any capture in general terms, so it can be saved even when it is none of the six kinds. Works only while `destinations` is on too. How to apply, turn on and undo it: `supabase/ROLLOUT.md`, "Universal items" |

Server flags are added with the features that need them, and refuse by default.

## AI spending
Migration `20261224100000_ai_gateway_ledger.sql` adds a second feature, `assistant`, to the inbox's ledger. It changes no inbox tier, cap or price. How to apply and check it: `supabase/ROLLOUT.md`, "AI gateway ledger".

**The assistant needs all of these to run:** the flag on, the person's consent to the current version, limits above 0 in `clearlist_ai_feature_limits`, room under the shared daily and monthly caps, and the breaker closed. The limits ship as 0. Their values are the owner's decision.

**Shared with the inbox:** the global caps and the breaker. The inbox's `pause:*` flags don't affect the assistant; its own flag does. Assistant spending uses up the same caps, and when one is reached the inbox stops reading too. The assistant can have a day's cap (`daily_cap_pence`, which must be above 0) and a month's (`monthly_total_cap_pence`, migration `20270109100000_ai_feature_month_cap.sql`; empty means none) of its own, for everybody together. The daily cost report counts every feature.

**A stuck request** ends by itself after 10 minutes. The person gets the use back. The money stays counted at its worst case, because the call may have been billed.

**An error starting `model_egress_`** on an inbox job means the check refused the request before it left. Nothing was sent or charged. It is a bug in our request, not an outage, and retrying won't help. The part after the prefix says what failed: shape, purpose, model, budget, prompt, content, size or identifier.

**Changing an inbox prompt on purpose** makes `ai-inbox-wire.test.mjs` fail. Check the difference, then record it again with `AI_WIRE_UPDATE=1 node --test supabase/tests/ai-inbox-wire.test.mjs`.

## Ask ClearList
The Edge function `assistant` and migration `20261227100000_assistant_records.sql` are live, and Ask is on for everyone, since 25 December 2026 at the owner's request. The steps below are how it was done.

### Order of release
1. Settle B9 (privacy notice) and B15 (other members' words). Run the model evaluation (B1).
2. Apply `20261224100000`, then `20261227100000` and `20270109100000`. Set the secrets and deploy the function: `supabase/ROLLOUT.md`, "Ask ClearList".
3. Check that `status` answers `available: false`.
4. Release the apps. They show Ask only while `status` says it is available.
5. Turn it on for testers, then for everyone.

### Turn it on
Run as the service role. The owner's limits of 23 December 2026: 100 questions a person a month, £10 a month for everybody together, no limit a day.

- `daily_cap_pence` has to be above 0, so it is the month's £10 and never stops anything first.
- The shared caps on all AI still hold: £2 a day and £20 a month. A very busy day for Ask can therefore stop the inbox reading until the next day (UTC). If that happens, lower `daily_cap_pence`.
- The ceiling of 5p is what one question may be priced at before it is sent, not what it costs. A question about a full list is priced at 0.2p to 0.5p, one with the longest documents at 0.4p to 0.7p, and at 4.6p in Chinese, where the estimate counts every character. 100 questions at 5p may not exceed the 500p a person.
- Two calls a question leave room for one retry. Two questions at once and 5 a minute are our choice, against a stuck app.

```sql
UPDATE public.clearlist_ai_feature_limits SET monthly_tasks = 100, task_ceiling_pence = 5, monthly_spend_cap_pence = 500,
  daily_cap_pence = 1000, monthly_total_cap_pence = 1000, max_concurrent = 2, tasks_per_minute = 5, calls_per_task = 2 WHERE feature = 'assistant';
SELECT public.inbox_set_flag('purpose:assistant', 'beta', 'operator', 'ask_beta');
```

Haiku answers alone. To let Sonnet answer again when Haiku isn't sure enough, set the function secret `ASSISTANT_SECOND_READING=on` (remove it to stop); no deploy is needed. `calls_per_task` must then be 3 to keep room for the retry. The ceiling holds both models' worst case: about 2.5p for a question about a list and 3.3p with a long document, at 1.25 dollars to the pound.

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

## Reading the lists
The optional setting "Learn what my lists are for". Migration `20270107100000_list_about.sql` and the `assistant` function; how to apply and undo it: `supabase/ROLLOUT.md`, "Reading what each list is for". Turn it on only after the owner has approved the notice in the apps and the privacy paragraph.

One request reads up to 10 lists in one Haiku call. It costs 0.17 US cents at the very most. A person is read once, then again only for new and renamed lists, so a month's use is a handful of requests. The capitals are the owner's numbers:

```sql
UPDATE public.clearlist_ai_feature_limits SET monthly_tasks = MONTHLY, task_ceiling_pence = 1, monthly_spend_cap_pence = SPEND,
  daily_cap_pence = DAILY, max_concurrent = 1, tasks_per_minute = PER_MINUTE, calls_per_task = 1 WHERE feature = 'lists';
SELECT public.inbox_set_flag('purpose:lists', 'beta', 'operator', 'lists_beta');
```

`MONTHLY` times 1p may not exceed `SPEND`. `PER_MINUTE` should be at least 5, so that somebody with 50 lists is read in one go. It spends from the same daily and monthly caps as the inbox. **Turn it off** with `'off'`: the phones keep the words they have and ask for no more. The daily cost report counts it; `clearlist_ai_report` doesn't show it as a purpose of its own yet.

## Recipe pictures
A recipe read from up to six pictures of it. Migration `20270111100000_recipe_pictures.sql` and the `assistant` function; how to apply and undo it: `supabase/ROLLOUT.md`, "Reading a recipe from its pictures". One Haiku call a recipe. By the price list, one with two pages costs about 0.12p; six full pages with the longest answer are priced at 0.7p before they are sent. Not measured with the real model yet. Live and on since 25 December 2026, with the numbers the owner agreed (30 recipes a person a month, £5 a month for everybody together):

```sql
UPDATE public.clearlist_ai_feature_limits SET monthly_tasks = 30, task_ceiling_pence = 1, monthly_spend_cap_pence = 30,
  daily_cap_pence = 200, monthly_total_cap_pence = 500, max_concurrent = 1, tasks_per_minute = 5, calls_per_task = 1 WHERE feature = 'recipes';
SELECT public.inbox_set_flag('purpose:recipes', 'on', 'operator', 'recipes_on');
```

It spends from the same daily and monthly caps as the rest of the AI. **Turn it off** with `'off'`: the phones read the pictures themselves.

## The menu of lists
Migration `20270108100000_ai_lists.sql`, the `assistant` function and `inbox-worker`; how to apply and undo it: `supabase/ROLLOUT.md`, "Lists the AI may see". For somebody who agreed to version 2 of the notice, the one general reading also gets a short menu of the lists they left open, and says which one fits. No extra call is made.

**Before turning it on:** the wording (`understand-menu-v1`, in `supabase/functions/_shared/ai/menu.ts`) has to have passed its paid test (`supabase/eval/thousand/MENU.md`), and the notice and the privacy paragraph have to be approved. A change of wording needs a new `MENU_VERSION` and a new test. `purpose:lists` must be on, with its limits set (above).

```sql
SELECT public.inbox_set_flag('lists_menu', 'beta', 'operator', 'menu_beta');
```

**What it costs:** all the lists of a menu go, at most 60. By estimate (3.5 characters a token, not measured), 60 ordinary lists with their words are about 1,200 input tokens, 0.012 US cents at Haiku's $0.10 a million; the most a menu can be, 15,000 characters, is about 4,300 tokens, 0.043 US cents. The longer prompt adds about 600 tokens, and the answer a few dozen for each subject. The test measured menus of up to 40 lists; more than 40 is not measured. It counts in that reading's task, ceiling and caps. When the menu doesn't fit the ceiling the reading is made without it; the capture's own text is never cut for it.

**Turn it off** with `'off'`: the next reading has no menu and is the same request as before. Menus stay stored until the person turns their switch off, or 90 days after they were last sent (`clearlist-ai-list-menu-purge`, daily). To delete them all at once: `DELETE FROM public.clearlist_ai_list_menu;`. Never delete `clearlist_ai_list_locks`: those are what people asked to keep private.

**New consent wording for lists:** raise `consent_version` for `lists` and set `oldest_consent_version` to null in the same statement, or older agreements go on counting. Raise the 2 in `clearlist_ai_set_list_menu` and `inbox_worker_list_menu` as well when the menu needs the new wording.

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
| `CD_ClearList` | `CD_projectType`, `CD_projectBudgetMinor`, `CD_projectBudgetCurrency`, `CD_projectLinksData` (with its `_ckAsset` field if the console shows one), `CD_travellers`, `CD_stayDraftJSON`, `CD_purpose`, `CD_folderID` |
| `CD_ListItem` | `CD_mealJSON`, `CD_mealShoppingJSON`, `CD_cancelByText`, `CD_bookingSaidJSON`, `CD_factsJSON`, `CD_sameItemID` |
| `CD_Recipe` | `CD_documentJSON`, `CD_sharedRevision`, `CD_isFavourite`, `CD_tagsJSON`, `CD_notes` |

A field exists in Development only after a debug build has saved a record that uses it. Repeat the list when a branch adds a stored field.

## Before release: the temporary test function
**Deleted on 23 December 2026, 15:20, and again at 17:44** after the Ask questions, for which the owner approved it once more. Another use needs a new yes. `supabase functions list` no longer names `ai-test-relay`, its address answers 404 "Requested function was not found", and its key pair is gone. Its code stays in the repository for the next test and refuses everything as committed; its section in `supabase/config.toml` stays with it, because every function there must say how it is guarded (`edge-entrypoints.test.mjs`). Check once more before release that it isn't listed: never run `supabase functions deploy` without a name.

## One project for V1 and V2
V2 uses V1's Supabase project, functions, secrets and Anthropic key (the owner, 22 December 2026). There is no separate project, so V2 has to be safe to add while V1 is in use:

- **Every migration only adds.** Released V1 apps go on working on the new schema; the backend tests run V1's requests against it.
- **Everything new is off until it is switched on**: Ask by its flag and limits, inbox destinations by their flag, V2's screens by the switch on the phone. Projects, meals, cooking and trips have access rules but no switch on the server (B18).
- **Order:** migrations at a quiet time, then functions, then app builds. Each step needs the owner's yes (B2).
- **To try it first with a few people:** put their accounts in the beta list and leave each flag at beta before turning anything on for everyone.
- **What this gives up:** the undo steps and a restore can't be rehearsed on a copy of the live system. The undo steps are run by `supabase/tests/v2-rollback.test.mjs` on a database inside the tests. Check that the day's backup has finished before each push.

## What to watch
| Question | Where | Look when |
| --- | --- | --- |
| Is AI spending near its limits? | `inbox_ops_alerts()` warns at 80% of the monthly cap; the daily cost report counts every feature | Daily while a feature is new |
| Is the inbox behind or failing? | `inbox_ops_alerts()`: waiting, dead and stuck jobs | Daily |
| Is Ask refusing or silent? | The function's logs: `cannot_send` and `no_answer` | After each release |
| Are people refused by access rules? | Database logs, code `42501`. A few are normal after someone is removed | After each migration |
| Did cooking sessions get cleaned up? | `cron.job_run_details` for `purge-cooking` | Weekly |
| Do the apps crash? | App Store Connect and Play Console | After each release |

Speed, success, cost and corrections: `clearlist_ai_report`, under "AI measures" below. There are no live figures yet.

## Backup and recovery
- Supabase makes a daily backup; those on record finished at 03:22 UTC. How long they are kept, and whether files are included, is not written down: check the dashboard.
- Before applying any V2 migration, wait for that day's backup to finish and note its time in ROLLOUT.
- V2's migrations only add. If one goes wrong, first turn the feature off and use its undo steps. A restore loses everything written since the backup, for everyone.
- After a restore: keep the apps' writes stopped, delete again every account and item deleted since the backup, check that the row access rules are on, then open it up. Phones hold newer data than the server at that point and will send it again.
- **No restore has been rehearsed**, and with one project there is no safe place to do it.
- Personal lists also live in each person's iCloud or on their Android phone. A server restore doesn't change those.

## When something goes wrong
**1. Stop it.** Pick the narrowest switch that works.

| What is wrong | Do this |
| --- | --- |
| Ask gives harmful or wrong answers | Turn `purpose:assistant` off |
| Items filed in the wrong place | Turn `destinations` off; for the inbox's own filing, `docs/universal-inbox/RUNBOOKS.md` §4 |
| The breaker is open with reason `provider_account` (monitor code `breaker_open`) | Anthropic turned the account away: no credit, or a wrong or revoked key. The server stopped all AI calls by itself on the first refusal; captures wait unread and use no attempt, Ask says it is resting. Top up or fix `ANTHROPIC_API_KEY`, then `select inbox_set_breaker(false, '<you>', null)`: waiting captures are read within 15 minutes. Receipts and trip AI don't use the breaker; each attempt there fails with "temporarily unavailable" until the account works From 20270104100000 you need not close it: every 20 minutes one waiting capture is sent as a probe and the breaker closes when the provider answers (`breaker.probe` and `breaker.closed` / `probe_ok` in the operator log). A stop you made yourself, with any other reason, is never probed. Receipts and trip plans raise the same stop when they meet the refusal; their own answers are unchanged. With no capture waiting there is no probe: close it by hand. |
| AI spending jumps, or private data may have been sent | Trip the breaker (`RUNBOOKS.md` §3). It stops the inbox and Ask. Receipts and trip AI need their own functions disabled (B19) |
| Someone can read what they shouldn't | Revoke the function or table involved, or take the function down. Don't wait to understand it |
| A secret may have leaked | Replace it at its provider first, then in Supabase; `ASSISTANT_APPROVAL_KEY` as above, the worker's as in `RUNBOOKS.md` §9 |
| V2's screens misbehave on phones | There is no remote switch: `clearlist.v2.shell` is on the phone. Release a build with it off |

**2. Write down** when it started, when it was seen, who and what is affected, and every step taken. Keep logs before they expire. Never copy people's content into the notes.

**3. Judge it.** If personal data was seen, lost or changed by someone who shouldn't have, UK GDPR may require telling the Information Commissioner's Office within 72 hours of becoming aware, and the people affected if the risk to them is high. The clock starts at step 1. The owner decides, with legal advice.

**4. Mend it** on a branch, with a test that fails first. Read the change again before deploying.

**5. Afterwards,** record the cause and what now prevents it in SECURITY_PRIVACY, "What reviews found".

## Helping people
- Ask for the app version, the phone and what they tapped. Never ask for a password, a code or a screenshot of a booking.
- "My item is stuck": Settings, Smart Inbox shows its state; see "An item stuck on being filed" above.
- "ClearList stopped reading my items": they or everyone has reached a limit. The item is saved and can be filled in by hand.
- "I want my data" or "delete everything": Settings, Account, Download My Data or Delete Account. Both cover V2's records.

## AI measures

One row for each day (UTC), feature, purpose and model. Run it in the SQL editor or with the service role; it only reads,
and returns totals, never a person:

```sql
select * from clearlist_ai_report(30) order by day desc, feature, model;
```

Needs `20261230100000_ai_measures` (`supabase/ROLLOUT.md`, "AI measures"). Costs are micro-USD (1,000,000 = 1 US dollar).

| Figure | What it means |
| --- | --- |
| `requests` | Ask: questions that reserved a unit. Inbox: items a model was called for. Receipts: scans (receipt, bill and booking alike). Trips: generations |
| `succeeded`, `success_share` | Ask: an answer, draft, question back or proposals. Inbox: the item was charged. Receipts and trips: the function recorded success. `open` ones are left out of the share |
| `failures` | Reason codes with counts. Ask: `abstain` (no answer in the records), `invalid_output`, `model_refused`, the provider's code (`timeout`, `unavailable`, `rate_limited`…), `ledger_failed`, or a cap (`paused`, `limit_reached`). Inbox: the item's last error, else why the unit was given back (`not_charged` includes duplicates and items with nothing usable). Trips and receipts: their error codes; `unfinished` is one that never reported |
| `p50_ms`, `p95_ms` | Half, and 95 in 100, took no longer than this. Ask: the whole request on the server, without the network to the phone. Inbox: its model calls added up, not the wait in the queue; batch items have none. Receipts and trips: what the function recorded |
| `cost_micro_usd`, `p50_cost_micro_usd`, `p95_cost_micro_usd`, `cost_per_success_micro_usd` | All calls of a request added up, a running or unreadable one at its worst case. The last is all the money over the successes, failures' money included |
| `tokens_in`, `tokens_out`, `cache_read_tokens`, `cache_write_tokens` | As the provider reported |
| `second_readings` | Requests where a second model was asked. For the inbox: calls by more than one model, so it also counts if classify and extract are set to different models |
| `suggested`, `accepted` | Inbox: items that proposed something, and those filed (by the person, or by itself). Ask: proposals needing a yes, and yeses. Trips: drafts, and those accepted |
| `edited`, `undone`, `dismissed`, `elsewhere` | What people did to correct it. `elsewhere` (inbox): a trip was suggested and they chose something else. A message whose booking changes they went through and closed (`action.reviewed`, from `20261231100000_inbox_reviewed`) is in `suggested` only |
| `corrected` | Inbox and trips: items with at least one correction, counted once |

An empty figure can't be measured. In particular:

- **Ask: dismissing a proposal** never reaches the server, so it isn't counted. `suggested` less `accepted` includes
  proposals ignored. Counting it needs a new request from both apps. Undo is seen only for changes the server made to a
  shared list; one the app made itself is undone on the phone. A repeated approve or undo can count twice.
- **Receipts:** no cost, no second reading and no corrections (the person edits on the phone). **Trips:** no cost.
- **Inbox:** an item with no model call isn't in the report. An old app that files elsewhere shows only as `edited`, if at
  all. Deleting Smart Inbox data or an account takes its corrections with it.
- **Refused before a unit was reserved** (switched off, no consent, a limit): only in the function's logs.
- Receipts and trips are kept 90 days, trip drafts sometimes only 30, so older days shrink.
- Inbox and trip corrections count on the day of the request, so recent days still change. Ask's count on the day of the act.

**Levels worth a look.** These are suggestions, not measurements: there is no live traffic yet. Set them again after a few
weeks of real figures, and ignore a row with fewer than 20 requests.

| Figure | Worth a look |
| --- | --- |
| `success_share` | Below 0.9 |
| `p95_ms` | Ask over 15,000; receipts over 30,000; inbox over 60,000; trips over 120,000 |
| `corrected` / `suggested` | Over 0.2; `elsewhere` / `suggested` over 0.05 |
| `p95_cost_micro_usd` | Over five times `p50_cost_micro_usd`, or `cost_per_success_micro_usd` doubling week on week |
| `second_readings` / `requests` | Over 0.1 once the second reading is on |


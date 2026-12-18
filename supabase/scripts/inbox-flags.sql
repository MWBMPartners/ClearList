-- Smart Inbox flag seeds for a staged rollout (docs/universal-inbox/BRIEF.md section 5; CONTRACT.md section 16.1).
--
-- Run as the service role / postgres, in the SQL editor or with psql. The part below the BASELINE line is idempotent and
-- safe to run any number of times: it only creates missing flags, as 'off', and never changes a flag that exists (so it
-- can never switch something off or on by accident). The STAGES are the lines starting with "--> ": nothing runs until
-- you remove the "--> " prefix from ONE stage and run it, in order. Every stage uses inbox_set_flag, which is idempotent
-- and writes clearlist_inbox_ops_log (actor, reason code, key, from and to; never content).
--
-- Flag states: off (default), beta (only accounts in clearlist_inbox_beta_users), on (everyone).
-- Reasons are short codes: lower case letters, digits and underscores.

-- ── BASELINE: everything off ────────────────────────────────────────────────
INSERT INTO public.clearlist_inbox_flags (key) VALUES
  ('ingest'), ('ai'), ('auto_file'),
  ('channel:ios_share'), ('channel:ios_app'), ('channel:ios_shortcut'), ('channel:ios_safari'),
  ('channel:android_share'), ('channel:android_app'), ('channel:test_synthetic'),
  ('domain:booking'), ('domain:receipt'), ('domain:recipe'), ('domain:link'),
  ('domain:expense'), ('domain:shopping_list'), ('domain:places'), ('domain:invoices'), ('domain:budget'),
  ('pause:booking'), ('pause:receipt'), ('pause:recipe'), ('pause:link'),
  ('notify:digest'), ('notify:urgent')
ON CONFLICT (key) DO NOTHING;

-- ── BETA USERS (run once per tester; replace the placeholder with the tester's auth user id) ──────────────────────
--> INSERT INTO public.clearlist_inbox_beta_users (user_id) VALUES ('00000000-0000-0000-0000-000000000000') ON CONFLICT DO NOTHING;

-- ── STAGE 1: capture for beta users only, no AI (deterministic parsing; every other item goes to review) ──────────
--> SELECT public.inbox_set_flag('ingest', 'beta', 'operator', 'stage1_capture');
--> SELECT public.inbox_set_flag('channel:ios_share', 'beta', 'operator', 'stage1_capture');
--> SELECT public.inbox_set_flag('domain:link', 'beta', 'operator', 'stage1_capture');
--> SELECT public.inbox_set_flag('domain:booking', 'beta', 'operator', 'stage1_capture');

-- ── STAGE 2: AI for beta users (needs consent, the ops caps and INBOX_MODEL_MODE=live; see inbox-rollout.md) ──────
--> SELECT public.inbox_set_flag('ai', 'beta', 'operator', 'stage2_ai');
--> SELECT public.inbox_set_flag('domain:receipt', 'beta', 'operator', 'stage2_ai');
--> SELECT public.inbox_set_flag('domain:recipe', 'beta', 'operator', 'stage2_ai');

-- ── STAGE 3: more channels and domains for beta users ─────────────────────────────────────────────────────────────
--> SELECT public.inbox_set_flag('channel:ios_app', 'beta', 'operator', 'stage3_more');
--> SELECT public.inbox_set_flag('channel:ios_shortcut', 'beta', 'operator', 'stage3_more');
--> SELECT public.inbox_set_flag('channel:ios_safari', 'beta', 'operator', 'stage3_more');
--> SELECT public.inbox_set_flag('domain:expense', 'beta', 'operator', 'stage3_more');
--> SELECT public.inbox_set_flag('domain:shopping_list', 'beta', 'operator', 'stage3_more');
--> SELECT public.inbox_set_flag('domain:places', 'beta', 'operator', 'stage3_more');
--> SELECT public.inbox_set_flag('domain:invoices', 'beta', 'operator', 'stage3_more');
--> SELECT public.inbox_set_flag('domain:budget', 'beta', 'operator', 'stage3_more');

-- ── STAGE 4: everyone (ingest and AI on; channels and domains as stage 3 proved) ──────────────────────────────────
--> SELECT public.inbox_set_flag('ingest', 'on', 'operator', 'stage4_everyone');
--> SELECT public.inbox_set_flag('ai', 'on', 'operator', 'stage4_everyone');
--> SELECT public.inbox_set_flag('channel:ios_share', 'on', 'operator', 'stage4_everyone');

-- ── STAGE 5: auto-filing, last, beta first (also needs the benchmark thresholds, D6, and each user's opt-in) ───────
--> SELECT public.inbox_set_flag('auto_file', 'beta', 'operator', 'stage5_autofile');
-- After a clean week for beta users:
--> SELECT public.inbox_set_flag('auto_file', 'on', 'operator', 'stage5_autofile');

-- ── ROLLBACK, most severe first ───────────────────────────────────────────────────────────────────────────────────
-- Auto-filing off, and pull back what it approved but no device has claimed yet:
--> SELECT public.inbox_set_flag('auto_file', 'off', 'operator', 'rollback_autofile');
--> SELECT public.inbox_recall_auto_approved('operator', 'rollback_autofile');
-- AI off everywhere, instantly (deterministic work and review go on):
--> SELECT public.inbox_set_breaker(true, 'operator', 'rollback_ai');
--> SELECT public.inbox_set_flag('ai', 'off', 'operator', 'rollback_ai');
-- One domain review-only, or one channel refused:
--> SELECT public.inbox_set_flag('pause:booking', 'on', 'operator', 'rollback_domain');
--> SELECT public.inbox_set_flag('channel:ios_share', 'off', 'operator', 'rollback_channel');
-- Everything (the whole inbox refuses new captures; existing features are untouched):
--> SELECT public.inbox_set_flag('ingest', 'off', 'operator', 'rollback_all');
-- Close the breaker again once the cause is fixed:
--> SELECT public.inbox_set_breaker(false, 'operator', 'resolved');

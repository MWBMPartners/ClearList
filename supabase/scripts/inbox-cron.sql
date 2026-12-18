-- Smart Inbox schedules (pg_cron and pg_net). CONTRACT.md section 13 and 16.4; BLOCKERS.md B6 item 4.
--
-- Run as postgres, after the inbox migrations, pg_cron and pg_net are enabled, and the Vault secrets exist:
--   inbox_worker_url    the full URL of the inbox-worker function (https://<ref>.supabase.co/functions/v1/inbox-worker)
--   inbox_cron_secret   the same value as the function secret INBOX_CRON_SECRET: the cron lanes' own secret, which may
--                       start every mode (S1-M2 step 3)
--   inbox_worker_secret the same value as the function secret INBOX_WORKER_SECRET: the kick secret inbox-ingest and
--                       inbox-api hold. Once INBOX_CRON_SECRET is set on the worker it starts 'instant' passes only. Until
--                       inbox_cron_secret exists the kick function falls back to this one, so the old single secret
--                       keeps working while you roll the two out.
-- The jobs never contain any value: the kick function reads them from vault.decrypted_secrets at run time and does
-- nothing while the URL or both secrets are missing. Create the Vault secrets with the dashboard (Project settings, Vault) or
-- supabase/scripts/inbox-rollout.md section "Secrets"; this file creates no secret and holds no value.
--
-- Idempotent: each job is unscheduled by name and scheduled again, so running it twice leaves exactly one of each.
-- Jobs:
--   inbox-sweep                  every minute      SELECT public.inbox_sweep()                         recover expired leases
--   inbox-worker-instant         every minute      kick 'instant'                                      worker kick (only when a job is ready)
--   inbox-worker-batch-submit    01:00 UTC         kick 'batch-submit'                                 the overnight batch
--   inbox-worker-batch-poll      every 15 minutes  kick 'batch-poll'                                   finish submitted batches
--   clearlist-inbox-retention    :23 every hour    SELECT public.inbox_retention_purge()               retention and the storage purge queue
--   clearlist-inbox-rules-sweep  03:17 UTC daily   SELECT public.inbox_rules_sweep()                   learned-rule expiry
--
-- The pg_net jobs are scheduled only where pg_net exists; every job only where pg_cron exists (elsewhere this file
-- does nothing, so it parses on any Postgres).

-- ── SCHEDULE ────────────────────────────────────────────────────────────────
DO $schedule$
DECLARE
  v_job record;
  v_net boolean := to_regprocedure('net.http_post(text,jsonb,jsonb,jsonb,integer)') IS NOT NULL;
BEGIN
  IF to_regprocedure('cron.schedule(text,text,text)') IS NULL THEN
    RAISE NOTICE 'pg_cron is not enabled: nothing scheduled';
    RETURN;
  END IF;
  IF NOT v_net THEN
    RAISE NOTICE 'pg_net is not enabled: the worker kicks are not scheduled (the sweep and retention are)';
  END IF;
  FOR v_job IN SELECT * FROM (VALUES
      ('inbox-sweep', '* * * * *', 'SELECT public.inbox_sweep()', false),
      ('inbox-worker-instant', '* * * * *', 'SELECT public.clearlist_inbox_kick(''instant'')', true),
      ('inbox-worker-batch-submit', '0 1 * * *', 'SELECT public.clearlist_inbox_kick(''batch-submit'')', true),
      ('inbox-worker-batch-poll', '*/15 * * * *', 'SELECT public.clearlist_inbox_kick(''batch-poll'')', true),
      ('clearlist-inbox-retention', '23 * * * *', 'SELECT public.inbox_retention_purge()', false),
      ('clearlist-inbox-rules-sweep', '17 3 * * *', 'SELECT public.inbox_rules_sweep()', false)) AS j(name, schedule, command, needs_net)
  LOOP
    CONTINUE WHEN v_job.needs_net AND NOT v_net;
    EXECUTE 'SELECT cron.unschedule(j.jobid) FROM cron.job j WHERE j.jobname = $1' USING v_job.name;
    EXECUTE 'SELECT cron.schedule($1, $2, $3)' USING v_job.name, v_job.schedule, v_job.command;
  END LOOP;
END
$schedule$;

-- Read-only: what is scheduled now, and which Vault secret NAMES exist (never values).
-- SELECT jobname, schedule, active FROM cron.job WHERE jobname LIKE 'inbox-%' OR jobname LIKE 'clearlist-inbox-%' ORDER BY jobname;
-- SELECT name FROM vault.secrets WHERE name IN ('inbox_worker_url', 'inbox_cron_secret', 'inbox_worker_secret');

-- ── UNSCHEDULE (rollback). Remove the "--> " prefix from the block below and run it. Safe to run twice. ──────────
--> DO $unschedule$
--> DECLARE
--> v_name text;
--> BEGIN
--> IF to_regprocedure('cron.unschedule(bigint)') IS NULL THEN
--> RAISE NOTICE 'pg_cron is not enabled: nothing to unschedule';
--> RETURN;
--> END IF;
--> FOREACH v_name IN ARRAY ARRAY['inbox-sweep', 'inbox-worker-instant', 'inbox-worker-batch-submit', 'inbox-worker-batch-poll',
--> 'clearlist-inbox-retention', 'clearlist-inbox-rules-sweep'] LOOP
--> EXECUTE 'SELECT cron.unschedule(j.jobid) FROM cron.job j WHERE j.jobname = $1' USING v_name;
--> END LOOP;
--> END
--> $unschedule$;
-- The 'clearlist_inbox_schedule()' call in the queue migration re-creates the first four jobs; running this file's
-- SCHEDULE block again re-creates all six.

-- Purge clearlist_api_usage rows older than 90 days.
--
-- The 90-day period is confirmed 28 Nov 2026 (relayed by the Eng Lead).
-- Until this migration the purge was only a comment in 001_clearlist_schema.sql.
-- The live project has neither pg_cron nor a cron schema: creating the
-- extension creates that schema. Nothing here is applied until Xavier runs
-- the rollout.
--
-- Idempotent. `create extension if not exists` does nothing once pg_cron is
-- installed. The guard refuses to schedule if that still left no extension.
-- An existing job of each name is unscheduled, then scheduled again, so a
-- second apply leaves one of each. Usage rows go at 03:00 UTC. cron run
-- history is not cleaned by pg_cron itself, so a second job deletes
-- cron.job_run_details older than 7 days at 03:30 UTC.

create extension if not exists pg_cron;

DO $guard$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_cron')
     AND NOT EXISTS (
       SELECT 1 FROM pg_proc p
       JOIN pg_namespace n ON n.oid = p.pronamespace
       WHERE n.nspname = 'cron' AND p.proname = 'schedule'
     ) THEN
    RAISE EXCEPTION 'pg_cron is required to schedule clearlist_api_usage retention';
  END IF;
END
$guard$;

-- The purge filters on called_at alone. The indexes already on this table
-- lead with user_id, so they do not serve a table-wide age delete.
CREATE INDEX IF NOT EXISTS idx_clearlist_api_usage_called_at
  ON public.clearlist_api_usage (called_at);

SELECT cron.unschedule(jobid) FROM cron.job WHERE jobname = 'cleanup-api-usage';
SELECT cron.schedule(
  'cleanup-api-usage',
  '0 3 * * *',
  $$DELETE FROM public.clearlist_api_usage WHERE called_at < now() - interval '90 days'$$
);

SELECT cron.unschedule(jobid) FROM cron.job WHERE jobname = 'cleanup-cron-run-details';
SELECT cron.schedule(
  'cleanup-cron-run-details',
  '30 3 * * *',
  $$DELETE FROM cron.job_run_details WHERE end_time < now() - interval '7 days'$$
);

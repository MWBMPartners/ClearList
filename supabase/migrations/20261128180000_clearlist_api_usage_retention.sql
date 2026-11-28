-- Purge clearlist_api_usage rows older than 90 days.
--
-- The 90-day period was relayed as the owner's decision of 28 November 2026
-- and still needs his confirmation. Until this migration the purge was only a
-- comment in 001_clearlist_schema.sql. The live project has neither pg_cron
-- nor a cron schema: creating the extension creates that schema.
--
-- Idempotent. `create extension if not exists` does nothing once pg_cron is
-- installed. An existing job of this name is unscheduled, then scheduled
-- again, so a second apply leaves one job. The daily run is 03:00 UTC.

create extension if not exists pg_cron;

-- The purge filters on called_at alone. The indexes already on this table
-- lead with user_id, so they do not serve a table-wide age delete.
CREATE INDEX IF NOT EXISTS idx_clearlist_api_usage_called_at
  ON public.clearlist_api_usage (called_at);

SELECT cron.unschedule(jobid)
FROM cron.job
WHERE jobname = 'cleanup-api-usage';

SELECT cron.schedule(
  'cleanup-api-usage',
  '0 3 * * *',
  $$DELETE FROM public.clearlist_api_usage WHERE called_at < now() - interval '90 days'$$
);

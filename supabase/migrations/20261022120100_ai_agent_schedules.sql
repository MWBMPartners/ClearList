-- Schedules for the AI agent queue (20261022120000_ai_agents):
--   * every 10 minutes, hand back items an agent claimed over 30 minutes ago
--     (it disconnected mid-task) so a list can't get stuck;
--   * every minute, send push notifications and Slack posts that waited out
--     their one-minute gap.
-- pg_net carries the database's nudges to ai-notify and notify-slack.
--
-- Both extensions ship with Supabase but weren't installed on this project.
-- Where they aren't available at all (local PGlite tests) this does nothing:
-- the queue works without them; only the sweeper's schedule, push
-- notifications and Slack posts need them.

DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'pg_net') THEN
    CREATE EXTENSION IF NOT EXISTS pg_net WITH SCHEMA extensions;
  ELSE
    RAISE NOTICE 'pg_net is not available: AI push notifications and the Slack bridge will not send';
  END IF;

  IF EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'pg_cron') THEN
    CREATE EXTENSION IF NOT EXISTS pg_cron WITH SCHEMA pg_catalog;
    -- Re-running with the same job name replaces the job.
    PERFORM cron.schedule('clearlist-ai-sweeper', '*/10 * * * *', 'SELECT public.ai_sweep_stale_items()');
    PERFORM cron.schedule('clearlist-ai-flush', '* * * * *', 'SELECT public.ai_notify_flush(), public.ai_slack_flush()');
  ELSE
    RAISE NOTICE 'pg_cron is not available: run SELECT public.ai_sweep_stale_items() on a schedule some other way';
  END IF;
END $$;

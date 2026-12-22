-- A capture that waits because AI is stopped says so.
--
-- While AI is paused for everyone (the breaker, the provider's account, the 'ai' flag, a product-wide cap) the worker
-- defers the job and the import goes back to 'queued', which a phone shows as "Queued" with no word of why or for how
-- long. inbox_defer_job now also sets the import's last_error to 'ai_paused' for those reasons (a code the phones already
-- receive and, for a queued row, ignore), and clears that code when the job is deferred for anything else. Nothing else
-- changes: the released app shows "Queued" as before.
--
-- Edited where it stands, so what other migrations made of the function is kept; a missing anchor stops the migration.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.inbox_defer_job(uuid, uuid, text, integer)'::regprocedure);
  v_anchor text := $a$UPDATE public.inbox_imports i SET status = 'queued' WHERE i.id = v_job.import_id AND i.status = 'processing';$a$;
BEGIN
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'inbox_defer_job has changed: set the paused reason by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor,
    $a$UPDATE public.inbox_imports i SET status = 'queued',
    last_error = CASE WHEN p_reason IN ('breaker_open', 'provider_account', 'ai_disabled', 'global_daily_cap', 'global_monthly_cap') THEN 'ai_paused'
                      ELSE NULLIF(i.last_error, 'ai_paused') END
  WHERE i.id = v_job.import_id AND i.status = 'processing';$a$);
END $$;

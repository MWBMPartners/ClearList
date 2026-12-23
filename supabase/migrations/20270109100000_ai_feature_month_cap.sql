-- A feature's own cap for the calendar month, for everybody together.
--
-- clearlist_ai_feature_limits caps what one person may cost in a month and what the whole feature may cost in a day. The
-- owner's limit for Ask is a sum for the month (23 December 2026), and a day's cap can't stand in for it: a 31st of it a day would
-- stop a busy day early, and the whole of it a day would allow thirty times as much. monthly_total_cap_pence is that sum,
-- checked before every call with the call's highest price added, as the day's is. NULL, which every row gets here, means the
-- feature has no month's cap of its own: the product-wide caps in clearlist_inbox_ops still hold for it.
--
-- Turns nothing on. Needs 20261224100000_ai_gateway_ledger.
ALTER TABLE public.clearlist_ai_feature_limits ADD COLUMN monthly_total_cap_pence integer
  CONSTRAINT clearlist_ai_feature_limits_month_cap_range CHECK (monthly_total_cap_pence >= 0);

-- Edited where it stands, so what other migrations made of the function is kept; a missing anchor stops the migration.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_ai_feature_refusal(public.clearlist_ai_tasks, text, bigint)'::regprocedure);
  v_anchor text := $a$    RETURN 'feature_daily_cap';
$a$;
BEGIN
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_ai_feature_refusal has changed: add the month''s cap by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, v_anchor || $a$  ELSIF (SELECT COALESCE(sum(CASE WHEN s.state = 'pending' THEN greatest(s.max_cost_micro_usd, s.cost_micro_usd) ELSE s.cost_micro_usd END), 0)
         FROM public.clearlist_ai_spend s WHERE s.feature = p_task.feature AND s.at >= date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC')
        + p_max_cost_micro_usd > public.clearlist_ai_pence_micro_usd(v_limits.monthly_total_cap_pence) THEN
    RETURN 'feature_monthly_cap';
$a$);
END $$;

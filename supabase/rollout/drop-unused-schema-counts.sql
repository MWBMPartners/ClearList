-- Read-only pre-push evidence for 20260927200000_drop_unused_legacy_schema.
-- One row per table the migration drops: exact row count and latest write.
-- ROLLOUT.md saves this before the export and re-runs it immediately before
-- the push; the two outputs must be identical. Views hold no rows.
BEGIN TRANSACTION READ ONLY;
-- A role subject to RLS would see (and pg_dump would export) filtered rows.
DO $$ BEGIN
  IF NOT (SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user) THEN
    RAISE EXCEPTION 'Role % is subject to RLS: connect as postgres for exact counts and export', current_user;
  END IF;
END $$;
SELECT tbl, row_count, last_write FROM (
  SELECT 'budget_history' AS tbl, count(*) AS row_count, max(created_at) AS last_write FROM public.budget_history
  UNION ALL SELECT 'frequently_bought_together', count(*), max(updated_at) FROM public.frequently_bought_together
  UNION ALL SELECT 'household_members', count(*), max(created_at) FROM public.household_members
  UNION ALL SELECT 'item_variants', count(*), max(updated_at) FROM public.item_variants
  UNION ALL SELECT 'purchase_history', count(*), max(greatest(created_at, updated_at, deleted_at)) FROM public.purchase_history
  UNION ALL SELECT 'purchase_items', count(*), max(updated_at) FROM public.purchase_items
  UNION ALL SELECT 'receipt_scan_log', count(*), max(created_at) FROM public.receipt_scan_log
  UNION ALL SELECT 'recipe_saves', count(*), max(saved_at) FROM public.recipe_saves
  UNION ALL SELECT 'shared_item_comments', count(*), max(created_at) FROM public.shared_item_comments
  UNION ALL SELECT 'shared_list_activity', count(*), max(created_at) FROM public.shared_list_activity
  UNION ALL SELECT 'shared_list_presence', count(*), max(last_seen_at) FROM public.shared_list_presence
  UNION ALL SELECT 'shared_list_spending', count(*), max(updated_at) FROM public.shared_list_spending
  UNION ALL SELECT 'shared_lists', count(*), max(greatest(invited_at, accepted_at, declined_at, last_resent_at)) FROM public.shared_lists
) counts ORDER BY tbl;
COMMIT;

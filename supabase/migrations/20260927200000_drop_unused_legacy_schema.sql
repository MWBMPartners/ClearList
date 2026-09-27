-- Drop legacy tables and views that nothing uses (owner-approved 2026-09-27).
--
-- Evidence (see BACKEND_REVIEW.md): no reference in the current Swift app,
-- the build-15 archive binaries, supabase/functions, web or proxy. The legacy
-- collaboration tables (shared_lists and friends, household_members) lost
-- their last main-line Swift caller in 2795e0b (2026-06-11, replaced by
-- list_shares); purchase_history's only writer (backupReceipt) never had a
-- call site and was deleted in cycle 2. After the earlier pending patches no
-- function body, no policy on a kept table and no realtime publication
-- references them. The only catalog dependents are the objects dropped here.
--
-- ROLLOUT.md makes a row export of every table below a mandatory pre-push
-- step. Explicit per-object drops, no CASCADE: an unexpected live dependency
-- (a view, policy or FK added outside migrations) stops the migration instead
-- of silently removing something else.

-- 1. Views first: all read purchase_items/purchase_history (security_invoker).
DROP VIEW IF EXISTS public.item_purchase_frequency;
DROP VIEW IF EXISTS public.item_store_prices;
DROP VIEW IF EXISTS public.monthly_item_prices;
DROP VIEW IF EXISTS public.user_spending_summary;
DROP VIEW IF EXISTS public.user_top_items;

-- 2. Legacy collaboration. The "read" policies on these five tables query
--    shared_lists, so they go before it.
DROP TABLE IF EXISTS public.household_members;
DROP TABLE IF EXISTS public.shared_item_comments;
DROP TABLE IF EXISTS public.shared_list_activity;
DROP TABLE IF EXISTS public.shared_list_presence;
DROP TABLE IF EXISTS public.shared_list_spending;
DROP TABLE IF EXISTS public.shared_lists;

-- 3. Receipt backup: purchase_items references purchase_history.
DROP TABLE IF EXISTS public.purchase_items;
DROP TABLE IF EXISTS public.purchase_history;

-- 4. Standalone per-user caches and logs.
DROP TABLE IF EXISTS public.budget_history;
DROP TABLE IF EXISTS public.frequently_bought_together;
DROP TABLE IF EXISTS public.item_variants;
DROP TABLE IF EXISTS public.receipt_scan_log;
DROP TABLE IF EXISTS public.recipe_saves;

-- 5. recipe_saves' AFTER INSERT/DELETE trigger function (maintained
--    recipes.save_count). Its only trigger went with the table; recipes and
--    the save_count column the app decodes stay.
DROP FUNCTION IF EXISTS public.sync_recipe_save_count();

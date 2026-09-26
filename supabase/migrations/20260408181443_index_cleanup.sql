-- Applied to production directly; recovered from supabase_migrations.schema_migrations.
-- Drop 36 indexes that pg_stat_user_indexes reports as never scanned. They
-- still cost write amplification on INSERT/UPDATE. They can always be
-- recreated if a future query plan needs them.
DROP INDEX IF EXISTS public.idx_grocery_lists_user_id;
DROP INDEX IF EXISTS public.idx_grocery_lists_list_type;
DROP INDEX IF EXISTS public.idx_grocery_lists_deleted;
DROP INDEX IF EXISTS public.idx_list_items_list_id;
DROP INDEX IF EXISTS public.idx_list_items_user_id;
DROP INDEX IF EXISTS public.idx_list_items_name_trgm;
DROP INDEX IF EXISTS public.idx_purchase_history_user_id;
DROP INDEX IF EXISTS public.idx_purchase_history_date;
DROP INDEX IF EXISTS public.idx_purchase_history_store;
DROP INDEX IF EXISTS public.idx_purchase_items_receipt_id;
DROP INDEX IF EXISTS public.idx_purchase_items_user_id;
DROP INDEX IF EXISTS public.idx_purchase_items_norm_name;
DROP INDEX IF EXISTS public.idx_purchase_items_norm_trgm;
DROP INDEX IF EXISTS public.idx_item_variants_user_norm;
DROP INDEX IF EXISTS public.idx_budget_history_list_id;
DROP INDEX IF EXISTS public.idx_fbt_user_item_a;
DROP INDEX IF EXISTS public.idx_fbt_user_item_b;
DROP INDEX IF EXISTS public.idx_recipes_author_id;
DROP INDEX IF EXISTS public.idx_recipes_share_code;
DROP INDEX IF EXISTS public.idx_recipes_public;
DROP INDEX IF EXISTS public.idx_recipes_title_trgm;
DROP INDEX IF EXISTS public.idx_recipes_tags;
DROP INDEX IF EXISTS public.idx_recipe_ingredients_recipe_id;
DROP INDEX IF EXISTS public.idx_recipe_imports_recipe_id;
DROP INDEX IF EXISTS public.idx_recipe_imports_user_id;
DROP INDEX IF EXISTS public.idx_recipe_saves_recipe_id;
DROP INDEX IF EXISTS public.idx_recipe_saves_user_id;
DROP INDEX IF EXISTS public.idx_shared_lists_list_id;
DROP INDEX IF EXISTS public.idx_shared_lists_collaborator_id;
DROP INDEX IF EXISTS public.idx_api_usage_user_recent;
DROP INDEX IF EXISTS public.idx_shared_activity_list_id;
DROP INDEX IF EXISTS public.idx_presence_list_id;
DROP INDEX IF EXISTS public.idx_item_comments_item;
DROP INDEX IF EXISTS public.idx_item_comments_list;
DROP INDEX IF EXISTS public.idx_scan_log_user_recent;
DROP INDEX IF EXISTS public.idx_scan_log_device_recent;

-- Add covering indexes for foreign keys without one. CASCADE deletes and
-- joins on these columns can otherwise force sequential scans.
CREATE INDEX IF NOT EXISTS idx_budget_history_user_id            ON public.budget_history(user_id);
CREATE INDEX IF NOT EXISTS idx_list_activity_list_id             ON public.list_activity(list_id);
CREATE INDEX IF NOT EXISTS idx_list_activity_user_id             ON public.list_activity(user_id);
CREATE INDEX IF NOT EXISTS idx_list_shares_user_id               ON public.list_shares(user_id);
CREATE INDEX IF NOT EXISTS idx_purchase_history_linked_list_id   ON public.purchase_history(linked_list_id);
CREATE INDEX IF NOT EXISTS idx_recipe_imports_list_id            ON public.recipe_imports(list_id);
CREATE INDEX IF NOT EXISTS idx_share_invites_invited_by          ON public.share_invites(invited_by);
CREATE INDEX IF NOT EXISTS idx_share_invites_list_id             ON public.share_invites(list_id);
CREATE INDEX IF NOT EXISTS idx_share_invites_used_by             ON public.share_invites(used_by);
CREATE INDEX IF NOT EXISTS idx_shared_item_comments_user_id      ON public.shared_item_comments(user_id);
CREATE INDEX IF NOT EXISTS idx_shared_list_activity_user_id      ON public.shared_list_activity(user_id);
CREATE INDEX IF NOT EXISTS idx_shared_list_presence_user_id      ON public.shared_list_presence(user_id);
CREATE INDEX IF NOT EXISTS idx_shared_list_spending_user_id      ON public.shared_list_spending(user_id);
CREATE INDEX IF NOT EXISTS idx_shared_lists_owner_id             ON public.shared_lists(owner_id);

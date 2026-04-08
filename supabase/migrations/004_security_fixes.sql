-- =============================================================================
-- 004_security_fixes.sql
-- Applied: 2026-04-08 via Supabase MCP
--
-- Resolves all ERROR-level findings from the Supabase security advisor:
--   - 5 views were created with the implicit SECURITY DEFINER property,
--     which bypasses RLS and let any authenticated user read every other
--     user's purchase data. ALTER VIEW ... SET (security_invoker = true)
--     forces the views to evaluate RLS as the calling user.
--
--   - 6 functions had a mutable search_path, exposing them to search_path
--     hijacking when invoked under SECURITY DEFINER triggers.
--     ALTER FUNCTION ... SET search_path = public, pg_temp pins it.
-- =============================================================================

ALTER VIEW public.item_purchase_frequency SET (security_invoker = true);
ALTER VIEW public.user_spending_summary  SET (security_invoker = true);
ALTER VIEW public.monthly_item_prices    SET (security_invoker = true);
ALTER VIEW public.user_top_items         SET (security_invoker = true);
ALTER VIEW public.item_store_prices      SET (security_invoker = true);

ALTER FUNCTION public.set_updated_at()                              SET search_path = public, pg_temp;
ALTER FUNCTION public.create_updated_at_trigger(text)                SET search_path = public, pg_temp;
ALTER FUNCTION public.increment_recipe_import_count()                SET search_path = public, pg_temp;
ALTER FUNCTION public.sync_recipe_save_count()                       SET search_path = public, pg_temp;
ALTER FUNCTION public.check_scan_rate_limit(uuid, text, integer)     SET search_path = public, pg_temp;
ALTER FUNCTION public.accept_invite(text)                            SET search_path = public, pg_temp;

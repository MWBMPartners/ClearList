-- Applied to production directly; recovered from supabase_migrations.schema_migrations.
ALTER VIEW public.item_purchase_frequency SET (security_invoker = true);
ALTER VIEW public.user_spending_summary  SET (security_invoker = true);
ALTER VIEW public.monthly_item_prices    SET (security_invoker = true);
ALTER VIEW public.user_top_items         SET (security_invoker = true);
ALTER VIEW public.item_store_prices      SET (security_invoker = true);

ALTER FUNCTION public.set_updated_at()                                              SET search_path = public, pg_temp;
ALTER FUNCTION public.create_updated_at_trigger(text)                                SET search_path = public, pg_temp;
ALTER FUNCTION public.increment_recipe_import_count()                                SET search_path = public, pg_temp;
ALTER FUNCTION public.sync_recipe_save_count()                                       SET search_path = public, pg_temp;
ALTER FUNCTION public.check_scan_rate_limit(uuid, text, integer)                     SET search_path = public, pg_temp;
ALTER FUNCTION public.accept_invite(text)                                            SET search_path = public, pg_temp;

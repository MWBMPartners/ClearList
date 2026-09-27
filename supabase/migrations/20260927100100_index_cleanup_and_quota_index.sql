-- Each dropped index is a left prefix of another index on the same table:
--   idx_list_items_list_id    <- idx_list_items_list_updated (list_id, updated_at)
--   idx_list_activity_list_id <- idx_list_activity_list_created (list_id, created_at DESC)
--   idx_list_shares_list      <- list_shares_list_id_user_id_key (list_id, user_id)
-- They only add write cost; FK and list_id lookups use the composite indexes.
DROP INDEX IF EXISTS public.idx_list_items_list_id;
DROP INDEX IF EXISTS public.idx_list_activity_list_id;
DROP INDEX IF EXISTS public.idx_list_shares_list;

-- reserve_receipt_scan_attempt counts a user's rolling 24-hour window on every
-- receipt request. (user_id, called_at) serves that range and the FK/owner
-- lookups that the user_id-only index served.
CREATE INDEX IF NOT EXISTS idx_clearlist_api_usage_user_called
  ON public.clearlist_api_usage (user_id, called_at);
DROP INDEX IF EXISTS public.idx_clearlist_api_usage_user_id;

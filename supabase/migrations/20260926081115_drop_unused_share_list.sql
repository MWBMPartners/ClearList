-- share_list(uuid) has no caller in the app, website or Edge functions (the
-- app bootstraps ownership through the "list_shares: owner bootstrap" policy).
-- Its SECURITY DEFINER body inserted grocery_lists rows and could claim owner
-- membership of another user's soft-deleted list. Remove it instead of
-- patching a dead RPC. Not yet applied anywhere; never applied under this name.
DROP FUNCTION IF EXISTS public.share_list(uuid);

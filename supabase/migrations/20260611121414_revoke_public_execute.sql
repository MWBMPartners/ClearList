-- =============================================================================
-- 011 — Complete the EXECUTE lockdown from 010
-- =============================================================================
--
-- 010 revoked EXECUTE from `anon`, but Postgres grants EXECUTE to PUBLIC at
-- function creation, and privileges resolve through PUBLIC — so anon could
-- still call the sharing RPCs (verified via has_function_privilege in the
-- post-010 test). This migration revokes PUBLIC and re-grants explicitly to
-- the roles that should hold EXECUTE.
--
--   accept_invite / preview_invite / set_display_name → authenticated (API)
--   is_list_owner / is_list_member / has_list_role    → authenticated
--     (RLS policies evaluate these as the querying role)
--   service_role keeps EXECUTE everywhere (edge functions / admin).
-- =============================================================================

REVOKE EXECUTE ON FUNCTION public.accept_invite(text) FROM PUBLIC;
GRANT  EXECUTE ON FUNCTION public.accept_invite(text) TO authenticated, service_role;

REVOKE EXECUTE ON FUNCTION public.preview_invite(text) FROM PUBLIC;
GRANT  EXECUTE ON FUNCTION public.preview_invite(text) TO authenticated, service_role;

REVOKE EXECUTE ON FUNCTION public.set_display_name(text) FROM PUBLIC;
GRANT  EXECUTE ON FUNCTION public.set_display_name(text) TO authenticated, service_role;

REVOKE EXECUTE ON FUNCTION public.is_list_owner(uuid, uuid)         FROM PUBLIC;
REVOKE EXECUTE ON FUNCTION public.is_list_member(uuid, uuid)        FROM PUBLIC;
REVOKE EXECUTE ON FUNCTION public.has_list_role(uuid, uuid, text[]) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION
  public.is_list_owner(uuid, uuid),
  public.is_list_member(uuid, uuid),
  public.has_list_role(uuid, uuid, text[])
TO authenticated, service_role;

-- =============================================================================
-- 014 — Let the website preview an invite before the recipient signs in
-- =============================================================================
--
-- preview_invite is SECURITY DEFINER and returns only the list name, emoji,
-- inviter, item count, and role. The token is the secret (single-use, 7-day).
-- Migration 010 revoked anon on purpose and noted it can be re-granted when a
-- pre-sign-in preview ships. The clearl1st.mwbm.io join page is that screen.
--
-- accept_invite stays authenticated-only. Joining still requires an account.
-- =============================================================================

GRANT EXECUTE ON FUNCTION public.preview_invite(text) TO anon;

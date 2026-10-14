-- Strengthen the server-side fallback entropy for share-invite tokens.
--
-- The `token` column default minted only 8 random bytes (64 bits). In practice
-- the app always supplies its own 122-bit token (UUID), so real invites were
-- already strong — but the default is the fallback for any insert that omits a
-- token, and bearer secrets should be 128-bit. This raises the default to 16
-- random bytes (128 bits). Tokens are hashed, single-use, and 7-day-expiring
-- (see earlier hardening migrations), so this is defense-in-depth, not a fix for
-- an exploitable gap.
--
-- Client-compatible: existing apps keep sending their own token; this only
-- changes what the server generates when none is provided.

ALTER TABLE public.share_invites
  ALTER COLUMN token SET DEFAULT encode(extensions.gen_random_bytes(16), 'hex');

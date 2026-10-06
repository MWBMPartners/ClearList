-- Invite expiry is computed by the server (R2-J3-13). Clients sent
-- expires_at from the device clock, so a wrong clock minted links that were
-- already expired or lasted far longer than the 7 days the app promises; the
-- column default (48 hours) also disagreed with the app.
--
-- Client-compatible: current apps keep sending expires_at and the trigger
-- replaces it on INSERT by a client role; once deployed every new link lasts
-- exactly 7 days from the server's clock. Service-role/administrative inserts
-- keep an explicit value (tests and support tooling create expired invites).

ALTER TABLE public.share_invites
  ALTER COLUMN expires_at SET DEFAULT (now() + interval '7 days');

CREATE OR REPLACE FUNCTION public.share_invites_server_expiry()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = public, pg_temp
AS $$
BEGIN
  IF current_user IN ('anon', 'authenticated') OR NEW.expires_at IS NULL THEN
    NEW.expires_at := now() + interval '7 days';
  END IF;
  RETURN NEW;
END;
$$;

REVOKE ALL ON FUNCTION public.share_invites_server_expiry() FROM PUBLIC, anon, authenticated;

DROP TRIGGER IF EXISTS share_invites_server_expiry ON public.share_invites;
CREATE TRIGGER share_invites_server_expiry
  BEFORE INSERT ON public.share_invites
  FOR EACH ROW
  EXECUTE FUNCTION public.share_invites_server_expiry();

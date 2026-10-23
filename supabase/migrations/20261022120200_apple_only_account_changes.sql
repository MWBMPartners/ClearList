-- ClearList accounts sign in with Apple only: the app and the website offer
-- nothing else, and no account has a password.
--
-- A connected AI app holds a real Supabase Auth token for its person, and
-- Supabase Auth accepts it on its own account endpoints (PUT /auth/v1/user
-- needs only a valid token; asking for reauthentication only starts once a
-- session is a day old). An app could add a password, or move the account to
-- an email address it controls and link its own Apple ID through it, then
-- sign in normally: a full session, outside every rule for AI tokens. So no
-- account may gain a password, or start an email or phone change, whoever
-- asks. Supabase Auth then answers "Database error updating user".
--
-- Turning on email or phone sign-in later starts with dropping this.
-- Undo: DROP TRIGGER clearlist_apple_only_account_changes ON auth.users;
--       DROP FUNCTION public.clearlist_apple_only_account_changes();

CREATE FUNCTION public.clearlist_apple_only_account_changes() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF coalesce(NEW.encrypted_password, '') <> ''
     AND (TG_OP = 'INSERT' OR NEW.encrypted_password IS DISTINCT FROM OLD.encrypted_password) THEN
    RAISE EXCEPTION 'ClearList accounts sign in with Apple, so they can''t have a password' USING ERRCODE = '42501';
  END IF;
  IF coalesce(NEW.email_change, '') <> ''
     AND (TG_OP = 'INSERT' OR NEW.email_change IS DISTINCT FROM OLD.email_change) THEN
    RAISE EXCEPTION 'ClearList accounts take their email address from Apple, so it can''t be changed' USING ERRCODE = '42501';
  END IF;
  IF coalesce(NEW.phone_change, '') <> ''
     AND (TG_OP = 'INSERT' OR NEW.phone_change IS DISTINCT FROM OLD.phone_change) THEN
    RAISE EXCEPTION 'ClearList accounts sign in with Apple, so they can''t add a phone number' USING ERRCODE = '42501';
  END IF;
  RETURN NEW;
END;
$$;
-- Firing a trigger doesn't check EXECUTE, and no client should call it.
REVOKE ALL ON FUNCTION public.clearlist_apple_only_account_changes() FROM PUBLIC, anon, authenticated;

-- On Supabase (where supabase_auth_admin exists) the trigger is always
-- created, so a changed auth.users fails this migration rather than leaving
-- accounts unguarded. Test databases without those columns skip it.
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'supabase_auth_admin')
     OR (SELECT count(*) FROM information_schema.columns WHERE table_schema = 'auth' AND table_name = 'users'
           AND column_name IN ('encrypted_password', 'email_change', 'phone_change')) = 3 THEN
    CREATE TRIGGER clearlist_apple_only_account_changes
      BEFORE INSERT OR UPDATE OF encrypted_password, email_change, phone_change ON auth.users
      FOR EACH ROW EXECUTE FUNCTION public.clearlist_apple_only_account_changes();
  END IF;
END $$;

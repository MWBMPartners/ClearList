-- Applied to production directly; recovered from supabase_migrations.schema_migrations.
-- 015 invite acceptance guards
ALTER TABLE public.share_invites
  ADD COLUMN IF NOT EXISTS token_hash text,
  ADD COLUMN IF NOT EXISTS revoked_at timestamptz,
  ADD COLUMN IF NOT EXISTS use_count integer NOT NULL DEFAULT 0,
  ADD COLUMN IF NOT EXISTS max_uses integer NOT NULL DEFAULT 1;

UPDATE public.share_invites
SET token_hash = encode(extensions.digest(trim(token), 'sha256'), 'hex')
WHERE token_hash IS NULL;

UPDATE public.share_invites
SET use_count = 1
WHERE used_by IS NOT NULL AND use_count = 0;

ALTER TABLE public.share_invites
  ALTER COLUMN token_hash SET NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS share_invites_token_hash_key
  ON public.share_invites (token_hash);

DO $$ BEGIN
  ALTER TABLE public.share_invites
    ADD CONSTRAINT share_invites_max_uses_check CHECK (max_uses >= 1);
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  ALTER TABLE public.share_invites
    ADD CONSTRAINT share_invites_use_count_check CHECK (use_count >= 0);
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

CREATE OR REPLACE FUNCTION public.share_invites_before_write()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = public, pg_temp
AS $$
BEGIN
  IF NEW.max_uses IS NULL OR NEW.max_uses < 1 THEN
    NEW.max_uses := 1;
  END IF;
  IF NEW.use_count IS NULL OR NEW.use_count < 0 THEN
    NEW.use_count := 0;
  END IF;
  IF NEW.token IS NULL OR length(trim(NEW.token)) = 0 THEN
    RAISE EXCEPTION 'Invite token is required';
  END IF;
  NEW.token := trim(NEW.token);
  NEW.token_hash := encode(extensions.digest(NEW.token, 'sha256'), 'hex');
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS share_invites_before_write ON public.share_invites;
CREATE TRIGGER share_invites_before_write
  BEFORE INSERT OR UPDATE OF token, max_uses, use_count
  ON public.share_invites
  FOR EACH ROW
  EXECUTE FUNCTION public.share_invites_before_write();

REVOKE ALL ON FUNCTION public.share_invites_before_write() FROM PUBLIC, anon, authenticated;

DROP POLICY IF EXISTS "share_invites: owner update" ON public.share_invites;
CREATE POLICY "share_invites: owner update" ON public.share_invites
  FOR UPDATE
  USING (public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner']))
  WITH CHECK (public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner']));


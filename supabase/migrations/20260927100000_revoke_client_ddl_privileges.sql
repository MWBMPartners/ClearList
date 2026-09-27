-- Clients must only reach public tables through RLS-governed DML.
--
-- create_updated_at_trigger(text) is a schema-setup macro from 001 with
-- invoker rights. Supabase's default grants gave anon/authenticated EXECUTE
-- on it plus TRIGGER on every public table, so any caller could attach a
-- set_updated_at trigger through PostgREST, e.g. to share_invites (no
-- updated_at column), making every accept_invite fail. Nothing calls it at
-- runtime.
DROP FUNCTION IF EXISTS public.create_updated_at_trigger(text);

-- DDL-adjacent table privileges, on existing and future postgres-owned tables.
-- (TRUNCATE also bypasses RLS.) service_role keeps its grants.
REVOKE TRIGGER, TRUNCATE, REFERENCES ON ALL TABLES IN SCHEMA public FROM anon, authenticated;
ALTER DEFAULT PRIVILEGES FOR ROLE postgres IN SCHEMA public
  REVOKE TRIGGER, TRUNCATE, REFERENCES ON TABLES FROM anon, authenticated;

-- Trigger functions are never called by clients, and firing a trigger does
-- not check EXECUTE. Without EXECUTE a client also cannot attach them.
REVOKE ALL ON FUNCTION public.set_updated_at(), public.clearlist_stamp_modified(),
  public.grocery_lists_guard_owner_columns(), public.increment_recipe_import_count(),
  public.sync_recipe_save_count() FROM PUBLIC, anon, authenticated;

-- A set_updated_at trigger on a table without updated_at can only make every
-- UPDATE there fail; remove any that were attached through the macro.
DO $$ DECLARE t record; BEGIN
  FOR t IN SELECT tg.tgname, c.relname FROM pg_trigger tg
    JOIN pg_class c ON c.oid = tg.tgrelid
    JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname = 'public' AND NOT tg.tgisinternal
      AND tg.tgfoid = 'public.set_updated_at()'::regprocedure
      AND NOT EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = c.oid
        AND a.attname = 'updated_at' AND a.attnum > 0 AND NOT a.attisdropped)
  LOOP
    RAISE WARNING 'Dropping stray trigger % on public.%', t.tgname, t.relname;
    EXECUTE format('DROP TRIGGER %I ON public.%I', t.tgname, t.relname);
  END LOOP;
END $$;

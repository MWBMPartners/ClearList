-- GDPR sweep S-01 (docs/gdpr/BASELINE_DB.md, findings DB-01, DB-03 and DB-04): account deletion takes
-- the leaver's name and user id off what the people who stay keep, and finds every object under the
-- leaver's prefix in every bucket.
--
-- delete-account calls the same RPCs in the same order as before (clearlist_deletion_storage, then
-- clearlist_handover_shared_items, then clearlist_release_bills), so no Edge function changes and the
-- deployed one picks this up as it is. Each step is idempotent: a retried deletion finds nothing left.
--
-- What the stayers keep is unchanged: every item, list, feed row and bill stays with the group. Only
-- the attribution goes:
-- - list_items.added_by on the items the leaver added (the trigger list_items_added_by copies the
--   adder's display name onto each insert), in the handover's own write, so each item moves once;
-- - list_items.checked_by and crossed_out_by where they hold one of the leaver's names, on the lists of
--   every tree the leaver belongs to (these columns carry a name and no id, so they are found by name;
--   another member of the same tree with exactly the same name loses it on those rows too: a name, not data);
-- - list_activity.target_name where it holds one of the leaver's names, on the same lists (the feed rows
--   the others' actions wrote about the leaver: "assigned to ...", "made ... an admin"); the leaver's
--   own feed rows already go by cascade;
-- - list_items.last_modified_by and grocery_lists.last_modified_by where they hold the leaver's id (no
--   foreign key; clearlist_release_bills already clears the bill tables').
-- Each becomes NULL. Both apps already render NULL: "Added 2 min ago" without "by"
-- (ItemAttribution.addedText, iOS ServicesSharedListItemMerge.swift:886-891, Android ItemAttribution.kt:67-70),
-- no "Collected by" line (ViewsComponentsItemRow.swift:234, ItemRowText.kt:75), no "Crossed out by" line
-- (ItemAttribution.crossedOutText), "someone" in the feed (ServicesSharedListSyncEngine.swift:2487-2493,
-- ActivityEntry.kt:110-114), and last_modified_by is read only to spot a device's own echoes.
--
-- Rows outside the NOT VALID text bounds of 20260927100200 and 20261107140100 are left alone (an UPDATE
-- of such a row is refused, which would stop the whole deletion): the ROLLOUT pre-check finds none.

-- ── The leaver's names and id on shared lists (DB-01, DB-03) ────────────────

-- Every name p_user went by: the profile's, and each membership's (set_display_name keeps them in step,
-- but a membership may still hold an older one). Read before succession, which deletes the memberships
-- of the trees it hands on.
CREATE OR REPLACE FUNCTION public.clearlist_leaver_names(p_user uuid) RETURNS text[]
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT COALESCE(array_agg(DISTINCT x.n), '{}') FROM (
    SELECT NULLIF(trim(p.display_name), '') AS n FROM public.clearlist_profiles p WHERE p.id = p_user
    UNION ALL
    SELECT NULLIF(trim(s.display_name), '') FROM public.list_shares s WHERE s.user_id = p_user) x
  WHERE x.n IS NOT NULL;
$$;
REVOKE ALL ON FUNCTION public.clearlist_leaver_names(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_leaver_names(uuid) TO service_role;

-- The rows of other people that name p_user (p_names) or carry p_user's id. p_user's own items are not
-- touched here: clearlist_handover_shared_items clears them in the same write that hands them over, so
-- each row moves (version, updated_at) once. One UPDATE per table, so a row is written once. Returns the
-- rows changed.
CREATE OR REPLACE FUNCTION public.clearlist_release_list_names(p_user uuid, p_names text[]) RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_names text[] := COALESCE(p_names, '{}');
  v_lists uuid[];
  v_count integer := 0;
  v_n integer;
BEGIN
  IF NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
    WHERE user_id = p_user AND phase = 'apple_revoked') THEN
    RAISE EXCEPTION 'No authorized pending deletion' USING ERRCODE = '42501';
  END IF;
  -- Every list of every tree the leaver belongs to or owns (memberships are on the roots).
  SELECT COALESCE(array_agg(l.id), '{}') INTO v_lists FROM public.grocery_lists l
  WHERE COALESCE(l.root_list_id, l.id) IN (
    SELECT s.list_id FROM public.list_shares s WHERE s.user_id = p_user
    UNION
    SELECT g.id FROM public.grocery_lists g WHERE g.user_id = p_user AND g.parent_list_id IS NULL);

  -- Ticks and cross-outs by name on the leaver's trees; the id wherever it is (no foreign key, so no
  -- index: a deletion is rare and the scan is one pass).
  UPDATE public.list_items li SET
    checked_by = CASE WHEN li.list_id = ANY (v_lists) AND trim(li.checked_by) = ANY (v_names) THEN NULL ELSE li.checked_by END,
    crossed_out_by = CASE WHEN li.list_id = ANY (v_lists) AND trim(li.crossed_out_by) = ANY (v_names) THEN NULL ELSE li.crossed_out_by END,
    last_modified_by = CASE WHEN li.last_modified_by = p_user THEN NULL ELSE li.last_modified_by END
  WHERE li.user_id IS DISTINCT FROM p_user
    AND (li.last_modified_by = p_user
         OR (li.list_id = ANY (v_lists) AND (trim(li.checked_by) = ANY (v_names) OR trim(li.crossed_out_by) = ANY (v_names))))
    AND char_length(li.name) <= 1000 AND COALESCE(char_length(li.notes), 0) <= 10000;
  GET DIAGNOSTICS v_n = ROW_COUNT;
  v_count := v_count + v_n;

  UPDATE public.list_activity a SET target_name = NULL
  WHERE a.list_id = ANY (v_lists) AND trim(a.target_name) = ANY (v_names)
    AND COALESCE(char_length(a.user_name), 0) <= 200 AND COALESCE(char_length(a.item_name), 0) <= 1000;
  GET DIAGNOSTICS v_n = ROW_COUNT;
  v_count := v_count + v_n;

  UPDATE public.grocery_lists l SET last_modified_by = NULL
  WHERE l.last_modified_by = p_user
    AND char_length(l.name) <= 1000 AND (l.event_at IS NULL OR isfinite(l.event_at));
  GET DIAGNOSTICS v_n = ROW_COUNT;
  RETURN v_count + v_n;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_release_list_names(uuid, text[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_release_list_names(uuid, text[]) TO service_role;

-- As in 20261217120000, with the leaver's names and id released first, and the leaver's own items
-- cleared of them in the write that hands them over (added_by goes; checked_by, crossed_out_by and
-- last_modified_by go where they name the leaver). The reply is unchanged: the items handed over.
CREATE OR REPLACE FUNCTION public.clearlist_handover_shared_items(p_user uuid) RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path TO '' AS $$
DECLARE
  v_count integer;
  v_root uuid;
  v_names text[];
BEGIN
  IF NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
    WHERE user_id = p_user AND phase = 'apple_revoked') THEN
    RAISE EXCEPTION 'No authorized pending deletion' USING ERRCODE = '42501';
  END IF;
  v_names := public.clearlist_leaver_names(p_user);
  PERFORM public.clearlist_release_list_names(p_user, v_names);
  FOR v_root IN
    SELECT l.id FROM public.grocery_lists l
    WHERE l.user_id = p_user AND l.parent_list_id IS NULL AND l.deleted_at IS NULL
      AND EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = l.id AND s.user_id <> p_user)
    ORDER BY l.id
  LOOP
    PERFORM public.clearlist_succeed(v_root, p_user, false);
  END LOOP;
  UPDATE public.list_items li SET user_id = gl.user_id, added_by = NULL,
    checked_by = CASE WHEN trim(li.checked_by) = ANY (v_names) THEN NULL ELSE li.checked_by END,
    crossed_out_by = CASE WHEN trim(li.crossed_out_by) = ANY (v_names) THEN NULL ELSE li.crossed_out_by END,
    last_modified_by = CASE WHEN li.last_modified_by = p_user THEN NULL ELSE li.last_modified_by END
  FROM public.grocery_lists gl
  WHERE li.list_id = gl.id AND li.user_id = p_user AND gl.user_id <> p_user;
  GET DIAGNOSTICS v_count = ROW_COUNT;
  RETURN v_count;
END;
$$;

-- ── Every object under the leaver's prefix (DB-04) ──────────────────────────

-- As in 20261218100000, with the prefix taken in every bucket, not only inbox-private: an object a
-- service-role or legacy upload left under "<user id>/" with no owner is the leaver's too (the
-- convention every bucket follows: storage.foldername(name)[1] is the owner's id). Still listed for
-- the Storage API to remove (delete-account), never deleted from SQL.
CREATE OR REPLACE FUNCTION public.clearlist_deletion_storage(p_user uuid)
RETURNS TABLE(bucket_id text, name text)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = ''
AS $$
  SELECT o.bucket_id, o.name FROM storage.objects o
  WHERE (o.owner_id = p_user::text OR o.owner = p_user OR starts_with(o.name, p_user::text || '/'))
    AND EXISTS (SELECT 1 FROM public.clearlist_account_deletions d
      WHERE d.user_id = p_user AND d.phase = 'apple_revoked')
  ORDER BY o.bucket_id, o.name LIMIT 500;
$$;
REVOKE ALL ON FUNCTION public.clearlist_deletion_storage(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_deletion_storage(uuid) TO service_role;

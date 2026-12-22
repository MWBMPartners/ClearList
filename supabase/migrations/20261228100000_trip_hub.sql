-- The trip hub (ClearList V2 phase 7; docs/clearlist-v2/ARCHITECTURE.md A11; contract android/docs/API_CONTRACT.md §18).
--
-- NOT APPLIED to any database. Needs 20261219100100_item_rules_history. It must be live before an app build that sends
-- list_items.cancel_by, grocery_lists.travellers or grocery_lists.stay_draft (PGRST204 otherwise): no row carries one until
-- a person sets it.
--
-- Three columns, and nothing else a trip needs:
-- - cancel_by, on a booked plan: the last moment it can be cancelled free, "2027-05-01 18:00 Europe/Rome". One value, so
--   that the date, its zone and whether the zone was assumed can't be merged from two edits.
-- - travellers, on the trip: how many people go. Not the members: a child has no account, and a member may stay at home.
-- - stay_draft, on the trip: the choice of where to stay being worked out, as the apps' JSON text. Kept off the plans, so a
--   draft can't be taken for a booking. Nobody is asked to parse it here.
--
-- What exists already and is used as it is: the budget is project_budget_minor and project_budget_currency
-- (20261223100000), which every list row has; a packing list is a list of type packing inside the trip; what the last
-- confirmation said is clearlist_inbox_last_said (20261225100000), read only by who captured it.
--
-- All three are ordinary fields of rows people on the trip already read and write, so the existing policies, the List Rules,
-- deletion, the handover and the export's lists and items (whole rows) cover them. Older apps never send them, so their
-- writes keep them.
--
-- Step A. Non-destructive and re-runnable: three nullable columns, one function edited in place. No row changes.

ALTER TABLE public.list_items
  ADD COLUMN IF NOT EXISTS cancel_by text
    CONSTRAINT list_items_cancel_by_format CHECK (
      cancel_by ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}( [0-9]{2}:[0-9]{2})? [A-Za-z0-9_+/-]{1,64}( assumed)?$');

ALTER TABLE public.grocery_lists
  ADD COLUMN IF NOT EXISTS travellers smallint
    CONSTRAINT grocery_lists_travellers_range CHECK (travellers BETWEEN 1 AND 99),
  ADD COLUMN IF NOT EXISTS stay_draft text
    CONSTRAINT grocery_lists_stay_draft_size CHECK (char_length(stay_draft) BETWEEN 1 AND 16000);

-- The 30-day scrub empties it too (clearlist_scrub_items, 20261219100100). Edited where it stands, so another migration's
-- columns are kept.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_scrub_items(uuid[])'::regprocedure);
  v_anchor text := 'link_price_key = NULL,';
BEGIN
  IF v_def LIKE '%cancel_by = NULL%' THEN
    RETURN;
  END IF;
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_scrub_items has changed: add cancel_by by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, v_anchor || ' cancel_by = NULL,');
END $$;

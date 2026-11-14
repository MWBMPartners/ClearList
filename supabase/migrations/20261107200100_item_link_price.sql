-- The link's starting price (holiday plan M9.11, 12 November 2026). "Check
-- Price Now" in Item Details fetches the page again through link-preview, on
-- the person's tap (nothing runs on a schedule), and shows the change since
-- the link was added. The four columns are one value: the price in minor
-- units, its currency, when it was read, and which link it was read from
-- (link_price_key: the first 16 hex digits of the link's SHA-256). A baseline
-- whose key isn't the item's link is stale (an older app changed the link):
-- the apps ignore it and replace it. No CHECK ties it to link, so an older
-- app can still clear a link.
--
-- Non-destructive: four nullable columns with CHECKs. RLS, grants and realtime
-- are unchanged: owners and editors write them, viewers read them. Apps send
-- them only once set, except the owner's sole-writer rows (the first share,
-- the personal backup), which send them as nulls: this must be live before any
-- build of this release ships (ROLLOUT).
ALTER TABLE public.list_items
  ADD COLUMN link_price_minor bigint
    CONSTRAINT list_items_link_price_range CHECK (link_price_minor BETWEEN 1 AND 9999999999),
  ADD COLUMN link_price_currency text
    CONSTRAINT list_items_link_price_currency_format CHECK (link_price_currency ~ '^[A-Z]{3}$'),
  ADD COLUMN link_price_at timestamptz
    CONSTRAINT list_items_link_price_at_finite CHECK (isfinite(link_price_at)),
  ADD COLUMN link_price_key text
    CONSTRAINT list_items_link_price_key_format CHECK (link_price_key ~ '^[0-9a-f]{16}$'),
  ADD CONSTRAINT list_items_link_price_whole CHECK (
    (link_price_minor IS NULL) = (link_price_currency IS NULL)
    AND (link_price_minor IS NULL) = (link_price_at IS NULL)
    AND (link_price_minor IS NULL) = (link_price_key IS NULL));

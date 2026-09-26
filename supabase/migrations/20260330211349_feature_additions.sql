-- Applied to production directly; recovered from supabase_migrations.schema_migrations.

-- Views for price comparison, inflation, and reorder frequency
CREATE OR REPLACE VIEW item_store_prices AS
SELECT
    pi.normalized_name,
    ph.store_name,
    AVG(pi.unit_price) AS avg_price,
    MIN(pi.unit_price) AS min_price,
    MAX(pi.unit_price) AS max_price,
    COUNT(*) AS purchase_count,
    MAX(ph.receipt_date) AS last_purchased
FROM purchase_items pi
JOIN purchase_history ph ON pi.receipt_id = ph.id
WHERE ph.deleted_at IS NULL
GROUP BY pi.normalized_name, ph.store_name
HAVING COUNT(*) >= 1;

CREATE OR REPLACE VIEW monthly_item_prices AS
SELECT
    pi.normalized_name,
    DATE_TRUNC('month', ph.receipt_date::timestamptz) AS month,
    AVG(pi.unit_price) AS avg_price,
    COUNT(*) AS data_points
FROM purchase_items pi
JOIN purchase_history ph ON pi.receipt_id = ph.id
WHERE ph.deleted_at IS NULL
GROUP BY pi.normalized_name, DATE_TRUNC('month', ph.receipt_date::timestamptz);

CREATE OR REPLACE VIEW item_purchase_frequency AS
SELECT
    ph.user_id,
    pi.normalized_name,
    COUNT(*) AS purchase_count,
    MIN(ph.receipt_date) AS first_purchased,
    MAX(ph.receipt_date) AS last_purchased,
    CASE
        WHEN COUNT(*) >= 2 THEN
            EXTRACT(EPOCH FROM (MAX(ph.receipt_date::timestamptz) - MIN(ph.receipt_date::timestamptz))) / (COUNT(*) - 1) / 86400
        ELSE NULL
    END AS avg_days_between
FROM purchase_items pi
JOIN purchase_history ph ON pi.receipt_id = ph.id
WHERE ph.deleted_at IS NULL
GROUP BY ph.user_id, pi.normalized_name;

-- Shared list activity table
CREATE TABLE IF NOT EXISTS shared_list_activity (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    list_id         uuid NOT NULL REFERENCES grocery_lists(id) ON DELETE CASCADE,
    user_id         uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    action          text NOT NULL,
    item_name       text,
    item_id         text,
    metadata        jsonb,
    created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_shared_activity_list_id ON shared_list_activity(list_id, created_at DESC);

ALTER TABLE shared_list_activity ENABLE ROW LEVEL SECURITY;

CREATE POLICY "shared_activity: user insert"
  ON shared_list_activity
  FOR INSERT
  WITH CHECK (auth.uid() = user_id);

CREATE POLICY "shared_activity: read shared"
  ON shared_list_activity
  FOR SELECT
  USING (
    EXISTS (
      SELECT 1 FROM grocery_lists gl
      WHERE gl.id = shared_list_activity.list_id
        AND gl.user_id = auth.uid()
    )
    OR
    EXISTS (
      SELECT 1 FROM shared_lists sl
      WHERE sl.list_id = shared_list_activity.list_id
        AND sl.collaborator_id = auth.uid()
        AND sl.accepted_at IS NOT NULL
    )
  );

-- Notification preferences on profiles
ALTER TABLE clearlist_profiles
  ADD COLUMN IF NOT EXISTS notify_store_arrival  boolean DEFAULT true,
  ADD COLUMN IF NOT EXISTS notify_budget_alerts  boolean DEFAULT true,
  ADD COLUMN IF NOT EXISTS notify_restock        boolean DEFAULT true,
  ADD COLUMN IF NOT EXISTS budget_alert_threshold integer DEFAULT 90;


-- =============================================================================
-- 002_feature_additions.sql
-- =============================================================================
-- Adds support for:
--   - Smart Reorder frequency tracking
--   - Store price comparison views
--   - Enhanced notification preferences
--   - Shared list item edit tracking (for real-time collaboration)

-- =============================================================================
-- 1. PRICE COMPARISON VIEW
-- =============================================================================
-- Convenience view: item prices across stores with comparison data.
-- Queries purchase_items joined with purchase_history for store info.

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
JOIN purchase_history ph ON pi.purchase_id = ph.id
WHERE ph.deleted_at IS NULL
GROUP BY pi.normalized_name, ph.store_name
HAVING COUNT(*) >= 1;

-- =============================================================================
-- 2. BASKET INFLATION VIEW
-- =============================================================================
-- Monthly average item prices for inflation tracking.

CREATE OR REPLACE VIEW monthly_item_prices AS
SELECT
    pi.normalized_name,
    DATE_TRUNC('month', ph.receipt_date) AS month,
    AVG(pi.unit_price) AS avg_price,
    COUNT(*) AS data_points
FROM purchase_items pi
JOIN purchase_history ph ON pi.purchase_id = ph.id
WHERE ph.deleted_at IS NULL
GROUP BY pi.normalized_name, DATE_TRUNC('month', ph.receipt_date);

-- =============================================================================
-- 3. REORDER FREQUENCY VIEW
-- =============================================================================
-- Purchase frequency analysis per item per user.

CREATE OR REPLACE VIEW item_purchase_frequency AS
SELECT
    ph.user_id,
    pi.normalized_name,
    COUNT(*) AS purchase_count,
    MIN(ph.receipt_date) AS first_purchased,
    MAX(ph.receipt_date) AS last_purchased,
    CASE
        WHEN COUNT(*) >= 2 THEN
            EXTRACT(EPOCH FROM (MAX(ph.receipt_date) - MIN(ph.receipt_date))) / (COUNT(*) - 1) / 86400
        ELSE NULL
    END AS avg_days_between
FROM purchase_items pi
JOIN purchase_history ph ON pi.purchase_id = ph.id
WHERE ph.deleted_at IS NULL
GROUP BY ph.user_id, pi.normalized_name;

-- =============================================================================
-- 4. SHARED LIST ACTIVITY LOG
-- =============================================================================
-- Tracks item-level changes on shared lists for real-time sync.

CREATE TABLE IF NOT EXISTS shared_list_activity (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    list_id         uuid NOT NULL REFERENCES grocery_lists(id) ON DELETE CASCADE,
    user_id         uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    action          text NOT NULL,  -- 'add_item', 'check_item', 'uncheck_item', 'remove_item', 'edit_item'
    item_name       text,
    item_id         text,
    metadata        jsonb,
    created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_shared_activity_list_id ON shared_list_activity(list_id, created_at DESC);

ALTER TABLE shared_list_activity ENABLE ROW LEVEL SECURITY;

-- Users can insert their own activity
CREATE POLICY "shared_activity: user insert"
  ON shared_list_activity
  FOR INSERT
  WITH CHECK (auth.uid() = user_id);

-- Users can read activity for lists they own or collaborate on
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

-- =============================================================================
-- 5. NOTIFICATION PREFERENCES
-- =============================================================================
-- Server-side notification preferences for future push notification support.

ALTER TABLE clearlist_profiles
  ADD COLUMN IF NOT EXISTS notify_store_arrival  boolean DEFAULT true,
  ADD COLUMN IF NOT EXISTS notify_budget_alerts  boolean DEFAULT true,
  ADD COLUMN IF NOT EXISTS notify_restock        boolean DEFAULT true,
  ADD COLUMN IF NOT EXISTS budget_alert_threshold integer DEFAULT 90;

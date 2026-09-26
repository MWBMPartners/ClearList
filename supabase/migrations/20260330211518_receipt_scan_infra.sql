-- Applied to production directly; recovered from supabase_migrations.schema_migrations.

-- 1. RECEIPT SCAN LOG
CREATE TABLE IF NOT EXISTS receipt_scan_log (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         uuid REFERENCES auth.users(id) ON DELETE SET NULL,
    device_token    text,
    scan_method     text NOT NULL DEFAULT 'claude',
    success         boolean NOT NULL DEFAULT true,
    error_code      text,
    created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_scan_log_user_recent ON receipt_scan_log(user_id, created_at DESC) WHERE user_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_scan_log_device_recent ON receipt_scan_log(device_token, created_at DESC) WHERE device_token IS NOT NULL;

ALTER TABLE receipt_scan_log ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN CREATE POLICY "scan_log: service_role insert" ON receipt_scan_log FOR INSERT WITH CHECK (auth.role() = 'service_role'); EXCEPTION WHEN duplicate_object THEN NULL; END $$;
DO $$ BEGIN CREATE POLICY "scan_log: owner read" ON receipt_scan_log FOR SELECT USING (auth.uid() = user_id); EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- 2. RATE LIMIT CHECK RPC
CREATE OR REPLACE FUNCTION check_scan_rate_limit(
    p_user_id      uuid DEFAULT NULL,
    p_device_token text DEFAULT NULL,
    p_daily_limit  integer DEFAULT 20
)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
DECLARE
    scan_count integer;
    window_start timestamptz := now() - interval '24 hours';
BEGIN
    IF p_user_id IS NOT NULL THEN
        SELECT COUNT(*) INTO scan_count FROM receipt_scan_log
        WHERE user_id = p_user_id AND created_at > window_start AND success = true;
    ELSIF p_device_token IS NOT NULL THEN
        SELECT COUNT(*) INTO scan_count FROM receipt_scan_log
        WHERE device_token = p_device_token AND created_at > window_start AND success = true;
    ELSE
        RETURN false;
    END IF;
    RETURN scan_count < p_daily_limit;
END;
$$;

-- 3. MISSING COLLABORATION RLS POLICIES
DO $$ BEGIN
  CREATE POLICY "grocery_lists: collaborator read" ON grocery_lists FOR SELECT
  USING (EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = grocery_lists.id AND sl.collaborator_id = auth.uid() AND sl.accepted_at IS NOT NULL));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  CREATE POLICY "list_items: editor delete" ON list_items FOR DELETE
  USING (EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = auth.uid() AND sl.accepted_at IS NOT NULL AND sl.role = 'editor'));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;


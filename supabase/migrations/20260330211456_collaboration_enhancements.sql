-- Applied to production directly; recovered from supabase_migrations.schema_migrations.

-- 1. PRESENCE TRACKING
CREATE TABLE IF NOT EXISTS shared_list_presence (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    list_id         uuid NOT NULL REFERENCES grocery_lists(id) ON DELETE CASCADE,
    user_id         uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    display_name    text,
    status          text NOT NULL DEFAULT 'viewing',
    last_seen_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (list_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_presence_list_id ON shared_list_presence(list_id);
ALTER TABLE shared_list_presence ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN
  CREATE POLICY "presence: user manage own" ON shared_list_presence USING (auth.uid() = user_id) WITH CHECK (auth.uid() = user_id);
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  CREATE POLICY "presence: read shared" ON shared_list_presence FOR SELECT
  USING (
    EXISTS (SELECT 1 FROM grocery_lists gl WHERE gl.id = shared_list_presence.list_id AND gl.user_id = auth.uid())
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = shared_list_presence.list_id AND sl.collaborator_id = auth.uid() AND sl.accepted_at IS NOT NULL)
  );
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- 2. ITEM COMMENTS
CREATE TABLE IF NOT EXISTS shared_item_comments (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    list_id         uuid NOT NULL REFERENCES grocery_lists(id) ON DELETE CASCADE,
    item_id         uuid NOT NULL,
    user_id         uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    display_name    text,
    comment         text NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_item_comments_item ON shared_item_comments(item_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_item_comments_list ON shared_item_comments(list_id);
ALTER TABLE shared_item_comments ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN CREATE POLICY "item_comments: user insert" ON shared_item_comments FOR INSERT WITH CHECK (auth.uid() = user_id); EXCEPTION WHEN duplicate_object THEN NULL; END $$;
DO $$ BEGIN CREATE POLICY "item_comments: user delete own" ON shared_item_comments FOR DELETE USING (auth.uid() = user_id); EXCEPTION WHEN duplicate_object THEN NULL; END $$;
DO $$ BEGIN
  CREATE POLICY "item_comments: read shared" ON shared_item_comments FOR SELECT
  USING (
    EXISTS (SELECT 1 FROM grocery_lists gl WHERE gl.id = shared_item_comments.list_id AND gl.user_id = auth.uid())
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = shared_item_comments.list_id AND sl.collaborator_id = auth.uid() AND sl.accepted_at IS NOT NULL)
  );
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- 3. INVITATION ENHANCEMENTS
ALTER TABLE shared_lists
  ADD COLUMN IF NOT EXISTS expires_at       timestamptz,
  ADD COLUMN IF NOT EXISTS declined_at      timestamptz,
  ADD COLUMN IF NOT EXISTS invite_message   text,
  ADD COLUMN IF NOT EXISTS last_resent_at   timestamptz;

DO $$ BEGIN
  CREATE POLICY "shared_lists: collaborator update own" ON shared_lists FOR UPDATE USING (auth.uid() = collaborator_id) WITH CHECK (auth.uid() = collaborator_id);
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- 4. COLLABORATIVE BUDGET TRACKING
CREATE TABLE IF NOT EXISTS shared_list_spending (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    list_id         uuid NOT NULL REFERENCES grocery_lists(id) ON DELETE CASCADE,
    user_id         uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    display_name    text,
    amount          double precision NOT NULL DEFAULT 0,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (list_id, user_id)
);
ALTER TABLE shared_list_spending ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN CREATE POLICY "spending: user manage own" ON shared_list_spending USING (auth.uid() = user_id) WITH CHECK (auth.uid() = user_id); EXCEPTION WHEN duplicate_object THEN NULL; END $$;
DO $$ BEGIN
  CREATE POLICY "spending: read shared" ON shared_list_spending FOR SELECT
  USING (
    EXISTS (SELECT 1 FROM grocery_lists gl WHERE gl.id = shared_list_spending.list_id AND gl.user_id = auth.uid())
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = shared_list_spending.list_id AND sl.collaborator_id = auth.uid() AND sl.accepted_at IS NOT NULL)
  );
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- 5. CONFLICT RESOLUTION
ALTER TABLE list_items
  ADD COLUMN IF NOT EXISTS version          integer NOT NULL DEFAULT 1,
  ADD COLUMN IF NOT EXISTS last_modified_by uuid,
  ADD COLUMN IF NOT EXISTS last_modified_at timestamptz DEFAULT now();

-- 6. HOUSEHOLD MEMBERS
CREATE TABLE IF NOT EXISTS household_members (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    name            text NOT NULL,
    emoji           text NOT NULL DEFAULT '🧑',
    color_hex       text NOT NULL DEFAULT '#2DD4BF',
    is_current_user boolean NOT NULL DEFAULT false,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (user_id, name)
);
ALTER TABLE household_members ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN CREATE POLICY "household: user manage own" ON household_members USING (auth.uid() = user_id) WITH CHECK (auth.uid() = user_id); EXCEPTION WHEN duplicate_object THEN NULL; END $$;
DO $$ BEGIN
  CREATE POLICY "household: collaborator read" ON household_members FOR SELECT
  USING (
    EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.owner_id = household_members.user_id AND sl.collaborator_id = auth.uid() AND sl.accepted_at IS NOT NULL)
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.collaborator_id = household_members.user_id AND sl.owner_id = auth.uid() AND sl.accepted_at IS NOT NULL)
  );
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- 7. EDITOR WRITE POLICIES (skip if exist)
DO $$ BEGIN CREATE POLICY "list_items: editor update" ON list_items FOR UPDATE USING (EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = auth.uid() AND sl.accepted_at IS NOT NULL AND sl.role = 'editor')); EXCEPTION WHEN duplicate_object THEN NULL; END $$;
DO $$ BEGIN CREATE POLICY "list_items: editor insert" ON list_items FOR INSERT WITH CHECK (EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = auth.uid() AND sl.accepted_at IS NOT NULL AND sl.role = 'editor')); EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- 8. COLLABORATION NOTIFICATION PREFERENCES
ALTER TABLE clearlist_profiles
  ADD COLUMN IF NOT EXISTS notify_collab_invites   boolean DEFAULT true,
  ADD COLUMN IF NOT EXISTS notify_collab_activity   boolean DEFAULT true,
  ADD COLUMN IF NOT EXISTS notify_collab_presence   boolean DEFAULT false;


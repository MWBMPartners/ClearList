-- =============================================================================
-- ClearList + Recipe App — Full Database Schema
-- Migration: 001_clearlist_schema.sql
-- Supabase project: puuyawhfjpttffyqfbrb  (eu-west-2)
-- =============================================================================
--
-- DESIGN PRINCIPLES
-- -----------------
-- 1. Two-app model: ClearList (shopping) + a future Recipe sharing app.
--    Both use auth.users as the identity anchor.
--
-- 2. CloudKit remains the source of truth for real-time device sync.
--    Supabase is additive: receipt backup, analytics, AI proxy, community
--    recipes, and cross-platform data access.
--
-- 3. Every user-owned table has an RLS policy so a row is only visible to
--    its owner. Shared/community tables (recipes) have public-read RLS.
--
-- 4. UUIDs everywhere. gen_random_uuid() as default PK.
--
-- 5. Soft deletes via deleted_at timestamptz. Hard deletes are never needed
--    for user-facing data; the deleted_at pattern lets the iOS app reconcile
--    sync deltas without losing history.
--
-- 6. created_at / updated_at on every table, maintained by trigger.
-- =============================================================================

-- ---------------------------------------------------------------------------
-- EXTENSIONS
-- ---------------------------------------------------------------------------

CREATE EXTENSION IF NOT EXISTS "uuid-ossp";
CREATE EXTENSION IF NOT EXISTS "pg_trgm";   -- fuzzy text search on item names


-- ---------------------------------------------------------------------------
-- HELPERS
-- ---------------------------------------------------------------------------

-- Automatically bumps updated_at whenever a row changes.
CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
  NEW.updated_at = now();
  RETURN NEW;
END;
$$;

-- Macro: attach the updated_at trigger to a table.
-- Call this after every CREATE TABLE.
CREATE OR REPLACE FUNCTION create_updated_at_trigger(tbl text)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  EXECUTE format(
    'CREATE TRIGGER trg_%I_updated_at
     BEFORE UPDATE ON %I
     FOR EACH ROW EXECUTE FUNCTION set_updated_at()',
    tbl, tbl
  );
END;
$$;


-- =============================================================================
-- 1. USER PROFILES  (clearlist_profiles)
-- =============================================================================
-- Extends auth.users with ClearList-specific preferences.
-- One row per authenticated user; created on first sign-in via a trigger or
-- the iOS app calling upsert.

CREATE TABLE clearlist_profiles (
    id                  uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,

    -- Display
    display_name        text,
    avatar_url          text,

    -- Preferences
    default_list_type   text NOT NULL DEFAULT 'grocery',  -- maps to iOS ListType raw value
    currency            text NOT NULL DEFAULT 'GBP',
    locale              text NOT NULL DEFAULT 'en_GB',

    -- Feature flags / onboarding
    has_completed_onboarding  boolean NOT NULL DEFAULT false,
    receipt_ai_enabled        boolean NOT NULL DEFAULT true,

    -- Subscription / tier (for future monetisation)
    tier                text NOT NULL DEFAULT 'free',   -- 'free' | 'pro' | 'family'
    tier_expires_at     timestamptz,

    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now()
);

SELECT create_updated_at_trigger('clearlist_profiles');

-- Auto-create a profile row whenever a new user signs up.
CREATE OR REPLACE FUNCTION handle_new_user()
RETURNS TRIGGER LANGUAGE plpgsql SECURITY DEFINER AS $$
BEGIN
  INSERT INTO clearlist_profiles (id)
  VALUES (NEW.id)
  ON CONFLICT (id) DO NOTHING;
  RETURN NEW;
END;
$$;

CREATE TRIGGER trg_auth_users_new_profile
  AFTER INSERT ON auth.users
  FOR EACH ROW EXECUTE FUNCTION handle_new_user();

-- RLS
ALTER TABLE clearlist_profiles ENABLE ROW LEVEL SECURITY;

CREATE POLICY "profiles: owner read/write"
  ON clearlist_profiles
  USING (auth.uid() = id)
  WITH CHECK (auth.uid() = id);


-- =============================================================================
-- 2. GROCERY LISTS  (grocery_lists)
-- =============================================================================
-- Mirrors ClearList (SwiftData model). CloudKit is still the primary sync
-- mechanism; this table is a server-side backup + cross-platform read layer.

CREATE TABLE grocery_lists (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,

    -- Core fields (mirror of iOS ClearList model)
    name                text NOT NULL,
    emoji               text NOT NULL DEFAULT '📝',
    list_type           text NOT NULL DEFAULT 'general',  -- ListType raw value
    accent_color_hex    text NOT NULL DEFAULT '#007AFF',

    -- State
    is_pinned           boolean NOT NULL DEFAULT false,
    is_archived         boolean NOT NULL DEFAULT false,
    is_permanent        boolean NOT NULL DEFAULT false,
    archive_reason      text,
    completed_at        timestamptz,

    -- Budget
    budget              numeric(10,2),
    budget_carryover    numeric(10,2),
    weekly_budget_reset_date  date,

    -- CloudKit reference — lets us reconcile between CloudKit and Supabase.
    cloudkit_record_id  text UNIQUE,

    -- Collaboration (Phase 2: shared_lists handles multi-user)
    store_name          text,         -- last shopped at

    deleted_at          timestamptz,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_grocery_lists_user_id   ON grocery_lists(user_id);
CREATE INDEX idx_grocery_lists_list_type ON grocery_lists(list_type);
CREATE INDEX idx_grocery_lists_deleted   ON grocery_lists(deleted_at) WHERE deleted_at IS NULL;

SELECT create_updated_at_trigger('grocery_lists');

ALTER TABLE grocery_lists ENABLE ROW LEVEL SECURITY;

CREATE POLICY "grocery_lists: owner read/write"
  ON grocery_lists
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);


-- =============================================================================
-- 3. LIST ITEMS  (list_items)
-- =============================================================================
-- Mirrors iOS ListItem. Source tracking tells us how each item was added.

CREATE TABLE list_items (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    list_id             uuid NOT NULL REFERENCES grocery_lists(id) ON DELETE CASCADE,
    user_id             uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,

    -- Core
    name                text NOT NULL,
    emoji               text,
    quantity            numeric(8,2) NOT NULL DEFAULT 1,
    unit                text NOT NULL DEFAULT 'each',
    category            text NOT NULL DEFAULT 'other',   -- AisleCategory raw value
    sort_order          integer NOT NULL DEFAULT 0,

    -- State
    is_checked          boolean NOT NULL DEFAULT false,
    checked_at          timestamptz,
    checked_by          text,

    -- Source tracking — how did this item get into the list?
    source              text NOT NULL DEFAULT 'manual',
    -- 'manual'     — user typed it
    -- 'recipe'     — imported from a recipe
    -- 'receipt'    — suggested from receipt history
    -- 'suggestion' — quick-add chip / AI suggestion
    -- 'siri'       — added via AppIntent
    -- 'share'      — added via Share Extension

    recipe_source       text,   -- recipe name if source = 'recipe'
    added_by            text,   -- household member name

    -- Price hint from receipt history
    estimated_price     numeric(10,2),

    -- Notes / extras
    notes               text,
    price               numeric(10,2),

    cloudkit_record_id  text,

    deleted_at          timestamptz,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_list_items_list_id  ON list_items(list_id);
CREATE INDEX idx_list_items_user_id  ON list_items(user_id);
CREATE INDEX idx_list_items_name_trgm ON list_items USING GIN (name gin_trgm_ops);

SELECT create_updated_at_trigger('list_items');

ALTER TABLE list_items ENABLE ROW LEVEL SECURITY;

CREATE POLICY "list_items: owner read/write"
  ON list_items
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);


-- =============================================================================
-- 4. PURCHASE HISTORY  (purchase_history)
-- =============================================================================
-- One row per receipt scan. Mirrors iOS Receipt model.

CREATE TABLE purchase_history (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,

    store_name          text NOT NULL DEFAULT 'Unknown Store',
    receipt_date        date NOT NULL DEFAULT CURRENT_DATE,
    subtotal            numeric(10,2),
    tax                 numeric(10,2),
    total               numeric(10,2),
    payment_method      text,
    loyalty_card        text,

    -- Linked list that was auto-checked-off from this receipt
    linked_list_id      uuid REFERENCES grocery_lists(id) ON DELETE SET NULL,

    -- Receipt image stored in Supabase Storage (optional — user opt-in)
    -- Path: receipts/{user_id}/{id}.jpg
    image_storage_path  text,

    cloudkit_record_id  text UNIQUE,

    deleted_at          timestamptz,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_purchase_history_user_id     ON purchase_history(user_id);
CREATE INDEX idx_purchase_history_date        ON purchase_history(receipt_date DESC);
CREATE INDEX idx_purchase_history_store       ON purchase_history(store_name);

SELECT create_updated_at_trigger('purchase_history');

ALTER TABLE purchase_history ENABLE ROW LEVEL SECURITY;

CREATE POLICY "purchase_history: owner read/write"
  ON purchase_history
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);


-- =============================================================================
-- 5. PURCHASE ITEMS  (purchase_items)
-- =============================================================================
-- Individual line items from a receipt. Mirrors iOS ReceiptItem.
-- raw_name   = exactly as printed on the receipt ("Tesco 2% Fat Greek Yogurt 500g")
-- norm_name  = core ingredient, lowercased ("greek yogurt")
-- variant_label = size/weight stripped out ("500g") — drives the variant strip UI

CREATE TABLE purchase_items (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    receipt_id          uuid NOT NULL REFERENCES purchase_history(id) ON DELETE CASCADE,
    user_id             uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,

    raw_name            text NOT NULL,
    normalized_name     text NOT NULL,
    variant_label       text,           -- e.g. "500g", "2-pack", "Reduced"
    emoji               text,
    category            text NOT NULL DEFAULT 'other',

    quantity            integer NOT NULL DEFAULT 1,
    unit_price          numeric(10,2) NOT NULL DEFAULT 0,
    total_price         numeric(10,2) NOT NULL DEFAULT 0,

    confidence          double precision NOT NULL DEFAULT 0.9,
    needs_review        boolean NOT NULL DEFAULT false,
    is_verified         boolean NOT NULL DEFAULT false,   -- user confirmed in ReceiptReviewView

    cloudkit_record_id  text,

    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_purchase_items_receipt_id      ON purchase_items(receipt_id);
CREATE INDEX idx_purchase_items_user_id         ON purchase_items(user_id);
CREATE INDEX idx_purchase_items_norm_name       ON purchase_items(normalized_name);
CREATE INDEX idx_purchase_items_norm_trgm       ON purchase_items USING GIN (normalized_name gin_trgm_ops);

SELECT create_updated_at_trigger('purchase_items');

ALTER TABLE purchase_items ENABLE ROW LEVEL SECURITY;

CREATE POLICY "purchase_items: owner read/write"
  ON purchase_items
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);


-- =============================================================================
-- 6. ITEM VARIANTS  (item_variants)
-- =============================================================================
-- Learned product variants per user. When a receipt item has the same
-- normalized_name but different raw_name / weight / size, each distinct
-- variant is stored here. The iOS ReceiptVariantStrip queries this table
-- to show "300g", "500g", "Organic" chips when the user types "lamb".

CREATE TABLE item_variants (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,

    normalized_name     text NOT NULL,   -- core ingredient, lowercased
    raw_name            text NOT NULL,   -- full receipt label
    variant_label       text,            -- short label shown in the UI strip
    store_name          text,            -- where this variant was seen
    last_price          numeric(10,2),
    last_seen_at        date,

    -- How many times this exact variant appeared in the user's receipts.
    -- Higher = more prominent in the suggestion strip.
    occurrence_count    integer NOT NULL DEFAULT 1,

    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),

    UNIQUE (user_id, normalized_name, raw_name)
);

CREATE INDEX idx_item_variants_user_norm ON item_variants(user_id, normalized_name);

SELECT create_updated_at_trigger('item_variants');

ALTER TABLE item_variants ENABLE ROW LEVEL SECURITY;

CREATE POLICY "item_variants: owner read/write"
  ON item_variants
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);


-- =============================================================================
-- 7. BUDGET HISTORY  (budget_history)
-- =============================================================================
-- Weekly budget carryover ledger for permanent lists. Each time a weekly
-- window closes, a row is appended. The iOS client reads this to show a
-- sparkline of savings/overage across weeks.

CREATE TABLE budget_history (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    list_id             uuid NOT NULL REFERENCES grocery_lists(id) ON DELETE CASCADE,

    week_start          date NOT NULL,
    budget_amount       numeric(10,2) NOT NULL,
    spent_amount        numeric(10,2) NOT NULL,
    delta               numeric(10,2) GENERATED ALWAYS AS (budget_amount - spent_amount) STORED,
    -- positive delta = saved, negative delta = overspent

    created_at          timestamptz NOT NULL DEFAULT now(),

    UNIQUE (list_id, week_start)
);

CREATE INDEX idx_budget_history_list_id ON budget_history(list_id, week_start DESC);

ALTER TABLE budget_history ENABLE ROW LEVEL SECURITY;

CREATE POLICY "budget_history: owner read/write"
  ON budget_history
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);


-- =============================================================================
-- 8. FREQUENTLY BOUGHT TOGETHER  (frequently_bought_together)
-- =============================================================================
-- Co-occurrence counts: how many receipts contained both item_a and item_b
-- for this user. The iOS AnalyticsService.frequentlyBoughtTogether() currently
-- computes this in-memory from SwiftData; this table caches it server-side
-- so it can be precomputed via a nightly Edge Function job.

CREATE TABLE frequently_bought_together (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,

    item_a              text NOT NULL,   -- normalized_name, alphabetically first
    item_b              text NOT NULL,   -- normalized_name, alphabetically second
    co_occurrence_count integer NOT NULL DEFAULT 1,
    last_seen_at        date,

    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),

    UNIQUE (user_id, item_a, item_b),
    CHECK (item_a < item_b)   -- enforce alphabetical order to prevent duplicates
);

CREATE INDEX idx_fbt_user_item_a ON frequently_bought_together(user_id, item_a);
CREATE INDEX idx_fbt_user_item_b ON frequently_bought_together(user_id, item_b);

SELECT create_updated_at_trigger('frequently_bought_together');

ALTER TABLE frequently_bought_together ENABLE ROW LEVEL SECURITY;

CREATE POLICY "fbt: owner read/write"
  ON frequently_bought_together
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);


-- =============================================================================
-- 9. RECIPES  (recipes)
-- =============================================================================
-- Shared between ClearList and the future Recipe app.
-- A recipe can be public (visible to all) or private (only the author).
-- share_code is a short 8-char code used in deep links:
--   clearlist://recipe?code=ABCD1234
-- The Recipe app will use the same code for its own deep links.

CREATE TABLE recipes (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    author_id           uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,

    title               text NOT NULL,
    description         text,
    emoji               text DEFAULT '🍳',
    cuisine             text,           -- 'Italian', 'British', 'Asian', etc.
    meal_type           text,           -- 'breakfast', 'lunch', 'dinner', 'snack'
    servings            integer NOT NULL DEFAULT 2,
    prep_time_minutes   integer,
    cook_time_minutes   integer,
    difficulty          text DEFAULT 'medium',  -- 'easy', 'medium', 'hard'

    -- Deep link / sharing
    share_code          text UNIQUE NOT NULL DEFAULT upper(substring(gen_random_uuid()::text, 1, 8)),

    -- Visibility
    is_public           boolean NOT NULL DEFAULT false,

    -- Community engagement (Phase 3)
    save_count          integer NOT NULL DEFAULT 0,
    import_count        integer NOT NULL DEFAULT 0,  -- how many times ingredients were added to a list

    -- Source URL if imported from a webpage
    source_url          text,

    -- Nutritional summary (optional, computed from ingredients)
    estimated_calories  integer,

    tags                text[],   -- ['quick', 'vegetarian', 'budget-friendly']

    deleted_at          timestamptz,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_recipes_author_id  ON recipes(author_id);
CREATE INDEX idx_recipes_share_code ON recipes(share_code);
CREATE INDEX idx_recipes_public     ON recipes(is_public) WHERE is_public = true;
CREATE INDEX idx_recipes_title_trgm ON recipes USING GIN (title gin_trgm_ops);
CREATE INDEX idx_recipes_tags       ON recipes USING GIN (tags);

SELECT create_updated_at_trigger('recipes');

ALTER TABLE recipes ENABLE ROW LEVEL SECURITY;

-- Authors can always read/write their own recipes.
CREATE POLICY "recipes: author full access"
  ON recipes
  USING (auth.uid() = author_id)
  WITH CHECK (auth.uid() = author_id);

-- Anyone (including anonymous) can read public recipes.
CREATE POLICY "recipes: public read"
  ON recipes
  FOR SELECT
  USING (is_public = true AND deleted_at IS NULL);


-- =============================================================================
-- 10. RECIPE INGREDIENTS  (recipe_ingredients)
-- =============================================================================
-- Ingredients for each recipe, with a mapping to ClearList's grocery category
-- system so that when a recipe is imported to a list, items land in the right
-- aisle section.

CREATE TABLE recipe_ingredients (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    recipe_id           uuid NOT NULL REFERENCES recipes(id) ON DELETE CASCADE,

    name                text NOT NULL,           -- "2 cloves garlic" — full description
    normalized_name     text NOT NULL,           -- "garlic" — core ingredient
    emoji               text,
    quantity            numeric(8,2),
    unit                text,                    -- "cloves", "g", "tbsp", etc.
    grocery_category    text NOT NULL DEFAULT 'other',  -- AisleCategory raw value

    is_optional         boolean NOT NULL DEFAULT false,
    substitution_note   text,    -- "can use dried if fresh unavailable"
    sort_order          integer NOT NULL DEFAULT 0,

    created_at          timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_recipe_ingredients_recipe_id ON recipe_ingredients(recipe_id);

ALTER TABLE recipe_ingredients ENABLE ROW LEVEL SECURITY;

-- Ingredient visibility follows the parent recipe's visibility.
CREATE POLICY "recipe_ingredients: author full access"
  ON recipe_ingredients
  USING (
    EXISTS (
      SELECT 1 FROM recipes r
      WHERE r.id = recipe_id AND r.author_id = auth.uid()
    )
  );

CREATE POLICY "recipe_ingredients: public recipe read"
  ON recipe_ingredients
  FOR SELECT
  USING (
    EXISTS (
      SELECT 1 FROM recipes r
      WHERE r.id = recipe_id AND r.is_public = true AND r.deleted_at IS NULL
    )
  );


-- =============================================================================
-- 11. RECIPE IMPORTS  (recipe_imports)
-- =============================================================================
-- Tracks every time a user imports a recipe's ingredients into a ClearList list.
-- Used to drive the import_count counter on recipes and to show "You imported
-- this recipe 3 times" in the Recipe app.

CREATE TABLE recipe_imports (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    recipe_id           uuid NOT NULL REFERENCES recipes(id) ON DELETE CASCADE,
    user_id             uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    list_id             uuid REFERENCES grocery_lists(id) ON DELETE SET NULL,

    imported_at         timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_recipe_imports_recipe_id ON recipe_imports(recipe_id);
CREATE INDEX idx_recipe_imports_user_id   ON recipe_imports(user_id);

-- Increment recipe.import_count automatically.
CREATE OR REPLACE FUNCTION increment_recipe_import_count()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
  UPDATE recipes SET import_count = import_count + 1 WHERE id = NEW.recipe_id;
  RETURN NEW;
END;
$$;

CREATE TRIGGER trg_recipe_imports_increment
  AFTER INSERT ON recipe_imports
  FOR EACH ROW EXECUTE FUNCTION increment_recipe_import_count();

ALTER TABLE recipe_imports ENABLE ROW LEVEL SECURITY;

CREATE POLICY "recipe_imports: owner read/write"
  ON recipe_imports
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);


-- =============================================================================
-- 12. RECIPE SAVES  (recipe_saves)
-- =============================================================================
-- Likes / bookmarks. One row per (user, recipe) pair.
-- Used by the Recipe app to show "Saved by 142 people" and drive the
-- save_count counter.

CREATE TABLE recipe_saves (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    recipe_id           uuid NOT NULL REFERENCES recipes(id) ON DELETE CASCADE,
    user_id             uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,

    saved_at            timestamptz NOT NULL DEFAULT now(),

    UNIQUE (recipe_id, user_id)
);

CREATE INDEX idx_recipe_saves_recipe_id ON recipe_saves(recipe_id);
CREATE INDEX idx_recipe_saves_user_id   ON recipe_saves(user_id);

-- Sync save_count on recipes.
CREATE OR REPLACE FUNCTION sync_recipe_save_count()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    UPDATE recipes SET save_count = save_count + 1 WHERE id = NEW.recipe_id;
  ELSIF TG_OP = 'DELETE' THEN
    UPDATE recipes SET save_count = GREATEST(0, save_count - 1) WHERE id = OLD.recipe_id;
  END IF;
  RETURN NULL;
END;
$$;

CREATE TRIGGER trg_recipe_saves_sync_count
  AFTER INSERT OR DELETE ON recipe_saves
  FOR EACH ROW EXECUTE FUNCTION sync_recipe_save_count();

ALTER TABLE recipe_saves ENABLE ROW LEVEL SECURITY;

CREATE POLICY "recipe_saves: owner read/write"
  ON recipe_saves
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);

-- Let anyone see save counts (needed to render public recipe cards).
CREATE POLICY "recipe_saves: public count read"
  ON recipe_saves
  FOR SELECT
  USING (
    EXISTS (
      SELECT 1 FROM recipes r
      WHERE r.id = recipe_id AND r.is_public = true
    )
  );


-- =============================================================================
-- 13. SHARED LISTS  (shared_lists)
-- =============================================================================
-- Collaborative shopping: one row per (list, collaborator) pair.
-- Phase 1 uses CloudKit sharing (CKShare). This table is Phase 2 —
-- Supabase-native sharing that works on non-Apple platforms.
-- role: 'owner' | 'editor' | 'viewer'

CREATE TABLE shared_lists (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    list_id             uuid NOT NULL REFERENCES grocery_lists(id) ON DELETE CASCADE,
    owner_id            uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    collaborator_id     uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,

    role                text NOT NULL DEFAULT 'editor',
    invited_at          timestamptz NOT NULL DEFAULT now(),
    accepted_at         timestamptz,

    UNIQUE (list_id, collaborator_id)
);

CREATE INDEX idx_shared_lists_list_id         ON shared_lists(list_id);
CREATE INDEX idx_shared_lists_collaborator_id ON shared_lists(collaborator_id);

ALTER TABLE shared_lists ENABLE ROW LEVEL SECURITY;

-- Owner can manage all shares for their list.
CREATE POLICY "shared_lists: owner manage"
  ON shared_lists
  USING (auth.uid() = owner_id)
  WITH CHECK (auth.uid() = owner_id);

-- Collaborator can see their own invitation.
CREATE POLICY "shared_lists: collaborator read"
  ON shared_lists
  FOR SELECT
  USING (auth.uid() = collaborator_id);

-- Shared list items: collaborators can read list_items for lists they're on.
-- (We add a second RLS policy on list_items rather than a join table.)
CREATE POLICY "list_items: collaborator read"
  ON list_items
  FOR SELECT
  USING (
    EXISTS (
      SELECT 1 FROM shared_lists sl
      WHERE sl.list_id = list_items.list_id
        AND sl.collaborator_id = auth.uid()
        AND sl.accepted_at IS NOT NULL
    )
  );


-- =============================================================================
-- 14. CLEARLIST API USAGE  (clearlist_api_usage)
-- =============================================================================
-- Rate-limiting table for the receipt-parsing Edge Function.
-- The function inserts a row on every successful call, then counts rows in the
-- last 24 hours for that user. If count >= daily_limit, it returns 429.
--
-- This is per-user (not per-device) because Supabase auth is in play.
-- The Cloudflare Worker (for unauthenticated users) does per-device limiting
-- via KV store — these two systems are complementary, not redundant.

CREATE TABLE clearlist_api_usage (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,

    endpoint            text NOT NULL DEFAULT 'parse-receipt',
    model               text,           -- e.g. 'claude-sonnet-4-6'
    input_tokens        integer,
    output_tokens       integer,
    latency_ms          integer,
    success             boolean NOT NULL DEFAULT true,
    error_code          text,

    called_at           timestamptz NOT NULL DEFAULT now()
);

-- Index for rate-limit queries (count rows per user in the last 24h window).
CREATE INDEX idx_api_usage_user_recent
  ON clearlist_api_usage(user_id, called_at DESC);

-- Cleanup old rows automatically (keep 90 days for analytics, delete older).
-- This runs as a Supabase cron job — set up in the Supabase dashboard under
-- Database → Extensions → pg_cron:
--   SELECT cron.schedule('cleanup-api-usage', '0 3 * * *',
--     'DELETE FROM clearlist_api_usage WHERE called_at < now() - interval ''90 days''');

ALTER TABLE clearlist_api_usage ENABLE ROW LEVEL SECURITY;

CREATE POLICY "api_usage: owner read"
  ON clearlist_api_usage
  FOR SELECT
  USING (auth.uid() = user_id);

-- Only the Edge Function (service_role) can insert usage rows.
-- Client apps never write to this table directly.
CREATE POLICY "api_usage: service_role insert"
  ON clearlist_api_usage
  FOR INSERT
  WITH CHECK (auth.role() = 'service_role');


-- =============================================================================
-- VIEWS  (convenience read models)
-- =============================================================================

-- Per-user spending summary (used by analytics endpoints).
CREATE VIEW user_spending_summary AS
SELECT
    ph.user_id,
    COUNT(*)                                         AS receipt_count,
    SUM(ph.total)                                    AS total_spent,
    AVG(ph.total)                                    AS avg_per_trip,
    MIN(ph.receipt_date)                             AS first_receipt_date,
    MAX(ph.receipt_date)                             AS last_receipt_date,
    date_trunc('month', ph.receipt_date)             AS month
FROM purchase_history ph
WHERE ph.deleted_at IS NULL
GROUP BY ph.user_id, date_trunc('month', ph.receipt_date);

-- Top items by spend for a user (used by analytics "Top Items" section).
CREATE VIEW user_top_items AS
SELECT
    pi.user_id,
    pi.normalized_name,
    MAX(pi.emoji)                                    AS emoji,
    COUNT(*)                                         AS purchase_count,
    SUM(pi.total_price)                              AS total_spent,
    AVG(pi.unit_price)                               AS avg_unit_price,
    MIN(pi.unit_price)                               AS min_price,
    MAX(pi.unit_price)                               AS max_price,
    MAX(ph.receipt_date)                             AS last_purchased
FROM purchase_items pi
JOIN purchase_history ph ON ph.id = pi.receipt_id
WHERE ph.deleted_at IS NULL
GROUP BY pi.user_id, pi.normalized_name;


-- =============================================================================
-- NOTES FOR FUTURE MIGRATIONS
-- =============================================================================
-- 002: Add price_submissions table (anonymised crowdsourced price intelligence)
-- 003: Add household_members table (synced from iOS HouseholdMember)
-- 004: Add loyalty_cards table
-- 005: Add push_notification_tokens for web push (if web app ships)
-- =============================================================================

// Objects removed by 20260927200000_drop_unused_legacy_schema (shared by the
// full-schema and bootstrap tests). Not a test file itself.
export const DROP_UNUSED_SCHEMA = "20260927200000";
export const droppedViews = ["item_purchase_frequency", "item_store_prices", "monthly_item_prices", "user_spending_summary", "user_top_items"];
export const droppedTables = ["budget_history", "frequently_bought_together", "household_members", "item_variants", "purchase_history",
  "purchase_items", "receipt_scan_log", "recipe_saves", "shared_item_comments", "shared_list_activity", "shared_list_presence",
  "shared_list_spending", "shared_lists"];
export const droppedFunctions = ["sync_recipe_save_count()"];
// Everything the app, website and Edge functions read or write must survive.
export const keptTables = ["clearlist_account_deletions", "clearlist_api_usage", "clearlist_profiles", "grocery_lists", "list_activity",
  "list_items", "list_shares", "recipe_imports", "recipe_ingredients", "recipes", "share_invites"];

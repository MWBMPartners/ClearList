# ClearList — Complete Functionality Reference

This document catalogs every feature in the ClearList app. Use it as a checklist
to verify no functionality is lost during code optimization or refactoring.

---

## 1. Core List Management

### 1.1 List CRUD
- **Create lists** with name, emoji, color, type (oneTime/permanent/grocery) — `ViewsNewListSheet.swift`
- **Edit list** name, emoji, color, type — `ViewsListDetailView.swift`
- **Delete lists** with confirmation — `ViewsHomeView.swift`
- **Archive/unarchive** lists — `ViewsHomeView.swift`
- **Pin/unpin** lists to top — `ViewsHomeView.swift`
- **Duplicate list** — `ViewsHomeView.swift`
- **Native grocery list** auto-seeded on first launch — `ContentView.swift`

### 1.2 Items
- **Add items** via text bar with live emoji preview — `ViewsListDetailView.swift`, `AddItemBar`
- **Edit items** — name, emoji, quantity, unit, category, notes — `ViewsItemEditSheet.swift`
- **Item detail sheet** — full item info + photo — `ViewsItemDetailSheet.swift`
- **Check/uncheck** items with animations — `ViewsListDetailView.swift`
- **Swipe to delete** items — `ViewsListDetailView.swift`
- **Undo delete** with toast — `UndoToast` in `ViewsListDetailView.swift`
- **Reorder items** via drag & drop — `ViewsListDetailView.swift`
- **Item photos** — add from photo library, display, delete — `ViewsItemDetailSheet.swift`
- **Photo indicator** — camera badge on items with photos — `ViewsComponentsItemRow.swift`
- **Duplicate detection** — warns before adding similar items — `ServicesDuplicateDetectionService.swift`
- **Frequently bought together** — suggests co-purchased items after adding — `FrequentlyBoughtStrip` in `ViewsListDetailView.swift`
- **Receipt variant strip** — shows OCR-detected variants — `ReceiptVariantStrip`

### 1.3 Smart Organization
- **Aisle-based sorting** — items organized by `AisleCategory` enum — `ModelsEnums.swift`
- **Custom emoji** — user overrides for item emojis — `ServicesCustomEmojiService.swift`
- **Emoji matching** — auto-assigns emoji + category from item name — `ServicesEmojiMatchingService.swift`
- **Smart reorder** — frequency-based restock suggestions — `ServicesSmartReorderService.swift`, `ViewsSmartReorderSheet.swift`

### 1.4 List Types & Features
- **Permanent lists** — persist across shopping trips, track budget — `ModelsList.swift`
- **One-time lists** — completed when all items checked — `ModelsList.swift`
- **Budget tracking** — set budget, track spending, weekly bar charts — `ViewsBudgetHistoryView.swift`
- **Budget carryover** — surplus/deficit rolls week to week — `ViewsBudgetHistoryView.swift`
- **List templates** — 20+ built-in templates (BBQ, Camping, Baby, etc.) — `ServicesTemplateService.swift`

---

## 2. Receipt Scanning

### 2.1 Two-Stage Pipeline
- **Stage 1**: Apple Vision OCR extracts text lines from receipt image (on-device) — `ServicesReceiptScannerService.swift`
- **Stage 2**: OCR text sent to Claude API for semantic parsing (text-only, no image) — `ServicesClaudeReceiptService.swift`
- **Confidence markers** — low-confidence OCR lines tagged for Claude — `formatOCRLines()`
- **Raw OCR text stored** on Receipt model for re-parsing capability — `ModelsReceipt.swift`

### 2.2 Three Routing Paths
1. **Supabase Edge Function** — authenticated users, key in Supabase secrets — `parseViaSupabase()`
2. **Cloudflare Worker proxy** — API key on server — `ServicesReceiptProxy.swift`
3. **Direct Anthropic API** — user's own key from Keychain — direct route

### 2.3 Receipt Management
- **Image capture** — camera, photo library, Files app — `ViewsReceiptScannerView.swift`
- **Receipt review** — edit store, date, items, prices before save — `ViewsReceiptReviewView.swift`
- **Receipt detail** — view saved receipt with image — `ViewsReceiptDetailView.swift`
- **Receipt history** — browse all scanned receipts — `ViewsReceiptsHistoryView.swift`
- **Auto-match grocery list** — cross-reference receipt items with list — `ViewsReceiptReviewView.swift`
- **Loyalty card linking** — associate receipt with loyalty card — `ViewsReceiptReviewView.swift`
- **Household member attribution** — assign receipt to member — `ViewsReceiptReviewView.swift`
- **Auto-delete images after 30 days** — strips `receiptImageData`, keeps parsed data + OCR text — `Receipt.cleanUpOldImages()`
- **Offline receipt queue** — queues OCR text when offline, processes on reconnect — `ServicesOfflineReceiptQueue.swift`

### 2.4 On-Device Fallback
- **Pure Vision OCR** — fully on-device parsing when Claude unavailable — `ReceiptScannerService.parse(lines:)`

---

## 3. Analytics & Insights

### 3.1 Spending Analytics
- **Monthly spending** summary — `ServicesAnalyticsService.swift`
- **Category breakdown** — pie/bar chart by category — `ViewsAnalyticsView.swift`
- **Store comparison** — which store is cheapest — `ViewsStorePriceComparisonView.swift`
- **Spending trends** — month-over-month changes — `ViewsAnalyticsView.swift`
- **Spending summary** synced to App Group for widgets — `syncSpendingSummary()`

### 3.2 Shopping Trips
- **Trip detection** — groups receipts by store+day — `ServicesTripMatchingService.swift`
- **Trip stats** — avg spend, most frequent store/day, avg days between — `ViewsShoppingTripsView.swift`
- **Trip history** — browseable list with totals — `ViewsShoppingTripsView.swift`

### 3.3 Smart Suggestions
- **Time-based suggestions** — "you usually buy X on Tuesdays" — `ServicesSmartSuggestionsService.swift`
- **Seasonal items** — peak month detection, in-season flagging — `SeasonalItemsView` in `ViewsSmartSuggestionsSheet.swift`
- **Smart suggestions banner** — inline horizontal chip strip — `SmartSuggestionsBanner`

### 3.4 Budget History
- **Weekly spending vs budget** bar chart (Charts framework) — `ViewsBudgetHistoryView.swift`
- **Running carryover balance** — green for savings, red for overspend — `ViewsBudgetHistoryView.swift`
- **Budget line** — dashed RuleMark on chart — `ViewsBudgetHistoryView.swift`

### 3.5 Inflation Tracking
- **Monthly price tracking** per item — `ViewsInflationTrackerView.swift`
- **Price change percentages** — up/down indicators — Supabase `monthly_item_prices` view

---

## 4. Collaboration & Sharing

### 4.1 CloudKit Sharing (Phase 1)
- **CKShare creation** for lists — `ServicesCollaborationService.swift`
- **UICloudSharingController** integration — `CloudSharingController`
- **Participant tracking** — `Collaborator` model with avatar colors
- **Invitation acceptance** via AppDelegate

### 4.2 Supabase Sharing (Phase 2)
- **Invite by email** — lookup user, create share with role — `ServicesSupabaseShareService.swift`
- **Roles**: editor (can modify) / viewer (read-only) — `SharedListInvitation`
- **Accept/decline invitations** — `acceptInvitation()`, `declineInvitation()`
- **Invitation expiry** — 7-day default, auto-expires — `expires_at` column
- **Invite message** — optional text message with invitation — `invite_message` column
- **Resend invitations** — resets expiry, clears declined state — `resendInvitation()`
- **Revoke access** — owner removes collaborator — `revokeAccess()`
- **Update role** — change editor↔viewer — `updateRole()`
- **Pending invitations management** — owner sees sent invites — `fetchSentInvitations()`

### 4.3 Real-Time Sync
- **WebSocket connection** to Supabase Realtime — `ServicesRealtimeSyncService.swift`
- **Channel subscriptions** per list (items, activity, presence) — `subscribeToList()`
- **Auto-reconnect** with exponential backoff — `handleDisconnect()`
- **Heartbeat** every 30s to keep connection alive — `sendHeartbeat()`

### 4.4 Live Presence
- **"Sarah is shopping now"** indicators — `ServicesPresenceService.swift`
- **Status**: viewing / shopping — `joinList()`, `startShopping()`
- **Heartbeat** every 60s, stale after 5 min — presence row upsert
- **Presence bar** in shared list detail — `SharedListDetailView.presenceBar`

### 4.5 Activity Feed
- **Persistent activity log** — written to `shared_list_activity` table — `ServicesActivityPersistenceService.swift`
- **Action types**: add_item, check_item, uncheck_item, remove_item, edit_item, add_comment
- **Incremental sync** — fetch since last known date — `fetchActivitySince()`
- **Activity feed view** — timestamped, avatar-decorated entries — `SharedActivityFeedView`
- **Local activity UI** — `ActivityFeedSheet` in `ViewsComponentsCollaborationUI.swift`

### 4.6 Per-Item Comments
- **Add notes** to shared list items ("get the organic one") — `ServicesItemCommentService.swift`
- **Comment display** inline on items, expandable — `SharedListDetailView.commentSection`
- **Delete own comments** — `deleteComment()`

### 4.7 Collaborative Budget
- **Per-member spending** upsert — `ServicesCollaborativeBudgetService.swift`
- **Team spending bar** with breakdown — `SharedListDetailView.budgetBar`
- **Budget input alert** — update spending amount

### 4.8 Split Shopping
- **Aisle zone grouping** — Fresh, Dairy/Frozen, Pantry, Household — `ViewsSharedSplitShoppingSheet.swift`
- **Auto-assignment** — round-robin by item count balance — `autoAssign()`
- **"My Items" filter** — see only your assigned items — toggle in sheet
- **Manual reassignment** — dropdown per zone

### 4.9 Conflict Resolution
- **Optimistic concurrency** — version column on `list_items` — `toggleSharedItemWithVersion()`
- **Conflict detection** — version mismatch triggers refresh — `conflictToast`
- **Last-write-wins** with notification — toast "Someone else just edited X"

### 4.10 Collaboration Notifications
- **Edge function** `collab-notify` — builds contextual notifications
- **Event types**: invitation_received, invitation_accepted, item_added, item_checked, started_shopping
- **Preference checks** — respects `notify_collab_*` profile settings
- **Client-side service** — `ServicesCollabNotificationService.swift`

### 4.11 Manage Collaborators
- **View active collaborators** with avatar and email — `ManageCollaboratorsSheet`
- **Change roles** — editor↔viewer — owner action
- **Revoke access** — remove collaborator — owner action
- **View/resend pending invitations** — owner action

### 4.12 Collaboration UI Components
- **ParticipantBar** — overlapping avatars + "Shared with..." — `ViewsComponentsCollaborationUI.swift`
- **CollaboratorAvatarsView** — max 3 visible + overflow bubble
- **Deterministic avatar colors** — 7-color palette based on name hash

---

## 5. Household Members

- **Create/edit/delete** members — name, emoji, color — `ViewsHouseholdView.swift`
- **Current user flag** — `isCurrentUser` on model — `ModelsHouseholdMember.swift`
- **Spending breakdown** per member in analytics — `ServicesAnalyticsService.swift`
- **Receipt attribution** — assign receipt to member — `ViewsReceiptReviewView.swift`
- **Item attribution** — `addedBy`, `checkedBy`, `assignedTo` on ListItem
- **Sync to Supabase** — push local members for cross-device/sharing — `ServicesHouseholdSyncService.swift`

---

## 6. Natural Language Input

- **"Smart Add" sheet** — free-form text parsing via Claude — `ViewsNaturalLanguageInputSheet.swift`
- **Example prompts** — "stuff for tacos for 4 people" — suggestion chips
- **Structured results** — name, emoji, quantity, unit, category — `ParsedNLItem`
- **Select/deselect items** before adding — checkbox list
- **Edge function** `parse-natural-language` — Supabase route

---

## 7. Shake Suggestions

- **Shake detection** — `ShakeDetectorView` (UIKit, iOS only) — `ViewsShakeSuggestSheet.swift`
- **"Forgotten something?"** sheet — chip grid of suggestions
- **Personalized vs generic** — uses purchase history or common items fallback
- **Rate limiting** — prevents spam on repeated shakes

---

## 8. Notifications & Location

### 8.1 Local Notifications
- **Restock reminders** — frequency-based, engagement-gated — `ServicesNotificationService.swift`
- **Budget alerts** — when spending exceeds threshold — `checkBudgetAlerts()`
- **Authorization request** on launch

### 8.2 Location Services
- **Geofencing** — up to 20 saved stores — `ServicesLocationService.swift`
- **Store arrival notification** — "You're at Tesco" — engagement-gated
- **Save stores** — name, location, linked list — `saveStore()`
- **Nearby store detection** — within configurable radius

---

## 9. Shopping Mode

- **Full-screen shopping** — large checkboxes, simplified UI — `ViewsShoppingModeView.swift`
- **Combined shopping** — multi-list shopping view — `ViewsCombinedShoppingModeView.swift`
- **Split shopping setup** — assign items to household members — `ViewsSplitShoppingSetupSheet.swift`
- **OCR scan sheet** — quick barcode/text scanning during shopping — `ViewsOCRScanSheet.swift`

---

## 10. Loyalty Cards

- **Add/edit/delete** loyalty cards — name, number, barcode, color — `ViewsLoyaltyCardsView.swift`
- **Barcode display** — scannable at checkout — `ViewsLoyaltyCardsView.swift`
- **Link to receipts** — associate card with scanned receipts

---

## 11. Nutrition Tracking

- **Per-receipt nutrition** — estimated calories after save — `ServicesNutritionService.swift`
- **Background fetch** — runs after receipt save — `ViewsReceiptReviewView.swift`
- **Summary on Receipt model** — `estimatedTotalCalories`, `nutritionDataAvailable`

---

## 12. Travel & Packing

- **Travel list detection** — identifies travel-related lists — `ServicesTravelDetectionService.swift`
- **Packing templates** — pre-built packing lists by destination type
- **Import queue** — process travel list imports — `processTravelImportQueue()`

---

## 13. Widgets (WidgetKit)

- **List widget** — shows items from a selected list — Widget target
- **AppIntentTimelineProvider** — updates widget data
- **App Group sync** — `syncListsToAppGroup()` in ContentView
- **Deep link** — tap widget to open specific list

---

## 14. Siri Shortcuts (AppIntents)

- **17 AppIntents** including:
  - Add item to list
  - Create new list
  - Get spending data
  - Toggle item checked state
  - Get list items
  - And more...
- **ClearlistLocalAPI** — shared data access for intents — `UtilitiesAppGroup.swift`

---

## 15. Adaptive Engagement System

### 15.1 Engagement Tracker
- **Score-based system** (0.0–1.0) per feature — `ServicesEngagementTracker.swift`
- **Events**: interacted (+0.15), dismissed (-0.1), ignored (-0.02)
- **Time decay**: -0.01/day with floor at 0.3
- **Prominence levels**: Full (0.7–1.0), Reduced (0.4–0.7), Minimal (0.15–0.4), Suppressed (0.0–0.15)
- **Daily limits**: Full=unlimited, Reduced=3, Minimal=1, Suppressed=0
- **12 engageable features**: timeSuggestions, seasonalSuggestions, duplicateWarnings, smartReorder, frequentlyBought, shakeSuggest, restockReminders, budgetAlerts, storeArrival, nlInputHint, receiptScanHint, priceComparisonHint

### 15.2 Feature Manager
- **Toggle feature groups** on/off — `ServicesFeatureManager.swift`
- **10 feature groups**: receiptScanning, analytics, smartSuggestions, sharedLists, notifications, naturalLanguage, inflationTracking, nutritionTracking, travelPacking, loyaltyCards
- **Usage counting** per feature — tracks how often used
- **Memory estimates** per group — displayed in settings
- **Feature settings UI** — `ViewsFeatureSettingsView.swift`

---

## 16. Settings

- **Full settings view** — `ViewsSettingsView.swift`
- **AI & Automation toggle** — `AISettings.isEnabled`
- **API key management** — Keychain storage for Anthropic key
- **Household management** link
- **Feature manager** section with active count
- **Supabase authentication** — sign in/out
- **Data export** — AI-readable export — `ServicesAIExportService.swift`

---

## 17. Supabase Backend

### 17.1 Authentication
- **Apple Sign In** via Supabase Auth — `ServicesSupabaseManager.swift`
- **Token refresh** — auto-refresh expired tokens — `validToken()`
- **Session persistence** — stored locally

### 17.2 Data Sync
- **Lists & items** — bidirectional sync — `syncLists()`, `syncListItems()`
- **Purchase history** — upload to Supabase — `syncPurchaseHistory()`
- **Recipes** — fetch shared recipes by code — `fetchRecipe(shareCode:)`

### 17.3 Edge Functions
- `parse-receipt` — Claude receipt parsing (text-only)
- `parse-natural-language` — Claude NL item parsing
- `collab-notify` — collaboration push notifications

### 17.4 Database Tables
- `clearlist_profiles`, `grocery_lists`, `list_items`, `purchase_history`
- `recipes`, `recipe_ingredients`, `recipe_imports`
- `shared_lists`, `shared_list_activity`, `shared_list_presence`
- `shared_item_comments`, `shared_list_spending`, `household_members`

---

## 18. Platform Support

- **iOS** — full feature set
- **iPadOS** — full feature set with larger layouts
- **macOS Catalyst** — "Designed for iPad" with `#if canImport(UIKit)` guards
- **watchOS** — companion app (Watch target)
- **CloudKit** — local-first with iCloud sync

---

## 19. UI Infrastructure

- **System color extensions** — `Color.systemBackground`, etc. — `UtilitiesExtensions.swift`
- **Image compression** — `compressedJPEG(maxBytes:)` — `UtilitiesExtensions.swift`
- **Relative date formatting** — `.relativeFormatted` — `UtilitiesExtensions.swift`
- **Hex color init** — `Color(hex:)` — `UtilitiesExtensions.swift`
- **AI hint banners** — dismissible feature discovery — `ViewsComponentsAIHintBanner.swift`
- **Haptic feedback** — `HapticFeedback.notification()`, `HapticFeedback.impact()`

---

## 20. Data Models

| Model | File | Key Fields |
|-------|------|------------|
| ClearList | ModelsList.swift | name, emoji, colorHex, listType, isPinned, isArchived, budget, items[] |
| ListItem | ModelsListItem.swift | name, emoji, quantity, unit, category, isChecked, photoData, addedBy, checkedBy, assignedTo |
| Receipt | ModelsReceipt.swift | storeName, receiptDate, total, receiptImageData, rawOCRText, items[] |
| ReceiptItem | ModelsReceipt.swift | name, normalizedName, emoji, category, quantity, unitPrice, totalPrice, confidence |
| PurchaseHistory | ModelsPurchaseHistory.swift | itemName, quantity, unit, purchasedAt, storeName |
| StoreLocation | ModelsStoreLocation.swift | name, latitude, longitude, radius, linkedListID |
| HouseholdMember | ModelsHouseholdMember.swift | name, emoji, colorHex, isCurrentUser |
| LoyaltyCard | ModelsLoyaltyCard.swift | name, cardNumber, barcode, colorHex |

---

*Last updated: 2026-03-28*
*Total codebase: ~36,000 lines across 143 Swift files + 3 Supabase migrations + 3 Edge Functions*

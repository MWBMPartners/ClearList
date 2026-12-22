//
//  ServicesSupabaseManager.swift
//  Clearlist
//
//  Created by Xavi Manasse on 26/03/2026.
//
//  Centralises all Supabase communication: auth, list sync, the receipt-parsing
//  Edge Function, and recipe import by share code.
//
//  ARCHITECTURE
//  ─────────────
//  Supabase is additive to CloudKit — it is NOT a replacement.
//
//    CloudKit (.automatic)  → real-time device sync (iPhone ↔ iPad ↔ Mac ↔ Watch)
//    Supabase               → AI proxy, receipt backup, analytics, recipes, web
//
//  When a user authenticates with Supabase, ClaudeReceiptService routes through
//  the Supabase Edge Function instead of Cloudflare Worker or direct API.
//  When no Supabase session exists, the app falls back to the existing paths.
//
//  DEPENDENCY-FREE
//  ────────────────
//  This file uses only URLSession and Foundation — no Supabase Swift package
//  dependency is required. The package can be added later for real-time
//  subscriptions and storage, but for auth + REST + Edge Functions the REST API
//  is sufficient and keeps the binary lean.
//
//  To add the official package later:
//    File → Add Package Dependency → https://github.com/supabase/supabase-swift
//    Version: >= 2.0.0
//

import Foundation
import Combine
import WidgetKit

// MARK: - Configuration

extension SupabaseManager {
    enum Config {
        #if DEBUG
        static let supabaseURL     = LiveInboxTest.launched?.server ?? "https://awflqeelefizohkgcopn.supabase.co"
        #else
        static let supabaseURL     = "https://awflqeelefizohkgcopn.supabase.co"
        #endif
        static let anonKey         = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF3ZmxxZWVsZWZpem9oa2djb3BuIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NzQ1NTYxMTAsImV4cCI6MjA5MDEzMjExMH0.HcuCph7ASp6ct330gjTTiL5qgTDcHUNJLToOzJfJQ5M" // gitleaks:allow -- public Supabase anon key; authorization enforced by RLS
        static let edgeFunctionURL = "\(supabaseURL)/functions/v1"
    }
}

// MARK: - Session Model

struct SupabaseSession: Codable {
    let accessToken:  String
    let refreshToken: String
    let expiresAt:    Date
    let userId:       String

    var isExpired: Bool { expiresAt < Date() }
}

// MARK: - Auth Response Models (Supabase REST)

private struct AuthResponse: Decodable {
    let accessToken:  String
    let refreshToken: String
    let expiresIn:    Int
    let user:         AuthUser

    enum CodingKeys: String, CodingKey {
        case accessToken  = "access_token"
        case refreshToken = "refresh_token"
        case expiresIn    = "expires_in"
        case user
    }
}

private struct AuthUser: Decodable {
    let id:    String
    let email: String?
}

nonisolated private struct SupabaseErrorBody: Decodable {
    let message: String?
    let error:   String?
    let msg:     String?
    /// PostgREST's SQLSTATE and hint (a tree refusal: `23514` and `has_children`, `too_deep`, …).
    var code:    String? = nil
    var hint:    String? = nil

    var displayMessage: String {
        message ?? error ?? msg ?? "Unknown Supabase error"
    }
}

// MARK: - Recipe Models

struct SharedRecipe: Decodable, Identifiable {
    let id:          String
    let title:       String
    let description: String?
    let emoji:       String?
    let cuisine:     String?
    let servings:    Int
    let shareCode:   String
    let authorId:    String
    let saveCount:   Int
    let importCount: Int

    enum CodingKeys: String, CodingKey {
        case id, title, description, emoji, cuisine, servings
        case shareCode  = "share_code"
        case authorId   = "author_id"
        case saveCount  = "save_count"
        case importCount = "import_count"
    }
}

struct SharedRecipeIngredient: Decodable, Identifiable {
    let id:              String
    let name:            String
    let normalizedName:  String
    let emoji:           String?
    let quantity:        Double?
    let unit:            String?
    let groceryCategory: String
    let isOptional:      Bool
    let sortOrder:       Int

    enum CodingKeys: String, CodingKey {
        case id, name, emoji, quantity, unit
        case normalizedName  = "normalized_name"
        case groceryCategory = "grocery_category"
        case isOptional      = "is_optional"
        case sortOrder       = "sort_order"
    }
}

// MARK: - Edge Function Receipt Response

/// The allowance fields every parse-receipt reply carries, and the balance they make.
protocol ScanAllowanceReply {
    var freeScansRemaining: Int? { get }
    var freeScansPerMonth: Int? { get }
    var resetsAt: String? { get }
}

extension ScanAllowanceReply {
    var balance: ScanBalance? {
        guard let freeScansRemaining else { return nil }
        return ScanBalance(remaining: freeScansRemaining,
                           perMonth: freeScansPerMonth ?? ScanBalance.defaultPerMonth,
                           resetsAt: SupabaseTimestamp.parse(resetsAt))
    }
}

/// Allowance fields are optional: servers before the monthly allowance send only the receipt.
struct SupabaseReceiptResponse: Decodable, ScanAllowanceReply {
    let receipt:            SupabaseReceipt
    let freeScansRemaining: Int?
    let freeScansPerMonth:  Int?
    let resetsAt:           String?
}

/// parse-receipt's `mode: "bill"` reply (M7 §3.4). `bill` is nil from a server before bill mode, which
/// answers with a grocery `receipt` instead (`billResponse` then throws `BillScanError.unavailable`).
struct SupabaseBillResponse: Decodable, ScanAllowanceReply {
    let bill:               SupabaseBill?
    let freeScansRemaining: Int?
    let freeScansPerMonth:  Int?
    let resetsAt:           String?
}

/// parse-receipt's `mode: "booking"` reply (M9b §1.6). `booking` is nil from a server before booking mode, which
/// answers with a grocery `receipt` instead (`bookingResponse` then throws `BookingImportError.unavailable`).
struct SupabaseBookingResponse: Decodable, ScanAllowanceReply {
    struct Booking: Decodable {
        var entries: [BookingEntry]
        var truncated: Bool

        private struct Lossy: Decodable {
            let entry: BookingEntry?
            init(from decoder: Decoder) throws { entry = try? BookingEntry(from: decoder) }
        }

        private enum Keys: String, CodingKey { case entries, truncated }

        /// An entry that doesn't decode is skipped rather than failing the scan.
        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: Keys.self)
            entries = try c.decode([Lossy].self, forKey: .entries).compactMap(\.entry)
            truncated = (try? c.decodeIfPresent(Bool.self, forKey: .truncated)) ?? false
        }

        init(entries: [BookingEntry], truncated: Bool = false) {
            self.entries = entries
            self.truncated = truncated
        }
    }

    let booking:            Booking?
    let freeScansRemaining: Int?
    let freeScansPerMonth:  Int?
    let resetsAt:           String?

    init(booking: Booking?, freeScansRemaining: Int? = nil, freeScansPerMonth: Int? = nil, resetsAt: String? = nil) {
        self.booking = booking
        self.freeScansRemaining = freeScansRemaining
        self.freeScansPerMonth = freeScansPerMonth
        self.resetsAt = resetsAt
    }
}

/// A scanned bill in integer minor units of `currency` (the server's `parseBillJson`). A line that doesn't
/// decode is skipped rather than failing the scan; `BillScanService.draft(from:hint:)` bounds the rest.
struct SupabaseBill: Decodable {
    let merchant:            String?
    let date:                String?
    let currency:            String?
    let currencyFromReceipt: Bool?
    let lines:               [SupabaseBillLine]
    let subtotalMinor:       Int64?
    let serviceMinor:        Int64?
    let tipMinor:            Int64?
    let taxMinor:            Int64?
    let taxIncludedMinor:    Int64?
    let discountMinor:       Int64?
    let totalMinor:          Int64?

    private enum CodingKeys: String, CodingKey {
        case merchant, date, currency, currencyFromReceipt, lines, subtotalMinor, serviceMinor, tipMinor, taxMinor,
             taxIncludedMinor, discountMinor, totalMinor
    }

    private struct Lossy: Decodable {
        let line: SupabaseBillLine?
        init(from decoder: Decoder) throws { line = try? SupabaseBillLine(from: decoder) }
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        func minor(_ key: CodingKeys) -> Int64? { (try? c.decodeIfPresent(Int64.self, forKey: key)) ?? nil }
        merchant = (try? c.decodeIfPresent(String.self, forKey: .merchant)) ?? nil
        date = (try? c.decodeIfPresent(String.self, forKey: .date)) ?? nil
        currency = (try? c.decodeIfPresent(String.self, forKey: .currency)) ?? nil
        currencyFromReceipt = (try? c.decodeIfPresent(Bool.self, forKey: .currencyFromReceipt)) ?? nil
        lines = try c.decode([Lossy].self, forKey: .lines).compactMap(\.line)
        subtotalMinor = minor(.subtotalMinor)
        serviceMinor = minor(.serviceMinor)
        tipMinor = minor(.tipMinor)
        taxMinor = minor(.taxMinor)
        taxIncludedMinor = minor(.taxIncludedMinor)
        discountMinor = minor(.discountMinor)
        totalMinor = minor(.totalMinor)
    }
}

struct SupabaseBillLine: Decodable {
    let name:           String
    let quantity:       Int64?
    let unitPriceMinor: Int64?
    let totalMinor:     Int64
}

struct SupabaseReceipt: Decodable {
    let storeName:     String
    let date:          String?
    let paymentMethod: String?
    let subtotal:      Double?
    let tax:           Double?
    let total:         Double?
    let items:         [SupabaseReceiptItem]

    enum CodingKeys: String, CodingKey {
        case storeName     = "storeName"
        case date
        case paymentMethod = "paymentMethod"
        case subtotal, tax, total, items
    }
}

struct SupabaseReceiptItem: Decodable {
    let name:           String
    let normalizedName: String
    let quantity:       Int
    let unitPrice:      Double
    let totalPrice:     Double
    let confidence:     Double

    enum CodingKeys: String, CodingKey {
        case name
        case normalizedName = "normalizedName"
        case quantity, unitPrice, totalPrice, confidence
    }
}

// MARK: - Cooperative Sharing Models
//
// These mirror the Supabase tables behind shared lists:
//   list_shares    — membership rows (one per member incl. the owner)
//   share_invites  — single-use join tokens (clearlist://joinList?token=…)
//   list_activity  — human-readable event feed per shared list
// plus the row shapes used by SharedListSyncEngine for pull/reconcile.

/// One member of a shared list (a `list_shares` row).
struct ListShareMember: Decodable, Identifiable, Equatable {
    let id:          String
    let listId:      String
    let userId:      String
    let role:        String          // "owner" | "editor" | "viewer"
    let displayName: String?
    /// This member muted the list's alerts (servers before 20261018120000 don't say).
    var alertsMuted: Bool? = nil

    enum CodingKeys: String, CodingKey {
        case id, role
        case listId      = "list_id"
        case userId      = "user_id"
        case displayName = "display_name"
        case alertsMuted = "alerts_muted"
    }
}

/// What became of an invite link, for the Groups tab.
struct ShareInviteState: Decodable {
    let id: String
    let listId: String
    let createdAt: String
    let expiresAt: String
    let usedBy: String?
    let revokedAt: String?
    let useCount: Int?
    let maxUses: Int?

    enum CodingKeys: String, CodingKey {
        case id
        case listId = "list_id"
        case createdAt = "created_at"
        case expiresAt = "expires_at"
        case usedBy = "used_by"
        case revokedAt = "revoked_at"
        case useCount = "use_count"
        case maxUses = "max_uses"
    }

    /// Nil when a time can't be read: that link is left alone.
    var link: AttentionInvites.Link? {
        guard let created = SupabaseTimestamp.parse(createdAt), let expires = SupabaseTimestamp.parse(expiresAt)
        else { return nil }
        return AttentionInvites.Link(id: id, listID: listId.lowercased(), created: Int(created.timeIntervalSince1970),
                                     expires: Int(expires.timeIntervalSince1970),
                                     used: usedBy != nil || (useCount ?? 0) >= (maxUses ?? 1), revoked: revokedAt != nil)
    }
}

/// A single-use share invite (a `share_invites` row).
struct ShareInvite: Decodable, Identifiable {
    let id:        String
    let listId:    String
    let role:      String
    let expiresAt: String

    enum CodingKeys: String, CodingKey {
        case id, role
        case listId    = "list_id"
        case expiresAt = "expires_at"
    }

    /// The link a recipient taps to join. `clearl1st.mwbm.io` opens ClearList.
    /// The server stores only a hash of the token, so the link exists only on
    /// the device that created the invite.
    @MainActor var joinURLString: String? {
        InviteTokenStore.token(forInvite: id).map { ShareLinks.listInvite(token: $0) }
    }

    /// The link of an invite to a group: the page says "Join the group (N lists)" (P5). The page makes no request, so the
    /// count rides in the link (OWNER REVIEW).
    @MainActor func joinURLString(groupLists: Int?) -> String? {
        InviteTokenStore.token(forInvite: id).map { ShareLinks.listInvite(token: $0, groupLists: groupLists) }
    }
}

/// Raw invite tokens, kept in the Keychain of the device that created them.
enum InviteTokenStore {
    private static func account(_ inviteID: String) -> String { "inviteToken.\(inviteID.lowercased())" }

    static func save(_ token: String, forInvite inviteID: String) {
        KeychainService.set(token, forAccount: account(inviteID))
    }

    static func token(forInvite inviteID: String) -> String? {
        KeychainService.get(account: account(inviteID))
    }

    static func remove(forInvite inviteID: String) {
        KeychainService.set(nil, forAccount: account(inviteID))
    }
}

/// HTTPS links handed out from the app. The host opens ClearList when it is
/// installed, and the same page lets someone join in the browser.
enum ShareLinks {
    static let origin = "https://clearl1st.mwbm.io"

    /// Share the app itself.
    static let app = "\(origin)/get"

    /// The privacy policy (web/src/pages/Legal.tsx `PrivacyPage`), Settings ▸ About ▸ Privacy Policy. Not a universal
    /// link, so it opens in the browser.
    static let privacy = "\(origin)/privacy"

    /// Share one list so the other person can join the cooperative list.
    static func listInvite(token: String, groupLists: Int? = nil) -> String {
        var parts = URLComponents(string: "\(origin)/join")
        parts?.queryItems = [URLQueryItem(name: "token", value: token)]
        // A group's invite says so (`layout=group&lists=N`); the page shows the count and never asks the server.
        if let groupLists { parts?.queryItems?.append(contentsOf: [URLQueryItem(name: "layout", value: "group"),
                                                                    URLQueryItem(name: "lists", value: String(min(max(groupLists, 0), 50)))]) }
        return parts?.string ?? "\(origin)/join?token=\(token)"
    }
}

/// Response from `rpc/accept_invite`.
struct AcceptInviteResult: Decodable {
    let success:        Bool?
    let error:          String?
    let role:           String?
    let listId:         String?
    let listName:       String?
    let listEmoji:      String?
    let listType:       String?
    let accentColorHex: String?
    let budget:         Double?
    let ownerId:        String?
    /// The root's layout: `nil`, `"itinerary"` or `"group"` (servers before 20261219100000 send none).
    var layout:         String? = nil

    enum CodingKeys: String, CodingKey {
        case success, error, role, budget, layout
        case listId         = "list_id"
        case listName       = "list_name"
        case listEmoji      = "list_emoji"
        case listType       = "list_type"
        case accentColorHex = "accent_color_hex"
        case ownerId        = "owner_id"
    }
}

/// A `list_activity` row.
struct ListActivityRow: Decodable, Identifiable {
    let id:        String
    let userId:    String
    let userName:  String
    let action:    String          // added|checked|unchecked|deleted|joined|left|claimed|assigned|unassigned
    let itemName:  String?
    let itemEmoji: String?
    let createdAt: String
    /// Who an "assigned" item went to.
    var targetName: String? = nil
    /// How many a bulk "cleared" row stands for (servers before 20261219100100 send none).
    var itemCount: Int? = nil

    enum CodingKeys: String, CodingKey {
        case id, action
        case itemCount = "item_count"
        case userId    = "user_id"
        case userName  = "user_name"
        case itemName  = "item_name"
        case itemEmoji = "item_emoji"
        case createdAt = "created_at"
        case targetName = "target_name"
    }
}

/// A `list_items` row as fetched for reconcile / received over realtime.
struct RemoteListItem: Decodable {
    let id:             String
    let listId:         String
    let name:           String
    let emoji:          String?
    let quantity:       Double
    let unit:           String
    let category:       String
    let sortOrder:      Int
    let isChecked:      Bool
    let checkedAt:      String?
    let checkedBy:      String?
    let notes:          String?
    let price:          Double?
    let recipeSource:   String?
    let deletedAt:      String?
    let updatedAt:      String
    let lastModifiedBy: String?
    /// Who added the item and when the server first stored it (see `ItemAttribution`).
    var addedBy:        String? = nil
    var createdAt:      String? = nil
    /// Who's getting it (servers before 20261017120000 send neither).
    var assigneeID:     String? = nil
    var assigneeName:   String? = nil
    /// When it's due (servers before 20261019120000 don't send it).
    var dueAt:          String? = nil
    /// The item's https link (servers before 20261107120000 don't send it).
    var link:           String? = nil
    /// Crossed out, when and by whom (servers before 20261107130000 send neither).
    var crossedOutAt:   String? = nil
    var crossedOutBy:   String? = nil
    /// Plan fields (servers before 20261107150000 send none of them). `cost_minor` is a `bigint`,
    /// which PostgREST returns as a JSON number.
    var startAt:          String? = nil
    var endAt:            String? = nil
    var durationMinutes:  Int?    = nil
    var dayDate:          String? = nil
    var placeName:        String? = nil
    var placeAddress:     String? = nil
    var placeLat:         Double? = nil
    var placeLng:         Double? = nil
    var placeMapsID:      String? = nil
    var placeTz:          String? = nil
    var bookingRef:       String? = nil
    var costMinor:        Int?    = nil
    var currency:         String? = nil
    var travelModeToNext: String? = nil
    /// The link's starting price, one group (servers before 20261107200100 send none of them). `link_price_minor`
    /// is a `bigint` (a JSON number), `link_price_at` a timestamp (`SupabaseTimestamp.parse`).
    var linkPriceMinor:    Int64?  = nil
    var linkPriceCurrency: String? = nil
    var linkPriceAt:       String? = nil
    var linkPriceKey:      String? = nil
    /// A planned meal, and what a meal plan put on the item (servers before 20261226100000 send neither).
    var meal:              String? = nil
    var mealShopping:      String? = nil
    /// A booking's cancel-by date (servers before 20261228100000 don't send it).
    var cancelBy:          String? = nil
    /// An item's details (servers before 20270101100000 don't send it; realtime leaves out a long unchanged one).
    @ColumnPresence var facts: InboxJSON? = nil
    var sendsFacts: Bool {
        if _facts.isSent { UniversalColumns.seen() }
        return _facts.isSent
    }
    /// Who added it and who ticked it (account ids; servers before 20261219100100 send neither), and a tick that
    /// waits for an admin (all three or none; never with `is_checked`). Server-stamped: a client never writes them.
    var userId:            String? = nil
    var checkedById:       String? = nil
    var tickPendingBy:     String? = nil
    var tickPendingAt:     String? = nil
    var tickPendingName:   String? = nil
    /// Set when the row is a removal (`removed_kind`: removed, cleared or not_added) and the 30-day scrub.
    var removedAt:         String? = nil
    var removedBy:         String? = nil
    var removedKind:       String? = nil
    var purgedAt:          String? = nil

    enum CodingKeys: String, CodingKey {
        case id, name, emoji, quantity, unit, category, notes, price, link, currency, meal, facts
        case mealShopping    = "meal_shopping"
        case cancelBy        = "cancel_by"
        case userId          = "user_id"
        case checkedById     = "checked_by_id"
        case tickPendingBy   = "tick_pending_by"
        case tickPendingAt   = "tick_pending_at"
        case tickPendingName = "tick_pending_name"
        case removedAt       = "removed_at"
        case removedBy       = "removed_by"
        case removedKind     = "removed_kind"
        case purgedAt        = "purged_at"
        case listId         = "list_id"
        case sortOrder      = "sort_order"
        case isChecked      = "is_checked"
        case checkedAt      = "checked_at"
        case checkedBy      = "checked_by"
        case recipeSource   = "recipe_source"
        case deletedAt      = "deleted_at"
        case updatedAt      = "updated_at"
        case lastModifiedBy = "last_modified_by"
        case addedBy        = "added_by"
        case createdAt      = "created_at"
        case assigneeID     = "assignee_id"
        case assigneeName   = "assignee_name"
        case dueAt          = "due_at"
        case crossedOutAt   = "crossed_out_at"
        case crossedOutBy   = "crossed_out_by"
        case startAt          = "start_at"
        case endAt            = "end_at"
        case durationMinutes  = "duration_minutes"
        case dayDate          = "day_date"
        case placeName        = "place_name"
        case placeAddress     = "place_address"
        case placeLat         = "place_lat"
        case placeLng         = "place_lng"
        case placeMapsID      = "place_maps_id"
        case placeTz          = "place_tz"
        case bookingRef       = "booking_ref"
        case costMinor        = "cost_minor"
        case travelModeToNext = "travel_mode_to_next"
        case linkPriceMinor    = "link_price_minor"
        case linkPriceCurrency = "link_price_currency"
        case linkPriceAt       = "link_price_at"
        case linkPriceKey      = "link_price_key"
    }
}

/// A column that remembers whether the row had it: null and "this server has no such column" decode differently.
@propertyWrapper nonisolated struct ColumnPresence<Value: Decodable>: Decodable {
    var wrappedValue: Value?
    private(set) var isSent: Bool

    init(wrappedValue: Value?) {
        self.wrappedValue = wrappedValue
        isSent = wrappedValue != nil
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        wrappedValue = container.decodeNil() ? nil : try container.decode(Value.self)
        isSent = true
    }
}

extension KeyedDecodingContainer {
    nonisolated func decode<Value>(_ type: ColumnPresence<Value>.Type, forKey key: Key) throws -> ColumnPresence<Value> {
        contains(key) ? try ColumnPresence(from: superDecoder(forKey: key)) : ColumnPresence(wrappedValue: nil)
    }
}

/// A `grocery_lists` row as fetched for reconcile / received over realtime.
nonisolated struct RemoteList: Decodable {
    let id:             String
    let userId:         String
    let name:           String
    let emoji:          String
    let listType:       String
    let accentColorHex: String
    let budget:         Double?
    let deletedAt:      String?
    let updatedAt:      String
    let lastModifiedBy: String?
    /// Event details (servers before 20261019120000 send neither).
    var eventAt:        String? = nil
    var eventPlace:     String? = nil
    /// The event's end and structured place (servers before 20261107140000 send none of them).
    var eventEndAt:     String? = nil
    var placeName:      String? = nil
    var placeAddress:   String? = nil
    var placeLat:       Double? = nil
    var placeLng:       Double? = nil
    var placeMapsID:    String? = nil
    var placeTz:        String? = nil
    /// The tree columns (servers before 20261107150000 send none of them; `root_list_id` is the server's).
    var layout:            String? = nil
    var parentListID:      String? = nil
    var rootListID:        String? = nil
    var sortOrderInParent: Int?    = nil
    /// The group this list is in, and the List Rules (servers before 20261219100000 send none of them).
    var groupID:           String? = nil
    var ruleMembersAdd:    Bool?   = nil
    var ruleMembersTick:   Bool?   = nil
    var ruleTickApproval:  Bool?   = nil
    var ruleMembersClear:  Bool?   = nil
    var ruleMembersDeleteOwn: Bool? = nil
    var rulesFollowGroup:  Bool?   = nil
    var rulesRev:          Int?    = nil
    /// A project's type (servers before 20261223100000 don't send it), and the budget of a project or a trip.
    @ColumnPresence var projectType: String? = nil
    var projectBudgetMinor:     Int?    = nil
    var projectBudgetCurrency:  String? = nil
    /// The row carries the project columns at all, null or not.
    var sendsProjectColumns: Bool { _projectType.isSent }
    /// The trip hub's (servers before 20261228100000 send neither). Realtime also leaves a long draft out of a row whose
    /// other columns changed: not sent is never "taken away".
    @ColumnPresence var travellers: Int? = nil
    @ColumnPresence var stayDraft: String? = nil
    var sendsTripColumns: Bool { _travellers.isSent }
    var sendsStayDraft: Bool { _stayDraft.isSent }
    /// What the list is for (servers before 20270101100000 don't send it).
    @ColumnPresence var purpose: String? = nil
    var sendsPurpose: Bool {
        if _purpose.isSent { UniversalColumns.seen() }
        return _purpose.isSent
    }

    enum CodingKeys: String, CodingKey {
        case id, name, emoji, budget, layout, travellers, purpose
        case projectType           = "project_type"
        case projectBudgetMinor    = "project_budget_minor"
        case projectBudgetCurrency = "project_budget_currency"
        case stayDraft         = "stay_draft"
        case groupID           = "group_id"
        case ruleMembersAdd    = "rule_members_add"
        case ruleMembersTick   = "rule_members_tick"
        case ruleTickApproval  = "rule_tick_approval"
        case ruleMembersClear  = "rule_members_clear"
        case ruleMembersDeleteOwn = "rule_members_delete_own"
        case rulesFollowGroup  = "rules_follow_group"
        case rulesRev          = "rules_rev"
        case parentListID      = "parent_list_id"
        case rootListID        = "root_list_id"
        case sortOrderInParent = "sort_order_in_parent"
        case userId         = "user_id"
        case listType       = "list_type"
        case accentColorHex = "accent_color_hex"
        case deletedAt      = "deleted_at"
        case updatedAt      = "updated_at"
        case lastModifiedBy = "last_modified_by"
        case eventAt        = "event_at"
        case eventPlace     = "event_place"
        case eventEndAt     = "event_end_at"
        case placeName      = "place_name"
        case placeAddress   = "place_address"
        case placeLat       = "place_lat"
        case placeLng       = "place_lng"
        case placeMapsID    = "place_maps_id"
        case placeTz        = "place_tz"
    }
}

/// A `grocery_lists` row's tree columns, as `patchListMetadataRow` asks for them back
/// (`select=id,layout,parent_list_id,root_list_id,sort_order_in_parent`): the shape the server stored.
struct RemoteListShape: Decodable, Equatable {
    var id:                String? = nil
    var layout:            String? = nil
    var parentListID:      String? = nil
    var rootListID:        String? = nil
    var sortOrderInParent: Int?    = nil
    var groupID:           String? = nil

    enum CodingKeys: String, CodingKey {
        case id, layout
        case parentListID      = "parent_list_id"
        case rootListID        = "root_list_id"
        case sortOrderInParent = "sort_order_in_parent"
        case groupID           = "group_id"
    }

    /// The `select` that returns it.
    static let select = "id,layout,parent_list_id,root_list_id,sort_order_in_parent,group_id"
}

/// The one body shape per table this app writes. Shared pushes, the first
/// share and the personal backup all build rows here; callers bring the
/// models within `ServerBounds` first.
///
/// `soleWriter`: the row is the owner's alone, so it sends every optional
/// column, null when unset (API_CONTRACT §5.2, §8). Only the first share and
/// the personal backup pass it: they upsert the same ids, so without the nulls
/// a value cleared since the last backup would survive on the server and come
/// back to every member with the next pull. Any other full row (a shared
/// list's insert or PATCH fallback) leaves unset optional columns out, so it
/// never erases what another member set.
enum SupabaseRows {
    /// A `grocery_lists` row. Pin and archive are personal: only a personal
    /// list or the owner's copy writes them. `backup` (the personal backup's
    /// sole-writer rows) sends the tree's structure only once set, never as
    /// nulls: a device that hasn't yet received a move of the list into a
    /// shared trip must not move it back out (M5 review finding 8). The first
    /// share sends all four, null when unset, so its row is reshaped.
    /// `structureBackedUp` (a backup only): this device's last backup of the
    /// list sent a shape, so a list it has since moved out of a personal trip,
    /// or turned back into a plain list, sends the four nulls (review 2, S3):
    /// otherwise its row stays live under the old root and counts toward that
    /// trip's 50 lists.
    @MainActor static func list(_ list: ClearList, userID: String?, soleWriter: Bool = false, backup: Bool = false,
                                structureBackedUp: Bool = false) -> [String: Any] {
        var row: [String: Any] = [
            "id":               list.id.uuidString,
            "name":             list.name,
            "emoji":            list.emoji,
            "list_type":        list.listType.rawValue,
            "accent_color_hex": list.accentColorHex,
            "is_permanent":     list.isPermanent,
            "budget":           ServerBounds.amount(list.budget).map { $0 as Any } ?? NSNull()
        ]
        // Only once set (a server without these columns still takes every other
        // list), unless the owner is the only writer: then all of them.
        let metadata = SyncedListMetadata(list)
        if list.shareRole == nil || list.shareRole == "owner" {
            row["is_pinned"] = list.isPinned
            row["is_archived"] = list.isArchived
            // Only the owner's or a personal copy ever writes a tree's shape (M5 §1.7), as one group.
            let structure = soleWriter && (!backup || structureBackedUp)
                ? metadata.soleWriterStructureFields : metadata.structureFields
            for (column, value) in structure { row[column] = value }
        }
        for (column, value) in soleWriter ? metadata.soleWriterEventFields : metadata.eventFields { row[column] = value }
        // Only a list that is or was a project: every other row is as it always was. A backup never nulls them.
        for (column, value) in soleWriter && !backup ? metadata.soleWriterProjectFields : metadata.projectFields { row[column] = value }
        // Only a list that has a purpose names the column; one taken away is cleared by a sole writer.
        if let purpose = metadata.purpose, !purpose.isEmpty { row["purpose"] = purpose }
        if soleWriter, list.purpose == "", UniversalColumns.live { row["purpose"] = NSNull() }
        // Only what the trip has, or had and a sole writer clears: every other list's row is as it always was.
        for (column, value) in metadata.trip?.columns ?? [:] { row[column] = value }
        if soleWriter, metadata.trip != nil {
            if list.travellers == 0 { row["travellers"] = NSNull() }
            if list.stayDraftJSON == "" { row["stay_draft"] = NSNull() }
            if list.projectBudgetMinor == 0 { row["project_budget_minor"] = NSNull(); row["project_budget_currency"] = NSNull() }
        }
        if let userID { row["user_id"] = userID }
        return row
    }

    /// A `list_items` row with every synced column (explicit NULLs). deleted_at
    /// is left out so a stale upsert can't revive an item a collaborator
    /// deleted; updated_at (the pull cursor) is server-stamped. added_by is
    /// only ever stored on insert (the server freezes it afterwards). The
    /// optional columns only once set, or all of them for a `soleWriter` row.
    /// `backup` marks the personal backup, which only its owner reads: it keeps the details' quotes and the like.
    @MainActor static func item(_ item: ListItem, listID: UUID, userID: String?, soleWriter: Bool = false,
                                backup: Bool = false) -> [String: Any] {
        var fields = SyncedItemFields(item)
        if backup { fields.facts = ItemFactsWire.shared(item.factsJSON) }
        var row = soleWriter ? fields.soleWriterBodyFields : fields.fullBodyFields
        row["id"] = item.id.uuidString
        row["list_id"] = listID.uuidString
        row["source"] = "manual"
        row["added_by"] = item.addedBy.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) as Any } ?? NSNull()
        // Not in `optionalColumns`: only an item that had one names the column, so a server without
        // 20261226100000 or 20261228100000 takes every other row. One taken away ("") is cleared, as those columns are.
        if soleWriter {
            if item.mealJSON == "" { row["meal"] = NSNull() }
            if item.mealShoppingJSON == "" { row["meal_shopping"] = NSNull() }
            if item.cancelByText == "" { row["cancel_by"] = NSNull() }
            // A first share overwrites what a backup left, even when nothing of it can be sent now.
            if item.factsJSON == "" || (!backup && item.factsJSON != nil && fields.facts == nil), UniversalColumns.live {
                row["facts"] = NSNull()
            }
        }
        if let userID { row["user_id"] = userID }
        return row
    }
}

/// Robust Postgres timestamptz parsing/formatting (microseconds + offsets).
nonisolated enum SupabaseTimestamp {
    private static let isoFractional: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()
    private static let isoPlain = ISO8601DateFormatter()
    private static let microFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd'T'HH:mm:ss.SSSSSSxxxxx"
        return f
    }()
    private static let secondsFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd'T'HH:mm:ssxxxxx"
        return f
    }()

    /// Nil for nil, unreadable text, and PostgREST's `"infinity"` / `"-infinity"`
    /// (valid timestamptz input that no instant represents): absent, never a date.
    static func parse(_ string: String?) -> Date? {
        guard let s = string, !isInfinite(s) else { return nil }
        return isoFractional.date(from: s)
            ?? isoPlain.date(from: s)
            ?? microFormatter.date(from: s)
            ?? secondsFormatter.date(from: s)
    }

    /// UTC "Z" form — deliberately avoids '+' so values are query-string safe.
    static func string(from date: Date) -> String {
        isoPlain.string(from: date)
    }

    /// Postgres' infinite timestamps, in any case, with an optional sign.
    private static func isInfinite(_ s: String) -> Bool {
        let word = s.trimmingCharacters(in: .whitespaces).lowercased()
        return word == "infinity" || word == "-infinity" || word == "+infinity"
    }
}

// MARK: - Errors

enum SupabaseError: LocalizedError {
    case notAuthenticated
    case invalidURL
    case encodingFailed
    case httpError(statusCode: Int, message: String)
    /// The app's own account-lifecycle refusal (deletion pending/running), written for people.
    case accountLifecycle(String)
    case decodingFailed(String)
    case rateLimited(String)
    case missingConfig
    /// Input the server would refuse, explained for people (e.g. a name too long).
    case invalidInput(String)

    /// The server's reply for an account whose deletion is pending or complete.
    static let accountUnavailable = "Account unavailable"
    static let accountUnavailableMessage = "Account deletion is in progress, so this account can't do that. Your personal data remains available."

    var errorDescription: String? {
        switch self {
        case .notAuthenticated:        return "Not signed in to Supabase."
        case .invalidURL:              return "Invalid Supabase URL."
        case .encodingFailed:          return "Failed to encode the request."
        case .httpError(403, Self.accountUnavailable): return Self.accountUnavailableMessage
        case .accountLifecycle(let m): return m
        case .httpError(let c, let m): return "Supabase error \(c): \(m)"
        case .decodingFailed(let s):   return "Could not decode Supabase response: \(s)"
        case .rateLimited(let m):      return m
        case .missingConfig:           return "Supabase anon key is not configured."
        case .invalidInput(let m):     return m
        }
    }

    /// The message every tree refusal starts with (`grocery_lists_tree_guard`, 20261107150000).
    static let treeRefusalPrefix = "clearlist_tree:"

    /// The server refused a tree shape (M5 §4.9): HTTP 400 whose body has `code` 23514 and a message
    /// starting `clearlist_tree:` (`sharingRequest` keeps only such a message under that prefix; a plain
    /// CHECK violation, also 23514, names its constraint instead).
    var isTreeRefusal: Bool {
        guard case .httpError(400, let message) = self else { return false }
        return message.hasPrefix(Self.treeRefusalPrefix)
    }

    /// The refusal's hint (`has_children`, `parent_missing`, `other_owner`, `not_a_trip`, `too_deep`,
    /// `shared`, `too_many`, `has_bills`), or nil when `data` with `status` isn't a tree refusal.
    static func treeRefusalHint(status: Int, data: Data) -> String? {
        guard status == 400, let body = try? JSONDecoder().decode(SupabaseErrorBody.self, from: data),
              body.code == "23514", body.message?.hasPrefix(treeRefusalPrefix) == true else { return nil }
        return body.hint ?? ""
    }

    /// A server without the projects migration refused a `project_*` column (400 `PGRST204`); `sharingRequest`
    /// gives it this message. OWNER REVIEW.
    static let projectsUnavailableMessage = "Projects can't be shared or synced yet. Update ClearList and try again later."

    var isMissingProjectColumns: Bool {
        if case .httpError(400, let message) = self { return message == Self.projectsUnavailableMessage }
        return false
    }

    /// PostgREST's answer to a call of a function (or argument list) this database doesn't have: 404 `PGRST202`.
    static func isMissingRPC(status: Int, data: Data) -> Bool {
        status == 404 && (try? JSONDecoder().decode(SupabaseErrorBody.self, from: data))?.code == "PGRST202"
    }

    /// The guard's hint for a stop that holds bills moving to another trip or out of its tree (20261107160100):
    /// its bills, claims and settlements stay with the trip's people (seams review S3).
    static let stopHasBillsHint = "has_bills"

    /// A tree refusal's message with its hint kept at the end, as " [hint]" (`sharingRequest`), so callers can
    /// tell the refusals apart (`treeRefusalReason`); still prefixed `clearlist_tree:`.
    static func treeRefusalMessage(_ message: String, hint: String) -> String {
        hint.isEmpty ? message : "\(message) [\(hint)]"
    }

    /// The tree refusal's hint (`has_bills`, `too_deep`, …), nil for any other error or a refusal without one.
    var treeRefusalReason: String? {
        guard isTreeRefusal, case .httpError(_, let message) = self, message.hasSuffix("]"),
              let open = message.range(of: " [", options: .backwards) else { return nil }
        let hint = message[open.upperBound..<message.index(before: message.endIndex)]
        return hint.isEmpty ? nil : String(hint)
    }

    /// The server kept a stop in its trip because it has bills.
    var isStopWithBillsRefusal: Bool { treeRefusalReason == Self.stopHasBillsHint }
}

// MARK: - SupabaseManager

/// Singleton that manages Supabase auth, REST calls, and Edge Function invocations.
/// All async methods are safe to call from any actor context.
extension Notification.Name {
    static let supabaseSessionRefreshed = Notification.Name("clearlist.supabaseSessionRefreshed")
}

@MainActor
final class SupabaseManager: ObservableObject {

    static let shared = SupabaseManager()

    // Published so Views can react to sign-in/out without explicit observation.
    @Published private(set) var session: SupabaseSession?
    @Published private(set) var accountGeneration = UUID()
    private let identity: AccountRequestGate
    private(set) var initialAccountScope = "guest"
    @Published private(set) var pendingDeletionAttempt: AccountDeletionAttempt?
    var hasPendingAccountDeletion: Bool { pendingDeletionAttempt?.scope == accountScope }
    private let deletionAttemptKey = "pendingAccountDeletionV1"
    private let deletionFlight = AccountDeletionFlight()

    var accountScope: String { identity.lease.scope }
    var accountLease: AccountLease { identity.lease }
    /// Only a previously persisted ownership marker can assign legacy queues.
    let legacyOwnerScope: String? = {
        let key = "legacySharedOwnerV1"
        let captured = KeychainService.get(account: key)
            ?? KeychainService.get(account: "collaborationDataOwner") ?? "unassigned"
        KeychainService.set(captured, forAccount: key)
        return captured == "unassigned" ? nil : captured
    }()

    func validate(_ lease: AccountLease) throws {
        try identity.validate(lease)
        try Task.checkCancellation()
        if let inherited = AccountOperation.lease { try identity.validate(inherited) }
    }

    private func prepareIdentityTransition(completingDeletion: Bool = false) throws {
        guard completingDeletion || !hasPendingAccountDeletion else {
            throw SupabaseError.accountLifecycle("Account deletion is in progress. Retry deletion before signing out or changing accounts; your personal data remains available.")
        }
        try syncEngine.saveBeforeAccountTransition()
        PendingInvitePolicy.clearOnLeaving(scope: accountScope)
        try AppGroupService.deactivateAccountScope()
        Self.forgetOpenRequests(in: .standard)
        HomeFeedStore.shared.forget()
        WidgetCenter.shared.reloadAllTimelines()
        ShoppingActivityService.shared.endAll()
        WatchConnectivityService.shared.sendListsToWatch()
    }

    /// The list, the bill and the payment a notification, widget or link asked to open: the old account's, so an
    /// account transition forgets them (M7 review N8: the bill was left behind; M8 §9.10 adds the payment).
    nonisolated static func forgetOpenRequests(in defaults: UserDefaults) {
        defaults.removeObject(forKey: "clearlist.openListID")
        defaults.removeObject(forKey: "clearlist.openBillID")
        defaults.removeObject(forKey: AlertRoute.openSettlementKey)
        defaults.removeObject(forKey: DismissedInvites.key)
    }

    /// For tests: what an account switch does to the requests already under way (a new generation of the
    /// same account, so their replies are refused), touching nothing stored.
    func startNewAccountGenerationForTesting() {
        identity.transition(to: accountScope)
        accountGeneration = identity.lease.generation
    }

    /// No fallible work belongs after the secure auth-state commit.
    private func commitIdentityTransition(to scope: String) {
        let store = syncEngine.configuredContext
        // Now, not at the next sweep: the old account's item names leave the schedule and the lock screen.
        NotificationService.shared.accountSwitched(in: store)
        syncEngine.resetForAccountTransition()
        refreshTask?.cancel()
        refreshTask = nil
        proactiveRefresh?.cancel()
        proactiveRefresh = nil
        cachedDisplayName = nil
        appleProvidedName = nil
        identity.transition(to: scope)
        accountGeneration = identity.lease.generation
    }

    private let sessionKeychainAccount = "supabaseSession"
    private let decoder = JSONDecoder()

    /// Single in-flight token refresh shared by concurrent callers.
    private var refreshTask: Task<SupabaseSession, Error>?

    /// Cached `clearlist_profiles.display_name` for the signed-in user.
    /// Used for presence, activity attribution, and `checked_by` stamping.
    private(set) var cachedDisplayName: String?
    /// The name Apple shared at this sign-in (first authorization only); the
    /// display-name prompt offers it.
    private(set) var appleProvidedName: String?

    private convenience init() {
        #if DEBUG
        if let test = LiveInboxTest.launched {
            self.init(transport: { try await URLSession.shared.data(for: $0) },
                      session: SupabaseSession(accessToken: test.token, refreshToken: test.token, expiresAt: .distantFuture, userId: test.person))
            return
        }
        #endif
        self.init(launchingWith: { try await URLSession.shared.data(for: $0) })
    }

    /// The app's launch (`shared`), or a test's relaunch whose requests go through `transport`: the session and any
    /// pending account deletion are read back from the Keychain.
    init(launchingWith transport: @escaping (URLRequest) async throws -> (Data, URLResponse)) {
        identity = AccountRequestGate(transport: transport)
        loadSessionFromKeychain()
        initialAccountScope = accountScope
    }

    /// The sync engine an account transition saves, suspends, resets and clears: the app's, unless a test names its
    /// own (an engine that runs on this manager).
    weak var syncEngineForTesting: SharedListSyncEngine?
    private var syncEngine: SharedListSyncEngine { syncEngineForTesting ?? .shared }

    /// For tests: a manager whose requests go through `transport`, signed in
    /// with `session`, reading and writing no stored session.
    init(transport: @escaping (URLRequest) async throws -> (Data, URLResponse), session: SupabaseSession) {
        identity = AccountRequestGate(scope: session.userId.lowercased(), transport: transport)
        self.session = session
        initialAccountScope = accountScope
    }

    // ── Computed ────────────────────────────────────────────────────────────

    /// A stored session counts as signed in even after the access token lapses:
    /// the refresh token stays valid until the server revokes it, and every
    /// authenticated request refreshes on demand.
    var isAuthenticated: Bool { session != nil }

    var currentUserId: String? { session?.userId }

    // ── MARK: Auth ───────────────────────────────────────────────────────────

    /// Sign out — clears the local session.
    func signOut() throws {
        let leaving = accountScope
        try prepareIdentityTransition()
        try saveAuthState(PersistedAuthState(session: nil, deletionAttempt: nil))
        commitIdentityTransition(to: "guest")
        session = nil
        // Smart Inbox: a forced sign-out (a refresh the server refused) comes here too, so the inbox's outbox,
        // cache and capture key for the account go with the session, not only through Settings (S1-L7).
        if leaving != "guest" {
            InboxStore.shared.forget(scope: leaving)
            // The push token may still be registered to the account that ended (forced, or offline): re-key it later.
            ListAlerts.shared.sessionEnded()
        }
    }

    /// Refresh the access token using the stored refresh token.
    /// Called automatically by request methods when the access token is expired.
    ///
    /// Coalesced: concurrent callers share one in-flight refresh. Supabase rotates refresh tokens, so firing
    /// several refreshes at once would invalidate all but the first.
    @discardableResult
    func refreshSession() async throws -> SupabaseSession {
        let lease = accountLease
        try validate(lease)
        guard !hasPendingAccountDeletion else { throw CancellationError() }
        if let inFlight = refreshTask {
            let refreshed = try await inFlight.value
            try validate(lease)
            return refreshed
        }
        guard let current = session else { throw SupabaseError.notAuthenticated }

        let task = Task<SupabaseSession, Error> {
            try await Self.retryingOnceOnNetworkLoss {
                try await self.authRequest(
                    path: "/auth/v1/token?grant_type=refresh_token",
                    body: ["refresh_token": current.refreshToken]
                ).session
            }
        }
        refreshTask = task
        defer { if accountLease == lease { refreshTask = nil } }

        do {
            let newSession = try await task.value
            try validate(lease)
            try persist(session: newSession)
            return newSession
        } catch SupabaseError.httpError(let status, let message) where (400...401).contains(status) {
            // The refresh token was revoked or already rotated elsewhere.
            if accountLease == lease, session?.refreshToken == current.refreshToken { try signOut() }
            throw SupabaseError.httpError(statusCode: status, message: message)
        }
    }

    /// Supabase rotates the refresh token as it answers. When the response is
    /// lost (connection dropped, timeout) the server may already have rotated
    /// it, and it honours the old token again only within a short reuse
    /// window. Retry once at once: waiting for the next request would get
    /// HTTP 400 and sign the user out mid-trip.
    static func retryingOnceOnNetworkLoss<T>(_ operation: () async throws -> T) async throws -> T {
        do {
            return try await operation()
        } catch let error as URLError where error.code != .cancelled {
            try Task.checkCancellation()
            return try await operation()
        }
    }

    /// Refreshes the access token when it has expired or is about to.
    /// Network failures keep the session so the next attempt can succeed.
    @discardableResult
    func refreshIfNeeded() async -> String? {
        try? await validToken()
    }

    // ── MARK: Apple Sign-In ──────────────────────────────────────────────────

    /// Sign in with Apple ID via Supabase OIDC token exchange.
    ///
    /// - Parameters:
    ///   - identityToken: The raw JWT Apple provides in `ASAuthorizationAppleIDCredential.identityToken`.
    ///   - rawNonce:      The *unhasked* nonce string you generated before the Apple request.
    ///                    Apple embeds `sha256(rawNonce)` in the JWT; Supabase reverifies it.
    ///   - fullName:      Name components from Apple (only non-nil on first sign-in).
    @discardableResult
    func signInWithApple(
        identityToken: String,
        rawNonce: String,
        fullName: PersonNameComponents? = nil
    ) async throws -> SupabaseSession {
        let lease = accountLease
        let (session, email) = try await authRequest(
            path: "/auth/v1/token?grant_type=id_token",
            body: ["provider": "apple", "id_token": identityToken, "nonce": rawNonce]
        )
        try validate(lease)
        try persist(session: session)

        // Upsert the profile with Apple's display name (non-nil only on first sign-in)
        let displayName: String? = fullName.flatMap { parts in
            let joined = [parts.givenName, parts.familyName]
                .compactMap { $0 }
                .joined(separator: " ")
                .trimmingCharacters(in: .whitespaces)
            return joined.isEmpty ? nil : joined
        }
        appleProvidedName = displayName
        await createOrUpdateProfile(userId: session.userId, displayName: displayName, email: email)
        return session
    }

    // ── MARK: Profile ─────────────────────────────────────────────────────────

    /// Upserts the user's `clearlist_profiles` row.
    /// The row is auto-created by a Supabase DB trigger; this call adds display name / email.
    /// Non-fatal — if it fails the user is still signed in.
    private func createOrUpdateProfile(userId: String, displayName: String?, email: String?) async {
        // clearlist_profiles' primary key is `id` (FK to auth.users). The row is
        // auto-created by the handle_new_user trigger; this upsert enriches it.
        var body: [String: Any] = ["id": userId]
        if let name = displayName, !name.isEmpty {
            body["display_name"] = ServerBounds.text(name, limit: ServerBounds.displayNameLength)
        }
        if let email, !email.isEmpty { body["email"] = email }
        _ = try? await sharingRequest(path: "/rest/v1/clearlist_profiles", method: "POST", body: body,
                                      prefer: "resolution=merge-duplicates,return=minimal")
    }

    /// Soft-deletes a list the caller owns and its items (sets deleted_at), e.g.
    /// the server copy left behind when an owner deletes a list after sharing.
    func softDeleteList(id: String) async throws {
        let body = ["deleted_at": SupabaseTimestamp.string(from: Date())]
        _ = try await sharingRequest(path: "/rest/v1/grocery_lists?id=eq.\(id)", method: "PATCH",
                                     body: body, prefer: "return=minimal")
        _ = try await sharingRequest(path: "/rest/v1/list_items?list_id=eq.\(id)&deleted_at=is.null",
                                     method: "PATCH", body: body, prefer: "return=minimal")
    }

    /// Soft-deletes one list row only (M5 §4.9): a stop, whose sub-stops and plans the server deletes
    /// (`grocery_lists_tree_delete`). `deletedAt` is the queued instant, so a retry sends the same one. Any
    /// 2xx is done (a row already gone matches nothing and still answers 204).
    func softDeleteListOnly(id: String, deletedAt: String) async throws {
        _ = try await sharingRequest(path: "/rest/v1/grocery_lists?id=eq.\(id.lowercased())", method: "PATCH",
                                     body: ["deleted_at": deletedAt], prefer: "return=minimal")
    }

    /// A trip's tree below its root (M5 §4.9, `TripTreeSync.treePath`): every live row, plus the tombstones of
    /// `knownIDs` (the tree's lists on this device; deleted stops pile up without bound, so never all of them).
    /// `complete` is false for a full page, whose absences prove nothing (`TripTreeSync.isCompletePull`).
    func fetchTree(rootID: UUID, knownIDs: [UUID]) async throws -> (rows: [RemoteList], complete: Bool) {
        let data = try await sharingRequest(path: TripTreeSync.treePath(rootID: rootID, knownIDs: knownIDs), method: "GET")
        let rows = try decoder.decode([RemoteList].self, from: data)
        return (rows, TripTreeSync.isCompletePull(rowCount: rows.count))
    }

    /// The rows of `ids`, live or tombstoned, wherever they live (an upload's check, M5 §4.6). The owner reads
    /// all of their own rows; ids the caller can't read are simply absent.
    func fetchListRows(ids: [UUID]) async throws -> [RemoteList] {
        let list = Set(ids.map { $0.uuidString.lowercased() }).sorted()
        guard !list.isEmpty else { return [] }
        let data = try await sharingRequest(path: "/rest/v1/grocery_lists?id=in.(\(list.joined(separator: ",")))&select=*",
                                            method: "GET")
        return try decoder.decode([RemoteList].self, from: data)
    }

    // ── MARK: Receipt Parsing (Edge Function) ────────────────────────────────

    /// Sends a base64 receipt image to the Supabase Edge Function.
    /// Returns the parsed receipt response including the scan allowance.
    ///
    /// Throws `ScanLimitError` when the month's AI scans are used up,
    /// `SupabaseError.rateLimited` for too many failed attempts,
    /// `SupabaseError.notAuthenticated` if no valid session exists.
    func parseReceipt(imageBase64: String, mimeType: String = "image/jpeg",
                      redaction: RedactedUpload? = nil) async throws -> SupabaseReceiptResponse {
        var body: [String: Any] = ["imageBase64": imageBase64, "mimeType": mimeType]
        Self.addRedaction(redaction, to: &body)
        let reply = try await edgeFunction("parse-receipt", body: body, timeout: 90)
        return try Self.receiptResponse(status: reply.status, data: reply.data)
    }

    // ── MARK: Photo redaction (GDPR sweep DV-02, docs/gdpr/IMAGE_REDACTION.md §2) ──

    /// Asks `parse-receipt` which runs of the OCR `lines` to paint over (`mode: "redact-plan"`, 15 s). No model
    /// call and no scan used. Any failure throws; the caller treats it as a plan failure and sends no photo.
    func redactPlan(lines: [String]) async throws -> RedactPlan {
        let reply = try await edgeFunction("parse-receipt",
                                           body: ["mode": "redact-plan", "version": RedactionRender.version, "lines": lines],
                                           timeout: 15)
        guard reply.status == 200 else { throw SupabaseError.httpError(statusCode: reply.status, message: "HTTP \(reply.status)") }
        return try JSONDecoder().decode(RedactPlan.self, from: reply.data)
    }

    /// A painted photo's scan carries the OCR text and the plan's digest (§2.2).
    nonisolated static func addRedaction(_ upload: RedactedUpload?, to body: inout [String: Any]) {
        guard let upload else { return }
        body["ocrText"] = upload.ocrText
        body["redaction"] = upload.attachment.json
    }

    /// 409 `REDACTION_STALE`: the plan no longer matches (§2.3). The scan used nothing; the flow plans again once.
    nonisolated static func throwIfRedactionStale(status: Int, data: Data) throws {
        guard status == 409,
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              object["code"] as? String == "REDACTION_STALE" else { return }
        throw PhotoRedactionFailure.stale
    }

    static func receiptResponse(status: Int, data: Data) throws -> SupabaseReceiptResponse {
        let decoder = JSONDecoder()
        try throwIfRedactionStale(status: status, data: data)
        if let limit = ScanLimitError.from(status: status, data: data) { throw limit }
        let message = { (fallback: String) in
            (try? decoder.decode(SupabaseErrorBody.self, from: data))?.displayMessage ?? fallback
        }
        if status == 429 { throw SupabaseError.rateLimited(message("Too many scan attempts. Try again later.")) }
        guard status == 200 else { throw SupabaseError.httpError(statusCode: status, message: message("HTTP \(status)")) }
        do {
            return try decoder.decode(SupabaseReceiptResponse.self, from: data)
        } catch {
            throw SupabaseError.decodingFailed(error.localizedDescription)
        }
    }

    /// Reads a restaurant bill (parse-receipt `mode: "bill"`, M7 §3.1). It reserves one of the same
    /// monthly AI scans as a receipt, and the server gives it back on any failure. `currencyHint` (the
    /// device's currency) is sent only when it's three letters A-Z; the server uses it only when the bill
    /// doesn't show its currency. Throws as `parseReceipt` does, and `BillScanError.unavailable` when the
    /// server has no bill mode yet.
    func parseBill(imageBase64: String, currencyHint: String?, redaction: RedactedUpload? = nil) async throws -> SupabaseBillResponse {
        let reply = try await edgeFunction("parse-receipt",
                                           body: Self.billScanBody(imageBase64: imageBase64, currencyHint: currencyHint, redaction: redaction),
                                           timeout: 90)
        return try Self.billResponse(status: reply.status, data: reply.data)
    }

    /// `{"mode":"bill","imageBase64":…,"currencyHint":…}`, the hint only when it's valid.
    nonisolated static func billScanBody(imageBase64: String, currencyHint: String?,
                                         redaction: RedactedUpload? = nil) -> [String: Any] {
        var body: [String: Any] = ["mode": "bill", "imageBase64": imageBase64]
        if let hint = BillDraft.validCurrency(currencyHint), hint == currencyHint { body["currencyHint"] = hint }
        addRedaction(redaction, to: &body)
        return body
    }

    /// `receiptResponse`'s mapping (402 `scan_limit`, 429, other statuses), for a bill; a 200 without a
    /// `bill` (an older server's grocery `receipt`) is `BillScanError.unavailable`.
    static func billResponse(status: Int, data: Data) throws -> SupabaseBillResponse {
        let decoder = JSONDecoder()
        try throwIfRedactionStale(status: status, data: data)
        if let limit = ScanLimitError.from(status: status, data: data) { throw limit }
        let message = { (fallback: String) in
            (try? decoder.decode(SupabaseErrorBody.self, from: data))?.displayMessage ?? fallback
        }
        if status == 429 { throw SupabaseError.rateLimited(message("Too many scan attempts. Try again later.")) }
        guard status == 200 else { throw SupabaseError.httpError(statusCode: status, message: message("HTTP \(status)")) }
        let response: SupabaseBillResponse
        do {
            response = try decoder.decode(SupabaseBillResponse.self, from: data)
        } catch {
            throw SupabaseError.decodingFailed(error.localizedDescription)
        }
        guard response.bill != nil else { throw BillScanError.unavailable }
        return response
    }

    /// Reads a booking (parse-receipt `mode: "booking"`, M9b §1.4): one of the same monthly AI scans, given back by
    /// the server on any failure. `body` is `bookingScanBody`. Throws as `parseReceipt` does, and
    /// `BookingImportError.unavailable` when the server has no booking mode yet.
    func parseBooking(_ body: [String: Any]) async throws -> SupabaseBookingResponse {
        let reply = try await edgeFunction("parse-receipt", body: body, timeout: 90)
        return try Self.bookingResponse(status: reply.status, data: reply.data)
    }

    /// §1.4 exactly: `{"mode":"booking", <one source>, "today", "locale"?, "tripStart"?, "tripEnd"?}`. An absent
    /// value is left out, never `null`; nothing else (no `currencyHint` or `mimeType`) is sent, and `ocrText` and
    /// `redaction` only with a painted photo (`redaction`, IMAGE_REDACTION.md §2.2).
    /// `locale` is language-REGION of `locale` when both exist; the trip dates go together or not at all.
    nonisolated static func bookingScanBody(source: BookingScanSource, today: String, locale: Locale,
                                            trip: (start: String, end: String)?,
                                            redaction: RedactedUpload? = nil) -> [String: Any] {
        var body: [String: Any] = ["mode": "booking", "today": today]
        if case .imageBase64 = source { addRedaction(redaction, to: &body) }
        switch source {
        case .text(let text): body["text"] = text
        case .imageBase64(let image): body["imageBase64"] = image
        case .pdfBase64(let pdf): body["pdfBase64"] = pdf
        }
        if let language = locale.language.languageCode?.identifier, let region = locale.region?.identifier,
           !language.isEmpty, !region.isEmpty {
            body["locale"] = "\(language)-\(region)"
        }
        if let trip {
            body["tripStart"] = trip.start
            body["tripEnd"] = trip.end
        }
        return body
    }

    /// `billResponse`'s mapping (402 `scan_limit`, 429, other statuses), for a booking; 422 `Unsupported mode`
    /// and a 200 without a `booking` (an older server's grocery `receipt`) are `BookingImportError.unavailable`.
    static func bookingResponse(status: Int, data: Data) throws -> SupabaseBookingResponse {
        let decoder = JSONDecoder()
        try throwIfRedactionStale(status: status, data: data)
        if let limit = ScanLimitError.from(status: status, data: data) { throw limit }
        let message = { (fallback: String) in
            (try? decoder.decode(SupabaseErrorBody.self, from: data))?.displayMessage ?? fallback
        }
        if status == 429 { throw SupabaseError.rateLimited(message("Too many scan attempts. Try again later.")) }
        if status == 422, message("") == BookingImportError.unsupportedModeMessage { throw BookingImportError.unavailable }
        guard status == 200 else { throw SupabaseError.httpError(statusCode: status, message: message("HTTP \(status)")) }
        let response: SupabaseBookingResponse
        do {
            response = try decoder.decode(SupabaseBookingResponse.self, from: data)
        } catch {
            throw SupabaseError.decodingFailed(error.localizedDescription)
        }
        guard response.booking != nil else { throw BookingImportError.unavailable }
        return response
    }

    /// The signed-in account's AI scan allowance this month.
    func fetchScanBalance() async throws -> ScanBalance {
        let data = try await sharingRequest(path: "/rest/v1/rpc/clearlist_scan_balance", method: "POST",
                                            body: [String: String]())
        return try ScanBalance.decodeRPC(data)
    }

    // ── MARK: Shared-list alerts (push) ──────────────────────────────────────

    /// Links this device's APNs token, and its end-to-end push key (`key`, base64 of 32 bytes), to the signed-in
    /// account. A server from before the key migration answers 404 `PGRST202`: the call is repeated once without it.
    func registerPushDevice(token: String, environment: String, key: String?) async throws {
        let path = "/rest/v1/rpc/clearlist_register_push_device"
        var body: [String: Any] = ["p_token": token, "p_environment": environment]
        if let key { body["p_key"] = key }
        let (data, http) = try await sharingResponse(path: path, method: "POST", body: body, prefer: nil, timeout: 30)
        if (200..<300).contains(http.statusCode) { return }
        if key != nil, SupabaseError.isMissingRPC(status: http.statusCode, data: data) {
            _ = try await sharingRequest(path: path, method: "POST", body: ["p_token": token, "p_environment": environment])
            return
        }
        let failure = try? decoder.decode(SupabaseErrorBody.self, from: data)
        throw SupabaseError.httpError(statusCode: http.statusCode, message: failure?.displayMessage ?? "HTTP \(http.statusCode)")
    }

    func unregisterPushDevice(token: String) async throws {
        _ = try await sharingRequest(path: "/rest/v1/rpc/clearlist_unregister_push_device", method: "POST",
                                     body: ["p_token": token])
    }

    /// Tells the server which shared lists this device's shopping Live Activity shows, and the activity's push token,
    /// so other members' ticks reach it as counts (API_CONTRACT §3.4a). `deviceToken` and `activityToken` are
    /// lowercase hex; `lists` are the shared lists only, 1 to 20. Callers ignore every failure, `PGRST202` included.
    func registerLiveActivity(deviceToken: String, lists: [UUID], activityToken: String) async throws {
        _ = try await sharingRequest(path: "/rest/v1/rpc/clearlist_register_live_activity", method: "POST",
                                     body: ["p_device_token": deviceToken, "p_kind": "shopping",
                                            "p_lists": lists.map { $0.uuidString.lowercased() },
                                            "p_activity_token": activityToken])
    }

    /// `clearlist_create_join_code(p_invite)` for the share sheet's "Code for a Watch" (API_CONTRACT §3.43): the raw
    /// answer, whatever its status, for `JoinCodeReply.parse`.
    func joinCodeRequest(inviteID: String) async throws -> (status: Int, data: Data) {
        let (data, http) = try await sharingResponse(path: "/rest/v1/rpc/clearlist_create_join_code", method: "POST",
                                                     body: ["p_invite": inviteID.lowercased()], prefer: nil, timeout: 30)
        return (http.statusCode, data)
    }

    /// Ends the registration above (idempotent; only the caller's own row).
    func endLiveActivity(deviceToken: String) async throws {
        _ = try await sharingRequest(path: "/rest/v1/rpc/clearlist_end_live_activity", method: "POST",
                                     body: ["p_device_token": deviceToken, "p_kind": "shopping"])
    }

    func fetchListAlertPrefs() async throws -> ListAlertPrefs {
        let data = try await sharingRequest(path: "/rest/v1/rpc/clearlist_notification_prefs", method: "POST",
                                            body: [String: String]())
        return try decoder.decode(ListAlertPrefs.self, from: data)
    }

    func setListAlertPrefs(_ prefs: ListAlertPrefs) async throws -> ListAlertPrefs {
        let data = try await sharingRequest(path: "/rest/v1/rpc/clearlist_set_notification_prefs", method: "POST",
                                            body: ["p_items_given": prefs.itemsGiven, "p_items_collected": prefs.itemsCollected])
        return try decoder.decode(ListAlertPrefs.self, from: data)
    }

    /// Replies to a shared list's event: user id → "going" | "maybe" | "not_going".
    func fetchRSVPs(listID: UUID) async throws -> [String: String] {
        struct Row: Decodable { let user_id: String; let status: String }
        let data = try await sharingRequest(
            path: "/rest/v1/list_rsvps?list_id=eq.\(listID.uuidString.lowercased())&select=user_id,status", method: "GET")
        let rows = try decoder.decode([Row].self, from: data)
        return Dictionary(rows.map { ($0.user_id.lowercased(), $0.status) }, uniquingKeysWith: { first, _ in first })
    }

    /// The signed-in member's reply; nil takes it back.
    func setRSVP(listID: UUID, status: String?) async throws {
        _ = try await sharingRequest(path: "/rest/v1/rpc/clearlist_set_rsvp", method: "POST",
                                     body: ["p_list": listID.uuidString.lowercased(), "p_status": status.map { $0 as Any } ?? NSNull()])
    }

    /// Mutes (or unmutes) one shared list's alerts for the signed-in member.
    func setListMuted(listID: UUID, muted: Bool) async throws {
        _ = try await sharingRequest(path: "/rest/v1/rpc/clearlist_set_list_muted", method: "POST",
                                     body: ["p_list": listID.uuidString.lowercased(), "p_muted": muted])
    }

    /// Asks list-notify to tell a shared list what the user just did (see `ListAlerts`).
    func notifyList(listID: UUID, kind: String, itemIDs: [UUID]) async throws -> (status: Int, data: Data) {
        var body: [String: Any] = ["listId": listID.uuidString.lowercased(), "kind": kind]
        if !itemIDs.isEmpty { body["itemIds"] = itemIDs.map { $0.uuidString.lowercased() } }
        return try await edgeFunction("list-notify", body: body, timeout: 20)
    }

    /// Asks list-notify to announce a shared bill to its other members (kind `bill`, M7 §4.1):
    /// `{listId, kind: "bill", billId}`. The server sends it once per bill, for its creator only.
    func notifyBill(listID: UUID, billID: UUID) async throws -> (status: Int, data: Data) {
        try await edgeFunction("list-notify", body: ["listId": listID.uuidString.lowercased(), "kind": "bill",
                                                     "billId": billID.uuidString.lowercased()], timeout: 20)
    }

    /// Asks list-notify to announce a payment's step (kind `settlement`, M8 §3.5.6): `{listId, kind:
    /// "settlement", settlementId}` (any row of the payment). The server picks the step and its hearer.
    func notifySettlement(listID: UUID, settlementID: UUID) async throws -> (status: Int, data: Data) {
        try await edgeFunction("list-notify", body: ["listId": listID.uuidString.lowercased(), "kind": "settlement",
                                                     "settlementId": settlementID.uuidString.lowercased()], timeout: 20)
    }

    /// The ECB's daily rates (the `fx` function, M8 §4.3): `POST {}`; `FxReplies` reads the reply.
    func fx() async throws -> (status: Int, data: Data) {
        try await edgeFunction("fx", body: [:], timeout: 15)
    }

    // ── MARK: Payment links (M8 §5) ──────────────────────────────────────────

    /// The signed-in user's own handles: `GET clearlist_profiles?id=eq.<me>&select=pay_monzo,pay_paypal,pay_revolut`.
    func fetchPaymentHandles() async throws -> (status: Int, data: Data) {
        guard let me = currentUserId?.lowercased() else { throw SupabaseError.notAuthenticated }
        return try await billRequest(path: "/rest/v1/clearlist_profiles?id=eq.\(me)&select=pay_monzo,pay_paypal,pay_revolut",
                                     method: "GET")
    }

    /// One of the signed-in user's own handles (`null` clears it): `PATCH clearlist_profiles?id=eq.<me>`,
    /// always the signed-in id, `Prefer: return=representation` (an empty reply is a refusal).
    func setPaymentHandle(_ provider: PaymentProvider, handle: String?) async throws -> (status: Int, data: Data) {
        guard let me = currentUserId?.lowercased() else { throw SupabaseError.notAuthenticated }
        return try await billRequest(path: "/rest/v1/clearlist_profiles?id=eq.\(me)", method: "PATCH",
                                     body: ["pay_\(provider.rawValue)": handle.map { $0 as Any } ?? NSNull()],
                                     prefer: "return=representation")
    }

    /// The co-members' handles of a list's tree: `rpc/clearlist_payment_links {"p_list"}`.
    func fetchPaymentLinks(listID: UUID) async throws -> (status: Int, data: Data) {
        try await billRequest(path: "/rest/v1/rpc/clearlist_payment_links", method: "POST",
                              body: ["p_list": listID.uuidString.lowercased()])
    }

    /// Asks link-preview for a page's title, picture and price (see
    /// `LinkPreviews.outcome`, which reads the reply). `language` is a BCP 47
    /// tag for the page's Accept-Language; the server falls back to en-GB.
    func linkPreview(url: String, language: String) async throws -> (status: Int, data: Data) {
        try await edgeFunction("link-preview", body: ["url": url, "language": language], timeout: 12)
    }

    /// Asks the weather function for a place's days or one day's hours (see
    /// `WeatherReplies`, which reads the reply; `WeatherRequest` builds the body).
    func weather(_ body: [String: Any]) async throws -> (status: Int, data: Data) {
        try await edgeFunction("weather", body: body, timeout: 15)
    }

    /// Asks the places function for travel times, the `eta` op (see `PlacesETAReply`, which builds the body and
    /// reads the reply). Optimise Day is the only caller: iPhone searches for places with MapKit and gets the gap
    /// rows' times from MKDirections.
    func places(_ body: [String: Any]) async throws -> (status: Int, data: Data) {
        try await edgeFunction("places", body: body, timeout: 15)
    }

    /// POSTs to an Edge Function as the signed-in account and hands back the raw reply.
    private func edgeFunction(_ name: String, body: [String: Any],
                              timeout: TimeInterval) async throws -> (status: Int, data: Data) {
        let lease = accountLease
        let token = try await validToken()
        try validate(lease)
        guard let url = URL(string: "\(Config.edgeFunctionURL)/\(name)") else { throw SupabaseError.invalidURL }
        var request = URLRequest(url: url, timeoutInterval: timeout)
        request.httpMethod = "POST"
        request.httpBody   = try Self.jsonBody(body)
        request.setValue("Bearer \(token)",  forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw SupabaseError.invalidURL }
        return (http.statusCode, data)
    }

    // ── MARK: Recipe Import ──────────────────────────────────────────────────

    /// Fetches a recipe by its 8-character share code.
    /// Works for public recipes even without authentication (anon key).
    func fetchRecipe(shareCode: String) async throws -> SharedRecipe {
        guard let code = Self.queryValue(shareCode),
              let url = URL(string: "\(Config.supabaseURL)/rest/v1/recipes?share_code=eq.\(code)&select=*") else {
            throw SupabaseError.invalidURL
        }
        let request = await recipeRequest(url)

        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            throw SupabaseError.httpError(statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0, message: "Recipe fetch failed")
        }

        let recipes = try decoder.decode([SharedRecipe].self, from: data)
        guard let recipe = recipes.first else {
            throw SupabaseError.httpError(statusCode: 404, message: "Recipe not found (code: \(shareCode))")
        }
        return recipe
    }

    /// Fetches ingredients for a recipe by recipe ID.
    func fetchIngredients(for recipeId: String) async throws -> [SharedRecipeIngredient] {
        guard let id = Self.queryValue(recipeId),
              let url = URL(string: "\(Config.supabaseURL)/rest/v1/recipe_ingredients?recipe_id=eq.\(id)&order=sort_order.asc&select=*") else {
            throw SupabaseError.invalidURL
        }
        let request = await recipeRequest(url)

        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            throw SupabaseError.httpError(statusCode: (response as? HTTPURLResponse)?.statusCode ?? 0, message: "Ingredients fetch failed")
        }
        return try decoder.decode([SharedRecipeIngredient].self, from: data)
    }

    /// Public recipes read with the session when one is usable (refreshed
    /// first: a stored token is often expired on a cold launch from a recipe
    /// link, and an expired JWT is refused even for public rows), otherwise
    /// with the anon key.
    private func recipeRequest(_ url: URL) async -> URLRequest {
        var request = URLRequest(url: url, timeoutInterval: 30)
        request.setValue(Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let token = (try? await validToken()) ?? Config.anonKey
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        return request
    }

    /// RFC 3986 unreserved characters only: a value from a link can't add
    /// query parameters or PostgREST operators ("+" would read as a space).
    nonisolated static func queryValue(_ value: String) -> String? {
        let unreserved = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")
        guard !value.isEmpty else { return nil }
        return value.addingPercentEncoding(withAllowedCharacters: unreserved)
    }

    /// Records that the authenticated user imported a recipe into a list.
    /// Non-fatal: if this fails, the import still succeeds — only the counter is affected.
    func recordRecipeImport(recipeId: String, listId: String?) async {
        // `user_id` is NOT NULL with no default and RLS requires it to be the caller.
        guard let userId = currentUserId else { return }
        var body: [String: Any] = ["recipe_id": recipeId, "user_id": userId]
        if let listId { body["list_id"] = listId }
        _ = try? await sharingRequest(path: "/rest/v1/recipe_imports", method: "POST", body: body, prefer: "return=minimal")
    }

    // ── MARK: Cooperative Sharing (list_shares / share_invites / list_activity)
    //
    // Backed by migration 009_cooperative_lists_hardening. Flow:
    //   owner:  pushList+items → bootstrapOwnerMembership → createShareInvite
    //   invitee: acceptInvite (RPC) → pull list + items
    //   both:   SharedListSyncEngine keeps everything live over Realtime.

    /// Inserts (or refreshes) the owner's own `list_shares` row.
    /// Must exist before invites can be created (RLS enforces role='owner').
    /// Any ON CONFLICT form (upsert or ignore-duplicates) also checks the
    /// member-read policy against the new row, which fails until the owner row
    /// exists — so plain INSERT, treat "already exists" (409) as done, then
    /// refresh the name as the owner.
    func bootstrapOwnerMembership(listId: String, displayName: String?) async throws {
        guard let userId = currentUserId else { throw SupabaseError.notAuthenticated }
        var body: [String: Any] = [
            "list_id": listId,
            "user_id": userId,
            "role":    "owner"
        ]
        let name = displayName.flatMap { $0.isEmpty ? nil : ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        if let name { body["display_name"] = name }
        do {
            _ = try await sharingRequest(path: "/rest/v1/list_shares", method: "POST", body: body, prefer: "return=minimal")
        } catch SupabaseError.httpError(statusCode: 409, _) {
            // The owner row is already there (re-share).
        }
        if let name {
            _ = try await sharingRequest(
                path:   "/rest/v1/list_shares?list_id=eq.\(listId)&user_id=eq.\(userId)",
                method: "PATCH",
                body:   ["display_name": name],
                prefer: "return=minimal"
            )
        }
    }

    /// 32 hex characters of CSPRNG entropy (128-bit). `UInt8.random` draws from
    /// the system cryptographic generator. Sending one means the share sheet
    /// always has a token and the server never uses its weaker default.
    private static func newInviteToken() -> String {
        (0..<16).map { _ in String(format: "%02x", UInt8.random(in: .min ... .max)) }.joined()
    }

    /// Creates a single-use invite link for a list the caller owns.
    func createShareInvite(listId: String, role: String) async throws -> ShareInvite {
        guard let userId = currentUserId else { throw SupabaseError.notAuthenticated }
        // Servers with 20260927100400 replace this with their own now() + 7
        // days; it's still sent because older servers default to 48 hours.
        // The sheet shows the expiry the server returns, not this value.
        let expires = SupabaseTimestamp.string(from: Date().addingTimeInterval(7 * 24 * 3600))
        let token = Self.newInviteToken()
        let body: [String: Any] = [
            "list_id":    listId,
            "invited_by": userId,
            "role":       role,
            "token":      token,
            "expires_at": expires
        ]
        let data = try await sharingRequest(
            path:   "/rest/v1/share_invites",
            method: "POST",
            body:   body,
            prefer: "return=representation"
        )
        guard let invite = (try? decoder.decode([ShareInvite].self, from: data))?.first else {
            throw SupabaseError.decodingFailed("share_invites insert returned no row")
        }
        InviteTokenStore.save(token, forInvite: invite.id)
        return invite
    }

    /// Active (unused, unexpired) invites for a list. Owner-only by RLS.
    func fetchShareInvites(listId: String) async throws -> [ShareInvite] {
        let now = SupabaseTimestamp.string(from: Date())
        let data = try await sharingRequest(
            path: "/rest/v1/share_invites?list_id=eq.\(listId)&used_by=is.null&revoked_at=is.null&expires_at=gt.\(now)&order=created_at.desc&select=*",
            method: "GET"
        )
        return try decoder.decode([ShareInvite].self, from: data)
    }

    /// Every recent link of these lists, used, revoked or run out too (`AttentionInvites`). Owner-only by RLS.
    func fetchShareInviteStates(listIds: [String]) async throws -> [ShareInviteState] {
        let since = SupabaseTimestamp.string(from: Date().addingTimeInterval(-TimeInterval(AttentionInvites.remembered)))
        let data = try await sharingRequest(
            path: "/rest/v1/share_invites?list_id=in.(\(listIds.joined(separator: ",")))&expires_at=gt.\(since)"
                + "&select=id,list_id,created_at,expires_at,used_by,revoked_at,use_count,max_uses",
            method: "GET"
        )
        return try decoder.decode([ShareInviteState].self, from: data)
    }

    func revokeShareInvite(id: String) async throws {
        _ = try await sharingRequest(
            path: "/rest/v1/share_invites?id=eq.\(id)",
            method: "PATCH",
            body: ["revoked_at": SupabaseTimestamp.string(from: Date())],
            prefer: "return=minimal"
        )
        InviteTokenStore.remove(forInvite: id)
    }

    /// Accepts an invite. The server checks auth, token hash, expiry, revocation,
    /// and the use limit, then adds a `list_shares` row and returns the list id.
    func acceptInvite(token: String) async throws -> AcceptInviteResult {
        let data = try await sharingRequest(
            path:   "/rest/v1/rpc/accept_invite",
            method: "POST",
            body:   ["p_token": token]
        )
        return try decoder.decode(AcceptInviteResult.self, from: data)
    }

    /// Memberships for the signed-in user, used to import lists created on the web.
    func fetchMyShares() async throws -> [ListShareMember] {
        guard let userId = currentUserId else { throw SupabaseError.notAuthenticated }
        let data = try await sharingRequest(
            path:   "/rest/v1/list_shares?user_id=eq.\(userId)&select=*",
            method: "GET"
        )
        return try decoder.decode([ListShareMember].self, from: data)
    }

    /// All members of a list (the owner appears with role "owner").
    func fetchListMembers(listId: String) async throws -> [ListShareMember] {
        let data = try await sharingRequest(
            path:   "/rest/v1/list_shares?list_id=eq.\(listId)&order=joined_at.asc&select=*",
            method: "GET"
        )
        return try decoder.decode([ListShareMember].self, from: data)
    }

    func updateMemberRole(listId: String, userId: String, role: String) async throws {
        _ = try await sharingRequest(
            path:   "/rest/v1/list_shares?list_id=eq.\(listId)&user_id=eq.\(userId)",
            method: "PATCH",
            body:   ["role": role]
        )
    }

    func removeMember(listId: String, userId: String) async throws {
        _ = try await sharingRequest(
            path:   "/rest/v1/list_shares?list_id=eq.\(listId)&user_id=eq.\(userId)",
            method: "DELETE"
        )
    }

    /// Leaves a shared list (deletes own membership). Logs 'left' first —
    /// after the row is gone, RLS no longer allows the activity insert.
    func leaveSharedList(listId: String) async throws {
        guard let userId = currentUserId else { throw SupabaseError.notAuthenticated }
        await logActivity(listId: listId, action: "left", itemName: nil, itemEmoji: nil)
        _ = try await sharingRequest(
            path:   "/rest/v1/list_shares?list_id=eq.\(listId)&user_id=eq.\(userId)",
            method: "DELETE"
        )
    }

    /// Owner tears the share down: deletes its invites, then every membership.
    /// Throws without touching memberships when the invite DELETE fails: an
    /// unused link that outlived Stop Sharing would let its holder re-join
    /// (servers before 20260927100300 re-create the owner row on accept).
    func unshareList(listId: String) async throws {
        _ = try await sharingRequest(path: "/rest/v1/share_invites?list_id=eq.\(listId)", method: "DELETE")
        _ = try await sharingRequest(path: "/rest/v1/list_shares?list_id=eq.\(listId)", method: "DELETE")
    }

    /// Appends a feed entry. Non-fatal — the feed is best-effort.
    func logActivity(listId: String, action: String, itemName: String?, itemEmoji: String?,
                     targetName: String? = nil, itemCount: Int? = nil) async {
        guard let userId = currentUserId else { return }
        var body: [String: Any] = [
            "list_id":   listId,
            "user_id":   userId,
            "user_name": ServerBounds.text(cachedDisplayName ?? "Someone", limit: ServerBounds.displayNameLength),
            "action":    action
        ]
        if let itemName  { body["item_name"]  = ServerBounds.text(itemName, limit: ServerBounds.nameLength) }
        if let itemEmoji { body["item_emoji"] = itemEmoji }
        if let targetName { body["target_name"] = ServerBounds.text(targetName, limit: ServerBounds.displayNameLength) }
        if let itemCount { body["item_count"] = min(max(itemCount, 1), 100_000) }
        _ = try? await sharingRequest(path: "/rest/v1/list_activity", method: "POST", body: body, prefer: "return=minimal")
    }

    func fetchActivity(listId: String, limit: Int = 50) async throws -> [ListActivityRow] {
        let data = try await sharingRequest(
            path:   "/rest/v1/list_activity?list_id=eq.\(listId)&order=created_at.desc&limit=\(limit)&select=*",
            method: "GET"
        )
        return try decoder.decode([ListActivityRow].self, from: data)
    }

    /// One feed for a whole trip (M5 §4.9): every list of the tree, newest first.
    func fetchActivity(listIDs: [UUID], limit: Int = 50) async throws -> [ListActivityRow] {
        let ids = listIDs.map { $0.uuidString.lowercased() }.sorted().joined(separator: ",")
        let data = try await sharingRequest(
            path: "/rest/v1/list_activity?list_id=in.(\(ids))&order=created_at.desc&limit=\(limit)&select=*",
            method: "GET"
        )
        return try decoder.decode([ListActivityRow].self, from: data)
    }

    // ── Pull / reconcile primitives ──────────────────────────────────────────

    func fetchRemoteList(listId: String) async throws -> RemoteList? {
        let data = try await sharingRequest(
            path:   "/rest/v1/grocery_lists?id=eq.\(listId)&select=*",
            method: "GET"
        )
        return (try decoder.decode([RemoteList].self, from: data)).first
    }

    /// Items for a list, INCLUDING tombstones (rows whose deleted_at is set),
    /// so a first pull drops local copies of deleted items instead of
    /// re-uploading them. With `since`, returns only the delta. Every page is
    /// fetched before anything is returned, so callers apply and push only
    /// against the complete set.
    func fetchRemoteListItems(listId: String, since: Date?) async throws -> [RemoteListItem] {
        try await Self.collectPages(pageSize: Self.itemPageSize) { after in
            try await self.fetchRemoteListItemPage(listId: listId, since: since, after: after)
        }
    }

    /// PostgREST cuts every response at the project's max_rows (1000 by
    /// default) without an error, so pages stay well below it: a page shorter
    /// than this is the last one.
    static let itemPageSize = 500

    /// Where the next page starts: rows sort by (updated_at, id), and the next
    /// page holds the rows after the last one received.
    struct ItemPageCursor: Equatable {
        let updatedAt: String
        let id: String
    }

    /// Fetches pages until one is short. A page that doesn't move past the
    /// previous cursor (a server ignoring it) fails instead of looping.
    static func collectPages(pageSize: Int, maxPages: Int = 2_000,
                             fetchPage: (ItemPageCursor?) async throws -> [RemoteListItem]) async throws -> [RemoteListItem] {
        var rows: [RemoteListItem] = []
        var cursor: ItemPageCursor?
        for _ in 0..<max(1, maxPages) {
            let page = try await fetchPage(cursor)
            rows.append(contentsOf: page)
            guard page.count >= max(1, pageSize), let last = page.last else { return rows }
            let next = ItemPageCursor(updatedAt: last.updatedAt, id: last.id)
            guard next != cursor else { throw SupabaseError.decodingFailed("list_items paging made no progress") }
            cursor = next
        }
        throw SupabaseError.decodingFailed("list_items paging exceeded \(maxPages) pages")
    }

    private func fetchRemoteListItemPage(listId: String, since: Date?, after: ItemPageCursor?) async throws -> [RemoteListItem] {
        var path = "/rest/v1/list_items?list_id=eq.\(listId)&select=*&order=updated_at.asc,id.asc&limit=\(Self.itemPageSize)"
        if let since {
            path += "&updated_at=gt.\(SupabaseTimestamp.string(from: since))"
        }
        if let after {
            guard let filter = Self.keysetFilter(after: after) else { throw SupabaseError.invalidURL }
            path += "&or=\(filter)"
        }
        let data = try await sharingRequest(path: path, method: "GET")
        return try decoder.decode([RemoteListItem].self, from: data)
    }

    /// `(updated_at, id) > cursor` as a percent-encoded PostgREST `or` filter.
    /// The timestamp is the server's own string: a Date keeps only
    /// milliseconds, so re-formatting one would skip or repeat rows that differ
    /// in microseconds. Quoted because it holds PostgREST's reserved "." and ":".
    static func keysetFilter(after cursor: ItemPageCursor) -> String? {
        let stamp = cursor.updatedAt.filter { $0 != "\"" && $0 != "\\" }
        let id = String(cursor.id.lowercased().filter { $0.isHexDigit || $0 == "-" })
        guard !stamp.isEmpty, !id.isEmpty else { return nil }
        return queryValue("(updated_at.gt.\"\(stamp)\",and(updated_at.eq.\"\(stamp)\",id.gt.\(id)))")
    }

    /// Soft-deletes an item (sets deleted_at) so other members receive a
    /// tombstone instead of silently losing the row. False when no row
    /// changed: the item never reached the server, or this account can no
    /// longer edit the list; the caller must not treat that as done.
    func softDeleteListItem(id: String) async throws -> Bool {
        try await softDeleteListItemOutcome(id: id) != .noRow
    }

    /// What a removal came to (docs/groups/DESIGN.md D22, §4 §5.7). The server accepts a removal the rules forbid but
    /// doesn't apply it: the row comes back with `deleted_at` still null.
    nonisolated enum SoftDeleteOutcome: Equatable { case deleted, refused, noRow }

    func softDeleteListItemOutcome(id: String) async throws -> SoftDeleteOutcome {
        let data = try await sharingRequest(
            path:   "/rest/v1/list_items?id=eq.\(id)&select=id,deleted_at",
            method: "PATCH",
            body:   ["deleted_at": SupabaseTimestamp.string(from: Date())],
            prefer: "return=representation"
        )
        return Self.softDeleteOutcome(of: data)
    }

    /// Reads a removal's reply. Only a row that says `deleted_at` is null was refused; a reply without the key (an older
    /// server, a stand-in) is a removal that happened, and no row at all is `.noRow`.
    nonisolated static func softDeleteOutcome(of data: Data) -> SoftDeleteOutcome {
        guard let rows = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]], let row = rows.first else {
            return .noRow
        }
        if let value = row["deleted_at"], value is NSNull { return .refused }
        return .deleted
    }

    /// Whether this account can read a live (not deleted) row for the item:
    /// nil when it can't read one at all (never uploaded, or access lost).
    func fetchRemoteItemIsLive(id: String) async throws -> Bool? {
        struct Row: Decodable { let deleted_at: String? }
        let data = try await sharingRequest(path: "/rest/v1/list_items?id=eq.\(id)&select=deleted_at", method: "GET")
        guard let row = try decoder.decode([Row].self, from: data).first else { return nil }
        return row.deleted_at == nil
    }

    /// Updates only the given columns of a live item. Returns false when no
    /// live row matched (never uploaded, or deleted by a collaborator).
    func patchListItemRow(id: String, fields: [String: Any]) async throws -> Bool {
        let data = try await sharingRequest(
            path:   "/rest/v1/list_items?id=eq.\(id)&deleted_at=is.null&select=id",
            method: "PATCH",
            body:   fields,
            prefer: "return=representation"
        )
        let rows = (try? JSONSerialization.jsonObject(with: data)) as? [Any]
        return !(rows?.isEmpty ?? true)
    }

    /// What a tick came to on the server (§4 §5.3): the stored state, which wins over what was sent.
    struct StoredTick: Equatable {
        var isChecked: Bool
        var checkedByID: String?
        var pendingBy: String?
        var pendingAt: String?
        var pendingName: String?
    }

    /// Like `patchListItemRow`, but a patch that carries `is_checked` asks for the stored tick state back, so the app
    /// can see a tick that was made pending or dropped. A server without the columns answers 400 and the patch goes
    /// again without them (`stored` is nil: nothing to compare).
    func patchListItemRowReadingTick(id: String, fields: [String: Any]) async throws -> (matched: Bool, stored: StoredTick?) {
        guard fields.keys.contains("is_checked") else {
            return (try await patchListItemRow(id: id, fields: fields), nil)
        }
        let select = "id,is_checked,checked_by_id,tick_pending_by,tick_pending_at,tick_pending_name"
        do {
            let data = try await sharingRequest(
                path: "/rest/v1/list_items?id=eq.\(id)&deleted_at=is.null&select=\(select)",
                method: "PATCH", body: fields, prefer: "return=representation")
            guard let rows = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]], let row = rows.first else {
                return (false, nil)
            }
            return (true, StoredTick(isChecked: (row["is_checked"] as? Bool) ?? false,
                                     checkedByID: (row["checked_by_id"] as? String)?.lowercased(),
                                     pendingBy: (row["tick_pending_by"] as? String)?.lowercased(),
                                     pendingAt: row["tick_pending_at"] as? String,
                                     pendingName: row["tick_pending_name"] as? String))
        } catch SupabaseError.httpError(let status, _) where status == 400 {
            return (try await patchListItemRow(id: id, fields: fields), nil)
        }
    }

    /// Shared metadata patches exclude ownership and personal pin/archive flags. A patch with structure
    /// columns (M5 §4.6) asks for the stored shape back and returns it: the server may have corrected the
    /// root, kept a trip's layout, or kept the old shape for a non-owner. Nil for a patch without them.
    @discardableResult
    func patchListMetadataRow(id: String, fields: [String: Any]) async throws -> RemoteListShape? {
        let hasStructure = !SyncedListMetadata.structureColumnNames.isDisjoint(with: fields.keys)
        let data = try await sharingRequest(
            path: "/rest/v1/grocery_lists?id=eq.\(id)&deleted_at=is.null&select=\(hasStructure ? RemoteListShape.select : "id")",
            method: "PATCH", body: fields, prefer: "return=representation"
        )
        guard let rows = try JSONSerialization.jsonObject(with: data) as? [[String: Any]], !rows.isEmpty else {
            throw SupabaseError.httpError(statusCode: 403, message: "This shared list is no longer editable.")
        }
        guard hasStructure else { return nil }
        return try decoder.decode([RemoteListShape].self, from: data).first
    }

    // ── Upserts ──────────────────────────────────────────────────────────────
    // PostgREST takes a JSON array on POST, so one request writes any number
    // of rows (built by `SupabaseRows`). A batch is one statement: if any row
    // is rejected, the whole batch fails. PostgREST also refuses an array whose
    // objects have different keys (400 PGRST102 "All object keys must match"),
    // and full rows carry optional columns (`assignee_*`, `due_at`, `link`,
    // `event_*`) only once set, so rows go in one POST per key set
    // (`columnGroups`). Upserts are idempotent (merge-duplicates): a group that
    // fails after an earlier one landed is simply retried as before.

    /// Parents before children across POSTs (`listBatches`): the tree guard reads a stop's parent as the
    /// earlier rows of the statement left it.
    func upsertListRows(_ bodies: [[String: Any]]) async throws {
        for group in Self.listBatches(bodies) {
            _ = try await sharingRequest(
                path:   "/rest/v1/grocery_lists",
                method: "POST",
                body:   group,
                prefer: "resolution=merge-duplicates,return=minimal"
            )
        }
    }

    /// `upsertListRows` for a tree's uploads (M5 §4.6), returning the stored rows (`return=representation`,
    /// `select=*`): an upsert that meets a tombstone "succeeds" (merge-duplicates keeps `deleted_at`), and only
    /// the reply shows it.
    func upsertTreeListRows(_ bodies: [[String: Any]]) async throws -> [RemoteList] {
        var stored: [RemoteList] = []
        for group in Self.listBatches(bodies) {
            let data = try await sharingRequest(
                path:   "/rest/v1/grocery_lists?select=*",
                method: "POST",
                body:   group,
                prefer: "resolution=merge-duplicates,return=representation"
            )
            stored += try decoder.decode([RemoteList].self, from: data)
        }
        return stored
    }

    /// `clearlist_backup_prune` (API_CONTRACT 8.1): the answer as a status and body, so the caller reads the code.
    func backupPrune(lists: [[String: Any]], forget: [String]) async throws -> (status: Int, data: Data) {
        try await billRequest(path: "/rest/v1/rpc/clearlist_backup_prune", method: "POST",
                              body: ["p_lists": lists, "p_forget": forget])
    }

    func upsertListItemRows(_ bodies: [[String: Any]]) async throws {
        for group in Self.columnGroups(bodies) {
            _ = try await sharingRequest(
                path:   "/rest/v1/list_items",
                method: "POST",
                body:   group,
                prefer: "resolution=merge-duplicates,return=minimal"
            )
        }
    }

    /// Rows in layers by their parents within this batch (a row whose parent isn't here goes in layer 0),
    /// then each layer split by key set (`columnGroups`). One POST per element, in order: a parent is always
    /// written before a child in another POST. Rows keep their order within a group. A row in a parent
    /// cycle, which can't happen, goes last (M5 §1.7).
    nonisolated static func listBatches(_ rows: [[String: Any]]) -> [[[String: Any]]] {
        func key(_ value: Any?) -> String? { (value as? String)?.lowercased() }
        let ids = Set(rows.compactMap { key($0["id"]) })
        // A list in a group waits for its group as a stop waits for its trip (`group_id`, docs/groups/DESIGN.md §4 §8).
        func parentKey(_ row: [String: Any]) -> String? { key(row["parent_list_id"]) ?? key(row["group_id"]) }
        var layerOf: [String: Int] = [:]
        var layers: [[[String: Any]]] = []
        var waiting: [[String: Any]] = []
        for row in rows {
            if let parent = parentKey(row), ids.contains(parent) {
                waiting.append(row)
            } else {
                if let id = key(row["id"]) { layerOf[id] = 0 }
                if layers.isEmpty { layers.append([]) }
                layers[0].append(row)
            }
        }
        while !waiting.isEmpty {
            var next: [[String: Any]] = []
            var placed = false
            var layer: [[String: Any]] = []
            let depth = layers.count
            for row in waiting {
                if let parent = parentKey(row), let parentLayer = layerOf[parent], parentLayer == depth - 1 {
                    layer.append(row)
                    placed = true
                } else {
                    next.append(row)
                }
            }
            for row in layer { if let id = key(row["id"]) { layerOf[id] = depth } }
            guard placed else {
                layers.append(next)   // a cycle
                break
            }
            layers.append(layer)
            waiting = next
        }
        return layers.flatMap(columnGroups)
    }

    /// `rows` split into groups whose rows have identical key sets, in order of
    /// each key set's first appearance (rows keep their order within a group).
    /// Each group is one bulk body PostgREST accepts. Empty input, no groups.
    nonisolated static func columnGroups(_ rows: [[String: Any]]) -> [[[String: Any]]] {
        var groups: [[[String: Any]]] = []
        var index: [Set<String>: Int] = [:]
        for row in rows {
            let keys = Set(row.keys)
            if let at = index[keys] {
                groups[at].append(row)
            } else {
                index[keys] = groups.count
                groups.append([row])
            }
        }
        return groups
    }

    /// Updates the user's display name everywhere it appears (profile +
    /// their `list_shares` membership rows) via the atomic
    /// `set_display_name` RPC, then refreshes the local cache.
    func setDisplayName(_ name: String) async throws {
        let trimmed = try Self.validatedDisplayName(name)
        do {
            _ = try await sharingRequest(
                path:   "/rest/v1/rpc/set_display_name",
                method: "POST",
                body:   ["p_name": trimmed]
            )
        } catch SupabaseError.httpError(_, let message) where message.contains("INVALID_NAME") {
            throw SupabaseError.invalidInput(Self.displayNameRule)
        }
        cachedDisplayName = trimmed
    }

    /// set_display_name's limit, in characters (Postgres `length`, i.e.
    /// Unicode scalars).
    static let maxDisplayNameLength = 60
    static let displayNameRule = "Your name must be 1 to \(maxDisplayNameLength) characters long."

    /// The trimmed name, or a plain-language refusal before any request.
    static func validatedDisplayName(_ name: String) throws -> String {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.unicodeScalars.count <= maxDisplayNameLength else {
            throw SupabaseError.invalidInput(displayNameRule)
        }
        return trimmed
    }

    /// Loads (and caches) the signed-in user's profile display name.
    @discardableResult
    func loadMyDisplayName() async -> String? {
        try? await fetchMyDisplayName()
    }

    /// The profile's display name, nil when it has none; throws when it
    /// couldn't be read, so "no name" is never guessed from a failed request.
    func fetchMyDisplayName() async throws -> String? {
        if let cached = cachedDisplayName { return cached }
        guard let userId = currentUserId else { throw SupabaseError.notAuthenticated }
        struct ProfileName: Decodable { let display_name: String? }
        let data = try await sharingRequest(
            path:   "/rest/v1/clearlist_profiles?id=eq.\(userId)&select=display_name",
            method: "GET"
        )
        guard let name = try decoder.decode([ProfileName].self, from: data).first?.display_name,
              !name.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        cachedDisplayName = name
        return name
    }

    /// JSONSerialization raises an uncatchable Objective-C exception for NaN
    /// or infinity, so validate first and report an ordinary encoding error.
    nonisolated static func jsonBody(_ body: Any) throws -> Data {
        guard JSONSerialization.isValidJSONObject(body),
              let data = try? JSONSerialization.data(withJSONObject: body) else {
            throw SupabaseError.encodingFailed
        }
        return data
    }

    /// A shared bill's REST request (M7 §7), answered with its status and body whatever the status: the bill
    /// outbox decides per status and PostgREST code what to do (`SharedBills`). Throws only when the request
    /// couldn't be made or sent (no session, an account transition, the network).
    func billRequest(path: String, method: String, body: Any? = nil,
                     prefer: String? = nil, timeout: TimeInterval = 30) async throws -> (status: Int, data: Data) {
        let reply = try await sharingResponse(path: path, method: method, body: body, prefer: prefer, timeout: timeout)
        return (reply.http.statusCode, reply.data)
    }

    /// Who added each of a shared list's items (grocery splits, M9d §1.6.4): `list_items.user_id` by item id,
    /// lowercase. `GET list_items?select=id,user_id&list_id=eq.<L>&id=in.(…)`, at most 50 ids a request, one after
    /// another, 10 s each. An id missing from the reply has no server row (an item still waiting to upload). Any
    /// failure throws, and the caller reads no adders for the whole split. Members already read these rows.
    func itemAdders(listID: UUID, itemIDs: [UUID]) async throws -> [UUID: String] {
        var seen: Set<UUID> = []
        let ids = itemIDs.filter { seen.insert($0).inserted }.map { $0.uuidString.lowercased() }
        var adders: [UUID: String] = [:]
        for start in stride(from: 0, to: ids.count, by: Self.itemAddersPerRequest) {
            let batch = ids[start..<min(start + Self.itemAddersPerRequest, ids.count)]
            let data = try await sharingRequest(
                path: "/rest/v1/list_items?select=id,user_id&list_id=eq.\(listID.uuidString.lowercased())&id=in.(\(batch.joined(separator: ",")))",
                method: "GET", timeout: 10)
            guard let rows = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
                throw SupabaseError.decodingFailed("list_items adders")
            }
            for row in rows {
                guard let id = (row["id"] as? String).flatMap(UUID.init(uuidString:)),
                      let user = (row["user_id"] as? String).flatMap(UUID.init(uuidString:)) else { continue }
                adders[id] = user.uuidString.lowercased()
            }
        }
        return adders
    }

    /// The ids one `itemAdders` request asks about.
    static let itemAddersPerRequest = 50

    /// Asks once whether the server has the columns of 20270101100000 (`UniversalColumns`): one row's `facts`. A server
    /// without them refuses the column, and nothing is learned.
    func probeUniversalColumns() async {
        guard !UniversalColumns.live, isAuthenticated,
              let reply = try? await sharingResponse(path: "/rest/v1/list_items?select=facts&limit=1", method: "GET",
                                                     body: nil, prefer: nil),
              reply.http.statusCode == 200 else { return }
        UniversalColumns.seen()
    }

    /// Shared request runner for the sharing endpoints. Throws on non-2xx.
    private func sharingRequest(
        path: String,
        method: String,
        body: Any? = nil,
        prefer: String? = nil,
        timeout: TimeInterval = 30
    ) async throws -> Data {
        let (data, http) = try await sharingResponse(path: path, method: method, body: body, prefer: prefer, timeout: timeout)
        guard (200..<300).contains(http.statusCode) else {
            let body = try? decoder.decode(SupabaseErrorBody.self, from: data)
            var msg = body?.displayMessage ?? "HTTP \(http.statusCode)"
            if body?.code == "PGRST204", msg.contains("'project_") { msg = SupabaseError.projectsUnavailableMessage }
            if let hint = SupabaseError.treeRefusalHint(status: http.statusCode, data: data) {
                #if DEBUG
                print("SupabaseManager: tree refusal (\(hint)) for \(method) \(path)")
                #endif
                // The hint names which rule refused it (a stop with bills is explained, not just snapped back).
                msg = SupabaseError.treeRefusalMessage(msg, hint: hint)
            } else if msg.hasPrefix(SupabaseError.treeRefusalPrefix) {
                // Only the guard's 23514 refusals may read as one (`isTreeRefusal`).
                msg = "HTTP \(http.statusCode): \(msg)"
            }
            throw SupabaseError.httpError(statusCode: http.statusCode, message: msg)
        }
        return data
    }

    /// One sharing request, answered whatever its status (`sharingRequest` throws on non-2xx).
    private func sharingResponse(
        path: String,
        method: String,
        body: Any?,
        prefer: String?,
        timeout: TimeInterval = 30
    ) async throws -> (data: Data, http: HTTPURLResponse) {
        let lease = accountLease
        try validate(lease)
        guard let url = URL(string: Config.supabaseURL + path) else { throw SupabaseError.invalidURL }

        var request = URLRequest(url: url, timeoutInterval: timeout)
        request.httpMethod = method
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        if let prefer { request.setValue(prefer, forHTTPHeaderField: "Prefer") }

        let token = try await validToken()
        try validate(lease)
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")

        if let body { request.httpBody = try Self.jsonBody(body) }

        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw SupabaseError.invalidURL }
        return (data, http)
    }

    private func checkedData(for request: URLRequest) async throws -> (Data, URLResponse) {
        try await identity.send(request)
    }

    /// The fresh code is single use. Persist the exact bearer/proof before the
    /// first request, so retries survive server-side session revocation.
    func deleteAccount(authorizationCode: String, identityToken: String, nonce: String) async throws {
        try await deletionFlight.run {
            guard !hasPendingAccountDeletion else {
                throw SupabaseError.accountLifecycle("Account deletion is already in progress. Use Retry Account Deletion to resume it.")
            }
            let lease = accountLease
            let token = try await validToken()
            try validate(lease)
            let attempt = AccountDeletionAttempt(scope: lease.scope, bearer: token,
                authorizationCode: authorizationCode, identityToken: identityToken, nonce: nonce)
            try storeDeletionAttempt(attempt)
            try await sendPendingAccountDeletion()
        }
    }

    func retryAccountDeletion() async throws {
        try await deletionFlight.run { try await sendPendingAccountDeletion() }
    }

    private func sendPendingAccountDeletion() async throws {
        let lease = accountLease
        guard let attempt = pendingDeletionAttempt, attempt.scope == lease.scope else {
            throw SupabaseError.notAuthenticated
        }
        let (data, response) = try await checkedData(for: attempt.request(baseURL: Config.supabaseURL, anonKey: Config.anonKey))
        try validate(lease)
        guard pendingDeletionAttempt == attempt else { throw CancellationError() }
        guard let http = response as? HTTPURLResponse else { throw SupabaseError.invalidURL }
        guard http.statusCode == 200 else {
            struct Failure: Decodable { let error: String; let retryWithFreshAppleAuthorization: Bool? }
            let failure = try? decoder.decode(Failure.self, from: data)
            if failure?.retryWithFreshAppleAuthorization == true { try storeDeletionAttempt(nil) }
            throw SupabaseError.httpError(statusCode: http.statusCode,
                message: failure?.error ?? "Deletion could not be completed. Retry to continue.")
        }
        struct Result: Decodable { let deleted: Bool }
        guard try decoder.decode(Result.self, from: data).deleted else {
            throw SupabaseError.decodingFailed("Account deletion was not confirmed.")
        }
        try validate(lease)
        try AccountDeletionFinalizer.finish(prepare: {
            TravelETAStore.shared.clearCache() // where they went: travel times and forecasts are caches of the places
            EtaCallControls.shared.quota.clear() // Optimise's eta call count, as Android's TravelEtaStore.clear drops its quota
            WeatherCache.removeAll()
            try syncEngine.removeDeletedAccountData(scope: lease.scope)
            try AppGroupService.removeAccountData(scope: lease.scope)
            InboxStore.shared.forget(scope: lease.scope) // Smart Inbox: outbox, cache, pending acks and the capture key
            PushKeyRing.live.deleteAll() // the end-to-end push keys (PUSH_E2E.md section 4.1)
            try prepareIdentityTransition(completingDeletion: true)
        }, persistSignedOutState: {
            try saveAuthState(PersistedAuthState(session: nil, deletionAttempt: nil))
        }, commit: {
            pendingDeletionAttempt = nil
            commitIdentityTransition(to: "guest")
            session = nil
        })
    }

    private func storeDeletionAttempt(_ attempt: AccountDeletionAttempt?) throws {
        try saveAuthState(PersistedAuthState(session: session, deletionAttempt: attempt))
        pendingDeletionAttempt = attempt
        if attempt != nil {
            proactiveRefresh?.cancel()
            refreshTask?.cancel()
            refreshTask = nil
            syncEngine.suspendNetworking()
        } else if let session { scheduleProactiveRefresh(for: session) }
    }

    /// One Keychain item makes session/proof changes atomic, including signout.
    /// An explicit signed-out envelope prevents fallback to an older session.
    private func saveAuthState(_ state: PersistedAuthState) throws {
        let encoded = try JSONEncoder().encode(state).base64EncodedString()
        guard KeychainService.set(encoded, forAccount: sessionKeychainAccount) else {
            throw SupabaseError.httpError(statusCode: 500, message: "Secure account storage could not be updated. Your previous session and deletion retry have been retained; try again.")
        }
    }

    // ── MARK: Private Helpers ────────────────────────────────────────────────

    /// Returns a valid access token, refreshing if needed.
    private func validToken() async throws -> String {
        guard !hasPendingAccountDeletion else {
            throw SupabaseError.accountLifecycle("Account deletion is in progress. Open Settings to retry deletion.")
        }
        try validate(accountLease)
        guard let s = session else { throw SupabaseError.notAuthenticated }
        if s.expiresAt < Date().addingTimeInterval(60) {
            return try await refreshSession().accessToken
        }
        return s.accessToken
    }

    /// Token endpoints (Apple sign-in, refresh). Only decoding failures are
    /// reported as `decodingFailed`.
    private func authRequest(path: String, body: [String: String]) async throws -> (session: SupabaseSession, email: String?) {
        guard let url = URL(string: Config.supabaseURL + path) else { throw SupabaseError.invalidURL }
        let bodyData = try Self.jsonBody(body)

        var request = URLRequest(url: url, timeoutInterval: 30)
        request.httpMethod = "POST"
        request.httpBody   = bodyData
        request.setValue(Config.anonKey,     forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        let (data, response) = try await checkedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw SupabaseError.invalidURL }

        guard http.statusCode == 200 else {
            let msg = (try? decoder.decode(SupabaseErrorBody.self, from: data))?.displayMessage ?? "HTTP \(http.statusCode)"
            throw SupabaseError.httpError(statusCode: http.statusCode, message: msg)
        }

        do {
            let auth = try decoder.decode(AuthResponse.self, from: data)
            let session = SupabaseSession(
                accessToken:  auth.accessToken,
                refreshToken: auth.refreshToken,
                expiresAt:    Date().addingTimeInterval(TimeInterval(auth.expiresIn)),
                userId:       auth.user.id
            )
            return (session, auth.user.email)
        } catch {
            throw SupabaseError.decodingFailed(error.localizedDescription)
        }
    }

    // ── Session persistence ──────────────────────────────────────────────────

    private func persist(session: SupabaseSession) throws {
        let scope = session.userId.lowercased()
        let changesAccount = scope != accountScope
        if changesAccount { try prepareIdentityTransition() }
        try saveAuthState(PersistedAuthState(session: session, deletionAttempt: pendingDeletionAttempt))
        if changesAccount { commitIdentityTransition(to: scope) }
        self.session = session
        NotificationCenter.default.post(name: .supabaseSessionRefreshed, object: nil)
        scheduleProactiveRefresh(for: session)
    }

    private var proactiveRefresh: Task<Void, Never>?

    /// Realtime sockets hold the JWT they joined with, so refresh shortly
    /// before expiry instead of waiting for the next REST call.
    private func scheduleProactiveRefresh(for session: SupabaseSession) {
        proactiveRefresh?.cancel()
        // Duration.seconds traps on NaN; a stored expiry is never trusted blindly.
        let remaining = session.expiresAt.timeIntervalSinceNow - 120
        let delay = remaining.isFinite ? min(max(remaining, 30), 86_400) : 30
        proactiveRefresh = Task { [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard !Task.isCancelled, let self,
                  self.session?.refreshToken == session.refreshToken else { return }
            _ = try? await self.refreshSession()
        }
    }

    private func loadSessionFromKeychain() {
        guard let data = supabaseLoadData(account: sessionKeychainAccount) else { return }
        if let stored = try? JSONDecoder().decode(PersistedAuthState.self, from: data) {
            session = stored.session
            pendingDeletionAttempt = stored.deletionAttempt
        } else if let legacy = try? JSONDecoder().decode(SupabaseSession.self, from: data) {
            session = legacy
            if let proof = supabaseLoadData(account: deletionAttemptKey),
               let attempt = try? JSONDecoder().decode(AccountDeletionAttempt.self, from: proof),
               attempt.scope == legacy.userId.lowercased() { pendingDeletionAttempt = attempt }
        }
        guard let session else { return }
        identity.transition(to: session.userId.lowercased())
        accountGeneration = identity.lease.generation
        if !hasPendingAccountDeletion { scheduleProactiveRefresh(for: session) }
    }

}

// MARK: - KeychainService Data Helpers (file-private)

// The existing KeychainService stores/loads String. These helpers add Data
// variants for the session blob by base64-encoding, without touching the
// original UtilitiesKeychain.swift.

private func supabaseLoadData(account: String) -> Data? {
    guard let string = KeychainService.get(account: account) else { return nil }
    return Data(base64Encoded: string)
}

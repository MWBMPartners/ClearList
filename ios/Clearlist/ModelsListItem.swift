//
//  ListItem.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation
import SwiftData

@Model
final class ListItem {
    var id: UUID = UUID()
    var name: String = ""
    /// One a person chose, else empty (see `ItemEmoji`).
    var emoji: String = ""
    var quantity: Double = 1
    var unit: String = "each"
    var category: AisleCategory = AisleCategory.other
    var isChecked: Bool = false
    var checkedBy: String?
    var checkedAt: Date?
    /// When it was crossed out: still on the list, not collected (see `isCrossedOut`).
    /// Optional with a default so older builds keep decoding; never set in `init`.
    /// CloudKit: deploy the schema (`CD_crossedOutAt`, `CD_crossedOutBy` on `CD_ListItem`) to
    /// Production before a build with it ships.
    var crossedOutAt: Date? = nil
    /// Who crossed it out (display name), on shared lists; nil on personal lists.
    var crossedOutBy: String? = nil
    var notes: String?
    var estimatedPrice: Double?
    var isRecurring: Bool = false
    var recurringInterval: RecurringInterval?
    var recipeSource: String?
    var addedBy: String?
    /// Who's getting this item: a display name (see `AssignablePerson`).
    var assignedTo: String?
    /// The assignee's account when they're a member of a shared list; nil for
    /// someone without the app or on a personal list.
    var assignedToUserID: String? = nil
    /// When it should be done by (a chore, a party job); the person it's for is reminded.
    var dueDate: Date? = nil
    /// The item's web page: an https link (`LinkURL`), nil for none. Synced on shared lists (`list_items.link`).
    /// Optional with a default so older builds keep decoding; set after construction (not in `init`).
    /// CloudKit: deploy the schema (`CD_link` on `CD_ListItem`) to Production before a build with it ships.
    var link: String? = nil
    /// The price the link's page had when the link was added, or first checked (holiday plan M9e §2.3): one value
    /// in four fields, read and written through `linkPriceBaseline` (all four or none), synced on shared lists as
    /// `list_items.link_price_*` (20261107200100). It belongs to the link whose key it holds; a baseline whose key
    /// isn't `link`'s is stale and ignored. Optional with nil defaults, never in `init`, so older builds keep
    /// decoding. CloudKit: deploy `CD_linkPriceMinor`, `CD_linkPriceCurrency`, `CD_linkPriceAt` and
    /// `CD_linkPriceKey` on `CD_ListItem` to Production before a build with them ships.
    var linkPriceMinor: Int64? = nil
    /// ISO 4217 code of `linkPriceMinor`.
    var linkPriceCurrency: String? = nil
    /// When the price was read, in whole seconds.
    var linkPriceAt: Date? = nil
    /// `LinkPriceBaseline.key` of the link the price was read from.
    var linkPriceKey: String? = nil
    /// ClearList V2 (`list_items.meal` and `meal_shopping`, 20261226100000): on a meal plan, what is planned
    /// (`PlannedMeal`); on a shopping list, what a plan put there (`MealShoppingRecord`). Read and written through
    /// `meal` and `mealShopping`. Nil: never had one; "": had one that was taken away, which a personal list's next
    /// backup clears on the server. Optional with nil defaults, never in `init`, so older builds keep decoding.
    /// CloudKit: deploy `CD_mealJSON` and `CD_mealShoppingJSON` on `CD_ListItem` to Production before V2 is on.
    var mealJSON: String? = nil
    var mealShoppingJSON: String? = nil
    /// ClearList V2 (`list_items.cancel_by`, 20261228100000): a booked plan's last moment to cancel, as
    /// `StoredCancelBy.text`. Read and written through `cancelBy`; nil, "" and older builds as `mealJSON`.
    /// CloudKit: deploy `CD_cancelByText` and `CD_bookingSaidJSON` on `CD_ListItem` to Production before V2 is on.
    var cancelByText: String? = nil
    /// What the booking's last confirmation said (`BookingSaid.text`), when it wasn't filed from the inbox, which keeps
    /// its own. On this person's devices only: never sent to the server, so nobody else on the trip has it.
    var bookingSaidJSON: String? = nil
    /// ClearList V2 (`list_items.facts`, 20270101100000): the details of an item of any kind, one versioned JSON value
    /// (API_CONTRACT §19). Stored as it is: a newer version's value is never written over. Nil and "" as `mealJSON`.
    /// What is sent is `ItemFactsWire.shared`. CloudKit: deploy `CD_factsJSON` on `CD_ListItem` to Production before
    /// V2 is on.
    var factsJSON: String? = nil
    /// ClearList V2 (A12): this row only shows another item, which holds the details, in a second list. It has the name
    /// and no price, reminder or details of its own that count (in a shared list, the parts the person approved). On this
    /// person's devices only: never sent to the server. CloudKit: deploy `CD_sameItemID` on `CD_ListItem` to Production
    /// before V2 is on.
    var sameItemID: UUID? = nil
    /// An item still being reviewed, on no list: its details stay details until it is filed.
    @Transient var isDraft = false

    // MARK: Plan fields (holiday plan M5; ModelsTrip.swift). Optional with nil defaults, never in `init`, so
    // older builds keep decoding. CloudKit: deploy `CD_startAt`, `CD_endAt`, `CD_durationMinutes`, `CD_dayDate`,
    // `CD_placeName`, `CD_placeAddress`, `CD_placeLatitude`, `CD_placeLongitude`, `CD_placeMapsID`,
    // `CD_placeTimeZoneID`, `CD_bookingRef`, `CD_costMinor`, `CD_currency` and `CD_travelModeToNext` on
    // `CD_ListItem` to Production before a build with them ships.

    /// When the plan starts: an instant, shown in its stop's zone (`list_items.start_at`).
    var startAt: Date? = nil
    /// When it ends: nil without a start, before it, or more than 7 days after it (`ServerBounds.planTimes`).
    var endAt: Date? = nil
    /// How long it takes, 1…10 080 minutes; nil whenever `endAt` is set.
    var durationMinutes: Int? = nil
    /// The plan's local day, "yyyy-MM-dd" in its stop's zone; nil puts it in Ideas.
    var dayDate: String? = nil
    /// The plan's place, flat as the list's (see `place`, ModelsTrip.swift).
    var placeName: String? = nil
    var placeAddress: String? = nil
    var placeLatitude: Double? = nil
    var placeLongitude: Double? = nil
    var placeMapsID: String? = nil
    var placeTimeZoneID: String? = nil
    /// A booking reference: one line, at most 200 characters (`ServerBounds.bookingRef`).
    var bookingRef: String? = nil
    /// The cost in minor units (pence, cents), with `currency`; both or neither (`ServerBounds.cost`).
    var costMinor: Int? = nil
    /// ISO 4217 code ("GBP") of `costMinor`.
    var currency: String? = nil
    /// How to get to the next plan ("walk", "drive", "transit"; M6). No UI in M5.
    var travelModeToNext: String? = nil

    // MARK: Item rules (docs/groups/DESIGN.md §5.1; ModelsGroups.swift). Optional with nil defaults, never in
    // `init`. CloudKit: deploy `CD_addedByUserID`, `CD_checkedByUserID`, `CD_tickPendingBy`, `CD_tickPendingAt`
    // and `CD_tickPendingName` on `CD_ListItem` to Production before a build with them ships.

    /// Who added the item (an account id, lowercase; `list_items.user_id`). Nil until the first pull of a shared list.
    var addedByUserID: String? = nil
    /// Who ticked it (an account id the server stamps; `list_items.checked_by_id`).
    var checkedByUserID: String? = nil
    /// A tick that waits for an admin's approval: who, when and the name shown. All three or none; never with `isChecked`.
    var tickPendingBy: String? = nil
    var tickPendingAt: Date? = nil
    var tickPendingName: String? = nil
    /// This person's tick, asked for and not yet answered: the row shows it as waiting for approval at once (offline
    /// too), and the next push sends the tick. The server's reply clears it (`takeStoredTick`). CloudKit: deploy
    /// `CD_tickAsked` with the others.
    var tickAsked: Bool? = nil

    var sortOrder: Int = 0
    var createdAt: Date = Date()
    var photoData: Data?
    /// Highest accepted Watch sequence per source. Saved with the mutation so
    /// an older delivery remains obsolete after a crash or another batch.
    var extensionToggleSequencesJSON: String?

    // Inverse relationship
    var list: ClearList?
    
    init(
        id: UUID = UUID(),
        name: String,
        emoji: String = "",
        quantity: Double = 1,
        unit: String = "each",
        category: AisleCategory = .other,
        isChecked: Bool = false,
        checkedBy: String? = nil,
        checkedAt: Date? = nil,
        notes: String? = nil,
        estimatedPrice: Double? = nil,
        isRecurring: Bool = false,
        recurringInterval: RecurringInterval? = nil,
        recipeSource: String? = nil,
        addedBy: String? = nil,
        assignedTo: String? = nil,
        sortOrder: Int = 0,
        createdAt: Date = Date(),
        photoData: Data? = nil
    ) {
        self.id = id
        self.name = name
        self.emoji = emoji
        self.quantity = quantity
        self.unit = unit
        self.category = category
        self.isChecked = isChecked
        self.checkedBy = checkedBy
        self.checkedAt = checkedAt
        self.notes = notes
        self.estimatedPrice = estimatedPrice
        self.isRecurring = isRecurring
        self.recurringInterval = recurringInterval
        self.recipeSource = recipeSource
        self.addedBy = addedBy
        self.assignedTo = assignedTo
        self.sortOrder = sortOrder
        self.createdAt = createdAt
        self.photoData = photoData
    }
}
// MARK: - Computed Properties

extension ListItem {
    /// The row whose price this one shows and edits: a linked row of the person's own lists has none of its own (V2 A12,
    /// `SameItem.amountRow`).
    var priced: ListItem {
        guard let same = sameItemID, list?.isSharedRemotely != true, let context = modelContext,
              let main = (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == same })))?.first,
              !main.isDeleted, main.list != nil else { return self }
        return main
    }

    /// Full display text for quantity and unit
    var quantityText: String { QuantityFormat.text(quantity, unit: unit) }
    
    /// Crossed out: kept on the list, struck through, never collected and left
    /// out of every count. A tick wins: a checked item is never crossed out, even
    /// with a leftover `crossedOutAt` (an older build ticked it).
    var isCrossedOut: Bool { crossedOutAt != nil && !isChecked }

    /// Still to get: neither collected nor crossed out. Every "remaining" count uses this.
    /// Reads the raw `crossedOutAt`: unchecked with a leftover one is crossed out, so not open.
    var isOpen: Bool { !isChecked && crossedOutAt == nil }

    /// The meal planned on this item. Nil for none, or for one this version can't read (the item's name still says it).
    var meal: PlannedMeal? { mealJSON.flatMap(PlannedMeal.decode) }

    /// False, with nothing changed, when it is out of bounds. Nil takes the meal away.
    @discardableResult func setMeal(_ meal: PlannedMeal?) -> Bool {
        guard let text = meal.map({ $0.encoded() }) ?? "" else { return false }
        if text != mealJSON ?? "" { mealJSON = text }
        return true
    }

    /// What a meal plan put on this item, for `MealShopping.propose`.
    var mealShopping: MealShoppingRecord? { mealShoppingJSON.flatMap(MealShoppingRecord.decode) }

    /// False, with nothing changed, when it is out of bounds. Nil forgets it.
    @discardableResult func setMealShopping(_ record: MealShoppingRecord?) -> Bool {
        guard let text = record.map({ $0.encoded() }) ?? "" else { return false }
        if text != mealShoppingJSON ?? "" { mealShoppingJSON = text }
        return true
    }

    /// The last moment to cancel this booking. Nil for none, or for one this device can't read (a zone it doesn't know):
    /// `cancelByText` then still holds it.
    var cancelBy: StoredCancelBy? {
        get { StoredCancelBy(cancelByText) }
        set {
            let text = newValue?.text ?? ""
            if text != cancelByText ?? "" { cancelByText = text }
        }
    }

    /// What the last confirmation said, kept here only when the inbox doesn't.
    var bookingSaid: BookingSaid? {
        get { bookingSaidJSON.flatMap(BookingSaid.init) }
        set { if newValue != bookingSaid { bookingSaidJSON = newValue?.text } }
    }

    /// The link's starting price (M9e §2.3): the four fields through `LinkPriceBaseline.bounded`, nil unless all
    /// four are within bounds. Setting it writes all four, or four nils, each only when it changes (CloudKit and
    /// the save observer see real edits only). Whether it applies to `link` is `applies(to:)`'s question.
    var linkPriceBaseline: LinkPriceBaseline? {
        get {
            LinkPriceBaseline.bounded(minor: linkPriceMinor, currency: linkPriceCurrency, at: linkPriceAt, key: linkPriceKey)
        }
        set {
            if linkPriceMinor != newValue?.amountMinor { linkPriceMinor = newValue?.amountMinor }
            if linkPriceCurrency != newValue?.currency { linkPriceCurrency = newValue?.currency }
            if linkPriceAt != newValue?.at { linkPriceAt = newValue?.at }
            if linkPriceKey != newValue?.key { linkPriceKey = newValue?.key }
        }
    }

    /// A collected item can't be crossed out; restoring clears who and when.
    func setCrossedOut(_ crossedOut: Bool, by userName: String?, at date: Date = Date()) {
        guard crossedOut else { clearCrossOut(); return }
        guard !isChecked else { return }
        crossedOutAt = date
        crossedOutBy = userName
    }

    /// Writes only what changes (CloudKit and the save observer see real edits only).
    func clearCrossOut() {
        if crossedOutAt != nil { crossedOutAt = nil }
        if crossedOutBy != nil { crossedOutBy = nil }
    }

    /// The list screen's action: crosses out an unchecked item, or restores a
    /// crossed-out one. Signed with `myName` on a shared list (as `checkedBy`
    /// is), unsigned on a personal one. A checked item is left alone.
    func toggleCrossedOut(in list: ClearList, myName: String, at date: Date = Date()) {
        setCrossedOut(!isCrossedOut, by: list.isSharedRemotely ? myName : nil, at: date)
    }

    /// Toggle checked state. Either way the cross-out is cleared, as the
    /// server's `list_items_cross_out` trigger does: a collected item is never
    /// crossed out, and an untick never brings a cross-out back.
    func toggleChecked(by userName: String? = nil) {
        clearCrossOut()
        isChecked.toggle()
        if isChecked {
            checkedBy = userName
            checkedAt = Date()
        } else {
            checkedBy = nil
            checkedAt = nil
        }
    }
}

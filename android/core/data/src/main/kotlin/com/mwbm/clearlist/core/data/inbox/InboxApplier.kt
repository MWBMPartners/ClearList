package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PersonalBillStore
import com.mwbm.clearlist.core.data.ReceiptStore
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.ExpenseForm
import com.mwbm.clearlist.core.featureslogic.InboxBooking
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ItemUnit
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.inbox.InboxActionReply
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.network.inbox.InboxApi
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/*
 * Applies the Smart Inbox actions the server approved, once, on this device (PLAN decision 4: the server never writes personal
 * data; the device does, under ids the server allocated). iOS `InboxApplier` (ServicesInboxApplier.swift); the trip-ai local
 * apply ([com.mwbm.clearlist.core.data.TripAiLocalApply]) is the precedent.
 *
 * Exactly once:
 *   1. `claim` takes a 24-hour single-device lease and answers the payload to apply.
 *   2. The records are written through the repositories, then the `AppliedInboxOperation` marker (the action id, per account).
 *      iOS saves both in one SwiftData save. Here the records are written first and the marker second, and the records are keyed
 *      by the server's ids, so a crash between them is repaired by the retry: it finds the records (a duplicate, written again
 *      never), writes the marker and acknowledges `{}`; Undo then keeps them, the safe way round.
 *   3. `ack` sends `{new_id: fingerprint}` for each record this device inserted. If the ack can't be sent, the map is kept (per
 *      account) and sent later; the marker alone stops a second apply, and a device that finds the marker claims the action again
 *      and acknowledges (`{}` when it has no map).
 * A second [apply] of the same action is a no-op: no new records, no second claim for the data.
 *
 * Kinds this build applies (CONTRACT section 8): `trip.add_plans`, `receipt.create`, `recipe.create`, `list.add_link`, the reconciling
 * `trip.update_plans`, `trip.cancel_plans` and `receipt.refund` (InboxReconcile.kt: guarded field changes, cancelled is crossed out,
 * a refund line), and the remaining domains `expense.create`, `bill.draft_split` and `list.add_items` (the bills module and the
 * lists; A-05). Typed drafts (`budget.expense`, `place.save`, ...) are never applied.
 *
 * Personal targets (PLAN decision 5, deterministic, nothing guessed):
 *   - An exact booking reference that is already on a personal trip's plan is a duplicate: no new record.
 *   - Else the one personal trip whose days overlap the booking's days and whose place or name holds the destination. Several
 *     fit: `decide(needs_review)` and nothing is written. None fits: a private trip.
 *
 * Undo (CONTRACT 11.5): the server records intent. [InboxApplier.compensate] removes only the records whose fingerprint is
 * unchanged since insert and keeps edited ones, then marks the compensation under `undo_id`.
 *
 * A plan's place is text on iOS (`placeName`, no coordinates). A plan here holds a [com.mwbm.clearlist.core.model.Place], which
 * needs coordinates the booking doesn't have, so the place is written as a line of the plan's notes instead.
 *
 * Logs hold no names, URLs or text.
 */

// MARK: - Fingerprints

/**
 * A short hash of the fields a person can edit, taken when a record is inserted. Undo removes a record only if its fingerprint
 * still matches. A value from another platform (a different prefix) never matches here, so that record is kept: the safe way round.
 */
public object InboxFingerprint {
    public const val PREFIX: String = "i1:"

    public fun make(parts: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u001F").toByteArray(Charsets.UTF_8))
        return PREFIX + digest.joinToString("") { "%02x".format(it) }.take(40)
    }

    private fun stamp(instant: Instant?): String = instant?.epochSecond?.toString() ?: "-"

    private fun opt(value: String?): String = value ?: "-"

    public fun plan(item: ListItem): String =
        make(
            listOf(
                "plan",
                item.name,
                stamp(item.startAt),
                stamp(item.endAt),
                opt(item.dayDate),
                opt(item.place?.name),
                opt(item.bookingRef),
                opt(item.notes),
                item.costMinor?.toString() ?: "-",
                opt(item.currency),
            ),
        )

    public fun trip(list: ClearList): String =
        make(listOf("trip", list.name, stamp(list.eventDate), stamp(list.eventEndDate), opt(list.eventPlace)))

    public fun line(item: ReceiptItem): String =
        make(listOf("line", item.name, item.quantity.toString(), item.unitPrice.toString(), item.totalPrice.toString()))

    public fun receipt(receipt: Receipt): String {
        val lines = receipt.uniqueItems.sortedBy { it.id.toString() }.map { "${it.id.toString().lowercase()}=${line(it)}" }
        return make(listOf("receipt", receipt.storeName, stamp(receipt.receiptDate), receipt.total.toString(), receipt.currency) + lines)
    }

    private val strings = ListSerializer(String.serializer())

    public fun recipe(recipe: Recipe): String =
        make(
            listOf(
                "recipe",
                recipe.name,
                opt(recipe.sourceUrl),
                opt(recipe.servings),
                Json.encodeToString(strings, recipe.ingredients),
                Json.encodeToString(strings, recipe.instructions),
            ),
        )

    public fun link(item: ListItem): String = make(listOf("link", item.name, opt(item.link), opt(item.notes)))

    /** A bill's editable fields, its lines, people and claims: any edit since insert changes it, so Undo keeps the bill. */
    public fun bill(bill: BillSnapshot): String {
        val parts =
            arrayListOf(
                "bill",
                opt(bill.merchant),
                opt(bill.billDate),
                bill.currency,
                bill.source.raw,
                bill.mode.raw,
                bill.status.raw,
                bill.service.amountMinor.toString(),
                bill.service.split.raw,
                bill.tip.amountMinor.toString(),
                bill.tip.split.raw,
                bill.tax.amountMinor.toString(),
                bill.tax.split.raw,
                bill.discount.amountMinor.toString(),
                bill.discount.split.raw,
                bill.receiptTotalMinor?.toString() ?: "-",
                bill.payerParticipantId?.toString()?.lowercase() ?: "-",
            )
        for (line in bill.lines.sortedBy { it.id.toString() }) {
            parts +=
                "L${line.id.toString().lowercase()}=${line.name}|${line.quantity}|${line.unitPriceMinor?.toString() ?: "-"}|${line.totalMinor}"
        }
        for (person in bill.participants.sortedBy { it.id.toString() }) {
            parts +=
                "P${person.id.toString().lowercase()}=${if (person.kind == BillSnapshot.Participant.Kind.Me) "me" else "guest"}|${opt(
                    person.name,
                )}"
        }
        for (claim in bill.claims.sortedWith(compareBy({ it.lineId.toString() }, { it.participantId.toString() }))) {
            val none = BillMath.LinePerson(claim.lineId, claim.participantId) in bill.hadNone
            parts += "C${claim.lineId.toString().lowercase()}|${claim.participantId.toString().lowercase()}|${claim.parts}|$none"
        }
        return make(parts)
    }

    public fun shoppingItem(item: ListItem): String = make(listOf("item", item.name, item.quantity.toString(), item.unit, opt(item.notes)))
}

// MARK: - Results

public data class InboxSuggestedItem(
    val name: String,
    val status: Status,
) {
    public enum class Status(
        public val raw: String,
    ) {
        ON_LIST("on_list"),
        NOT_ON_LIST("not_on_list"),
    }
}

public enum class InboxIgnoreReason {
    /** The row was fetched under another account's session (or the user is signed out). */
    OTHER_ACCOUNT,

    /** A typed draft or a kind this build doesn't know: never applied. */
    NOT_APPLICABLE,

    /** Not approved (still a proposal, or already finished). */
    NOT_APPROVED,

    /** A reconciling action whose target action isn't applied on this device: left unclaimed until it is. */
    TARGET_NOT_APPLIED,
}

public sealed interface InboxApplyOutcome {
    /** Records written. [duplicatesSkipped] counts plans (or a recipe) that were already here. */
    public data class Applied(
        val created: Int,
        val duplicatesSkipped: Int,
        val acknowledged: Boolean,
        val suggestions: List<InboxSuggestedItem>,
    ) : InboxApplyOutcome

    /** The marker was already here: nothing written; the server was told (again). */
    public data object AlreadyApplied : InboxApplyOutcome

    /** Several local trips fit: `needs_review` was sent and nothing was written. */
    public data object SentToReview : InboxApplyOutcome

    /**
     * The other way to record the same payment was applied here first (an expense or a draft split of one receipt): this action was
     * dismissed, nothing was written and it was never acknowledged as applied.
     */
    public data object DismissedAlternative : InboxApplyOutcome

    public data class Ignored(
        val reason: InboxIgnoreReason,
    ) : InboxApplyOutcome

    public data class Failed(
        val error: InboxApiError,
    ) : InboxApplyOutcome

    public data class InvalidPayload(
        val reason: String,
    ) : InboxApplyOutcome
}

public data class InboxApplyResult(
    val actionId: UUID,
    val outcome: InboxApplyOutcome,
    /** The server's latest answer for the action, for the store to keep. */
    val reply: InboxActionReply? = null,
)

public data class InboxUndoReport(
    val removed: List<UUID> = emptyList(),
    /** Records edited since insert: "You've changed this since; it was kept." */
    val kept: List<UUID> = emptyList(),
)

// MARK: - Local trip matching

/** Which local trip an action's plans belong to (PLAN decision 5). Deterministic; never a guess. */
public object InboxTripMatcher {
    public sealed interface Resolution {
        /** File into [trip]; plans at [skip] are already on this device. */
        public data class Existing(
            val trip: ClearList,
            val skip: Set<Int>,
        ) : Resolution

        public data class CreateNew(
            val skip: Set<Int>,
        ) : Resolution

        public data class Ambiguous(
            val trips: List<UUID>,
        ) : Resolution

        /** Every plan is already here. */
        public data object NothingToAdd : Resolution
    }

    public fun normalizedReference(value: String): String =
        buildString { SwiftText.uppercased(value).codePoints().forEach { if (Character.isLetterOrDigit(it)) appendCodePoint(it) } }

    public fun normalizedWords(value: String): String {
        val folded = Normalizer.normalize(value, Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        val words = ArrayList<String>()
        val current = StringBuilder()
        for (scalar in SwiftText.lowercased(folded).codePoints().toArray()) {
            if (Character.isLetterOrDigit(scalar)) {
                current.appendCodePoint(scalar)
            } else if (current.isNotEmpty()) {
                words += current.toString()
                current.clear()
            }
        }
        if (current.isNotEmpty()) words += current.toString()
        return words.joinToString(" ")
    }

    /**
     * Top-level itineraries on this device that this account can match: not shared, archived or a template, and not another
     * account's backup.
     */
    public fun personalTrips(
        lists: List<ClearList>,
        scope: String,
    ): List<ClearList> =
        lists
            .filter {
                it.parentListId == null &&
                    it.isItinerary &&
                    !it.isArchived &&
                    !it.isTemplate &&
                    !it.isSharedRemotely &&
                    (it.backupAccountScope == null || it.backupAccountScope == ClearList.UNASSIGNED_SCOPE || it.backupAccountScope == scope)
            }.distinctBy { it.id }

    public fun resolve(
        payload: InboxTripPayload,
        lists: List<ClearList>,
        itemsOf: (ClearList) -> List<ListItem>,
        scope: String,
        existingItemIds: Set<UUID>,
        choice: InboxTripChoice? = null,
        zone: ZoneId = ZoneId.systemDefault(),
        skipsSameReference: Boolean = true,
    ): Resolution {
        val trips = personalTrips(lists, scope)
        val rootIds = trips.map { it.id }.toSet()
        // References already on a personal trip's plans, by root.
        val referenceRoots = HashMap<String, MutableSet<UUID>>()
        for (list in lists.distinctBy { it.id }) {
            if (!list.isTripNode || list.isSharedRemotely || list.treeRootId !in rootIds) continue
            for (item in itemsOf(list)) {
                val ref = item.bookingRef?.takeIf { it.isNotEmpty() } ?: continue
                referenceRoots.getOrPut(normalizedReference(ref)) { LinkedHashSet() }.add(list.treeRootId)
            }
        }
        val skip = LinkedHashSet<Int>()
        val referenceTrips = LinkedHashSet<UUID>()
        for ((index, plan) in payload.plans.withIndex()) {
            if (payload.planIds[index] in existingItemIds) {
                skip += index
                continue
            }
            val ref = plan.reference?.let(::normalizedReference)?.takeIf { it.isNotEmpty() } ?: continue
            val roots = referenceRoots[ref] ?: continue
            if (skipsSameReference) skip += index
            referenceTrips += roots
        }
        if (skip.size == payload.plans.size) return Resolution.NothingToAdd
        val byId = trips.associateBy { it.id }
        // The server reuses an earlier import's trip id for a related booking (S1-M4): that trip, when it is a live personal one
        // here, is where the plans go. Never a second trip under the same id.
        payload.tripId?.let { reused -> byId[reused]?.let { return Resolution.Existing(it, skip) } }
        if (referenceTrips.isNotEmpty()) {
            // An exact reference beats dates: the trip that already holds it.
            val found = referenceTrips.sortedBy { it.toString() }
            if (found.size == 1) byId[found[0]]?.let { return Resolution.Existing(it, skip) }
            if (found.size <= 1) return Resolution.CreateNew(skip)
            return chosen(choice, found, byId, skip) ?: Resolution.Ambiguous(found)
        }
        val matches = trips.filter { overlapsDates(it, payload, lists, zone) && namesDestination(it, payload) }
        if (matches.size == 1) return Resolution.Existing(matches[0], skip)
        if (matches.size > 1) {
            val found = matches.map { it.id }.sortedBy { it.toString() }
            return chosen(choice, found, byId, skip) ?: Resolution.Ambiguous(found)
        }
        return Resolution.CreateNew(skip)
    }

    /** The person's answer to an ambiguity, when it names one of the trips in question (or a new one). */
    private fun chosen(
        choice: InboxTripChoice?,
        found: List<UUID>,
        byId: Map<UUID, ClearList>,
        skip: Set<Int>,
    ): Resolution? =
        when (choice) {
            is InboxTripChoice.Trip -> byId[choice.id]?.takeIf { choice.id in found }?.let { Resolution.Existing(it, skip) }
            InboxTripChoice.NewTrip -> Resolution.CreateNew(skip)
            null -> null
        }

    /** The booking's first and last day: the new trip's range, else the plans' days. */
    public fun span(payload: InboxTripPayload): Pair<String, String>? {
        val days = ArrayList<String>()
        payload.newTrip?.let { days += listOfNotNull(it.startDate, it.endDate) }
        for (plan in payload.plans) days += listOfNotNull(plan.startsOn, plan.endsOn, plan.startDate, plan.endDate)
        val first = days.minOrNull() ?: return null
        return first to days.max()
    }

    private fun overlapsDates(
        trip: ClearList,
        payload: InboxTripPayload,
        lists: List<ClearList>,
        zone: ZoneId,
    ): Boolean {
        val span = span(payload) ?: return false
        val days = TripTree.tripDays(trip.id, lists, zone)
        val first = days.firstOrNull() ?: return false
        val last = days.last()
        return first <= span.second && span.first <= last
    }

    private fun namesDestination(
        trip: ClearList,
        payload: InboxTripPayload,
    ): Boolean {
        val destination =
            payload.newTrip
                ?.destination
                ?.let(::normalizedWords)
                ?.takeIf { it.length >= 3 } ?: return false
        val haystacks = listOfNotNull(trip.eventPlace, trip.name, trip.place?.name).map(::normalizedWords)
        return haystacks.any { it.contains(destination) || (it.isNotEmpty() && it.length >= 3 && destination.contains(it)) }
    }
}

// MARK: - The applier

public class InboxApplier(
    internal val api: InboxApi,
    internal val scope: () -> String,
    internal val deviceId: () -> UUID,
    internal val lists: ListStore,
    internal val repository: ListRepository,
    private val receipts: ReceiptStore,
    private val recipes: RecipeStore,
    private val markers: InboxMarkers,
    internal val prefs: PreferenceStore,
    private val bills: PersonalBillStore,
    internal val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Instant = Instant::now,
    /** Whether the List Rules let this account add to a list (a chosen destination may be a shared one). */
    internal val canAdd: (ClearList) -> Boolean = { !it.isSharedViewer },
) {
    /** ClearList V2: the cancel-by date and what the message said, for the plan about to be made under this id. */
    internal var bookingStamp: (UUID) -> InboxBooking.Stamp? = { null }

    /** ClearList V2: the web addresses this device read from codes (API_CONTRACT §19). */
    internal var codeLinks: () -> List<String> = { emptyList() }
    internal val now: () -> Instant get() = clock

    /**
     * True when the action adds only the plans left once those already on a trip were reviewed (V2 G1): sharing their
     * booking reference doesn't make them repeats.
     */
    internal var keepsSameReference: (UUID) -> Boolean = { false }

    private val undone = LinkedHashMap<UUID, InboxUndoReport>()
    private val reconcile = InboxReconcileWriter(lists, repository, receipts, { zone() }, { clock() })

    /** What each compensation removed and kept, by action id (this process). */
    public val undoReports: Map<UUID, InboxUndoReport> get() = undone

    // MARK: Markers

    public suspend fun hasMarker(
        id: UUID,
        scope: String,
    ): Boolean = markers.has(markerScope(scope), id)

    internal suspend fun addMarker(
        id: UUID,
        scope: String,
    ) = markers.add(markerScope(scope), id)

    // MARK: Process

    /**
     * Whether a choice made here still stands for [row]. The server never holds a choice as `approved`: one with nothing filed
     * and nothing to send didn't land, and the item was approved some other way meanwhile, so it is dropped.
     */
    private fun heldByChoice(
        row: InboxActionRow,
        choices: InboxChoiceJournal,
    ): Boolean {
        val choice = choices.entry(row.uuid) ?: return false
        if (row.state != "approved" || choice.applied != null || choice.calendar != null || choice.unsent) return true
        choices.clear(row.uuid)
        return false
    }

    /**
     * Handles every action the store holds for the current account: applies approved ones, compensates undone ones, and sends
     * pending acknowledgements. Rows stamped with another account are ignored without a call.
     */
    public suspend fun process(actions: List<InboxActionRow>): List<InboxApplyResult> {
        val current = scope()
        val results = ArrayList<InboxApplyResult>()
        val dismissedHere = HashSet<UUID>()
        val ordered = actions.sortedWith(compareBy({ it.ordinal ?: 0 }, { it.createdAt.orEmpty() }))
        val choices = InboxChoiceJournal(prefs, current)
        for (row in ordered) {
            // A chosen destination is filed by `fileChoice` only (API_CONTRACT §15.1), never as its kind says.
            if ((row.state == "approved" || row.state == "applying") &&
                (row.destination is JsonObject || heldByChoice(row, choices))
            ) {
                continue
            }
            if (row.accountScope != current || current == ClearList.GUEST_SCOPE) {
                if (row.state == "approved" || row.state == "applying") {
                    results += InboxApplyResult(row.uuid, InboxApplyOutcome.Ignored(InboxIgnoreReason.OTHER_ACCOUNT))
                }
                continue
            }
            when (row.state) {
                "approved", "applying" -> {
                    if (row.uuid in dismissedHere) continue
                    val result = apply(row)
                    results += result
                    if (result.outcome is InboxApplyOutcome.Applied && InboxActionKind.fromRaw(row.kind)?.isBillAlternative == true) {
                        for (other in dismissAlternatives(row, ordered)) {
                            dismissedHere += other.actionId
                            results += other
                        }
                    }
                }
                "undone" -> if (row.undoId != null) compensate(row)
                "applied" -> InboxPendingAcks(prefs, current).clear(row.uuid)
            }
            if (scope() != current) break
        }
        return results
    }

    // MARK: Apply

    public suspend fun apply(row: InboxActionRow): InboxApplyResult {
        fun done(
            outcome: InboxApplyOutcome,
            reply: InboxActionReply? = null,
        ) = InboxApplyResult(row.uuid, outcome, reply)

        val account = scope()
        if (account == ClearList.GUEST_SCOPE ||
            row.accountScope != account
        ) {
            return done(InboxApplyOutcome.Ignored(InboxIgnoreReason.OTHER_ACCOUNT))
        }
        if (row.destination is JsonObject) return done(InboxApplyOutcome.Ignored(InboxIgnoreReason.NOT_APPROVED))
        val kind = InboxActionKind.fromRaw(row.kind) ?: return done(InboxApplyOutcome.Ignored(InboxIgnoreReason.NOT_APPLICABLE))
        val device = deviceId()
        val mine = row.claimDevice?.let(Ids::parse) == device
        if (!(row.state == "approved" || (row.state == "applying" && mine))) {
            return done(
                InboxApplyOutcome.Ignored(InboxIgnoreReason.NOT_APPROVED),
            )
        }
        val pending = InboxPendingAcks(prefs, account)

        // Applied here already (a crash or a lost ack): tell the server, write nothing.
        if (hasMarker(row.uuid, account)) {
            try {
                api.claim(row.uuid, device)
                if (scope() != account) return done(InboxApplyOutcome.Ignored(InboxIgnoreReason.OTHER_ACCOUNT))
                val reply = api.ack(row.uuid, device, pending.applied(row.uuid) ?: emptyMap())
                pending.clear(row.uuid)
                return done(InboxApplyOutcome.AlreadyApplied, reply)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val error = InboxApiError.from(e)
                // Applied elsewhere, or reclaimed by another device after the lease ran out: nothing left to say.
                if (error is InboxApiError.Refused && error.hint in SETTLED) {
                    pending.clear(row.uuid)
                    return done(InboxApplyOutcome.AlreadyApplied)
                }
                return done(InboxApplyOutcome.Failed(error))
            }
        }

        // Look before claiming: an ambiguous trip goes to review, and nothing is claimed.
        try {
            if (kind == InboxActionKind.TRIP_ADD_PLANS && row.state == "approved") {
                val payload = InboxPayloads.trip(row.payload)
                val all = allLists(account)
                val items = allItems(account)
                val resolution =
                    InboxTripMatcher.resolve(
                        payload,
                        all,
                        { items[it.key].orEmpty() },
                        account,
                        existingIds(payload.planIds, items),
                        InboxTripChoices(prefs).choice(row.uuid),
                        zone(),
                    )
                if (resolution is InboxTripMatcher.Resolution.Ambiguous) return sendToReview(row, ::done)
            } else if (kind == InboxActionKind.LIST_ADD_LINK && row.state == "approved") {
                val payload = InboxPayloads.link(row.payload)
                if (chooseList(payload, allLists(account)) is ListChoice.Ambiguous) return sendToReview(row, ::done)
            } else if (kind == InboxActionKind.LIST_ADD_ITEMS) {
                val payload = InboxPayloads.items(row.payload)
                // No list is named and none was picked: the person is asked (the row's question), nothing is written.
                if (row.state == "approved" &&
                    InboxListMatcher.resolve(payload, allLists(account), account, InboxListChoices(prefs).choice(row.uuid)) is
                        InboxListMatcher.Resolution.NeedsAnswer
                ) {
                    return sendToReview(row, ::done)
                }
            } else if (kind.isBillAlternative) {
                validate(kind, row.payload)
                // The other way to record this payment made the bill first: this one is dismissed, never applied.
                if (alternativeExists(kind, row.payload)) return dismissAlternative(row.uuid, row.version, ::done)
            } else if (kind.isReconciling) {
                val payload = InboxReconcilePayloads.parse(kind, row.payload)
                if (row.state == "approved") {
                    val applied = hasMarker(payload.targetAction, account)
                    when (
                        val readiness =
                            reconcile.readiness(
                                payload,
                                applied,
                                InboxReconcileWriter.allowedIds(payload, InboxAppliedLedger(prefs, account)),
                                account,
                            )
                    ) {
                        InboxReconcileWriter.Readiness.Ready -> Unit
                        InboxReconcileWriter.Readiness.Waiting -> return done(
                            InboxApplyOutcome.Ignored(InboxIgnoreReason.TARGET_NOT_APPLIED),
                        )
                        is InboxReconcileWriter.Readiness.Review -> {
                            InboxReconcileReports(prefs, account).set(InboxReconcileReport(review = readiness.note), row.uuid)
                            return sendToReview(row, ::done)
                        }
                    }
                }
            } else {
                validate(kind, row.payload)
            }
        } catch (e: InboxPayloadException) {
            return done(InboxApplyOutcome.InvalidPayload(e.error.reason))
        }

        // Claim: the answer's payload is the one to apply.
        val claimed =
            try {
                api.claim(row.uuid, device)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return done(InboxApplyOutcome.Failed(InboxApiError.from(e)))
            }
        if (scope() != account) return done(InboxApplyOutcome.Ignored(InboxIgnoreReason.OTHER_ACCOUNT), claimed)
        // The claim's answer must be this action, leased to this device, and of a kind this build applies (S1-L6).
        val answer = claimed.action
        if (answer.id != row.id ||
            answer.state != "applying" ||
            answer.claimDevice?.let(Ids::parse) != device ||
            InboxActionKind.fromRaw(answer.kind) != kind
        ) {
            return done(InboxApplyOutcome.Failed(InboxApiError.Malformed), claimed)
        }

        val written =
            try {
                write(kind, answer.payload, row.uuid, account)
            } catch (e: InboxPayloadException) {
                return done(InboxApplyOutcome.InvalidPayload(e.error.reason), claimed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Ambiguous) {
                return done(InboxApplyOutcome.Failed(InboxApiError.Refused(InboxApiError.Hint.INVALID_STATE)), claimed)
            } catch (e: AlternativeExists) {
                return dismissAlternative(row.uuid, claimed.action.version, ::done)
            } catch (e: Exception) {
                return done(InboxApplyOutcome.Failed(InboxApiError.Offline), claimed)
            }

        // Saved with the marker. Now say so.
        pending.set(written.fingerprints, row.uuid)

        fun applied(acknowledged: Boolean) =
            InboxApplyOutcome.Applied(written.created, written.duplicates, acknowledged, written.suggestions)
        return try {
            val acked = api.ack(row.uuid, device, written.fingerprints)
            pending.clear(row.uuid)
            done(applied(true), acked)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val error = InboxApiError.from(e)
            if (error is InboxApiError.Refused && error.hint in SETTLED) pending.clear(row.uuid)
            done(applied(false))
        }
    }

    private suspend fun sendToReview(
        row: InboxActionRow,
        done: (InboxApplyOutcome, InboxActionReply?) -> InboxApplyResult,
    ): InboxApplyResult =
        try {
            done(InboxApplyOutcome.SentToReview, api.decide(row.uuid, InboxApi.Decision.NEEDS_REVIEW, version = row.version))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            done(InboxApplyOutcome.Failed(InboxApiError.from(e)), null)
        }

    /**
     * P1-I3: a receipt is applied only if CONTRACT section 8 says it is valid, as iOS refuses it: a line count outside 1 to 999 is
     * refused rather than clamped to 99,999 (the readers stay kind for what is already stored).
     */
    private fun strictReceipt(payload: JsonElement): JsonElement {
        InboxPayloads.validate(InboxActionKind.RECEIPT_CREATE.raw, payload)?.let { throw InboxPayloadException(it) }
        return payload
    }

    private fun validate(
        kind: InboxActionKind,
        payload: JsonElement,
    ) {
        when (kind) {
            InboxActionKind.TRIP_ADD_PLANS -> InboxPayloads.trip(payload)
            InboxActionKind.RECEIPT_CREATE -> InboxPayloads.receipt(strictReceipt(payload))
            InboxActionKind.RECIPE_CREATE -> InboxPayloads.recipe(payload)
            InboxActionKind.LIST_ADD_LINK -> InboxPayloads.link(payload)
            InboxActionKind.TRIP_UPDATE_PLANS, InboxActionKind.TRIP_CANCEL_PLANS, InboxActionKind.RECEIPT_REFUND ->
                InboxReconcilePayloads.parse(kind, payload)
            InboxActionKind.EXPENSE_CREATE -> InboxPayloads.expense(payload)
            InboxActionKind.BILL_DRAFT_SPLIT -> InboxPayloads.draftSplit(payload)
            InboxActionKind.LIST_ADD_ITEMS -> InboxPayloads.items(payload)
        }
    }

    // MARK: Reading what is here

    internal suspend fun allLists(account: String): List<ClearList> =
        (lists.activeLists(account).first() + lists.templates(account).first() + lists.archivedLists(account).first()).distinctBy { it.key }

    internal suspend fun allItems(account: String): Map<ListKey, List<ListItem>> = lists.visibleItems(account).first()

    internal fun existingIds(
        ids: List<UUID>,
        items: Map<ListKey, List<ListItem>>,
    ): Set<UUID> {
        val here = items.values.flatMapTo(HashSet()) { rows -> rows.map { it.id } }
        return ids.filterTo(LinkedHashSet()) { it in here }
    }

    // MARK: Writing

    internal class Written {
        val fingerprints = LinkedHashMap<String, String>()
        var created = 0
        var duplicates = 0
        var suggestions: List<InboxSuggestedItem> = emptyList()
        var report: InboxReconcileReport? = null
    }

    /** Several lists or trips fit, with the apply under way: the claim stays and the action is not acknowledged. */
    private class Ambiguous : Exception()

    /** The other way to record this payment made the bill first (an expense or a draft split of one receipt). */
    private class AlternativeExists : Exception()

    /** The records, then the ledger and the marker. */
    private suspend fun write(
        kind: InboxActionKind,
        payload: JsonElement,
        actionId: UUID,
        account: String,
    ): Written {
        val written =
            when (kind) {
                InboxActionKind.TRIP_ADD_PLANS -> writeTrip(InboxPayloads.trip(payload), account, actionId)
                InboxActionKind.RECEIPT_CREATE -> writeReceipt(InboxPayloads.receipt(strictReceipt(payload)))
                InboxActionKind.RECIPE_CREATE -> writeRecipe(InboxPayloads.recipe(payload), account)
                InboxActionKind.LIST_ADD_LINK -> writeLink(InboxPayloads.link(payload), account)
                InboxActionKind.EXPENSE_CREATE -> writeExpense(InboxPayloads.expense(payload))
                InboxActionKind.BILL_DRAFT_SPLIT -> writeDraftSplit(InboxPayloads.draftSplit(payload))
                InboxActionKind.LIST_ADD_ITEMS -> writeItems(InboxPayloads.items(payload), actionId, account)
                InboxActionKind.TRIP_UPDATE_PLANS, InboxActionKind.TRIP_CANCEL_PLANS, InboxActionKind.RECEIPT_REFUND -> {
                    val parsed = InboxReconcilePayloads.parse(kind, payload)
                    // Only ids the target action's own apply recorded here (P1-L1); without a record, nothing is touched.
                    val allowed = InboxReconcileWriter.allowedIds(parsed, InboxAppliedLedger(prefs, account)) ?: emptySet()
                    val outcome = reconcile.write(parsed, allowed, account)
                    Written().also {
                        it.fingerprints.putAll(outcome.fingerprints)
                        it.created = outcome.created
                        it.duplicates = outcome.already
                        it.report = outcome.report
                    }
                }
            }
        written.report?.let { InboxReconcileReports(prefs, account).set(it, actionId) }
        val ledger = InboxAppliedLedger(prefs, account)
        // A retry after a crash between the records and the marker finds them (a duplicate): what the first try recorded stands.
        ledger.set(written.fingerprints.ifEmpty { ledger.recorded(actionId) ?: emptyMap() }, actionId)
        addMarker(actionId, account)
        return written
    }

    // trip.add_plans

    private suspend fun writeTrip(
        payload: InboxTripPayload,
        account: String,
        actionId: UUID,
    ): Written {
        val written = Written()
        val all = allLists(account)
        val items = allItems(account)
        val resolution =
            InboxTripMatcher.resolve(
                payload,
                all,
                { items[it.key].orEmpty() },
                account,
                existingIds(payload.planIds, items),
                InboxTripChoices(prefs).choice(actionId),
                zone(),
                skipsSameReference = !keepsSameReference(actionId),
            )
        val root: ClearList
        val skip: Set<Int>
        when (resolution) {
            InboxTripMatcher.Resolution.NothingToAdd -> {
                written.duplicates = payload.plans.size
                return written
            }
            is InboxTripMatcher.Resolution.Ambiguous -> throw Ambiguous()
            is InboxTripMatcher.Resolution.Existing -> {
                root = resolution.trip
                skip = resolution.skip
            }
            is InboxTripMatcher.Resolution.CreateNew -> {
                skip = resolution.skip
                root = repository.createList(newTrip(payload, idTaken = all.any { it.id == payload.tripId }))
                written.created += 1
                // Only an id the server allocated is acknowledged; a trip made under a fresh id (the reused one belongs to a shared,
                // archived or other record) has none, so Undo leaves it alone.
                payload.tripId?.let { if (root.id == it) written.fingerprints[it.toString().lowercase()] = InboxFingerprint.trip(root) }
            }
        }
        val tree = TripTree.tree(root.id, all.filter { it.id != root.id } + root)
        val tripZone = TripTree.zone(root, tree, zone())
        val added = addPlans(root, payload, skip, tripZone, written)
        for (item in added) {
            written.fingerprints[item.id.toString().lowercase()] = InboxFingerprint.plan(item)
            written.created += 1
        }
        return written
    }

    /** The plans of [payload] not in [skip], on [root] in one repository write; each day's order is normalised, nothing re-flowed. */
    internal suspend fun addPlans(
        root: ClearList,
        payload: InboxTripPayload,
        skip: Set<Int>,
        tripZone: ZoneId,
        written: Written,
    ): List<ListItem> {
        var before: List<ListItem> = emptyList()
        var renumbered: List<ListItem> = emptyList()
        val added =
            repository.addItems(root) { _, existing ->
                before = existing
                var all = existing
                val made = ArrayList<ListItem>()
                for ((index, plan) in payload.plans.withIndex()) {
                    if (index in skip) {
                        written.duplicates += 1
                        continue
                    }
                    var item = makePlan(plan, payload.planIds[index], all, tripZone) ?: continue
                    bookingStamp(item.id)?.let { stamp ->
                        item = item.copy(cancelByText = stamp.cancelBy ?: item.cancelByText, bookingSaidJson = stamp.said?.text)
                        // The price the confirmation printed (§15.1). The item is new, so there is none of the person's to keep.
                        val minor = stamp.said?.facts?.costMinor
                        val code = stamp.said?.facts?.currency
                        if (minor != null && !code.isNullOrEmpty() && item.costMinor == null) {
                            item = item.copy(costMinor = minor, currency = code)
                        }
                    }
                    all = all + item
                    made += item
                    item.dayDate?.let { all = TripPlanEdits.normalize(all, it) }
                }
                renumbered = all
                made.map { plan -> all.first { it.id == plan.id } }
            }
        // A day's other plans may take a new place in the order; only their order changes (no time moves).
        val byId = before.associateBy { it.id }
        for (plan in renumbered) {
            val old = byId[plan.id] ?: continue
            if (old.sortOrder != plan.sortOrder) repository.editItem(root, plan.id) { it.copy(sortOrder = plan.sortOrder) }
        }
        return added
    }

    internal fun newTrip(
        payload: InboxTripPayload,
        idTaken: Boolean,
    ): ClearList {
        val draft = payload.newTrip
        val kind = ListKind.all.first { it.id == "trip" }
        val title = ServerBounds.text(SwiftText.trimmed(draft?.title ?: "Imported plans"), ServerBounds.NAME_LENGTH)
        val span = InboxTripMatcher.span(payload)
        val first = draft?.startDate ?: span?.first
        val last = draft?.endDate ?: span?.second
        val zone = zone()
        val start = first?.let { TripTime.noon(it, zone) }
        val now = clock()
        return ClearList(
            id = payload.tripId?.takeUnless { idTaken } ?: UUID.randomUUID(),
            name = SwiftText.trimmed(title).ifEmpty { "Imported plans" },
            emoji = kind.emoji,
            listType = kind.type,
            accentColorHex = kind.colorHex,
            layout = TripLayout.ITINERARY,
            eventDate = start,
            eventEndDate = if (start != null && last != null && last > first) TripTime.noon(last, zone) else null,
            eventPlace = draft?.destination?.let { ServerBounds.text(it, ServerBounds.NAME_LENGTH) }?.takeIf { it.isNotEmpty() },
            createdAt = now,
            updatedAt = now,
        )
    }

    /** One plan. A time prints a time; a date alone makes an untimed plan on that day: no midnight is invented. */
    internal fun makePlan(
        plan: InboxTripPlan,
        id: UUID,
        existing: List<ListItem>,
        tripZone: ZoneId,
    ): ListItem? {
        val name = SwiftText.trimmed(ServerBounds.text(SwiftText.trimmed(plan.title), ServerBounds.NAME_LENGTH))
        if (name.isEmpty()) return null
        var start: Instant? = null
        var end: Instant? = null
        var day: String?
        val notes = ArrayList<String>()
        if (plan.startsAt != null) {
            val times =
                ServerBounds.planTimes(
                    plan.startsAt.let {
                        ServerBounds.epochSeconds(it)
                    },
                    plan.endsAt?.let { ServerBounds.epochSeconds(it) },
                    null,
                )
            start = times.first?.let(Instant::ofEpochSecond)
            end = times.second?.let(Instant::ofEpochSecond)
            day = start?.let { ServerBounds.dayDate(TripTime.localDate(it, tripZone)) } ?: ServerBounds.dayDate(plan.startsOn)
            // A booking in another zone than the trip's: the plan keeps the day it prints (its `starts_at` carries the offset), not the
            // day the same instant falls on in the trip's zone (S2-11).
            val printed = plan.startOffset
            if (printed != null && start != null && printed.toLong() != TripTime.offset(tripZone, start.epochSecond)) {
                ServerBounds.dayDate(plan.startsOn)?.let { day = it }
            }
        } else {
            day = ServerBounds.dayDate(plan.startDate ?: plan.endDate)
            val last = plan.endDate
            val first = plan.startDate
            if (last != null && first != null && last > first) notes += "Until $last"
        }
        plan.place?.let { place -> ServerBounds.text(place, ServerBounds.NAME_LENGTH).takeIf { it.isNotEmpty() }?.let { notes += it } }
        val order =
            if (day != null) {
                (existing.filter { it.dayDate == day }.maxOfOrNull { it.sortOrder } ?: -1) + 1
            } else {
                (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
            }
        return ListItem(
            id = id,
            name = name,
            emoji = "",
            quantity = 1.0,
            unit = ItemUnit.EACH.raw,
            sortOrder = order,
            dayDate = day,
            startAt = start,
            endAt = end,
            bookingRef = ServerBounds.bookingRef(plan.reference),
            notes = notes.joinToString("\n").ifEmpty { null }?.let { ServerBounds.text(it, ServerBounds.NOTES_LENGTH) },
            createdAt = clock(),
        )
    }

    // receipt.create

    private suspend fun writeReceipt(payload: InboxReceiptPayload): Written {
        val written = Written()
        if (receipts.contains(payload.receiptId)) {
            written.duplicates = 1
            return written
        }
        val digits = CurrencyFormat.fractionDigits(payload.currency)
        var scale = 1.0
        repeat(digits) { scale *= 10.0 }
        val date = TripTime.noon(payload.purchasedOn, zone()) ?: clock()
        val lines =
            payload.lines.mapIndexed { index, line ->
                val quantity = InboxPayloads.clampedQuantity(line.quantity)
                val total = line.totalMinor / scale
                ReceiptItem(
                    id = payload.lineIds[index],
                    name = ServerBounds.text(line.name, ServerBounds.NAME_LENGTH),
                    quantity = quantity,
                    unitPrice = total / quantity,
                    totalPrice = total,
                )
            }
        val receipt =
            Receipt(
                id = payload.receiptId,
                storeName = ServerBounds.text(payload.merchant, ServerBounds.BILL_MERCHANT_LENGTH),
                receiptDate = date,
                total = payload.totalMinor / scale,
                currency = payload.currency,
                createdAt = clock(),
                items = lines,
            )
        receipts.save(receipt)
        written.created = 1
        written.fingerprints[receipt.id.toString().lowercase()] = InboxFingerprint.receipt(receipt)
        for (item in receipt.uniqueItems) written.fingerprints[item.id.toString().lowercase()] = InboxFingerprint.line(item)
        return written
    }

    // recipe.create

    private suspend fun writeRecipe(
        payload: InboxRecipePayload,
        account: String,
    ): Written {
        val written = Written()
        if (recipes.recipe(payload.recipeId) != null) {
            written.duplicates = 1
            return written
        }
        // A recipe with the same source link is already here.
        payload.sourceUrl?.let(::normalizedUrl)?.let { source ->
            if (recipes.all().any { it.sourceUrl?.let(::normalizedUrl) == source }) {
                written.duplicates = 1
                written.suggestions = markSuggestions(payload.suggested, allLists(account), allItems(account))
                return written
            }
        }
        val now = clock()
        val recipe =
            Recipe(
                id = payload.recipeId,
                name = ServerBounds.text(payload.title, ServerBounds.NAME_LENGTH),
                sourceUrl = payload.sourceUrl,
                servings = payload.servings?.toString(),
                ingredients = payload.ingredients,
                instructions = payload.steps,
                createdAt = now,
                updatedAt = now,
            )
        recipes.save(recipe)
        written.created = 1
        written.fingerprints[recipe.id.toString().lowercase()] = InboxFingerprint.recipe(recipe)
        written.suggestions = markSuggestions(payload.suggested, allLists(account), allItems(account))
        return written
    }

    // list.add_link

    private sealed interface ListChoice {
        data class Chosen(
            val list: ClearList,
        ) : ListChoice

        data object None : ListChoice

        data object Ambiguous : ListChoice
    }

    /** The list named by the hint (exactly one personal everyday list), else none. Several is ambiguous. */
    private fun chooseList(
        payload: InboxLinkPayload,
        lists: List<ClearList>,
    ): ListChoice {
        val hint = payload.listHint?.let(InboxTripMatcher::normalizedWords)?.takeIf { it.isNotEmpty() } ?: return ListChoice.None
        val matches =
            lists.filter {
                it.isEverydayList &&
                    // A group root holds no items (D4): never a place to file into.
                    !it.isGroup &&
                    !it.isTemplate &&
                    !it.isSharedRemotely &&
                    !it.isItinerary &&
                    InboxTripMatcher.normalizedWords(it.name) == hint
            }
        return when {
            matches.size == 1 -> ListChoice.Chosen(matches[0])
            matches.isEmpty() -> ListChoice.None
            else -> ListChoice.Ambiguous
        }
    }

    private suspend fun writeLink(
        payload: InboxLinkPayload,
        account: String,
    ): Written {
        val all = allLists(account)
        val items = allItems(account)
        if (existingIds(listOf(payload.itemId), items).isNotEmpty()) return Written().also { it.duplicates = 1 }
        val target =
            when (val choice = chooseList(payload, all)) {
                is ListChoice.Chosen -> choice.list
                ListChoice.Ambiguous -> throw Ambiguous()
                ListChoice.None ->
                    all.firstOrNull { it.isEverydayList && !it.isSharedRemotely && !it.isItinerary && it.name == SAVED_LINKS_NAME }
                        ?: repository.createList(newSavedLinks())
            }
        return writeLink(payload, target, items)
    }

    /** The link as an item on [target]. */
    internal suspend fun writeLink(
        payload: InboxLinkPayload,
        target: ClearList,
        items: Map<ListKey, List<ListItem>>,
    ): Written {
        val written = Written()
        val link = ServerBounds.link(payload.url)
        if (existingIds(listOf(payload.itemId), items).isNotEmpty() ||
            (link != null && items[target.key].orEmpty().any { it.link?.let(::normalizedUrl) == normalizedUrl(link) })
        ) {
            written.duplicates = 1
            return written
        }
        val host = hostOf(payload.url) ?: payload.url
        val name = ServerBounds.text(SwiftText.trimmed(payload.title ?: host), ServerBounds.NAME_LENGTH)
        val added =
            repository.addItems(target) { _, existing ->
                listOf(
                    ListItem(
                        id = payload.itemId,
                        name = name.ifEmpty { host },
                        emoji = "",
                        quantity = 1.0,
                        unit = ItemUnit.EACH.raw,
                        sortOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1,
                        link = link,
                        createdAt = clock(),
                    ),
                )
            }
        val item = added.firstOrNull() ?: return written
        written.created = 1
        written.fingerprints[payload.itemId.toString().lowercase()] = InboxFingerprint.link(item)
        return written
    }

    // expense.create

    /** A bill under this action's `new_ids.bill` that this action didn't make (its marker is checked before this). */
    private suspend fun alternativeExists(
        kind: InboxActionKind,
        payload: JsonElement,
    ): Boolean {
        val id =
            when (kind) {
                InboxActionKind.EXPENSE_CREATE -> runCatching { InboxPayloads.expense(payload) }.getOrNull()?.billId
                InboxActionKind.BILL_DRAFT_SPLIT -> runCatching { InboxPayloads.draftSplit(payload) }.getOrNull()?.billId
                else -> null
            }
        return id != null && bills.bill(id) != null
    }

    /** A personal expense, as Add Expense saves one: a closed bill with one line and only "You". */
    private suspend fun writeExpense(payload: InboxExpensePayload): Written {
        val written = Written()
        if (bills.bill(payload.billId) != null) throw AlternativeExists()
        val expense =
            QuickExpense(
                name = payload.title,
                amountMinor = payload.amountMinor,
                currency = payload.currency,
                date = payload.spentOn,
                payer = BillPerson.Me,
                people = listOf(BillPerson.Me),
                weights = null,
                lineId = payload.lineId,
                billId = payload.billId,
            )
        if (expense.validate().isNotEmpty()) throw InboxPayloadException(InboxPayloadError("the expense is not valid"))
        val record =
            try {
                bills.createExpense(expense, null)
            } catch (e: com.mwbm.clearlist.core.data.BillStoreError) {
                throw InboxPayloadException(InboxPayloadError("the expense is not valid"))
            }
        written.created = 1
        written.fingerprints[record.id.toString().lowercase()] = InboxFingerprint.bill(record)
        return written
    }

    // bill.draft_split

    /** An open personal bill, as Receipts > Split a Bill makes one from a scan. No list, no guests, nothing sent: it is private. */
    private suspend fun writeDraftSplit(payload: InboxDraftSplitPayload): Written {
        val written = Written()
        if (bills.bill(payload.billId) != null) throw AlternativeExists()
        val draft =
            BillDraft(
                currency = payload.currency,
                source = BillSource.SCAN,
                currencyFromReceipt = true,
                merchant = payload.merchant,
                billDate = payload.billedOn,
                lines =
                    payload.lineIds.zip(payload.lines).map { (id, line) ->
                        BillDraft.Line(
                            id = id,
                            name = line.name,
                            quantity = line.quantity ?: 1,
                            unitPriceMinor = null,
                            totalMinor = line.totalMinor,
                        )
                    },
                service = BillMath.Extra(payload.serviceMinor ?: 0, BillSplit.PRO_RATA),
                tip = BillMath.Extra(payload.tipMinor ?: 0, BillSplit.PRO_RATA),
                tax = BillMath.Extra(payload.taxMinor ?: 0, BillSplit.PRO_RATA),
                discount = BillMath.Extra(payload.discountMinor ?: 0, BillSplit.PRO_RATA),
                receiptTotalMinor = payload.totalMinor,
            )
        val record =
            try {
                // No list and no guests: a private, open bill with only "You", under the ids the server allocated.
                bills.createUnder(draft, payload.billId, ExpenseForm.placeId(payload.billId, BillPerson.Me), BillMode.ONE_PAID)
            } catch (e: com.mwbm.clearlist.core.data.BillStoreError) {
                throw InboxPayloadException(InboxPayloadError("the bill is not valid"))
            }
        written.created = 1
        written.fingerprints[record.id.toString().lowercase()] = InboxFingerprint.bill(record)
        return written
    }

    /** Dismisses this action because its alternative was applied: nothing written, never acknowledged as applied. */
    private suspend fun dismissAlternative(
        id: UUID,
        version: Int,
        done: (InboxApplyOutcome, InboxActionReply?) -> InboxApplyResult,
    ): InboxApplyResult =
        try {
            done(InboxApplyOutcome.DismissedAlternative, api.decide(id, InboxApi.Decision.DISMISS, version = version))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            done(InboxApplyOutcome.Failed(InboxApiError.from(e)), null)
        }

    /** After one way to record a payment was applied, dismisses the other where it still waits (proposed, or approved and not claimed). */
    private suspend fun dismissAlternatives(
        row: InboxActionRow,
        among: List<InboxActionRow>,
    ): List<InboxApplyResult> {
        val bill = billId(row) ?: return emptyList()
        val out = ArrayList<InboxApplyResult>()
        for (other in among) {
            if (other.id == row.id || other.accountScope != row.accountScope) continue
            if (InboxActionKind.fromRaw(other.kind)?.isBillAlternative != true || billId(other) != bill) continue
            if (other.state != "proposed" && other.state != "approved") continue
            out +=
                try {
                    InboxApplyResult(
                        other.uuid,
                        InboxApplyOutcome.DismissedAlternative,
                        api.decide(other.uuid, InboxApi.Decision.DISMISS, version = other.version),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    InboxApplyResult(other.uuid, InboxApplyOutcome.Failed(InboxApiError.from(e)))
                }
        }
        return out
    }

    // list.add_items

    private suspend fun writeItems(
        payload: InboxItemsPayload,
        actionId: UUID,
        account: String,
    ): Written {
        val all = allLists(account)
        val items = allItems(account)
        val here = existingIds(payload.itemIds, items)
        if (here.size == payload.itemIds.size) return Written().also { it.duplicates = here.size }
        val target =
            (
                InboxListMatcher.resolve(
                    payload,
                    all,
                    account,
                    InboxListChoices(prefs).choice(actionId),
                ) as? InboxListMatcher.Resolution.Chosen
            )?.list ?: throw Ambiguous()
        return writeItems(payload, target, items, here)
    }

    /** The items on [target], skipping those already there. */
    internal suspend fun writeItems(
        payload: InboxItemsPayload,
        target: ClearList,
        items: Map<ListKey, List<ListItem>>,
        here: Set<UUID>,
    ): Written {
        val written = Written()
        val seen = items[target.key].orEmpty().mapTo(HashSet()) { InboxListMatcher.folded(it.name) }
        val inserted = ArrayList<ListItem>()
        repository.addItems(target) { _, existing ->
            val sort = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
            val made = ArrayList<ListItem>()
            for ((index, item) in payload.items.withIndex()) {
                val id = payload.itemIds[index]
                val name = SwiftText.trimmed(ServerBounds.text(SwiftText.trimmed(item.name), ServerBounds.NAME_LENGTH))
                val key = InboxListMatcher.folded(name)
                // Already here (a replay), or a name already on the list (case and accents aside): skipped, not acknowledged.
                if (name.isEmpty() || id in here || key in seen) {
                    written.duplicates += 1
                    continue
                }
                seen += key
                val unit = item.unit?.let { ServerBounds.text(SwiftText.trimmed(it), 20) }
                made +=
                    ListItem(
                        id = id,
                        name = name,
                        emoji = "",
                        quantity = item.quantity ?: 1.0,
                        unit = if (unit.isNullOrEmpty()) ItemUnit.EACH.raw else unit,
                        sortOrder = sort + made.size,
                        createdAt = clock(),
                    )
            }
            inserted += made
            made
        }
        for (item in inserted) {
            written.fingerprints[item.id.toString().lowercase()] = InboxFingerprint.shoppingItem(item)
            written.created += 1
        }
        return written
    }

    private fun newSavedLinks(): ClearList {
        val now = clock()
        return ClearList(name = SAVED_LINKS_NAME, emoji = "🔗", createdAt = now, updatedAt = now)
    }

    // MARK: What the sheet asks

    /** A trip a booking could belong to (the review sheet's question offers each by name). */
    public data class TripCandidate(
        val id: UUID,
        val name: String,
    )

    /** Where an applied action's result is on this device (iOS `InboxDestination`). */
    public sealed interface Destination {
        /** A list, or a trip by its root. */
        public data class ListOrTrip(
            val id: UUID,
        ) : Destination

        public data class ReceiptDetail(
            val id: UUID,
        ) : Destination

        /** A filed recipe: only V2 has a page to open for it. */
        public data class RecipePage(
            val id: UUID,
        ) : Destination
    }

    /**
     * The trips an ambiguous booking could belong to, worked out the way [apply] will; empty for anything that isn't a proposal for
     * several trips.
     */
    public suspend fun tripCandidates(row: InboxActionRow): List<TripCandidate> {
        if (row.kind != "trip.add_plans" || row.state != "proposed") return emptyList()
        val payload = runCatching { InboxPayloads.trip(row.payload) }.getOrNull() ?: return emptyList()
        val account = row.accountScope.ifEmpty { scope() }
        val all = allLists(account)
        val items = allItems(account)
        val resolution = InboxTripMatcher.resolve(payload, all, { items[it.key].orEmpty() }, account, emptySet(), null, zone())
        val ids = (resolution as? InboxTripMatcher.Resolution.Ambiguous)?.trips ?: return emptyList()
        return ids.mapNotNull { id -> all.firstOrNull { it.id == id }?.let { TripCandidate(id, it.name) } }
    }

    /** Looks the new records up by the ids the server allocated (the same on every device); null for an action not applied here. */
    public suspend fun destination(row: InboxActionRow): Destination? {
        if (row.state != "applied") return null
        val kind = InboxActionKind.fromRaw(row.kind) ?: return null
        val account = row.accountScope.ifEmpty { scope() }
        val all = allLists(account)
        val items = allItems(account)

        fun listOf(item: UUID): ClearList? =
            items.entries.firstOrNull { (_, rows) -> rows.any { it.id == item } }?.key?.let { key ->
                all.firstOrNull {
                    it.key ==
                        key
                }
            }
        return try {
            when (kind) {
                InboxActionKind.TRIP_ADD_PLANS -> {
                    val payload = InboxPayloads.trip(row.payload)
                    val proposed = payload.tripId.takeIf { row.chosen == null || row.chosen?.kind == "newTrip" }
                    proposed?.let { id -> all.firstOrNull { it.id == id }?.let { return Destination.ListOrTrip(it.treeRootId) } }
                    payload.planIds.firstNotNullOfOrNull { listOf(it) }?.let { Destination.ListOrTrip(it.treeRootId) }
                }
                InboxActionKind.RECEIPT_CREATE ->
                    InboxPayloads
                        .receipt(row.payload)
                        .receiptId
                        .takeIf {
                            receipts.contains(it)
                        }?.let { Destination.ReceiptDetail(it) }
                InboxActionKind.RECIPE_CREATE ->
                    InboxPayloads
                        .recipe(row.payload)
                        .recipeId
                        .takeIf {
                            recipes.recipe(it) != null
                        }?.let { Destination.RecipePage(it) }
                InboxActionKind.LIST_ADD_LINK -> listOf(InboxPayloads.link(row.payload).itemId)?.let { Destination.ListOrTrip(it.id) }
                InboxActionKind.LIST_ADD_ITEMS ->
                    InboxPayloads
                        .items(row.payload)
                        .itemIds
                        .firstNotNullOfOrNull { listOf(it) }
                        ?.let { Destination.ListOrTrip(it.id) }
                InboxActionKind.TRIP_UPDATE_PLANS, InboxActionKind.TRIP_CANCEL_PLANS ->
                    InboxReconcilePayloads
                        .parse(kind, row.payload)
                        .planIds
                        .firstNotNullOfOrNull { listOf(it) }
                        ?.let { Destination.ListOrTrip(it.treeRootId) }
                InboxActionKind.RECEIPT_REFUND ->
                    (InboxReconcilePayloads.parse(kind, row.payload).detail as? InboxReconcilePayload.Detail.RefundDetail)
                        ?.refund
                        ?.receipt
                        ?.takeIf { receipts.contains(it) }
                        ?.let { Destination.ReceiptDetail(it) }
                // A bill is private and lives in Bills; the sheet has no screen to open for it.
                InboxActionKind.EXPENSE_CREATE, InboxActionKind.BILL_DRAFT_SPLIT -> null
            }
        } catch (_: InboxPayloadException) {
            null
        }
    }

    // MARK: Undo (compensation)

    /** The ids a creating action's payload allocates (`new_ids`); null when the payload doesn't parse. */
    private fun createdIds(
        kind: InboxActionKind,
        payload: JsonElement,
    ): Set<UUID>? =
        try {
            when (kind) {
                InboxActionKind.TRIP_ADD_PLANS -> InboxPayloads.trip(payload).let { (it.planIds + listOfNotNull(it.tripId)).toSet() }
                InboxActionKind.RECEIPT_CREATE -> InboxPayloads.receipt(payload).let { (listOf(it.receiptId) + it.lineIds).toSet() }
                InboxActionKind.RECIPE_CREATE -> setOf(InboxPayloads.recipe(payload).recipeId)
                InboxActionKind.LIST_ADD_LINK -> setOf(InboxPayloads.link(payload).itemId)
                InboxActionKind.EXPENSE_CREATE -> InboxPayloads.expense(payload).let { setOf(it.billId, it.lineId) }
                InboxActionKind.BILL_DRAFT_SPLIT -> InboxPayloads.draftSplit(payload).let { (listOf(it.billId) + it.lineIds).toSet() }
                InboxActionKind.LIST_ADD_ITEMS -> InboxPayloads.items(payload).itemIds.toSet()
                InboxActionKind.TRIP_UPDATE_PLANS, InboxActionKind.TRIP_CANCEL_PLANS -> emptySet()
                InboxActionKind.RECEIPT_REFUND ->
                    (
                        InboxReconcilePayloads
                            .parse(
                                InboxActionKind.RECEIPT_REFUND,
                                payload,
                            ).detail as? InboxReconcilePayload.Detail.RefundDetail
                    )?.let { setOf(it.refund.line) }
            }
        } catch (_: InboxPayloadException) {
            null
        }

    /**
     * Removes what an undone action's apply inserted on this device, only where the fingerprint still matches, and marks the
     * compensation under `undo_id`. Null when this device never applied the action, or already compensated it.
     */
    public suspend fun compensate(row: InboxActionRow): InboxUndoReport? {
        val account = scope()
        val undoId = row.undoId?.let(Ids::parse)
        val itemAction = row.kind == ITEM_SAVE_KIND || row.kind == ITEM_SET_DETAILS_KIND
        if (account == ClearList.GUEST_SCOPE ||
            row.accountScope != account ||
            undoId == null ||
            row.state != "undone" ||
            // Details are undone on any device: each part only where the item still holds what was written.
            (row.kind != ITEM_SET_DETAILS_KIND && !hasMarker(row.uuid, account)) ||
            hasMarker(undoId, account)
        ) {
            return null
        }
        if (itemAction) {
            val report = undoItemAction(row.kind, row.applyPayload, row.uuid, account)
            addMarker(undoId, account)
            undone[row.uuid] = report
            return report
        }
        val kind = InboxActionKind.fromRaw(row.kind)
        // Only what this device recorded for this action, and only ids the payload names (S1-L5). The server's `applied_ids` is read
        // for its fingerprints but never widens the set. Without a local record (an earlier build), the payload's `new_ids` is the bound.
        val ledger = InboxAppliedLedger(prefs, account).recorded(row.uuid)
        val named = kind?.let { createdIds(it, row.payload) }
        val recorded =
            (row.appliedIds ?: emptyMap())
                .mapNotNull { (key, value) ->
                    val id = Ids.parse(key)
                    if (id == null || value == null || named?.contains(id) != true) return@mapNotNull null
                    if (ledger == null) return@mapNotNull id to value
                    val mine = ledger[id.toString().lowercase()] ?: return@mapNotNull null
                    id to mine
                }.sortedBy { it.first.toString() }

        // A reconciling action changed existing records: put back only what its apply wrote, under the guards.
        if (kind != null && kind.isReconciling) {
            val payload = runCatching { InboxReconcilePayloads.parse(kind, row.payload) }.getOrNull() ?: return null
            val fingerprints = recorded.associate { (id, value) -> id.toString().lowercase() to value }
            val report = reconcile.compensate(payload, InboxReconcileReports(prefs, account).report(row.uuid), fingerprints, account)
            addMarker(undoId, account)
            undone[row.uuid] = report
            return report
        }
        val removed = ArrayList<UUID>()
        val kept = ArrayList<UUID>()
        // Plans, links, receipts and recipes first; a trip last, and only if nothing else is left in it. Each kind removes only the
        // model types it creates.
        val all = allLists(account)
        val items = allItems(account)
        val trips = ArrayList<Pair<UUID, String>>()
        for ((id, fingerprint) in recorded) {
            when (kind) {
                InboxActionKind.TRIP_ADD_PLANS, InboxActionKind.LIST_ADD_LINK, InboxActionKind.LIST_ADD_ITEMS -> {
                    val located = items.entries.firstNotNullOfOrNull { (key, rows) -> rows.firstOrNull { it.id == id }?.let { key to it } }
                    if (located != null) {
                        val (key, item) = located
                        val current =
                            when (kind) {
                                InboxActionKind.LIST_ADD_ITEMS -> InboxFingerprint.shoppingItem(item)
                                InboxActionKind.LIST_ADD_LINK -> InboxFingerprint.link(item)
                                else -> InboxFingerprint.plan(item)
                            }
                        val list = all.firstOrNull { it.key == key }
                        if (current == fingerprint && list != null && repository.deleteItem(list, id)) removed += id else kept += id
                    } else if (kind == InboxActionKind.TRIP_ADD_PLANS && all.any { it.id == id }) {
                        trips += id to fingerprint
                    }
                }
                InboxActionKind.RECEIPT_CREATE ->
                    receipts.receipt(id)?.let {
                        if (InboxFingerprint.receipt(it) == fingerprint) {
                            receipts.delete(id)
                            removed += id
                        } else {
                            kept += id
                        }
                    }
                InboxActionKind.RECIPE_CREATE ->
                    recipes.recipe(id)?.let {
                        if (InboxFingerprint.recipe(it) == fingerprint) {
                            recipes.delete(id)
                            removed += id
                        } else {
                            kept += id
                        }
                    }
                InboxActionKind.EXPENSE_CREATE, InboxActionKind.BILL_DRAFT_SPLIT ->
                    bills.bill(id)?.let { bill ->
                        if (InboxFingerprint.bill(bill) == fingerprint && !hasSettlements(id)) {
                            bills.delete(id)
                            removed += id
                        } else {
                            kept += id
                        }
                    }
                else -> Unit
            }
        }
        if (trips.isNotEmpty()) {
            val fresh = allLists(account)
            val freshItems = allItems(account)
            for ((id, fingerprint) in trips) {
                val trip = fresh.firstOrNull { it.id == id } ?: continue
                val remaining = freshItems[trip.key].orEmpty().isNotEmpty() || TripTree.children(trip.id, fresh).isNotEmpty()
                if (InboxFingerprint.trip(trip) == fingerprint && !remaining) {
                    repository.deleteList(trip)
                    removed += id
                } else {
                    kept += id
                }
            }
        }
        addMarker(undoId, account)
        val report = InboxUndoReport(removed, kept)
        undone[row.uuid] = report
        return report
    }

    private suspend fun hasSettlements(bill: UUID): Boolean = bills.observeSettlements().first().any { it.billId == bill }

    public companion object {
        /** The bill id both ways of recording a payment carry in `new_ids.bill` (an expense and a draft split of one receipt). */
        public fun billId(row: InboxActionRow): UUID? {
            val ids = (row.payload as? JsonObject)?.get("new_ids") as? JsonObject
            return Ids.parse((ids?.get("bill") as? JsonPrimitive)?.takeIf { it.isString }?.content)
        }

        /**
         * Smart Inbox markers live under their own scope key, so the companion queue's launch prune (which compares scopes exactly)
         * never reaches them: an Undo still works after a relaunch (S1-M3). They go with the account.
         */
        public const val MARKER_SCOPE_PREFIX: String = "inbox:"

        public fun markerScope(scope: String): String = MARKER_SCOPE_PREFIX + scope

        /** Where a link goes when no list is named. */
        public const val SAVED_LINKS_NAME: String = "Saved Links"

        private val SETTLED =
            setOf(
                InboxApiError.Hint.CLAIMED,
                InboxApiError.Hint.ALREADY_APPLIED,
                InboxApiError.Hint.INVALID_STATE,
                InboxApiError.Hint.NOT_FOUND,
            )

        public fun normalizedUrl(value: String): String {
            var text = SwiftText.lowercased(SwiftText.trimmed(value))
            while (text.endsWith("/")) text = text.dropLast(1)
            return text
        }

        private fun hostOf(url: String): String? = runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotEmpty() }

        /**
         * Each suggested name, marked against the lists as they are now: on a list (an unchecked item of an everyday personal or
         * shared list, by canonical name) or not. The server's marks are only a hint, and nothing is ever "in the pantry".
         */
        public fun markSuggestions(
            names: List<String>,
            lists: List<ClearList>,
            items: Map<ListKey, List<ListItem>>,
        ): List<InboxSuggestedItem> {
            val onList = HashSet<String>()
            for (list in lists) {
                if (!list.isEverydayList || list.isTemplate) continue
                for (item in items[list.key].orEmpty()) if (!item.isChecked) onList += ProductName.canonical(item.name)
            }
            return names.map { name ->
                InboxSuggestedItem(
                    name,
                    if (ProductName.canonical(name) in
                        onList
                    ) {
                        InboxSuggestedItem.Status.ON_LIST
                    } else {
                        InboxSuggestedItem.Status.NOT_ON_LIST
                    },
                )
            }
        }
    }
}

/** The action's id as a UUID (the server's are). */
internal val InboxActionRow.uuid: UUID get() = UUID.fromString(id)

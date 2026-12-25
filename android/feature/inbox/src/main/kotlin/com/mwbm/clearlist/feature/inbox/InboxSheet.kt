package com.mwbm.clearlist.feature.inbox

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.CaptureLocationStore
import com.mwbm.clearlist.core.data.inbox.FileByHandActions
import com.mwbm.clearlist.core.data.inbox.FilingOffer
import com.mwbm.clearlist.core.data.inbox.InboxActionKind
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.data.inbox.InboxBookingAnswering
import com.mwbm.clearlist.core.data.inbox.InboxBookingRequest
import com.mwbm.clearlist.core.data.inbox.InboxBookingReview
import com.mwbm.clearlist.core.data.inbox.InboxCalendarUndo
import com.mwbm.clearlist.core.data.inbox.InboxChoiceModel
import com.mwbm.clearlist.core.data.inbox.InboxChoiceOutcome
import com.mwbm.clearlist.core.data.inbox.InboxChoiceProblem
import com.mwbm.clearlist.core.data.inbox.InboxDecision
import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxDetailTarget
import com.mwbm.clearlist.core.data.inbox.InboxFinding
import com.mwbm.clearlist.core.data.inbox.InboxHomes
import com.mwbm.clearlist.core.data.inbox.InboxReconcileReport
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxSaveModel
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.data.inbox.InboxTripChoice
import com.mwbm.clearlist.core.data.inbox.ListAboutState
import com.mwbm.clearlist.core.data.inbox.chosen
import com.mwbm.clearlist.core.data.inbox.inApplyShape
import com.mwbm.clearlist.core.data.inbox.takesDestination
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.PrivateListRow
import com.mwbm.clearlist.core.designsystem.component.PrivateListsSheet
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.rememberSheetClose
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationRule
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import com.mwbm.clearlist.core.network.inbox.InboxOriginalError
import com.mwbm.clearlist.core.network.inbox.InboxOriginalException
import com.mwbm.clearlist.core.network.inbox.InboxRulesText
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.time.Instant
import java.util.UUID
import com.mwbm.clearlist.core.featureslogic.Destination as ChosenDestination

// The Smart Inbox's one surface (iOS `InboxSheet`, ViewsInboxSheet.swift; the rows are ViewsInboxRow.swift): a compact sheet opened
// from a discreet toolbar icon on Home. No tab, no banner, no alert; the icon carries a count of what needs the person and nothing
// else. Questions about where something goes are grouped in one section.

/** iOS's identifiers (ViewsInboxSheet.swift, ViewsInboxRow.swift), for tests and TalkBack's automation. */
public const val INBOX_SHEET_TAG: String = "inbox-sheet"
public const val INBOX_DONE_TAG: String = "inbox-done"
public const val INBOX_EMPTY_TAG: String = "inbox-empty"
public const val INBOX_REFRESH_ERROR_TAG: String = "inbox-refresh-error"

public fun inboxRowTag(id: String): String = "inbox-row-$id"

public fun inboxStatusTag(id: String): String = "inbox-status-$id"

public fun inboxConfirmTag(id: String): String = "inbox-confirm-$id"

public fun inboxEditTag(id: String): String = "inbox-edit-$id"

public fun inboxSaveTag(id: String): String = "inbox-save-$id"

public fun inboxCancelEditTag(id: String): String = "inbox-cancel-edit-$id"

public fun inboxDismissTag(id: String): String = "inbox-dismiss-$id"

public fun inboxDismissCaptureTag(id: String): String = "inbox-dismiss-capture-$id"

public fun inboxUndoTag(id: String): String = "inbox-undo-$id"

public fun inboxKeptTag(id: String): String = "inbox-kept-$id"

public fun inboxQuestionTag(id: String): String = "inbox-question-$id"

public fun inboxOptionTag(tripId: String): String = "inbox-option-$tripId"

public fun inboxNewTripTag(id: String): String = "inbox-new-trip-$id"

public fun inboxOpenTag(id: String): String = "inbox-open-$id"

public fun inboxOriginalTag(id: String): String = "inbox-original-$id"

public fun inboxNoteTag(id: String): String = "inbox-note-$id"

public fun inboxSavedLaterTag(id: String): String = "inbox-saved-later-$id"

public fun inboxFlagTag(id: String): String = "inbox-flag-$id"

public fun inboxReconcileNoteTag(
    id: String,
    index: Int,
): String = "inbox-reconcile-note-$id-$index"

public fun inboxAlternativesTag(bill: String): String = "inbox-alternatives-$bill"

public fun inboxAlternativeJustMeTag(bill: String): String = "inbox-alternative-just-me-$bill"

public fun inboxAlternativeSplitTag(bill: String): String = "inbox-alternative-split-$bill"

public fun inboxAlternativeDismissTag(bill: String): String = "inbox-alternative-dismiss-$bill"

public fun inboxListQuestionTag(id: String): String = "inbox-list-question-$id"

public fun inboxListOptionTag(list: String): String = "inbox-list-option-$list"

public fun inboxRulesNoteTag(id: String): String = "inbox-rules-note-$id"

public fun inboxRulesAlwaysTag(id: String): String = "inbox-rules-always-$id"

public fun inboxRulesSavedTag(id: String): String = "inbox-rules-saved-$id"

public fun inboxFieldTag(
    action: String,
    field: String,
): String = "inbox-field-$action-$field"

/** The sheet's detents (iOS `.presentationDetents([.medium, .large])`): it opens at medium. */
public val InboxDetents: List<SheetDetent> = listOf(SheetDetent.Medium, SheetDetent.Large)

/** What the sheet asks of the store and the device (the view model answers; a screenshot test stands in). */
public interface InboxHost {
    public suspend fun refresh()

    public suspend fun decide(
        action: InboxActionRow,
        decision: InboxDecision,
    ): InboxDecisionOutcome

    /** The person's answer to an ambiguous booking: kept against the action, then the proposal is confirmed. */
    public suspend fun answer(
        action: InboxActionRow,
        choice: InboxTripChoice,
    ): InboxDecisionOutcome

    public suspend fun undo(action: InboxActionRow): InboxDecisionOutcome

    // Choosing where an item is saved (API_CONTRACT §15). Only asked while the store says it can choose, or the item has a choice.

    public suspend fun choiceModel(action: InboxActionRow): InboxChoiceModel? = null

    public suspend fun choose(
        action: InboxActionRow,
        destination: ChosenDestination,
        inGroup: UUID?,
        payload: JsonElement?,
    ): InboxChoiceOutcome = InboxChoiceOutcome.Refused(InboxChoiceProblem.Unavailable)

    public suspend fun resume(action: InboxActionRow): InboxChoiceOutcome = InboxChoiceOutcome.Done()

    /** V2: "Yes, File Them" or "Not Now" to what the store offers to file by itself. */
    public suspend fun answerOffer(
        offer: FilingOffer,
        yes: Boolean,
    ) {}

    /** The pattern something in the row was filed by, in words. */
    public fun filedAbout(row: InboxRow): String? = null

    /** The item `item.set_details` is for, as it is here now (§19.6). */
    public suspend fun detailTarget(item: UUID): InboxDetailTarget? = null

    /** The web addresses this device read from codes (§19). */
    public fun codeLinks(): List<String> = emptyList()

    /** "Let the AI See My Lists" (A13), for its one suggestion; null where it isn't there. */
    public val listAccess: StateFlow<ListAboutState>? get() = null

    public fun checkListOffer() {}

    /** A capture for which no list was offered, or the person chose one that wasn't. */
    public fun noteListMiss() {}

    public fun dismissListOffer() {}

    public fun letTheAiSeeLists() {}

    public fun setListPrivate(
        list: String,
        locked: Boolean,
    ) {}

    public fun finishListReview() {}

    /** A list to save something to, made before the choice is sent (§22); its id. */
    public suspend fun makeList(
        name: String,
        grocery: Boolean,
    ): String? = null

    /** Where an `item.save` might go, ranked with why. */
    public suspend fun saveModel(action: InboxActionRow): InboxSaveModel? = null

    /** V2: where this capture's photo was taken, if the person had it noted; linked to the item it is proposed as. */
    public fun capturePlace(
        action: InboxActionRow,
        item: UUID,
    ): CaptureLocationStore.Record? = null

    /** V2: kept with the item, or forgotten. */
    public fun keepCapturePlace(
        record: CaptureLocationStore.Record,
        keep: Boolean,
    ) {}

    /** What accepting will put in places the item has of its own. */
    public fun setHomes(
        action: InboxActionRow,
        homes: InboxHomes,
    ) {}

    /** The currency set in Settings. */
    public fun currency(): String = "GBP"

    public suspend fun giveUp(action: InboxActionRow): InboxChoiceOutcome = InboxChoiceOutcome.Done()

    public fun calendarDrafts(action: InboxActionRow): List<CalendarDraft> = emptyList()

    /** The phone's calendar, for the clash warning and Undo (A9); null and adding is as without access. */
    public val calendarSupport: InboxCalendarSupport? get() = null

    /** Whether the calendar app opened on the entry, which is all that can be known. */
    public suspend fun calendarFinished(
        actionId: String,
        opened: Boolean,
    ) {}

    public suspend fun placeName(id: String): String? = null

    public fun isClaimedHere(action: InboxActionRow): Boolean = true

    public fun claimRanOut(action: InboxActionRow): Boolean = false

    /** Dismisses a capture that has nothing to decide ([InboxRow.canDismiss]). */
    public suspend fun dismiss(row: InboxRow): InboxDecisionOutcome

    public suspend fun tripCandidates(action: InboxActionRow): List<InboxApplier.TripCandidate>

    public suspend fun destination(action: InboxActionRow): InboxApplier.Destination?

    /** The import's retained original as a private file, to show and then [release]. Throws [InboxOriginalException] or [InboxApiError]. */
    public suspend fun original(importId: String): File

    public fun release(file: File)

    /** How long ago a time was, in the system's words ("5 minutes ago"). */
    public fun relative(time: Instant): String

    /** A reconciling action's plans by id (lower case), as they are named on this device. */
    public suspend fun planNames(action: InboxActionRow): Map<String, String> = emptyMap()

    /** What this device did for a reconciling action (what was kept, why it went back to review); null when there is nothing. */
    public suspend fun reconcileReport(action: InboxActionRow): InboxReconcileReport? = null

    /** The lists a `list.add_items` question offers while no list is named or picked; null when there is nothing to ask. */
    public suspend fun listOptions(action: InboxActionRow): List<InboxListOption>? = null

    /** The list the person picked for shopping items: kept against the action, then the proposal is confirmed. */
    public suspend fun chooseList(
        action: InboxActionRow,
        list: UUID,
    ): InboxDecisionOutcome = decide(action, InboxDecision.Confirm)

    /** The proactive checks' suggestions, recomputed on this device's own data. */
    public suspend fun headsUp(): List<InboxFinding> = emptyList()

    public fun dismissHeadsUp(finding: InboxFinding) {}

    /** False for a suggestion with nowhere to go (a recipe that isn't in a list). */
    public fun canOpenHeadsUp(finding: InboxFinding): Boolean = true

    // ClearList V2 G1 and G8.

    /** Where a proposed confirmation about a booking already on a trip stands; null for any other. */
    public suspend fun bookingReview(action: InboxActionRow): InboxBookingReview? = null

    /** The answers to that action's parts, for its sheet. */
    public fun bookingAnswering(action: InboxActionRow): InboxBookingAnswering = InboxBookingAnswering({ emptyMap() }) { _, _ -> }

    public suspend fun undoFiled() {}

    /** Remove or keep an added event that has changed since (A9). */
    public suspend fun answerCalendarAsk(remove: Boolean) {}

    public fun dismissFiled() {}

    public fun setSheetOpen(open: Boolean) {}

    /** The places learned since the "What I learned" card was last dismissed. */
    public fun learnedNews(): List<DestinationRule> = emptyList()

    public suspend fun learnedPlaces(): List<DestinationContainer> = emptyList()

    public fun dismissLearned() {}

    /** The in-app capture (the Add menu: Files, Photos, Scan Document); null shows no Add button, as a screenshot's stand-in has none. */
    public val capture: InboxCaptureModel? get() = null

    /** V2 "File by Hand" for a capture that never reached the server; null hides it. */
    public val byHand: FileByHandActions? get() = null

    /** Whether the host makes rules ("Always Do This"); a screenshot's stand-in doesn't, so only the app's own host shows the button. */
    public val supportsRules: Boolean get() = false

    /** "Always Do This": a rule from a confirmed item (CONTRACT section 14.3 `inbox_rule_from_action`). */
    public suspend fun alwaysDo(action: InboxActionRow): InboxAlwaysOutcome =
        InboxAlwaysOutcome.Failed(InboxRulesText.message(InboxApiError.Offline))
}

/** What "Always Do This" came to: the rule's own explanation to show, or a plain sentence for why not. */
public sealed interface InboxAlwaysOutcome {
    public data class Saved(
        val text: String,
    ) : InboxAlwaysOutcome

    public data class Failed(
        val message: String,
    ) : InboxAlwaysOutcome
}

/** A list the which-list question offers (iOS `(id, name)`). */
public data class InboxListOption(
    val id: UUID,
    val name: String,
)

/** What the sheet opens elsewhere: a list or trip on Home (the sheet closes first), or a receipt. */
public class InboxOpeners(
    public val openList: (UUID) -> Unit = {},
    public val openReceipt: (UUID) -> Unit = {},
    /** A filed recipe's page; null without ClearList V2, where there is nowhere to open. */
    public val openRecipe: ((UUID) -> Unit)? = null,
    /** The Booking Changes sheet (:feature:trip), and whether anything was accepted in it (V2 G1). */
    public val bookingSheet: (
        @Composable (InboxBookingRequest, InboxBookingAnswering, closed: (acted: Boolean) -> Unit) -> Unit
    )? = null,
    /** The Learned Rules page (:feature:settings), for the "What I learned" card (V2 G8). */
    public val learnedRules: (@Composable (onBack: () -> Unit) -> Unit)? = null,
)

/**
 * The sheet over Home: the inbox's rows grouped, each with its source, where it is going, how far it got and what the person can
 * do about it. Done, a drag down, the dim or Back close it; [onDismiss] runs once it has gone.
 */
@Composable
public fun InboxSheet(
    state: InboxStoreState,
    host: InboxHost,
    openers: InboxOpeners,
    onDismiss: () -> Unit,
    sheetState: ClearlistSheetState = rememberClearlistSheetState(InboxDetents),
) {
    val close = rememberSheetClose(sheetState::hide, onDismiss)
    LaunchedEffect(host) { host.refresh() }
    ClearlistBottomSheet(onDismissRequest = onDismiss, state = sheetState, containerColor = ClearlistTheme.colors.canvas) {
        InboxSheetContent(
            state,
            host,
            InboxOpeners(
                openList = { id ->
                    close()
                    openers.openList(id)
                },
                openReceipt = { id ->
                    close()
                    openers.openReceipt(id)
                },
                openRecipe =
                    openers.openRecipe?.let { open ->
                        { id ->
                            close()
                            open(id)
                        }
                    },
                bookingSheet = openers.bookingSheet,
                learnedRules = openers.learnedRules,
            ),
            onDone = close,
        )
    }
}

/** The sheet's inside: the bar, then the groups, or "Nothing to Review". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun InboxSheetContent(
    state: InboxStoreState,
    host: InboxHost,
    openers: InboxOpeners,
    onDone: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val groups = InboxSheetModel.grouped(state.rows)
    val title = stringResource(R.string.inbox_title)
    val scope = rememberCoroutineScope()
    // Suggestions from the proactive checks on this device's own data, recomputed when the sheet opens and when the rows change.
    var headsUp by remember { mutableStateOf<List<InboxFinding>>(emptyList()) }
    LaunchedEffect(host, state.rows) { headsUp = host.headsUp() }
    val capture = host.capture
    val captureActions = capture?.let { rememberInboxCaptureActions(it) }
    val captureState = capture?.state?.collectAsStateWithLifecycle()?.value ?: InboxCaptureState.Idle
    val calendar = rememberInboxCalendar(host)
    var answeringOffer by remember { mutableStateOf(false) }
    // Said after the card has gone.
    var offerAnnouncement by remember { mutableStateOf<String?>(null) }
    val resources = LocalResources.current
    // An Undo takes events out of the calendar: what is kept is read again.
    LaunchedEffect(state.calendarNotes) { calendar.refresh() }
    InboxCalendarAskDialog(state.calendarAsk, host::answerCalendarAsk)
    val filed = if (state.canChoose) InboxSheetModel.filedByItself(state.rows, Instant.now()) else emptyList()
    // V2 G8: what was learned since the card was last dismissed, and the sheet's own copy of "Added to … · Undo".
    var learned by remember { mutableStateOf<List<DestinationRule>>(emptyList()) }
    var places by remember { mutableStateOf<List<DestinationContainer>>(emptyList()) }
    var showRules by remember { mutableStateOf(false) }
    LaunchedEffect(host, state.rows, showRules, state.learningRevision) {
        learned = host.learnedNews()
        places = if (learned.isEmpty()) emptyList() else host.learnedPlaces()
    }
    val listAccess = host.listAccess?.collectAsStateWithLifecycle()?.value
    val offersLists = listAccess?.isOfferDue == true && listAccess.isAvailable == true
    LaunchedEffect(host) { host.checkListOffer() }
    // Agreed here: the Private Lists page follows, as the last step. Closed before Done, Settings asks it again.
    var agreedHere by rememberSaveable { mutableStateOf(false) }
    var reviewsLists by rememberSaveable { mutableStateOf(false) }
    val reviewDue = listAccess?.isReviewDue == true
    if (reviewsLists && listAccess != null && reviewDue) {
        PrivateListsSheet(
            listAccess.lists.map { PrivateListRow(it.id, it.name, it.lock, it.automatic) },
            host::setListPrivate,
            review = true,
            onDone = {
                reviewsLists = false
                host.finishListReview()
            },
            onDismiss = { reviewsLists = false },
        )
    }
    DisposableEffect(host) {
        host.setSheetOpen(true)
        onDispose { host.setSheetOpen(false) }
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().testTag(INBOX_SHEET_TAG).semantics { paneTitle = title }) {
            SheetBar(
                title = title,
                height = 64.dp,
                leading = captureActions?.let { actions -> { InboxAddButton(captureState != InboxCaptureState.Saving, actions) } },
                trailing = {
                    SheetButton(
                        stringResource(R.string.inbox_done),
                        appText(17f, colors.text),
                        Modifier.testTag(INBOX_DONE_TAG),
                        onClick = onDone,
                    )
                },
            )
            InboxCaptureStatus(captureState)
            if (calendar.noApp) {
                BasicText(
                    stringResource(R.string.inbox_no_calendar_app),
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    style = appText(13f, WarningText.color()),
                )
            }
            // An empty inbox may only be one that couldn't be read, so it says so and can be pulled down too.
            val refreshFailed = state.lastError != null
            if (groups.isEmpty() && headsUp.isEmpty() && learned.isEmpty() && !offersLists && state.offer == null) {
                PullToRefreshBox(
                    isRefreshing = state.isRefreshing,
                    onRefresh = { scope.launch { host.refresh() } },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        if (refreshFailed) item(key = "refresh-error") { RefreshError() }
                        item(key = "empty") { InboxEmptyState(Modifier.fillParentMaxHeight(if (refreshFailed) 0.8f else 1f)) }
                    }
                }
            } else {
                PullToRefreshBox(
                    isRefreshing = state.isRefreshing,
                    onRefresh = { scope.launch { host.refresh() } },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        if (refreshFailed) item(key = "refresh-error") { RefreshError() }
                        state.offer?.let { offer ->
                            item(key = "filing-offer") {
                                FilingOfferCard(offer, answeringOffer) { yes ->
                                    if (answeringOffer) return@FilingOfferCard
                                    answeringOffer = true
                                    scope.launch {
                                        try {
                                            host.answerOffer(offer, yes)
                                            offerAnnouncement =
                                                resources.getString(
                                                    if (yes) R.string.inbox_offer_announce_yes else R.string.inbox_offer_announce_no,
                                                )
                                        } finally {
                                            answeringOffer = false
                                        }
                                    }
                                }
                            }
                        }
                        inboxHeadsUpItems(
                            headsUp,
                            canOpen = { host.canOpenHeadsUp(it) || (openers.openRecipe != null && it.link.kind == "recipe") },
                            onOpen = { finding ->
                                val target = Ids.parse(finding.link.id)
                                if (target != null) {
                                    when (finding.link.kind) {
                                        "receipt" -> openers.openReceipt(target)
                                        "recipe" -> openers.openRecipe?.invoke(target)
                                        else -> openers.openList(target)
                                    }
                                }
                            },
                            onDismiss = { finding ->
                                host.dismissHeadsUp(finding)
                                scope.launch { headsUp = host.headsUp() }
                            },
                        )
                        if (offersLists) {
                            item(key = "lists-about-offer") {
                                InboxListOffer(
                                    {
                                        agreedHere = true
                                        reviewsLists = true
                                        host.letTheAiSeeLists()
                                    },
                                    host::dismissListOffer,
                                )
                            }
                        }
                        if (agreedHere && reviewDue && !offersLists) {
                            item(key = "lists-review") { InboxListReview { reviewsLists = true } }
                        }
                        if (learned.isNotEmpty()) {
                            item(key = "learned-card") {
                                InboxLearnedCardView(
                                    learned,
                                    places,
                                    open = openers.learnedRules?.let { { showRules = true } },
                                    dismiss = {
                                        host.dismissLearned()
                                        learned = emptyList()
                                    },
                                )
                            }
                        }
                        if (filed.isNotEmpty()) {
                            item(key = "filed-by-itself") { FiledByItself(filed, host::filedAbout) }
                        }
                        for ((group, rows) in groups) {
                            item(key = "header-${group.name}") { SectionHeader(group.title) }
                            items(rows, key = { it.id }) { row ->
                                InboxRowView(
                                    row,
                                    state.keptByUndo,
                                    host,
                                    openers,
                                    choosing =
                                        RowChoosing(
                                            state.canChoose,
                                            state.levels,
                                            calendar::show,
                                            state.learningRevision,
                                            calendar,
                                            state.calendarNotes,
                                        ),
                                )
                            }
                            if (group == InboxRowGroup.QUESTIONS) {
                                item(key = "footer-${group.name}") { SectionFooter(stringResource(R.string.inbox_questions_footer)) }
                            }
                        }
                    }
                }
            }
        }
        offerAnnouncement?.let { Announcement(it) }
        state.filed?.let { notice ->
            InboxFiledNoticeBar(notice, host::undoFiled, host::dismissFiled, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
        }
    }
    val rulesPage = openers.learnedRules
    if (showRules && rulesPage != null) {
        ClearlistBottomSheet(
            onDismissRequest = { showRules = false },
            state = rememberClearlistSheetState(listOf(SheetDetent.Large)),
            containerColor = ClearlistTheme.colors.canvas,
        ) { rulesPage { showRules = false } }
    }
}

@Composable
private fun SectionHeader(text: String) {
    StyleSectionTitle(text, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 17.dp, bottom = 8.dp))
}

/** A polite live region, read when [said] appears (iOS posts an accessibility announcement). */
@Composable
private fun Announcement(said: String) {
    Box(
        Modifier.size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = said
        },
    )
}

@Composable
private fun SectionFooter(text: String) {
    BasicText(
        text,
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp),
        style = appText(13f, ClearlistTheme.colors.textSecondary),
    )
}

@Composable
private fun RefreshError() {
    BasicText(
        stringResource(R.string.inbox_refresh_error),
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag(INBOX_REFRESH_ERROR_TAG),
        style = appText(13f, WarningText.color()),
    )
}

/** The larger text sizes, where two lines of a title hold only a word or so each. */
@Composable
private fun largeText(): Boolean = LocalDensity.current.fontScale >= LARGE_FONT_SCALE

private fun titleLines(large: Boolean): Int = if (large) Int.MAX_VALUE else 2

private const val LARGE_FONT_SCALE = 1.5f

@Composable
private fun InboxEmptyState(modifier: Modifier) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp).testTag(INBOX_EMPTY_TAG),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol("tray", 44f, colors.textSecondary)
        BasicText(
            stringResource(R.string.inbox_empty_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        BasicText(
            stringResource(R.string.inbox_empty_detail),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
    }
}

/** What was filed without asking in the last week, from what the inbox already holds. Each can be undone below. */
@Composable
private fun FiledByItself(
    rows: List<InboxRow>,
    about: (InboxRow) -> String?,
) {
    Column(Modifier.fillMaxWidth().testTag(INBOX_FILED_BY_ITSELF_TAG)) {
        SectionHeader(stringResource(R.string.inbox_filed_by_itself))
        for (row in rows) {
            BasicText(
                InboxSheetModel.title(row),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                style = appText(15f, ClearlistTheme.colors.text),
                maxLines = titleLines(largeText()),
                overflow = TextOverflow.Ellipsis,
            )
            about(row)?.let {
                BasicText(
                    stringResource(R.string.inbox_offer_said_yes, it),
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                    style = appText(13f, ClearlistTheme.colors.textSecondary),
                )
            }
        }
    }
}

/** What a row knows about choosing where things are saved. */
internal class RowChoosing(
    val canChoose: Boolean = false,
    val levels: Map<String, String> = emptyMap(),
    val showCalendar: (String, List<CalendarDraft>) -> Unit = { _, _ -> },
    val learningRevision: Int = 0,
    val calendar: InboxCalendar? = null,
    val calendarNotes: Map<String, List<InboxCalendarUndo>> = emptyMap(),
)

/** What a row's person is doing right now: editing an action's fields, working on a call, the note under the row. */
internal class RowUi(
    editing: String? = null,
    note: String? = null,
) {
    var editing by mutableStateOf(editing)
    var working by mutableStateOf(false)
    var note by mutableStateOf(note)
    val edits = mutableStateMapOf<String, String>()

    /** What the person picked for an action, so a suggestion never replaces it. */
    val picked = mutableStateMapOf<String, InboxPicked>()
    var original by mutableStateOf<File?>(null)

    /** What a rule made from an action says, by action (iOS `ruleSaved`). */
    val ruleSaved = mutableStateMapOf<String, String>()

    /** What TalkBack says once an action finished (iOS posts an accessibility announcement); a polite live region reads it. */
    var announcement by mutableStateOf<String?>(null)
}

/**
 * One item in the sheet (ViewsInboxRow.swift): where it came from, where it is going, how far it got, and what the person can do
 * about it (confirm, edit, dismiss, undo, answer a question, open the result or the original). The words and rules are in
 * [InboxSheetModel]; the store does the deciding.
 */
@Composable
internal fun InboxRowView(
    row: InboxRow,
    keptByUndo: Map<String, List<UUID>>,
    host: InboxHost,
    openers: InboxOpeners,
    ui: RowUi = remember(row.id) { RowUi() },
    choosing: RowChoosing = RowChoosing(),
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val colors = ClearlistTheme.colors
    val candidates = remember(row.id) { mutableStateMapOf<String, List<InboxApplier.TripCandidate>>() }
    val destinations = remember(row.id) { mutableStateMapOf<String, InboxApplier.Destination>() }
    val extras = remember(row.id) { mutableStateMapOf<String, ActionExtras>() }
    // V2 G1: confirmations about a booking already on a trip, with something to ask, by action.
    val changes = remember(row.id) { mutableStateMapOf<String, InboxBookingReview>() }
    var reviewing by remember(row.id) { mutableStateOf<Pair<InboxActionRow, InboxBookingRequest>?>(null) }
    var reviewed by remember(row.id) { mutableStateOf(0) }
    // The trips an ambiguous booking could belong to, worked out the way the applier will; where an applied one went.
    val versions = row.actions.map { "${it.id}${it.version}" }
    LaunchedEffect(versions, reviewed) {
        for (action in row.actions) {
            val change = if (openers.bookingSheet != null) host.bookingReview(action) else null
            if (change == null) changes.remove(action.id) else changes[action.id] = change
            val found = host.tripCandidates(action)
            if (found.isEmpty()) candidates.remove(action.id) else candidates[action.id] = found
            val destination = host.destination(action)
            if (destination == null) destinations.remove(action.id) else destinations[action.id] = destination
            extras[action.id] =
                ActionExtras(
                    names = host.planNames(action),
                    report = host.reconcileReport(action),
                    lists = if (action.state == "proposed") host.listOptions(action) else null,
                )
        }
    }
    val announce: (Int) -> Unit = { id -> ui.announcement = view.context.getString(id) }
    val finish: (InboxDecisionOutcome, Int) -> Unit = { outcome, announcement ->
        ui.note = InboxSheetModel.message(outcome)
        if (ui.note == null) announce(announcement)
    }
    val id = row.id
    val finishChoice: (InboxChoiceOutcome) -> Unit = { outcome ->
        when (outcome) {
            is InboxChoiceOutcome.Refused -> {
                val message = InboxDestinationText.problem(view.context, outcome.problem)
                ui.note = message
                ui.announcement = message
            }
            is InboxChoiceOutcome.Done -> ui.note = null
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag(inboxRowTag(id)),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RowHeader(row, host)
        FileByHandButton(row, host.byHand)
        InboxSheetModel.holdNote(row)?.let { hold -> BasicText(hold, style = appText(13f, WarningText.color())) }
        val pairs = InboxSheetModel.alternatives(row.actions)
        val paired = pairs.flatMap { listOf(it.expense.id, it.split.id) }.toSet()
        for (pair in pairs) {
            AlternativeCard(
                pair,
                ui,
                onDecide = { target, decision ->
                    scope.launch {
                        ui.working = true
                        finish(
                            host.decide(target, decision),
                            if (decision is InboxDecision.Confirm) R.string.inbox_announce_confirmed else R.string.inbox_announce_dismissed,
                        )
                        ui.working = false
                    }
                },
                onDismissBoth = {
                    scope.launch {
                        ui.working = true
                        host.decide(pair.expense, InboxDecision.Dismiss)
                        finish(host.decide(pair.split, InboxDecision.Dismiss), R.string.inbox_announce_dismissed)
                        ui.working = false
                    }
                },
            )
        }
        for (action in row.actions.filter { it.id !in paired && !InboxSheetModel.isHiddenAlternative(it) }) {
            if (action.isItemAction) {
                InboxItemCard(
                    action,
                    row,
                    host,
                    ui,
                    choosing.canChoose,
                    finishChoice,
                    onDismiss = { scope.launch { finish(host.decide(action, InboxDecision.Dismiss), R.string.inbox_announce_dismissed) } },
                    onUndo = { scope.launch { finish(host.undo(action), R.string.inbox_announce_undone) } },
                )
                continue
            }
            ActionCard(
                action,
                ui,
                extras[action.id] ?: ActionExtras(),
                ActionChoosing(
                    host,
                    offered =
                        choosing.canChoose &&
                            action.takesDestination &&
                            action.state == "proposed" &&
                            changes[action.id]?.review?.holdsConfirm != true,
                    refreshKey = listOf(choosing.levels, row.details, choosing.learningRevision),
                    finish = { outcome ->
                        if (outcome is InboxChoiceOutcome.Done) {
                            ui.editing = null
                            ui.edits.clear()
                        }
                        finishChoice(outcome)
                        if (outcome is InboxChoiceOutcome.Done) choosing.showCalendar(action.id, outcome.calendar)
                    },
                    showCalendar = choosing.showCalendar,
                    calendar = choosing.calendar,
                    calendarNotes = choosing.calendarNotes[action.id.lowercase()].orEmpty(),
                ),
                onChooseList = { list ->
                    scope.launch {
                        ui.working = true
                        finish(host.chooseList(action, list), R.string.inbox_announce_answered)
                        ui.working = false
                    }
                },
                booking = changes[action.id],
                onReviewBooking = { request -> reviewing = action to request },
                trips = candidates[action.id].orEmpty(),
                destination = destinations[action.id],
                kept = keptByUndo[action.id]?.size ?: 0,
                openers = openers,
                onConfirm = {
                    scope.launch {
                        ui.working = true
                        finish(host.decide(action, InboxDecision.Confirm), R.string.inbox_announce_confirmed)
                        ui.working = false
                    }
                },
                onDismiss = {
                    scope.launch {
                        ui.working = true
                        finish(host.decide(action, InboxDecision.Dismiss), R.string.inbox_announce_dismissed)
                        ui.working = false
                    }
                },
                onSave = {
                    scope.launch {
                        try {
                            val corrected = InboxSheetModel.corrected(action.payload, ui.edits.toMap())
                            ui.editing = null
                            ui.edits.clear()
                            ui.working = true
                            finish(host.decide(action, InboxDecision.Correct(corrected)), R.string.inbox_announce_corrected)
                            ui.working = false
                        } catch (error: InboxEditError) {
                            ui.note = error.message
                        }
                    }
                },
                onAnswer = { choice ->
                    scope.launch {
                        ui.working = true
                        finish(host.answer(action, choice), R.string.inbox_announce_answered)
                        ui.working = false
                    }
                },
                onUndo = {
                    scope.launch {
                        ui.working = true
                        finish(host.undo(action), R.string.inbox_announce_undone)
                        ui.working = false
                    }
                },
                // V2 asks by itself, once the person's own filing has shown what to ask.
                onAlways =
                    if (host.supportsRules && !choosing.canChoose) {
                        {
                            scope.launch {
                                ui.working = true
                                when (val outcome = host.alwaysDo(action)) {
                                    is InboxAlwaysOutcome.Saved -> {
                                        ui.ruleSaved[action.id] = outcome.text
                                        ui.note = null
                                        announce(R.string.inbox_rules_saved_announce)
                                    }
                                    is InboxAlwaysOutcome.Failed -> ui.note = outcome.message
                                }
                                ui.working = false
                            }
                        }
                    } else {
                        null
                    },
            )
        }
        if (row.original != null && row.importId != null) {
            Row(
                Modifier
                    .heightIn(min = 44.dp)
                    .testTag(inboxOriginalTag(id))
                    .clickable(role = Role.Button) {
                        scope.launch {
                            try {
                                ui.original = host.original(row.importId!!)
                                ui.note = null
                            } catch (error: InboxOriginalException) {
                                ui.note =
                                    view.context.getString(
                                        if (error.error == InboxOriginalError.UNSUPPORTED || error.error == InboxOriginalError.TOO_LARGE) {
                                            R.string.inbox_original_unsupported
                                        } else {
                                            R.string.inbox_original_failed
                                        },
                                    )
                            } catch (_: InboxApiError) {
                                ui.note = view.context.getString(R.string.inbox_original_failed)
                            }
                        }
                    },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("doc.text", 15f, colors.accent)
                BasicText(stringResource(R.string.inbox_view_original), style = appText(17f, colors.accent))
            }
        }
        if (row.canDismiss) {
            PillButton(
                stringResource(R.string.inbox_dismiss),
                prominent = false,
                enabled = !ui.working,
                tag = inboxDismissCaptureTag(id),
                onClick = {
                    scope.launch {
                        ui.working = true
                        finish(host.dismiss(row), R.string.inbox_announce_dismissed)
                        ui.working = false
                    }
                },
                minHeight = 44.dp,
                label = InboxSheetModel.dismissLabel(row),
                // iOS's `.bordered` is a wash of the tint (UtilitiesStyle.swift:273); this button sits on the page, where the
                // field grey is the page's own in Native and Soft.
                fill = colors.accent.copy(alpha = BORDERED_ALPHA),
            )
        }
        ui.note?.let { note ->
            BasicText(note, Modifier.testTag(inboxNoteTag(id)), style = appText(13f, WarningText.color()))
        }
        ui.announcement?.let { Announcement(it) }
    }
    reviewing?.let { (action, request) ->
        openers.bookingSheet?.invoke(request, host.bookingAnswering(action)) {
            reviewing = null
            scope.launch {
                // Closed only once every part is answered; otherwise the next one is offered.
                val closes = host.bookingReview(action)?.review?.closes
                if (closes != null) {
                    ui.working = true
                    val decision = if (closes == "reviewed") InboxDecision.Reviewed else InboxDecision.Dismiss
                    finish(host.decide(action, decision), R.string.inbox_done)
                    ui.working = false
                }
                reviewed += 1
            }
        }
    }
    // P1-L4: a preview that is left any other way than its close button (the sheet dismissed) still leaves no file behind.
    DisposableEffect(ui) {
        onDispose {
            ui.original?.let { host.release(it) }
            ui.original = null
        }
    }
    ui.original?.let { file ->
        InboxOriginalViewer(file, onClose = {
            host.release(file)
            ui.original = null
        })
    }
}

@Composable
private fun RowHeader(
    row: InboxRow,
    host: InboxHost,
) {
    val colors = ClearlistTheme.colors
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val large = largeText()
        val title = @Composable { modifier: Modifier ->
            BasicText(
                InboxSheetModel.title(row),
                modifier,
                style = appText(17f, colors.text, FontWeight.SemiBold),
                maxLines = titleLines(large),
                overflow = TextOverflow.Ellipsis,
            )
        }
        val status = @Composable {
            BasicText(
                InboxSheetModel.statusLabel(row),
                Modifier.testTag(inboxStatusTag(row.id)),
                style = appText(13f, if (row.isUnresolved) WarningText.color() else colors.textSecondary, FontWeight.Medium),
            )
        }
        if (large) {
            title(Modifier.fillMaxWidth())
            status()
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                title(Modifier.weight(1f))
                status()
            }
        }
        BasicText(InboxSheetModel.sourceLine(row, host::relative), style = appText(13f, colors.textSecondary))
    }
}

/** The kind's icon (iOS: airplane, receipt, fork.knife, link; Android draws doc.text for the receipt, which has no SF Symbol of its own here). */
private fun symbolFor(kind: String): String =
    when (kind) {
        "trip.add_plans" -> "airplane"
        "receipt.create" -> "doc.text"
        "recipe.create" -> "fork.knife"
        "list.add_link" -> "link"
        "trip.update_plans", "trip.cancel_plans" -> "airplane"
        "receipt.refund" -> "doc.text"
        "expense.create", "bill.draft_split" -> "doc.text"
        "list.add_items" -> "link"
        else -> "tray"
    }

/** What an action's card needs to offer a place, or to show the one chosen. */
private class ActionChoosing(
    val host: InboxHost,
    val offered: Boolean,
    val refreshKey: Any,
    val finish: (InboxChoiceOutcome) -> Unit,
    val showCalendar: (String, List<CalendarDraft>) -> Unit,
    val calendar: InboxCalendar?,
    val calendarNotes: List<InboxCalendarUndo>,
)

@Composable
private fun ActionCard(
    action: InboxActionRow,
    ui: RowUi,
    extras: ActionExtras,
    choosing: ActionChoosing,
    onChooseList: (UUID) -> Unit,
    booking: InboxBookingReview?,
    onReviewBooking: (InboxBookingRequest) -> Unit,
    trips: List<InboxApplier.TripCandidate>,
    destination: InboxApplier.Destination?,
    kept: Int,
    openers: InboxOpeners,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onAnswer: (InboxTripChoice) -> Unit,
    onUndo: () -> Unit,
    onAlways: (() -> Unit)?,
) {
    val colors = ClearlistTheme.colors
    val id = action.id.lowercase()
    if (InboxSheetModel.isSavedForLater(action)) {
        // A typed draft the server keeps for a module the app doesn't have yet: a quiet note, nothing to confirm.
        BasicText(
            InboxSheetModel.SAVED_FOR_LATER_NOTE,
            Modifier.testTag(inboxSavedLaterTag(id)),
            style = appText(13f, colors.textSecondary),
        )
        return
    }
    Column(
        Modifier.fillMaxWidth().styledCard().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val chosen = action.chosen
        // Where it goes is the chooser's to say, or the choice's.
        if (!choosing.offered && chosen == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol(symbolFor(action.kind), 15f, colors.text)
                BasicText(InboxSheetModel.destination(action), style = appText(15f, colors.text))
            }
        }
        // With the place being chosen, the trip the server proposed isn't the answer.
        val elsewhere = choosing.offered || (chosen != null && chosen.kind != "newTrip")
        FieldList(
            action,
            id,
            ui,
            extras.names,
            hideProposedPlace = elsewhere,
            readable = if (choosing.offered || chosen != null) readableStamps() else null,
        )
        FlagNotes(action, id)
        if (booking != null && action.state == "proposed" && (booking.request != null || booking.review.add.isNotEmpty())) {
            BasicText(stringResource(R.string.inbox_booking_about), style = appText(13f, colors.text))
            val request = booking.request
            if (request != null) {
                PillButton(
                    stringResource(R.string.inbox_booking_review),
                    prominent = true,
                    enabled = !ui.working,
                    tag = "inbox-review-booking-$id",
                    minHeight = 48.dp,
                    onClick = { onReviewBooking(request) },
                )
            } else {
                BasicText(
                    stringResource(R.string.inbox_booking_only_new),
                    Modifier.testTag("inbox-only-new-$id"),
                    style = appText(13f, colors.textSecondary),
                )
            }
        }
        // "Filed by your rule: ..." where a rule filed it, the rule's explanation where it only held it back (S2-02).
        val ruleNote = InboxRulesText.ruleNote(action)
        // The chooser shows one reason, which may be this note.
        ruleNote?.takeUnless { choosing.offered }?.let { note ->
            BasicText(note, Modifier.testTag(inboxRulesNoteTag(id)), style = appText(13f, colors.textSecondary))
        }
        if (action.state == "proposed" && InboxActionKind.fromRaw(action.kind)?.isReconciling == true) {
            InboxReconcileText.question(action)?.let { question ->
                BasicText(question, Modifier.testTag(inboxQuestionTag(id)), style = appText(15f, colors.text, FontWeight.SemiBold))
            }
        }
        for ((index, note) in InboxSheetModel.reconcileNotes(extras.report, extras.names).withIndex()) {
            BasicText(note, Modifier.testTag(inboxReconcileNoteTag(id, index)), style = appText(13f, WarningText.color()))
        }
        InboxCalendarNote(action.id, choosing.calendarNotes)
        // Once undone, it is saved nowhere.
        if (chosen != null && action.state != "proposed" && action.state != "undone") {
            InboxChosen(action, chosen, choosing.host, ui, choosing.finish, choosing.showCalendar, choosing.calendar)
        }
        when (action.state) {
            "proposed" ->
                if (choosing.offered) {
                    InboxSheetModel.question(action)?.let { question ->
                        BasicText(
                            question.prompt,
                            Modifier.testTag(inboxQuestionTag(id)),
                            style = appText(15f, colors.text, FontWeight.SemiBold),
                        )
                    }
                    InboxChooser(
                        action,
                        choosing.host,
                        ui,
                        choosing.refreshKey,
                        ruleNote,
                        correction = { correction(action, ui) },
                        finish = choosing.finish,
                        calendar = choosing.calendar,
                    ) {
                        EditAndDismiss(action, id, ui, onDismiss)
                    }
                } else {
                    ProposalControls(
                        action,
                        id,
                        ui,
                        trips,
                        extras.lists,
                        holdsForReview = extras.report?.review != null,
                        // While a change to a booking is unanswered, nothing here may file the whole message.
                        held = booking?.review?.holdsConfirm == true,
                        onConfirm,
                        onDismiss,
                        onSave,
                        onAnswer,
                        onChooseList,
                    )
                }
            "approved", "applying" ->
                if (chosen == null) BasicText(stringResource(R.string.inbox_adding), style = appText(13f, colors.textSecondary))
            "applied" -> AppliedControls(action, id, ui, destination, kept, openers, onUndo, onAlways)
        }
    }
}

@Composable
private fun FieldList(
    action: InboxActionRow,
    id: String,
    ui: RowUi,
    names: Map<String, String> = emptyMap(),
    hideProposedPlace: Boolean = false,
    readable: ((String) -> String)? = null,
) {
    val colors = ClearlistTheme.colors
    val editing = ui.editing == action.id
    val fields =
        InboxSheetModel
            .fields(action, names = names, readable = readable)
            .filterNot { hideProposedPlace && (it.id.startsWith("new_trip.") || it.id == "list_hint") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (field in fields) {
            if (editing && field.isEditable) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(field.label, style = appText(12f, colors.textSecondary))
                    val value = ui.edits[field.id] ?: field.value
                    BasicTextField(
                        value = value,
                        onValueChange = { ui.edits[field.id] = it },
                        textStyle = appText(17f, colors.text),
                        cursorBrush = SolidColor(colors.accent),
                        singleLine = true,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .background(colors.field, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 10.dp)
                                .testTag(inboxFieldTag(id, field.id)),
                    )
                }
            } else {
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BasicText(field.label, style = appText(13f, colors.textSecondary))
                    BasicText(field.value, Modifier.weight(1f), style = appText(15f, colors.text).copy(textAlign = TextAlign.End))
                }
            }
        }
    }
}

@Composable
private fun ProposalControls(
    action: InboxActionRow,
    id: String,
    ui: RowUi,
    trips: List<InboxApplier.TripCandidate>,
    lists: List<InboxListOption>?,
    holdsForReview: Boolean,
    held: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onAnswer: (InboxTripChoice) -> Unit,
    onChooseList: (UUID) -> Unit,
) {
    val question = InboxSheetModel.question(action)
    if (ui.editing == action.id) {
        Buttons(Modifier.heightIn(min = 44.dp)) {
            PillButton(
                stringResource(R.string.inbox_save_confirm),
                prominent = true,
                enabled = !ui.working,
                tag = inboxSaveTag(id),
                onClick = onSave,
            )
            PillButton(
                stringResource(R.string.inbox_cancel),
                prominent = false,
                enabled = !ui.working,
                tag = inboxCancelEditTag(id),
                onClick = {
                    ui.editing = null
                    ui.edits.clear()
                },
            )
        }
        return
    }
    if (!held && (question != null || trips.isNotEmpty())) {
        QuestionControls(id, question, trips, ui, onAnswer)
    }
    if (lists != null) ListQuestionControls(id, lists, ui, onChooseList)
    Buttons(Modifier.heightIn(min = 44.dp)) {
        if (trips.isEmpty() && lists == null && !holdsForReview && !held) {
            PillButton(
                stringResource(R.string.inbox_confirm),
                prominent = true,
                enabled = !ui.working,
                tag = inboxConfirmTag(id),
                onClick = onConfirm,
            )
        }
        if (!held && InboxSheetModel.fields(action).any { it.isEditable }) {
            PillButton(
                stringResource(R.string.inbox_edit),
                prominent = false,
                enabled = !ui.working,
                tag = inboxEditTag(id),
                onClick = {
                    ui.edits.clear()
                    ui.editing = action.id
                },
            )
        }
        PillButton(
            stringResource(R.string.inbox_dismiss),
            prominent = false,
            enabled = !ui.working,
            tag = inboxDismissTag(id),
            onClick = onDismiss,
        )
    }
}

/** Dates and times as this phone's locale and 12 or 24-hour setting write them. */
@Composable
private fun readableStamps(): (String) -> String {
    val locale = LocalConfiguration.current.locales[0]
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val date = DateFormat.getBestDateTimePattern(locale, "EEEdMMMyyyy")
    val time = DateFormat.getBestDateTimePattern(locale, if (use24Hour) "Hm" else "hm")
    return { InboxDestinationText.readableStamp(it, date, time, locale) }
}

/** The person's corrections in the shape `inbox_choose` takes, or null; fails when a field isn't valid. */
private fun correction(
    action: InboxActionRow,
    ui: RowUi,
): Result<JsonElement?> =
    runCatching {
        if (ui.editing != action.id || ui.edits.isEmpty()) {
            null
        } else {
            action.inApplyShape(InboxSheetModel.corrected(action.payload, ui.edits.toMap()))
        }
    }

/** The chooser's other buttons. */
@Composable
private fun EditAndDismiss(
    action: InboxActionRow,
    id: String,
    ui: RowUi,
    onDismiss: () -> Unit,
) {
    if (ui.editing == action.id) {
        PillButton(
            stringResource(R.string.inbox_cancel),
            prominent = false,
            enabled = !ui.working,
            tag = inboxCancelEditTag(id),
            minHeight = 48.dp,
            onClick = {
                ui.editing = null
                ui.edits.clear()
            },
        )
    } else if (InboxSheetModel.fields(action).any { it.isEditable }) {
        PillButton(
            stringResource(R.string.inbox_edit),
            prominent = false,
            enabled = !ui.working,
            tag = inboxEditTag(id),
            minHeight = 48.dp,
            onClick = {
                ui.edits.clear()
                ui.editing = action.id
            },
        )
    }
    PillButton(
        stringResource(R.string.inbox_dismiss),
        prominent = false,
        enabled = !ui.working,
        tag = inboxDismissTag(id),
        minHeight = 48.dp,
        onClick = onDismiss,
    )
}

/** What a row loads about an action: plan names, what an apply kept, the lists a shopping question offers. */
internal data class ActionExtras(
    val names: Map<String, String> = emptyMap(),
    val report: InboxReconcileReport? = null,
    val lists: List<InboxListOption>? = null,
)

/** One line each for the flags that keep a proposal in review (`zone_assumed`, `recurrence_ignored`, `not_booked`, `truncated`). */
@Composable
private fun FlagNotes(
    action: InboxActionRow,
    id: String,
) {
    for (note in InboxSheetModel.reviewFlagNotes(action)) {
        BasicText(note, Modifier.testTag(inboxFlagTag(id)), style = appText(13f, WarningText.color()))
    }
}

/** An expense and a draft split of one receipt, shown as one choice: "Just Me" or "Split It" (CONTRACT section 8). */
@Composable
private fun AlternativeCard(
    pair: InboxSheetModel.AlternativePair,
    ui: RowUi,
    onDecide: (InboxActionRow, InboxDecision) -> Unit,
    onDismissBoth: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val bill = pair.bill.toString().lowercase()
    Column(
        Modifier.fillMaxWidth().styledCard().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            InboxSheetModel.ALTERNATIVE_PROMPT,
            Modifier.testTag(inboxAlternativesTag(bill)),
            style = appText(15f, colors.text, FontWeight.SemiBold),
        )
        for (action in listOf(pair.expense, pair.split)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol(symbolFor(action.kind), 15f, colors.text)
                BasicText(InboxSheetModel.destination(action), style = appText(15f, colors.text))
            }
            FieldList(action, action.id.lowercase(), ui)
            FlagNotes(action, action.id.lowercase())
        }
        Buttons(Modifier.heightIn(min = 44.dp)) {
            PillButton(
                InboxSheetModel.JUST_ME_LABEL,
                prominent = true,
                enabled = !ui.working,
                tag = inboxAlternativeJustMeTag(bill),
                onClick = { onDecide(pair.expense, InboxDecision.Confirm) },
            )
            PillButton(
                InboxSheetModel.SPLIT_IT_LABEL,
                prominent = true,
                enabled = !ui.working,
                tag = inboxAlternativeSplitTag(bill),
                onClick = { onDecide(pair.split, InboxDecision.Confirm) },
            )
            PillButton(
                stringResource(R.string.inbox_dismiss),
                prominent = false,
                enabled = !ui.working,
                tag = inboxAlternativeDismissTag(bill),
                onClick = onDismissBoth,
            )
        }
    }
}

/** Shopping items with no list to go to: pick one of the person's lists. Nothing is added until they answer. */
@Composable
private fun ListQuestionControls(
    id: String,
    lists: List<InboxListOption>,
    ui: RowUi,
    onChoose: (UUID) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicText(
            if (lists.isEmpty()) InboxSheetModel.NO_LIST_NOTE else InboxSheetModel.LIST_QUESTION_PROMPT,
            Modifier.testTag(inboxListQuestionTag(id)),
            style = appText(15f, ClearlistTheme.colors.text, FontWeight.SemiBold),
        )
        for (list in lists) {
            PillButton(
                list.name,
                prominent = false,
                enabled = !ui.working,
                tag = inboxListOptionTag(list.id.toString().lowercase()),
                onClick = { onChoose(list.id) },
            )
        }
    }
}

/** A grouped question: pick one of the trips it could be, or make a new one. Nothing is filed until the person answers. */
@Composable
private fun QuestionControls(
    id: String,
    question: InboxSheetModel.Question?,
    trips: List<InboxApplier.TripCandidate>,
    ui: RowUi,
    onAnswer: (InboxTripChoice) -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicText(
            question?.prompt ?: "Which trip does this belong to?",
            Modifier.testTag(inboxQuestionTag(id)),
            style = appText(15f, colors.text, FontWeight.SemiBold),
        )
        for (trip in trips) {
            PillButton(
                trip.name,
                prominent = false,
                enabled = !ui.working,
                tag = inboxOptionTag(trip.id.toString().lowercase()),
                onClick = { onAnswer(InboxTripChoice.Trip(trip.id)) },
            )
        }
        if (question?.allowsNew != false) {
            PillButton(
                stringResource(R.string.inbox_new_trip),
                prominent = false,
                enabled = !ui.working,
                tag = inboxNewTripTag(id),
                onClick = { onAnswer(InboxTripChoice.NewTrip) },
            )
        }
    }
}

@Composable
private fun AppliedControls(
    action: InboxActionRow,
    id: String,
    ui: RowUi,
    destination: InboxApplier.Destination?,
    kept: Int,
    openers: InboxOpeners,
    onUndo: () -> Unit,
    onAlways: (() -> Unit)?,
) {
    val colors = ClearlistTheme.colors
    if (kept > 0) {
        BasicText(InboxSheetModel.keptNote(kept), Modifier.testTag(inboxKeptTag(id)), style = appText(13f, colors.textSecondary))
    }
    Buttons(Modifier.heightIn(min = 44.dp)) {
        when (destination) {
            is InboxApplier.Destination.ListOrTrip ->
                PillButton(
                    stringResource(
                        R.string.inbox_open,
                    ),
                    prominent = false,
                    enabled = !ui.working,
                    tag = inboxOpenTag(id),
                    onClick = {
                        openers.openList(destination.id)
                    },
                )
            is InboxApplier.Destination.ReceiptDetail ->
                PillButton(
                    stringResource(
                        R.string.inbox_open_receipt,
                    ),
                    prominent = false,
                    enabled = !ui.working,
                    tag = inboxOpenTag(id),
                    onClick = {
                        openers.openReceipt(destination.id)
                    },
                )
            is InboxApplier.Destination.RecipePage ->
                openers.openRecipe?.let { open ->
                    PillButton(
                        stringResource(R.string.inbox_open),
                        prominent = false,
                        enabled = !ui.working,
                        tag = inboxOpenTag(id),
                        onClick = { open(destination.id) },
                    )
                }
            null -> Unit
        }
        // A rule can't remember a chosen place (A10), so none is offered for one.
        if (onAlways != null && action.chosen == null && InboxRulesText.canOfferAlways(action) && ui.ruleSaved[action.id] == null) {
            PillButton(
                stringResource(R.string.inbox_rules_always),
                prominent = false,
                enabled = !ui.working,
                tag = inboxRulesAlwaysTag(id),
                onClick = onAlways,
            )
        }
        if (InboxSheetModel.canUndo(action)) {
            PillButton(
                stringResource(R.string.inbox_undo),
                prominent = false,
                enabled = !ui.working,
                tag = inboxUndoTag(id),
                onClick = onUndo,
            )
        }
    }
    ui.ruleSaved[action.id]?.let { saved ->
        BasicText(saved, Modifier.testTag(inboxRulesSavedTag(id)), style = appText(13f, colors.textSecondary))
    }
}

private const val BORDERED_ALPHA = 0.15f

/**
 * iOS's `.borderedProminent` (the accent) and `.bordered` (the field grey) capsule buttons, in a row 44 points tall; one that stands
 * alone takes that as its own [minHeight]. [label] is what TalkBack reads when the text alone doesn't say what it acts on.
 */
@Composable
internal fun PillButton(
    text: String,
    prominent: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
    minHeight: Dp = 36.dp,
    /** What TalkBack reads instead of [text]. */
    label: String? = null,
    /** In place of the kind's own fill. */
    fill: Color? = null,
) {
    val colors = ClearlistTheme.colors
    val shape = StyleMetrics.Capsule
    val background = fill ?: if (prominent) colors.accentFill else colors.field
    val content = if (prominent) colors.onAccentFill else colors.accent
    Box(
        Modifier
            .heightIn(min = minHeight)
            .clip(shape)
            .background(background, shape)
            .clickable(enabled = enabled, role = Role.Button, indication = ripple(), interactionSource = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .then(if (label == null) Modifier else Modifier.semantics { contentDescription = label })
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = appText(15f, content).copy(textAlign = TextAlign.Center), maxLines = 2)
    }
}

/** The sheet over the tab that opened it, bound to the store (the shell shows it from Home's icon). */
@Composable
public fun InboxSheetHost(
    openers: InboxOpeners,
    onDismiss: () -> Unit,
    viewModel: InboxViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    InboxSheet(state, viewModel.host, openers, onDismiss)
}

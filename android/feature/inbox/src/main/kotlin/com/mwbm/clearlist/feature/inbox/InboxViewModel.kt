package com.mwbm.clearlist.feature.inbox

import android.net.Uri
import android.text.format.DateUtils
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CaptureLocationStore
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.ReceiptStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.inbox.FileByHand
import com.mwbm.clearlist.core.data.inbox.FileByHandActions
import com.mwbm.clearlist.core.data.inbox.FileByHandOutcome
import com.mwbm.clearlist.core.data.inbox.FilingOffer
import com.mwbm.clearlist.core.data.inbox.InboxActionKind
import com.mwbm.clearlist.core.data.inbox.InboxAppCapture
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.data.inbox.InboxCalendarAdditions
import com.mwbm.clearlist.core.data.inbox.InboxCheckInputBuilder
import com.mwbm.clearlist.core.data.inbox.InboxChecks
import com.mwbm.clearlist.core.data.inbox.InboxDecision
import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxFinding
import com.mwbm.clearlist.core.data.inbox.InboxHeadsUpDismissals
import com.mwbm.clearlist.core.data.inbox.InboxHomes
import com.mwbm.clearlist.core.data.inbox.InboxListChoices
import com.mwbm.clearlist.core.data.inbox.InboxListMatcher
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxPayloads
import com.mwbm.clearlist.core.data.inbox.InboxReadsBlocks
import com.mwbm.clearlist.core.data.inbox.InboxReconcileReport
import com.mwbm.clearlist.core.data.inbox.InboxReconcileReports
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxSidecarReader
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.data.inbox.InboxTripChoice
import com.mwbm.clearlist.core.data.inbox.InboxTripChoices
import com.mwbm.clearlist.core.data.inbox.InboxUploadTrigger
import com.mwbm.clearlist.core.data.inbox.ListAboutReader
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.NewListForm
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import com.mwbm.clearlist.core.network.inbox.InboxOriginalError
import com.mwbm.clearlist.core.network.inbox.InboxOriginalException
import com.mwbm.clearlist.core.network.inbox.InboxOriginalFetcher
import com.mwbm.clearlist.core.network.inbox.InboxOriginalLinks
import com.mwbm.clearlist.core.network.inbox.InboxRulesApi
import com.mwbm.clearlist.core.network.inbox.InboxRulesText
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.feature.receipts.ReceiptImages
import com.mwbm.clearlist.feature.receipts.ReceiptJpeg
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/** The Smart Inbox's retained originals: a signed link, fetched into a private file (iOS `InboxOriginalFetcher.live`). */
public class InboxOriginals(
    private val links: InboxOriginalLinks,
    private val fetcher: InboxOriginalFetcher,
) {
    public suspend fun open(importId: UUID): File = fetcher.fetch(links.originalLink(importId))

    /** Removes what a preview left. */
    public fun release(file: File) {
        file.delete()
    }

    /** Launch: nothing a closed preview left stays. */
    public fun removeAll(): Unit = fetcher.removeAll()
}

/** What Home's toolbar shows of the inbox (iOS `inboxShown`, `InboxBadge`): nothing for someone who never turned it on and has nothing in it. */
public data class InboxChrome(
    val shown: Boolean = false,
    val badge: String? = null,
    /** TalkBack's value after the icon's name ("3 need you"). */
    val value: String? = null,
)

// An item's photo (iOS `receiptUploadJPEG(maxDimension: 1600, maxBytes: 1_048_576)`, ViewsSmartCapture.swift:361).
private const val ITEM_PHOTO_SIDE = 1600
private const val ITEM_PHOTO_BYTES = 1_048_576

/** The toolbar icon's state, from the smart filing switch and the store's rows. */
@HiltViewModel
public class InboxChromeViewModel
    @Inject
    constructor(
        store: InboxStore,
        settings: AppSettings,
    ) : ViewModel() {
        public val chrome: StateFlow<InboxChrome> =
            combine(InboxSmartFiling.flow(settings), store.state) { on, state ->
                InboxChrome(
                    shown = InboxSheetModel.showsToolbarButton(on, state.rows.size),
                    badge = InboxSheetModel.badge(state.unresolvedCount),
                    value = InboxSheetModel.buttonValue(state.unresolvedCount),
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxChrome())
    }

/** The sheet's view model: the store's state, and what a row asks of it. */
@HiltViewModel
public class InboxViewModel
    @Inject
    constructor(
        private val store: InboxStore,
        private val applier: InboxApplier,
        private val prefs: PreferenceStore,
        private val originals: InboxOriginals,
        private val auth: AuthClient,
        private val lists: ListStore,
        private val receipts: ReceiptStore,
        private val recipes: RecipeStore,
        private val rules: InboxRulesApi,
        private val listRepository: ListRepository,
        private val outbox: InboxOutbox,
        private val settings: AppSettings,
        private val sidecars: InboxSidecarReader,
        private val upload: InboxUploadTrigger,
        private val v2: V2Switch,
        emoji: RememberedEmoji,
        photos: ReceiptImages,
        private val listAbout: ListAboutReader,
        calendarAdditions: InboxCalendarAdditions,
    ) : ViewModel() {
        private val calendarAdding =
            InboxCalendarSupport(
                calendarAdditions,
                account = { auth.accountScope },
                scanning = { settings[AppSetting.TRAVEL_DETECTION_ENABLED] },
                setScanning = { settings.set(AppSetting.TRAVEL_DETECTION_ENABLED, it) },
            )

        private val fileByHand =
            FileByHand(
                outbox,
                applier,
                lists,
                listRepository,
                emoji,
                settings,
                scope = { auth.accountScope },
                photo = { file ->
                    photos.load(Uri.fromFile(file))?.let { bitmap ->
                        withContext(Dispatchers.Default) { ReceiptJpeg.encode(bitmap, ITEM_PHOTO_SIDE, ITEM_PHOTO_BYTES) }
                    }
                },
            )

        // Saved in this view model's scope: a sheet closed mid-save must not leave the capture behind its item.
        private val byHandActions =
            object : FileByHandActions by fileByHand {
                override suspend fun save(
                    itemId: UUID,
                    name: String,
                    listId: UUID?,
                ): FileByHandOutcome =
                    viewModelScope
                        .async {
                            fileByHand.save(itemId, name, listId).also {
                                if (it == FileByHandOutcome.SAVED) viewModelScope.launch { store.refresh() }
                            }
                        }.await()
            }

        // The in-app capture (iOS `InboxCaptureModel`): Files, Photos and the camera, saved to the outbox as `android_app`.
        private val captureModel =
            InboxCaptureModel(
                viewModelScope,
                capture = {
                    InboxAppCapture(
                        outbox,
                        scope = { auth.accountScope.takeIf { auth.isAuthenticated } ?: InboxAppCapture.GUEST_SCOPE },
                        smartFilingEnabled = { InboxSmartFiling.isEnabled(settings) },
                        sidecars = sidecars,
                        readCodes = v2.isOn,
                        readBlocks = InboxReadsBlocks.isOn(settings),
                    )
                },
                afterSave = { runCatching { upload.kick() } },
            )

        public val state: StateFlow<InboxStoreState> = store.state

        public val host: InboxHost =
            object : InboxHost {
                override val capture: InboxCaptureModel = captureModel

                override val byHand: FileByHandActions? get() = byHandActions.takeIf { v2.isOn }

                override suspend fun refresh() = store.refresh()

                override suspend fun decide(
                    action: InboxActionRow,
                    decision: InboxDecision,
                ): InboxDecisionOutcome = store.decide(action, decision)

                override suspend fun answer(
                    action: InboxActionRow,
                    choice: InboxTripChoice,
                ): InboxDecisionOutcome {
                    // Kept against the action, then confirmed: the applier reads it when the trips alone can't decide.
                    Ids.parse(action.id)?.let { InboxTripChoices(prefs).set(choice, it) }
                    return store.decide(action, InboxDecision.Confirm)
                }

                override suspend fun undo(action: InboxActionRow): InboxDecisionOutcome = store.undo(action)

                override val listAccess = listAbout.state

                override fun checkListOffer() {
                    listAbout.launch { checkOffer() }
                }

                override fun noteListMiss() {
                    listAbout.launch {
                        noteMiss()
                        checkOffer()
                    }
                }

                override fun dismissListOffer() {
                    listAbout.launch { dismissOffer() }
                }

                override fun letTheAiSeeLists() {
                    listAbout.launch { turnOn() }
                }

                override fun setListPrivate(
                    list: String,
                    locked: Boolean,
                ) {
                    listAbout.launch { setPrivate(list, locked) }
                }

                override fun finishListReview() {
                    listAbout.launch { finishReview() }
                }

                override suspend fun choiceModel(action: InboxActionRow) = store.choiceModel(action)

                override suspend fun choose(
                    action: InboxActionRow,
                    destination: Destination,
                    inGroup: UUID?,
                    payload: JsonElement?,
                ) = store.choose(action, destination, inGroup, payload)

                override suspend fun resume(action: InboxActionRow) = store.resume(action)

                override suspend fun answerOffer(
                    offer: FilingOffer,
                    yes: Boolean,
                ) = store.answer(offer, yes)

                override fun filedAbout(row: InboxRow) = store.filedAbout(row)

                override suspend fun giveUp(action: InboxActionRow) = store.giveUp(action)

                override fun calendarDrafts(action: InboxActionRow) = store.calendarDrafts(action)

                override val calendarSupport = calendarAdding

                override suspend fun calendarFinished(
                    actionId: String,
                    opened: Boolean,
                ) = store.calendarFinished(actionId, opened)

                override suspend fun placeName(id: String) = store.placeName(id)

                override suspend fun bookingReview(action: InboxActionRow) = store.bookingReview(action)

                override fun bookingAnswering(action: InboxActionRow) = store.bookingAnswering(action.id)

                override suspend fun undoFiled() = store.undoFiled()

                override suspend fun answerCalendarAsk(remove: Boolean) = store.answerCalendarAsk(remove)

                override fun dismissFiled() = store.dismissFiled()

                override fun setSheetOpen(open: Boolean) = store.setSheetOpen(open)

                override fun learnedNews() = store.learnedNews()

                override suspend fun learnedPlaces() = store.places()

                override suspend fun detailTarget(item: UUID) = store.detailTarget(item)

                override fun codeLinks() = store.codeLinks()

                override fun capturePlace(
                    action: InboxActionRow,
                    item: UUID,
                ): CaptureLocationStore.Record? = store.capturePlace(action, item)

                override fun keepCapturePlace(
                    record: CaptureLocationStore.Record,
                    keep: Boolean,
                ): Unit = store.keepCapturePlace(record, keep)

                override suspend fun makeList(
                    name: String,
                    grocery: Boolean,
                ): String? {
                    val form = NewListForm.forSaving(name, grocery, settings[AppSetting.DEFAULT_ACCENT_HEX])
                    val (list, _) = form.newList(null, emptyList()) ?: return null
                    return listRepository.createList(list).id.toString()
                }

                override suspend fun saveModel(action: InboxActionRow) = store.saveModel(action)

                override fun setHomes(
                    action: InboxActionRow,
                    homes: InboxHomes,
                ) = store.setHomes(action, homes)

                override fun currency() = settings[AppSetting.CURRENCY_CODE]

                override fun dismissLearned() = store.dismissLearned()

                override fun isClaimedHere(action: InboxActionRow) = store.isClaimedHere(action)

                override fun claimRanOut(action: InboxActionRow) = store.claimRanOut(action)

                override suspend fun dismiss(row: InboxRow): InboxDecisionOutcome = store.dismiss(row)

                override suspend fun tripCandidates(action: InboxActionRow) = applier.tripCandidates(action)

                override suspend fun destination(action: InboxActionRow) = applier.destination(action)

                override suspend fun original(importId: String): File =
                    originals.open(Ids.parse(importId) ?: throw InboxOriginalException(InboxOriginalError.FAILED))

                override fun release(file: File) = originals.release(file)

                override suspend fun planNames(action: InboxActionRow): Map<String, String> {
                    val ids =
                        ((action.payload as? JsonObject)?.get("plans") as? JsonArray)
                            .orEmpty()
                            .mapNotNull { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull?.lowercase() }
                            .toSet()
                    if (ids.isEmpty()) return emptyMap()
                    val items =
                        lists
                            .visibleItems(action.accountScope)
                            .first()
                            .values
                            .flatten()
                    return items.filter { it.id.toString().lowercase() in ids }.associate { it.id.toString().lowercase() to it.name }
                }

                override suspend fun reconcileReport(action: InboxActionRow): InboxReconcileReport? {
                    if (InboxActionKind.fromRaw(action.kind)?.isReconciling != true) return null
                    return Ids.parse(action.id)?.let { InboxReconcileReports(prefs, action.accountScope).report(it) }
                }

                override suspend fun listOptions(action: InboxActionRow): List<InboxListOption>? {
                    if (action.kind != "list.add_items") return null
                    val payload = runCatching { InboxPayloads.items(action.payload) }.getOrNull() ?: return null
                    val scope = action.accountScope
                    val all = lists.activeLists(scope).first() + lists.templates(scope).first() + lists.archivedLists(scope).first()
                    val choice = Ids.parse(action.id)?.let { InboxListChoices(prefs).choice(it) }
                    if (InboxListMatcher.resolve(payload, all, scope, choice) !is InboxListMatcher.Resolution.NeedsAnswer) return null
                    return InboxListMatcher.options(payload, all, scope).map { InboxListOption(it.id, it.name) }
                }

                override suspend fun chooseList(
                    action: InboxActionRow,
                    list: UUID,
                ): InboxDecisionOutcome {
                    Ids.parse(action.id)?.let { InboxListChoices(prefs).set(list, it) }
                    return store.decide(action, InboxDecision.Confirm)
                }

                override suspend fun headsUp(): List<InboxFinding> {
                    val scope = auth.accountScope
                    val all = lists.activeLists(scope).first()
                    val items = lists.visibleItems(scope).first()
                    val input = InboxCheckInputBuilder.input(all, { items[it].orEmpty() }, receipts.all(), recipes.all())
                    return InboxHeadsUpDismissals(prefs).visible(InboxChecks.run(input))
                }

                override fun dismissHeadsUp(finding: InboxFinding) = InboxHeadsUpDismissals(prefs).dismiss(finding.id)

                // A recipe the inbox makes belongs to no list on this device, so there is nowhere to open.
                override fun canOpenHeadsUp(finding: InboxFinding): Boolean = finding.link.kind != "recipe"

                override val supportsRules: Boolean = true

                override suspend fun alwaysDo(action: InboxActionRow): InboxAlwaysOutcome =
                    try {
                        val id = Ids.parse(action.id) ?: return InboxAlwaysOutcome.Failed(InboxRulesText.SAVE_FAILED)
                        val rule = rules.fromAction(id, fields = InboxRulesText.fieldsFor(action))
                        InboxAlwaysOutcome.Saved(rule.explanation.ifEmpty { InboxRulesText.SAVED_DEFAULT })
                    } catch (error: InboxApiError) {
                        InboxAlwaysOutcome.Failed(InboxRulesText.message(error))
                    }

                override fun relative(time: Instant): String =
                    DateUtils
                        .getRelativeTimeSpanString(
                            time.toEpochMilli(),
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS,
                            0,
                        ).toString()
            }
    }

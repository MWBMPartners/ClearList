package com.mwbm.clearlist.feature.listdetail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.catalog.QuickAddChip
import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.catalog.SuggestionBankItem
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.LinkUrl
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.data.AisleMemoryStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.Dictation
import com.mwbm.clearlist.core.data.ItemDeleteUndoFactory
import com.mwbm.clearlist.core.data.LinkPreviews
import com.mwbm.clearlist.core.data.ListExtras
import com.mwbm.clearlist.core.data.ListOpenAction
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.ReceiptSuggestionStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SpeechRecognition
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.UserCustomItemStore
import com.mwbm.clearlist.core.data.WeatherStore
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.data.observeListFollowingRekeys
import com.mwbm.clearlist.core.designsystem.component.MESSAGE_TOAST_MILLIS
import com.mwbm.clearlist.core.featureslogic.AddBarPaste
import com.mwbm.clearlist.core.featureslogic.AddPanel
import com.mwbm.clearlist.core.featureslogic.AmountDefault
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.BarcodeProduct
import com.mwbm.clearlist.core.featureslogic.BillText
import com.mwbm.clearlist.core.featureslogic.BoughtTogether
import com.mwbm.clearlist.core.featureslogic.ChoresCelebration
import com.mwbm.clearlist.core.featureslogic.EventForm
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.EventReplies
import com.mwbm.clearlist.core.featureslogic.ItemActor
import com.mwbm.clearlist.core.featureslogic.ItemRuleText
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.ItemSortOrder
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.LinkItemNaming
import com.mwbm.clearlist.core.featureslogic.LinkPriceRules
import com.mwbm.clearlist.core.featureslogic.ListAdd
import com.mwbm.clearlist.core.featureslogic.ListAssignments
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.featureslogic.PackingWeather
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.PurchaseHistory
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.SameItem
import com.mwbm.clearlist.core.featureslogic.ShakeSuggest
import com.mwbm.clearlist.core.featureslogic.ShoppingTrip
import com.mwbm.clearlist.core.featureslogic.TemperaturePreference
import com.mwbm.clearlist.core.featureslogic.TypedAmount
import com.mwbm.clearlist.core.featureslogic.UserCustomItem
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.featureslogic.billToPick
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.model.WeatherForecast
import com.mwbm.clearlist.core.model.WeatherHour
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.GroupError
import com.mwbm.clearlist.core.network.GroupText
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.network.ReviewAction
import com.mwbm.clearlist.core.platform.DeviceZoneChanges
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.feature.groups.HistoryRowState
import com.mwbm.clearlist.feature.groups.HistoryState
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

/** What a list's screen draws (iOS `ListDetailView`'s derived data and `@State`). */
public data class ListDetailState(
    /** False until the list has been read once. */
    val loaded: Boolean,
    /** The list, its items and what the screen offers; null before it's read and once it has gone. */
    val content: ListDetailContent?,
    /** The list was deleted, left or never here: the screen closes (iOS `dismiss()` when it isn't available). */
    val isGone: Boolean,
    /** The Collected group is open (collapsed by default). */
    val isCollectedExpanded: Boolean,
    /** Edit mode: rows show drag handles, to reorder within an aisle. */
    val isReordering: Boolean,
    /** Items a collaborator just changed (the row glow). */
    val recentlyChanged: Set<UUID>,
    /** Items with a photo (the row's camera badge). */
    val itemIdsWithPhotos: Set<UUID>,
    /** The currency the budget banner and alert use (Settings ▸ Currency). */
    val currencyCode: String,
    /** The emoji the person chose per item name (iOS `RememberedEmoji`): only those show on rows (`ItemEmoji.shown`). */
    val rememberedEmoji: Map<String, String>,
    /** The item deleted in the last four seconds: hidden from [content], with "{name} deleted · Undo" above the add bar. */
    val pendingDelete: ListItem? = null,
    /** The message above the add bar for 2.5 s ("Saved {name} as a template", Mute Alerts' answers), or none. */
    val toast: ListToast? = null,
    /**
     * The link item "Named from the link" offers to rename (the last one added), while the toast shows: none once it was
     * deleted or while a delete waits out its Undo (iOS `linkToastItem` with `!showUndoToast`, ViewsListDetailView.swift:1577).
     */
    val linkToastItem: ListItem? = null,
    /** This member muted the shared list's alerts (their own `list_shares` row says so): More offers Unmute Alerts. */
    val alertsMuted: Boolean = false,
    /** Who's coming to a shared list's event, by lowercase user id (iOS `eventReplies`): the card's count, the sheet's rows. */
    val eventReplies: Map<String, String> = emptyMap(),
    /** The user's last reply couldn't be saved: the Event sheet says so under Who's Coming until it opens again. */
    val eventReplyFailed: Boolean = false,
    /** Every link preview this device knows, by link: a row's chip shows the page's cached icon (iOS `LinkPreviews.shared.iconImage`). */
    val linkPreviews: Map<String, LinkPreview> = emptyMap(),
    /** Settings ▸ Lists ▸ Cross Out With (iOS `crossOutGestureRaw`): Double Tap makes a row's second tap cross it out. */
    val crossOutGesture: CrossOutGesture = CrossOutGesture.DOUBLE_TAP,
    /** The weather under the event card (iOS `WeatherStrip`'s inputs); null on a list with no place, or no event. */
    val weather: WeatherUi? = null,
    /** Find a Place's page (iOS `PlaceSearch`'s observed properties). */
    val placeSearch: PlaceSearch.State = PlaceSearch.State(),
    /** Whether Find on Map is offered: signed in, and the `places` function not known to be unavailable. */
    val canFindPlace: Boolean = false,
    /** The item rules for this person on this list (docs/groups/DESIGN.md D20, D32); open on a list that isn't shared. */
    val itemRules: ItemRulesUi = ItemRulesUi.OPEN,
) {
    public companion object {
        public val LOADING: ListDetailState =
            ListDetailState(
                loaded = false,
                content = null,
                isGone = false,
                isCollectedExpanded = false,
                isReordering = false,
                recentlyChanged = emptySet(),
                itemIdsWithPhotos = emptySet(),
                currencyCode = CurrencyFormat.DEFAULT_CODE,
                rememberedEmoji = emptyMap(),
            )
    }
}

/**
 * The add panel at the foot of the screen (iOS `AddItemPanel`'s `@State`, the Quick Add strip and the strips above
 * the add bar). Only the foot reads it, so typing redraws the panel, never the list above it.
 */
public data class AddPanelState(
    /** The Quick Add chips showing: at most eight, none already on the list or tapped earlier on this screen. */
    val chips: List<QuickAddChip> = emptyList(),
    /** Chips tapped in the last 0.75 s, by name: they show a tick, then retire. */
    val tappedChips: Set<String> = emptySet(),
    /** Autocomplete for the text typed: up to five catalog items. */
    val suggestions: List<ItemCatalog.Suggestion> = emptyList(),
    /** The typed item's remembered emoji, which replaces the bar's plus; "" when there is none. */
    val liveEmoji: String = "",
    /** "You usually buy …": the typed item's usual amount from purchase history. */
    val quantitySuggestion: AmountDefault? = null,
    /** "From receipts:": receipt names containing the text (grocery lists, three characters or more). */
    val receiptVariants: List<String> = emptyList(),
    /** Frequently bought together, after an add on a grocery list, until the next item is typed. */
    val boughtTogether: AddPanel.BoughtTogetherOffer? = null,
    /** The More sheet's sections: "Your Items", "Seasonal", then the bank in aisle order. */
    val moreSections: List<SuggestionBank.Section> = emptyList(),
    /** Settings ▸ Smart Quantity Suggestions: off, no usual amount is offered or used. */
    val smartSuggestions: Boolean = true,
    /** The mic is recording (red, pulsing; iOS `voice.isRecording`). */
    val isRecording: Boolean = false,
    /** What the recording has heard so far, which the add bar shows while it records (iOS `voice.transcript`). */
    val transcript: String = "",
    /** "Added 3 items" above the add bar for 2 s after dictated items are added, or none. */
    val voiceAdded: VoiceAdded? = null,
    /** "Tip: Tap [mic] to add multiple items at once": the first five times a list opens, until the mic is first used. */
    val showsMicTip: Boolean = false,
    /** A pasted link waits (up to 3 s) for its page title: the field waits and a spinner shows (iOS `addingLink`). */
    val addingLink: Boolean = false,
)

/**
 * The dictated items just added (iOS `voiceAddedCount` and `showVoiceConfirmation`). Each is a value of its own (no
 * value equality), so the same count again plays the success haptic again, as each of iOS's adds does.
 */
public class VoiceAdded(
    public val count: Int,
)

/** What dictation asks of the screen once: empty the add bar, play the error haptic, or say the mic isn't allowed. */
public enum class VoiceEvent {
    /** Dictated items were added: the bar empties (iOS `text = ""`). */
    CLEARED,

    /** Dictation couldn't start (iOS's error haptic). */
    FAILED,

    /** The microphone was refused: "Microphone Access Required" (iOS `onMicPermissionDenied`). */
    NOT_ALLOWED,
}

/**
 * A message just above the add bar for 2.5 s (iOS `templateToast`, which Save Copy as Template, Mute / Unmute Alerts,
 * Take Turns and the chores cheer all show through), the newest replacing the last and restarting the wait. Each is a value of its own (no
 * value equality), so the same message shown again plays the success haptic again, as iOS's `showTemplateToast`
 * does.
 */
public class ListToast(
    public val kind: Kind,
    /** The list saved as a template, for [Kind.TEMPLATE_SAVED]. */
    public val listName: String? = null,
    /** Who finished every job, for [Kind.CHORES_DONE]. */
    public val personName: String? = null,
    /** The words, for [Kind.RULE_REFUSED]. */
    public val text: String? = null,
) {
    public enum class Kind {
        /** "Saved {name} as a template". */
        TEMPLATE_SAVED,

        /** "Alerts muted for this list". */
        ALERTS_MUTED,

        /** "Alerts back on for this list". */
        ALERTS_ON,

        /** "Couldn't change alerts. Check your connection." */
        ALERTS_FAILED,

        /** Take Turns: "Everyone's moved on to the next person's items". */
        TOOK_TURNS,

        /** A chores list, the user's last job done: "🌟 You finished all your jobs!". */
        CHORES_DONE_MINE,

        /** A chores list, someone else's last job done: "🌟 {name} finished every job!". */
        CHORES_DONE,

        /** The server accepted an add, tick or removal and did not apply it, or refused a review: [ListToast.text] says why (docs/groups/DESIGN.md D22). */
        RULE_REFUSED,
    }
}

/**
 * The item rules for this person on this list (docs/groups/DESIGN.md D20, D32): who they are on it, the rules in force and any
 * tick they have just made under approval, shown as waiting until the server answers. A list that isn't shared has none: every
 * action is open ([OPEN]).
 */
public data class ItemRulesUi(
    val rules: ListRules = ListRules.EVERYDAY,
    val actor: ItemActor = ItemActor.owner(),
    val optimisticPending: Set<UUID> = emptySet(),
    /** Shared lists only: a personal list has no rules to hide anything by. */
    val enforced: Boolean = false,
) {
    public companion object {
        public val OPEN: ItemRulesUi = ItemRulesUi()
    }
}

/** The screen's own choices (iOS `@State`): sort, person filter, the Collected group, edit mode. */
private data class Choices(
    val sortOrder: ItemSortOrder = ItemSortOrder.CATEGORY,
    val filter: PersonFilter = PersonFilter.Everyone,
    val isCollectedExpanded: Boolean = false,
    val isReordering: Boolean = false,
)

/** What the screen shows as it changes, besides the list itself. */
private data class Live(
    val recentlyChanged: Set<UUID>,
    val currencyCode: String,
    val rememberedEmoji: Map<String, String>,
    val toast: ListToast?,
    val event: EventReplyState,
    val linkPreviews: Map<String, LinkPreview> = emptyMap(),
    val crossOutGesture: CrossOutGesture = CrossOutGesture.DOUBLE_TAP,
    val weather: WeatherUi? = null,
    val placeSearch: PlaceSearch.State = PlaceSearch.State(),
    val canFindPlace: Boolean = false,
    val linkToast: UUID? = null,
)

/**
 * What the weather strip needs of the store (iOS `WeatherStrip`'s reads of `WeatherStore.shared`, ViewsWeatherStrip.swift:
 * 31-47): the [request] for the list's place and trip, the [forecast] held for it, [today] in the place's zone, Apple's
 * mark for each appearance once loaded, and whether Settings ▸ Temperature reads Fahrenheit.
 */
public class WeatherUi(
    public val request: WeatherRequest,
    public val placeName: String,
    public val forecast: WeatherForecast?,
    public val today: String,
    public val lightMark: ByteArray?,
    public val darkMark: ByteArray?,
    public val fahrenheit: Boolean,
    /** When the shown forecast was fetched, if it is no longer fresh: the strip's "Updated 14:05" (M9b §3.5). */
    public val updated: Instant? = null,
) {
    /** The mark for this appearance. */
    public fun mark(dark: Boolean): ByteArray? = if (dark) darkMark else lightMark

    override fun equals(other: Any?): Boolean =
        other is WeatherUi &&
            request == other.request &&
            placeName == other.placeName &&
            forecast == other.forecast &&
            today == other.today &&
            lightMark.contentEquals(other.lightMark) &&
            darkMark.contentEquals(other.darkMark) &&
            fahrenheit == other.fahrenheit &&
            updated == other.updated

    override fun hashCode(): Int = request.hashCode() * 31 + (forecast?.hashCode() ?: 0)
}

/** The event's replies as last read or shown, and whether the user's last reply failed. */
private data class EventReplyState(
    val replies: Map<String, String> = emptyMap(),
    val failed: Boolean = false,
)

/** The list as last read: [list] null once it has gone (or was never here). */
private data class Stored(
    val list: ClearList?,
)

/** What the engine knows about the list's people right now. */
private data class People(
    val household: List<HouseholdMember>,
    val members: List<ListMember>,
    val shoppers: List<String>,
    /** Our own member row says the list's alerts are muted. */
    val alertsMuted: Boolean,
)

/** The list and its rows as read, with the item waiting out its Undo window. */
private data class Read(
    val stored: Stored?,
    val items: List<ListItem>,
    /** The copy [items] were read for: until they are, the list isn't shown (it would read as empty). */
    val itemsKey: ListKey?,
    val pending: ListItem?,
    val amounts: Map<UUID, Double?>,
)

/**
 * What the list's content is made of: the list and its rows as read, the sort and filter chosen, the store's learned
 * route and the people. A toast, a link preview, the weather or a keystroke in Find a Place changes none of it.
 */
private data class ContentInputs(
    val read: Read,
    val sortOrder: ItemSortOrder,
    val filter: PersonFilter,
    val learned: LearnedStoreLayout?,
    val people: People,
)

/** The content [inputs] made (null until the list's items are read, and once it has gone), and the user's name it used. */
private class Shown(
    val inputs: ContentInputs,
    val myName: String?,
    val content: ListDetailContent?,
)

/** The add panel's own state, before the chips are worked out. */
private data class Panel(
    val tapped: Set<String> = emptySet(),
    val suggestions: List<ItemCatalog.Suggestion> = emptyList(),
    val liveEmoji: String = "",
    val quantity: AmountDefault? = null,
    val variants: List<String> = emptyList(),
    val boughtTogether: AddPanel.BoughtTogetherOffer? = null,
    val addingLink: Boolean = false,
)

/**
 * A list's screen (iOS `ListDetailView`): the list [listId] names as this account sees it, with its items in aisle
 * sections in the store's learned order, sorting, the Collected group, budget, the people on a shared list and who's
 * shopping; ticking (with purchase history on grocery lists), reordering within an aisle, Clear Collected and the
 * budget; the add panel (autocomplete, the usual amount, receipt names, frequently bought together, the Quick Add
 * chips and the More sheet, Bulk Add for a paste, learning "Your Items"); and deleting an item with a four-second
 * Undo. Every write goes through [ListRepository]. While shown, a shared list holds its realtime channel
 * ([shown]/[hidden], iOS `onAppear`/`onDisappear`). One per account generation, as the shell rebuilds its tabs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = ListDetailViewModel.Factory::class)
public class ListDetailViewModel
    @AssistedInject
    constructor(
        @Assisted private val listId: UUID,
        private val store: ListStore,
        private val repository: ListRepository,
        private val trips: TripRepository,
        private val engine: SharedListSyncEngine,
        auth: AuthClient,
        private val settings: AppSettings,
        private val rememberedEmoji: RememberedEmoji,
        private val purchases: PurchaseHistoryStore,
        private val recorder: PurchaseHistoryRecorder,
        private val aisleMemory: AisleMemoryStore,
        private val customItems: UserCustomItemStore,
        private val receipts: ReceiptSuggestionStore,
        private val linkPreviews: LinkPreviews,
        private val weather: WeatherStore,
        private val places: PlaceSearch,
        itemDeleteUndos: ItemDeleteUndoFactory,
        private val clock: Clock,
        private val deviceZone: DeviceZone,
        private val zoneChanges: DeviceZoneChanges,
        speech: SpeechRecognition,
        private val billsSource: ListBillsSource,
        prefs: PreferenceStore,
        /** Items' dates and their reminders (V2 A12). */
        internal val whenWhere: WhenWhere,
    ) : ViewModel() {
        /** What the list is for and, on "Kept for later", the list it might suggest (V2 A12). */
        internal val extras: ListExtras = ListExtras(store, repository, prefs) { auth.accountScope }

        @AssistedFactory
        public interface Factory {
            public fun create(listId: UUID): ListDetailViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val myUserId: String? = auth.currentUserId
        private val choices = MutableStateFlow(Choices())
        private val learned = MutableStateFlow<LearnedStoreLayout?>(null)
        private val added = MutableSharedFlow<UUID>(extraBufferCapacity = 1)
        private val toast = MutableStateFlow<ListToast?>(null)
        private var toastTimer: Job? = null
        private val linkToast = MutableStateFlow<UUID?>(null)
        private var linkToastTimer: Job? = null

        /** A screen reader is on: the link toast stays longer (iOS `voiceOverEnabled`), set by the screen. */
        private var screenReaderOn = false
        private val eventReplies = MutableStateFlow(EventReplyState())

        /** Server steps closing the screen doesn't cancel, as iOS's `Task`s outlive the view. */
        private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        /** Null until read. */
        private val list = MutableStateFlow<Stored?>(null)
        private val items = MutableStateFlow<List<ListItem>>(emptyList())
        private val itemsKey = MutableStateFlow<ListKey?>(null)
        private val photos = MutableStateFlow<Set<UUID>>(emptySet())
        private val remembered = MutableStateFlow<Map<String, String>>(emptyMap())

        /** The chips loaded once for this screen, and the ones retired since (lowercased). */
        private val chipPool = MutableStateFlow<List<QuickAddChip>>(emptyList())

        /** What the pool is built from, read once; it is rebuilt when the forecast's items change (iOS `rebuildChips`). */
        private class ChipInputs(
            val listType: ListType,
            val items: List<ListItem>,
            val learned: List<UserCustomItem>,
            val history: List<PurchaseRecord>,
        )

        private val chipInputs = MutableStateFlow<ChipInputs?>(null)

        /** The list's weather request (iOS `WeatherRequest.forList`), null without a place and an event. */
        private val weatherRequest: Flow<WeatherRequest?> =
            combine(list, zoneChanges.changes().onStart { emit(Unit) }) { stored, _ ->
                stored?.list?.let { WeatherRequest.forList(it, clock.instant(), deviceZone.current()) }
            }.distinctUntilChanged()

        private val weatherUi: Flow<WeatherUi?> =
            combine(
                list.map { it?.list }.distinctUntilChanged(),
                weatherRequest,
                weather.replies,
                weather.marks,
                settings.flow(AppSetting.TEMPERATURE_UNIT),
            ) { current, request, _, _, unit ->
                if (current == null || request == null) return@combine null
                val forecast = weather.forecast(request)
                val attribution = forecast?.attribution
                WeatherUi(
                    request,
                    EventPlace.effective(current)?.name.orEmpty(),
                    forecast,
                    weather.today(request),
                    attribution?.let { weather.mark(it, dark = false) },
                    attribution?.let { weather.mark(it, dark = true) },
                    unit.resolved(TemperaturePreference.prefersFahrenheit(Locale.getDefault(Locale.Category.FORMAT))),
                    updated = weather.updatedAt(request),
                )
            }.distinctUntilChanged()

        /**
         * A packing list with weather: its forecast items (iOS `PackingWeather.suggestions(for:)`), else null. Only once
         * Apple's mark has loaded, the strip's own condition: forecast-based chips never appear while the strip is hidden.
         */
        private val seasonalOverride: Flow<List<SuggestionBankItem>?> =
            combine(list.map { it?.list?.listType }.distinctUntilChanged(), weatherUi) { type, ui ->
                val marked = ui != null && (ui.lightMark != null || ui.darkMark != null)
                type?.let { PackingWeather.suggestions(it, ui?.forecast?.days.takeIf { marked }) }
            }.distinctUntilChanged()
        private val usedChips = MutableStateFlow<Set<String>>(emptySet())
        private val panel = MutableStateFlow(Panel())

        /** The pause before the stores are asked about the text typed (iOS `lookupTask`). */
        private var lookup: Job? = null

        /** "Added N items" (iOS `showVoiceConfirmation`) and the wait before it goes. */
        private val voiceAdded = MutableStateFlow<VoiceAdded?>(null)
        private var voiceAddedTimer: Job? = null
        private val voiceEvents = MutableSharedFlow<VoiceEvent>(extraBufferCapacity = 8)

        /** What dictation asks of the screen, as it happens. */
        public val voice: SharedFlow<VoiceEvent> = voiceEvents.asSharedFlow()

        private val linkEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

        /**
         * A pasted link became an item: the screen empties the bar, keeps the keyboard up and plays the success haptic
         * (iOS `addLinkItem`'s `HapticFeedback.notification(.success)` and `AddItemPanel.addLink`, ViewsListDetailView.swift:1767-1769,
         * :2424-2430).
         */
        public val linkAdded: SharedFlow<Unit> = linkEvents.asSharedFlow()

        /** "Forgotten something?" after a shake (iOS `shakeSuggestions` and `showShakeSuggest`), or none. */
        private val shakeSheet = MutableStateFlow<ShakeSuggest.Sheet?>(null)
        public val shake: StateFlow<ShakeSuggest.Sheet?> = shakeSheet.asStateFlow()

        /**
         * The add bar's dictation (iOS `AddItemPanel`'s `VoiceInputService`): once the mic records, the tip is never
         * shown again (iOS `tipShownCount = 6`).
         */
        private val dictation =
            Dictation(
                speech,
                addItems = ::addVoiceItems,
                onStarted = { viewModelScope.launch { settings.set(AppSetting.TIP_SHOWN_COUNT, MIC_TIP_RETIRED) } },
                onFailed = { voiceEvents.tryEmit(VoiceEvent.FAILED) },
                onNotAllowed = { voiceEvents.tryEmit(VoiceEvent.NOT_ALLOWED) },
                onCleared = { voiceEvents.tryEmit(VoiceEvent.CLEARED) },
            )

        /**
         * Item deletion with Undo (iOS `deleteWithUndo`): available while the list and the item are still here; the
         * deletion itself runs on the app's scope, so it finishes if the screen goes.
         */
        private val undo = itemDeleteUndos.create(viewModelScope, { currentList }, { items.value })

        /** Set while this screen holds the list's realtime channel. */
        private var subscribedListId: UUID? = null
        private var isShown = false

        /** The item rules as they are now for this person (§5.2): the list's rules, their role and admin flag, ticks awaiting the answer. */
        public val itemRules: StateFlow<ItemRulesUi> =
            combine(list, engine.membersState, engine.optimisticPendingTickIds) { stored, _, optimistic ->
                val current = stored?.list
                if (current == null || !current.isSharedRemotely) {
                    ItemRulesUi.OPEN
                } else {
                    ItemRulesUi(current.rules, engine.itemActor(current), optimistic, enforced = true)
                }
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ItemRulesUi.OPEN)

        init {
            // What the server accepted and did not apply (a removal, a tick, an add): said once, and the item is already back.
            viewModelScope.launch {
                engine.ruleRefusals.collect { refusal ->
                    if (refusal.listId == list.value?.list?.id) showToast(ListToast(ListToast.Kind.RULE_REFUSED, text = refusal.text))
                }
            }
            // Followed through Stop Sharing, which gives the list new ids: the screen stays on it, as iOS keeps the model.
            viewModelScope.launch { store.observeListFollowingRekeys(listId, scope, engine::rekeyedId).collect { list.value = Stored(it) } }
            val key = list.map { it?.list?.key }.distinctUntilChanged()
            viewModelScope.launch {
                key
                    .flatMapLatest { copy ->
                        copy?.let { store.observeItems(it).map { rows -> copy to rows } }
                            ?: flowOf(null to emptyList())
                    }.collect { (copy, rows) ->
                        // The rows first: the screen waits for the key, so it never shows one copy's rows as another's.
                        items.value = rows
                        itemsKey.value = copy
                    }
            }
            viewModelScope.launch {
                key.flatMapLatest { it?.let(store::observeItemIdsWithPhotos) ?: flowOf(emptySet()) }.collect { photos.value = it }
            }
            // Followed as it changes, so an emoji picked in Item Details shows on its row at once (iOS's is @Observable).
            viewModelScope.launch { rememberedEmoji.observe().collect { remembered.value = it } }
            // The learned route and the chip pool load once per screen, as iOS's `.task` does.
            viewModelScope.launch {
                val first = list.filterNotNull().first().list ?: return@launch
                learned.value = aisleMemory.learnedLayout(ShoppingTrip.storeName(first, null))
                if (isShown) subscribe(first)
            }
            // The mic tip counts the list's first five openings (iOS `.task`: `if tipShownCount <= 5 { tipShownCount += 1 }`).
            viewModelScope.launch {
                list.filterNotNull().first().list ?: return@launch
                val shown = settings[AppSetting.TIP_SHOWN_COUNT]
                if (shown <= MIC_TIP_OPENS) settings.set(AppSetting.TIP_SHOWN_COUNT, shown + 1)
            }
            viewModelScope.launch {
                val first = list.filterNotNull().first().list ?: return@launch
                val history = if (first.listType == ListType.GROCERY) purchases.all() else emptyList()
                chipInputs.value = ChipInputs(first.listType, store.items(first.key), customItems.forListType(first.listType), history)
            }
            // A packing list's forecast items stand in for the month's seasonal ones, in the chips and the More sheet (iOS
            // `weatherChipOverride`, `.onChange(of: weatherChipOverride?.map(\.name))`, ViewsListDetailView.swift).
            viewModelScope.launch {
                combine(chipInputs.filterNotNull(), seasonalOverride) { inputs, override ->
                    AddPanel.chipPool(inputs.listType, inputs.items, inputs.learned, inputs.history, month(), override)
                }.collect { chipPool.value = it }
            }
            // The cached icons of the links on the list (iOS `.task(id: Set(list.items.compactMap(\.link)))`,
            // ViewsListDetailView.swift `detailScreen`): read from disk, never the network.
            viewModelScope.launch {
                items
                    .map { rows -> rows.mapNotNullTo(HashSet()) { it.link } }
                    .distinctUntilChanged()
                    .collect { links -> linkPreviews.prime(links) }
            }
            // A pending item a collaborator deleted first: the toast goes (iOS's didSave check), nothing more to do.
            viewModelScope.launch {
                combine(items, undo.pending) { rows, pending -> pending?.takeIf { p -> rows.none { it.id == p.id } } }
                    .filterNotNull()
                    .collect { undo.commit() }
            }
        }

        private val people =
            combine(store.householdMembers(), engine.members, engine.shoppers) { household, members, shoppers ->
                val listMembers = members[listId].orEmpty()
                People(
                    household = household,
                    members = listMembers.map { ListMember(it.userId, it.role, it.displayName) },
                    shoppers = shoppers[listId].orEmpty(),
                    alertsMuted = listMembers.any { it.userId.lowercase() == myUserId?.lowercase() && it.alertsMuted == true },
                )
            }

        /** What this list's linked rows add to its budget ([SameItem.linkedAmounts]). */
        private val linkedAmounts: Flow<Map<UUID, Double?>> =
            combine(itemsKey, store.visibleItems(scope)) { key, all -> key?.let { SameItem.linkedAmounts(all, it) }.orEmpty() }
                .distinctUntilChanged()

        /**
         * The list's content, made again only when what it's made of changes ([ContentInputs]): the screen's other
         * changes (a toast, a preview, the weather, a keystroke in Find a Place) keep the same content, so its rows
         * stay as they are.
         */
        private val shown: StateFlow<Shown?> =
            combine(
                combine(list, items, itemsKey, undo.pending, linkedAmounts, ::Read),
                choices,
                learned,
                people,
            ) { read, chosen, route, everyone ->
                ContentInputs(read, chosen.sortOrder, chosen.filter, route, everyone)
            }.distinctUntilChanged()
                .map { inputs -> engine.myDisplayNameIfLoaded.let { name -> Shown(inputs, name, content(inputs, name)) } }
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /** The screen's content for [inputs] and the user's [myName]: none until the list's items are read, and once it has gone. */
        private fun content(
            inputs: ContentInputs,
            myName: String?,
        ): ListDetailContent? {
            val read = inputs.read
            val current = read.stored?.list
            // A list whose items haven't been read yet isn't drawn: it would flash "empty", with a template's Start
            // List off, before its items arrive.
            if (current == null || read.itemsKey != current.key) return null
            val everyone = inputs.people
            return ListDetailContent
                .of(
                    current,
                    read.items.filter { item -> item.id != read.pending?.id },
                    inputs.sortOrder,
                    inputs.filter,
                    inputs.learned,
                    everyone.members.takeIf { current.isSharedRemotely }.orEmpty(),
                    everyone.household,
                    myUserId,
                    myName,
                    everyone.shoppers,
                    read.amounts,
                ).copy(clearAllowed = !current.isSharedRemotely || ItemRules.canClearAny(engine.itemActor(current), current.rules))
        }

        public val state: StateFlow<ListDetailState> =
            combine(
                shown.filterNotNull(),
                photos,
                choices,
                combine(
                    combine(
                        engine.recentlyChangedItemIds,
                        settings.flow(AppSetting.CURRENCY_CODE),
                        remembered,
                        toast,
                        eventReplies,
                        ::Live,
                    ),
                    linkPreviews.previews,
                    settings.flow(AppSetting.CROSS_OUT_GESTURE),
                    weatherUi,
                    // Find on Map follows sign-in and the gate's expiry, not just the next time something else changes.
                    combine(places.state, places.availability, linkToast, ::Triple),
                ) { live, previews, gesture, forecast, (place, available, linked) ->
                    live.copy(
                        linkToast = linked,
                        linkPreviews = previews,
                        crossOutGesture = gesture,
                        weather = forecast,
                        placeSearch = place,
                        canFindPlace = available,
                    )
                },
            ) { made, photoIds, chosen, live ->
                val read = made.inputs.read
                val current = read.stored?.list
                val pending = read.pending
                val itemsRead = current != null && read.itemsKey == current.key
                // The engine learns the user's name without a flow to say so: read on each change, as it always was, a
                // newer one makes the content again.
                val myName = engine.myDisplayNameIfLoaded
                ListDetailState(
                    loaded = read.stored != null && (current == null || itemsRead),
                    content = if (myName == made.myName) made.content else content(made.inputs, myName),
                    isGone = read.stored != null && current == null,
                    isCollectedExpanded = chosen.isCollectedExpanded,
                    isReordering = chosen.isReordering && chosen.sortOrder == ItemSortOrder.CATEGORY && current?.isSharedViewer == false,
                    recentlyChanged = live.recentlyChanged,
                    itemIdsWithPhotos = photoIds,
                    currencyCode = live.currencyCode,
                    rememberedEmoji = live.rememberedEmoji,
                    pendingDelete = pending,
                    toast = live.toast,
                    linkToastItem =
                        live.linkToast?.takeIf { pending == null }?.let { id -> read.items.firstOrNull { it.id == id } },
                    alertsMuted = made.inputs.people.alertsMuted,
                    eventReplies = live.event.replies,
                    eventReplyFailed = live.event.failed,
                    linkPreviews = live.linkPreviews,
                    crossOutGesture = live.crossOutGesture,
                    weather = live.weather,
                    placeSearch = live.placeSearch,
                    canFindPlace = live.canFindPlace,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ListDetailState.LOADING)

        init {
            // A chores list cheers whoever has just finished every job given to them, whoever ticked the last one (iOS
            // `onChange` of `ListAssignments.finished`, ViewsListDetailView.swift:318-322): from the list as first shown,
            // so what was already done when the screen opened isn't cheered. Checked as the content changes, not on each
            // toast or keystroke.
            viewModelScope.launch {
                var finished: Set<String>? = null
                shown.mapNotNull { it?.content }.collect { content ->
                    val now = ChoresCelebration.finished(content)
                    val before = finished
                    finished = now
                    if (before == null || before == now) return@collect
                    val person = ChoresCelebration.justFinished(before, now, content.people) ?: return@collect
                    showToast(
                        if (person.isMe) {
                            ListToast(
                                ListToast.Kind.CHORES_DONE_MINE,
                            )
                        } else {
                            ListToast(ListToast.Kind.CHORES_DONE, personName = person.name)
                        },
                    )
                }
            }
        }

        init {
            // Who's coming, for the card (iOS `.task(id: list.isSharedRemotely && list.eventDate != nil)`,
            // ViewsListDetailView.swift:366-370): read when the screen opens on a shared list with an event, and again
            // when it becomes one.
            viewModelScope.launch {
                list
                    .mapNotNull { it?.list }
                    .map { it.isSharedRemotely && it.eventDate != null }
                    .distinctUntilChanged()
                    .collect { loadEventReplies(forSheet = false) }
            }
        }

        /**
         * The shared list's activity feed (iOS `activityByList`): its newest 50 entries in iOS's words, read as its
         * channel opens and added to live; empty for a personal list. More ▸ Activity shows it.
         */
        public val activity: StateFlow<List<ActivityEntry>> =
            combine(
                list
                    .map {
                        it
                            ?.list
                            ?.takeIf { shared ->
                                shared.isSharedRemotely
                            }?.id
                    }.distinctUntilChanged(),
                engine.activity,
            ) { id, feeds ->
                id?.let { feeds[it] }.orEmpty()
            }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

        /** The items as the person sees them: all of the list's but the one waiting out its Undo window. */
        private val shownItems =
            combine(items, undo.pending) { rows, pending -> if (pending == null) rows else rows.filter { it.id != pending.id } }

        private val moreSections =
            list
                .map { it?.list?.listType }
                .distinctUntilChanged()
                .flatMapLatest { type ->
                    type?.let {
                        combine(customItems.observeForListType(it), seasonalOverride) { learned, override ->
                            SuggestionBank.allItems(type, learned, month(), override)
                        }
                    } ?: flowOf(emptyList())
                }

        public val addPanel: StateFlow<AddPanelState> =
            combine(
                panel,
                combine(chipPool, shownItems, usedChips, AddPanel::visibleChips),
                moreSections,
                settings.flow(AppSetting.SMART_SUGGESTIONS),
                combine(dictation.state, voiceAdded, settings.flow(AppSetting.TIP_SHOWN_COUNT), ::Voice),
            ) { typed, chips, sections, smart, voice ->
                AddPanelState(
                    chips = chips,
                    tappedChips = typed.tapped,
                    suggestions = typed.suggestions,
                    liveEmoji = typed.liveEmoji,
                    quantitySuggestion = typed.quantity,
                    receiptVariants = typed.variants,
                    boughtTogether = typed.boughtTogether,
                    moreSections = sections,
                    smartSuggestions = smart,
                    isRecording = voice.dictation.isRecording,
                    transcript = voice.dictation.transcript,
                    voiceAdded = voice.added,
                    showsMicTip = voice.tipShownCount <= MIC_TIP_OPENS,
                    addingLink = typed.addingLink,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, AddPanelState())

        /** Each item the add panel adds, so the list can scroll it into view (iOS `lastAddedID`). */
        public val addedItems: SharedFlow<UUID> = added.asSharedFlow()

        private val currentList: ClearList? get() = list.value?.list

        /** This month in the person's calendar (iOS `Calendar.current.component(.month, from: .now)`). */
        private fun month(): Int = clock.instant().atZone(deviceZone.current()).monthValue

        // Showing (iOS onAppear / onDisappear)

        /** The screen is on show: a shared list opens its channel and reconciles (balanced by [hidden]). */
        public fun shown() {
            isShown = true
            currentList?.let(::subscribe)
        }

        /**
         * The screen has gone (pushed over or closed): a waiting delete goes ahead, dictation stops (adding what it heard),
         * and the channel is released.
         */
        public fun hidden() {
            isShown = false
            hideLinkToast()
            undo.commit()
            dictation.stop()
            lookup?.cancel()
            subscribedListId?.let(engine::unsubscribe)
            subscribedListId = null
        }

        private fun subscribe(list: ClearList) {
            if (subscribedListId != null) return
            subscribedListId = list.id
            engine.subscribe(list)
        }

        override fun onCleared() {
            hidden()
        }

        /** Shows [message] for 2.5 s; a newer one replaces it and restarts the wait (iOS `showTemplateToast`). */
        private fun showToast(message: ListToast) {
            hideLinkToast()
            toast.value = message
            toastTimer?.cancel()
            toastTimer =
                viewModelScope.launch {
                    delay(MESSAGE_TOAST_MILLIS)
                    toast.value = null
                }
        }

        // The screen's choices

        public fun setSortOrder(order: ItemSortOrder) {
            // Leaving category order ends edit mode (iOS `onChange(of: sortOrder)`).
            choices.value =
                choices.value.copy(sortOrder = order, isReordering = choices.value.isReordering && order == ItemSortOrder.CATEGORY)
        }

        public fun setFilter(filter: PersonFilter) {
            choices.value = choices.value.copy(filter = filter)
        }

        public fun setCollectedExpanded(expanded: Boolean) {
            choices.value = choices.value.copy(isCollectedExpanded = expanded)
        }

        /** "Reorder Items" (category order, someone who can edit) and "Done". */
        public fun setReordering(reordering: Boolean) {
            val chosen = choices.value
            val offered = chosen.sortOrder == ItemSortOrder.CATEGORY && currentList?.isSharedViewer == false
            choices.value = chosen.copy(isReordering = reordering && offered)
        }

        // Writes

        /**
         * Ticks or unticks an item (iOS `toggleCheck`): on a shared list it records who ticked it; on an everyday
         * grocery list ticking records a purchase and unticking takes it back.
         */
        public fun toggle(itemId: UUID) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            viewModelScope.launch {
                val item = repository.toggle(list, itemId) ?: return@launch
                if (ListAdd.recordsPurchases(list)) recorder.toggled(list, item)
            }
        }

        /**
         * Crosses an item out or restores it (iOS `toggleCrossOut`, Settings ▸ Lists ▸ Cross Out With): never a collected
         * item or on a view-only copy; on a shared list it records who crossed it out. No purchase is recorded.
         */
        public fun toggleCrossOut(itemId: UUID) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            viewModelScope.launch { repository.toggleCrossedOut(list, itemId) }
        }

        /** A drag within an aisle (iOS `moveItems`): only in category order, from the ids the person saw. */
        public fun reorder(
            category: AisleCategory,
            renderedIds: List<UUID>,
            from: Int,
            to: Int,
        ) {
            val list = currentList ?: return
            if (choices.value.sortOrder != ItemSortOrder.CATEGORY) return
            viewModelScope.launch { repository.reorder(list, category, renderedIds, setOf(from), to) }
        }

        /**
         * Clear Collected: every ticked item goes (not on a template or a viewer's copy), and the group closes. A
         * deleted item waiting out its Undo window is deleted first (iOS `clearCollected`).
         */
        public fun clearCollected() {
            val content = state.value.content ?: return
            if (!content.offersClearInCollected) return
            undo.commit()
            choices.value = choices.value.copy(isCollectedExpanded = false)
            viewModelScope.launch { repository.clearCollected(content.list) }
        }

        /** "Save" in Set Budget: a positive amount sets the budget, anything else removes it (iOS `CurrencyFormat.parseInput`). */
        public fun saveBudget(
            text: String,
            locale: Locale = Locale.getDefault(),
        ) {
            val value = CurrencyFormat.parseInput(text, locale)
            setBudget(value?.takeIf { it > 0 })
        }

        /** "Remove Budget". */
        public fun removeBudget(): Unit = setBudget(null)

        /** More ▸ Rename's Save (iOS `showRename`): trimmed; a blank name changes nothing. Not on a view-only copy. */
        public fun renameList(name: String) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            viewModelScope.launch { repository.rename(list, name) }
        }

        private fun setBudget(budget: Double?) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            viewModelScope.launch { repository.editList(list) { it.copy(budget = budget) } }
        }

        // Icon & Colour (iOS `ListLookSheet`, ViewsComponentsListKinds.swift:249-334)

        /**
         * A kind picked: the list's emoji becomes the kind's (its type stays as it is) and the list is marked updated; a
         * shared list's members get the new emoji. Not on a view-only copy. The write finishes even if the screen goes.
         */
        public fun setKind(kind: ListKind) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            work.launch { repository.editList(list) { it.copy(emoji = kind.emoji) } }
        }

        /** A colour picked: the list's accent, as [setKind] writes the emoji. */
        public fun setColour(hex: String) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            work.launch { repository.editList(list) { it.copy(accentColorHex = hex) } }
        }

        // Templates (iOS `moreMenu`'s last section, ViewsListDetailView.swift:1038-1050)

        /**
         * "Save Copy as Template" (iOS `ListTemplates.saveAsTemplate`): a new template copied from the list and its
         * items, then "Saved {name} as a template" for 2.5 s, a newer one restarting the wait (iOS
         * `showTemplateToast`). Not on a template or an empty list, which the menu doesn't offer it for; a view-only
         * copy can be saved, as on iOS.
         */
        public fun saveCopyAsTemplate() {
            val content = state.value.content ?: return
            if (content.list.isTemplate || content.isEmpty) return
            viewModelScope.launch {
                repository.saveAsTemplate(content.list) ?: return@launch
                showToast(ListToast(ListToast.Kind.TEMPLATE_SAVED, content.list.name))
            }
        }

        /**
         * More ▸ "Make This a Trip" (iOS `makeTrip`, ViewsListDetailView.swift:1400-1406): the list's layout becomes an
         * itinerary and its items Ideas. True when it changed (the screen plays the success haptic); the shell then shows
         * the list as a trip.
         */
        public suspend fun makeTrip(): Boolean {
            val list = currentList ?: return false
            return trips.makeTrip(list) != null
        }

        // Alerts (iOS `setAlertsMuted`, ViewsListDetailView.swift:1414-1431)

        /**
         * More ▸ "Mute Alerts" / "Unmute Alerts" on a shared list (any member, a viewer too): asks the server, reads the
         * members again, then says "Alerts muted for this list" or "Alerts back on for this list"; when the server
         * couldn't be asked, "Couldn't change alerts. Check your connection." The request finishes even if the screen
         * goes.
         */
        public fun setAlertsMuted(muted: Boolean) {
            val list = currentList?.takeIf { it.isSharedRemotely } ?: return
            work.launch {
                val answer =
                    try {
                        engine.setAlertsMuted(list.id, muted)
                        if (muted) ListToast.Kind.ALERTS_MUTED else ListToast.Kind.ALERTS_ON
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        ListToast.Kind.ALERTS_FAILED
                    }
                showToast(ListToast(answer))
            }
        }

        // Schedule & Reminders (iOS `ListScheduleSheet`, ViewsListScheduleSheet.swift)

        /**
         * A change in Schedule & Reminders (iOS's bindings to the list, then `apply`): [change] gets the list as stored
         * now and the time, and its result is written, marking the list updated; the list's notices follow it (and its
         * due items' are untouched). Not on a view-only copy or a template, which More doesn't offer it for. The write
         * finishes even if the screen closes at once.
         */
        public fun editSchedule(change: (list: ClearList, now: Instant) -> ClearList) {
            val list = writableContent()?.list?.takeIf { !it.isTemplate } ?: return
            work.launch { repository.editList(list) { stored -> change(stored, clock.instant()) } }
        }

        // The event (iOS `ListEventSheet` and its replies, ViewsListEventSheet.swift)

        /**
         * The Event sheet is showing (iOS its `.task { await loadReplies() }`): a shared list's replies are read again,
         * and the sheet starts without the last failure, as iOS's `replyFailed` starts false.
         */
        public fun eventShown() {
            eventReplies.update { it.copy(failed = false) }
            viewModelScope.launch { loadEventReplies(forSheet = true) }
        }

        /**
         * A shared list's replies, when there's an event to reply to (or, from the sheet, whatever it has); a read that
         * fails leaves the last ones, as iOS's `try?` does.
         */
        private suspend fun loadEventReplies(forSheet: Boolean) {
            val shared = currentList?.takeIf { it.isSharedRemotely } ?: return
            if (!forSheet && shared.eventDate == null && shared.eventPlace == null) return
            val loaded =
                try {
                    engine.fetchRsvps(shared.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return
                }
            if (currentList?.id == shared.id) eventReplies.update { it.copy(replies = loaded) }
        }

        /**
         * Done (or Remove Event Details) in the Event sheet (iOS `save()`): the date while the switch is on and the place
         * trimmed, written only when they changed, and not on a view-only copy. The write finishes even if the screen
         * closes at once, as iOS's model write is done when Done returns.
         */
        public fun saveEvent(form: EventForm) {
            val list = currentList?.takeIf { !it.isSharedViewer } ?: return
            val details = form.changes(list) ?: return
            work.launch { repository.setEvent(list, details.date, details.end, details.place, details.structured) }
        }

        // Places and weather (holiday plan M4; iOS `PlaceSearchView`, `WeatherStrip` and `WeatherDaySheet`)

        /** Find a Place's text changed (iOS `search.query`): searched after the pause, through `places`. */
        public fun placeQuery(text: String) {
            places.setQuery(text)
        }

        /** The tapped suggestion's place, or null (the page says why); iOS `search.resolve`. */
        public suspend fun resolvePlace(suggestion: PlaceSearch.Suggestion): Place? = places.resolve(suggestion)

        /** The strip (or its hidden loader) is on screen for [request] in this appearance: the forecast, then Apple's mark. */
        public suspend fun loadWeather(
            request: WeatherRequest,
            dark: Boolean,
        ) {
            weather.load(request)
            weather.forecast(request)?.attribution?.let { weather.loadMark(it, dark) }
        }

        /** One forecast day's hours for the day sheet, or null when they can't be had now. */
        public suspend fun weatherHours(
            request: WeatherRequest,
            date: String,
        ): List<WeatherHour>? = weather.hours(request, date)

        /**
         * "Your Reply" on a shared list (iOS `reply(_:)`): shown at once, then sent; if it couldn't be saved the user's
         * reply goes back to what it was and the sheet says so. Nothing without an account on the list to reply as. The
         * request finishes even if the screen goes.
         */
        public fun replyToEvent(status: RsvpStatus?) {
            val content = state.value.content?.takeIf { it.list.isSharedRemotely } ?: return
            val me = content.people.firstOrNull { it.isMe }?.userId ?: return
            val previous = eventReplies.value.replies[me]
            val shown = EventReplies.replying(content.people, eventReplies.value.replies, status) ?: return
            eventReplies.update { it.copy(replies = shown) }
            work.launch {
                try {
                    engine.setRsvp(content.list.id, status)
                    eventReplies.update { it.copy(failed = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    eventReplies.update {
                        it.copy(replies = if (previous == null) it.replies - me else it.replies + (me to previous), failed = true)
                    }
                }
            }
        }

        // Who's getting what (iOS `assign`, `applyAssignments` and the alerts, ViewsListDetailView.swift:374-400, 1467-1493)

        /** Gives an item to [person], or to nobody with null (the row's person button and its long-press menu). */
        public fun assign(
            itemId: UUID,
            person: AssignablePerson?,
        ) {
            val list = writableContent()?.list ?: return
            viewModelScope.launch { repository.assign(list, itemId, person) }
        }

        /**
         * "Add" in the Someone Else alert (iOS `ListAssignments.addPerson`): the person of that name (ignoring case) if
         * the list has one, else a new household member in the first colour nobody has; then the item is theirs.
         * Nothing for a blank name or a view-only copy: false, so the screen plays no haptic.
         */
        public fun assignToSomeoneElse(
            itemId: UUID,
            name: String,
        ): Boolean {
            val content = writableContent() ?: return false
            val added = ListAssignments.addPerson(name, content.people) ?: return false
            viewModelScope.launch {
                added.newMember?.let { store.saveHouseholdMember(it.copy(createdAt = clock.instant())) }
                repository.assign(content.list, itemId, added.person)
            }
            return true
        }

        /** "Clear" in "Clear Who's Getting What?": every item goes back to nobody; the items stay. Not on a template. */
        public fun clearAssignments() {
            val content = writableContent()?.takeIf { it.offersClearAssignments } ?: return
            viewModelScope.launch { repository.assignAll(content.list, content.items.associate { it.id to null }) }
        }

        // Share Out and Take Turns (iOS `ShareOutSheet`, `takeTurns`, ViewsListDetailView.swift:371-373, 1018-1029, 1494-1497)

        /**
         * "Share Out N Items" (iOS `ShareOutSheet.onShareOut`, then `applyAssignments`): each item [plan] names goes to
         * its person. Only the items it changes are written, each sent with no feed entry, and a member handed one hears
         * of it once the `given` pause is over. Nothing on a view-only copy or a template, which More doesn't offer it
         * for; the sheet closes either way.
         */
        public fun shareOut(plan: Map<UUID, AssignablePerson>) {
            val content = writableContent()?.takeIf { it.offersShareOut } ?: return
            if (plan.isEmpty()) return
            viewModelScope.launch { repository.assignAll(content.list, plan) }
        }

        /**
         * "Add" in Share Out's Add Someone (iOS `ListAssignments.addPerson`): someone without the app joins the household
         * in the first colour nobody has, and so the sheet's people, helping; a name already there (ignoring case) or a
         * blank one adds nobody. Nothing is given to them yet.
         */
        public fun addPerson(name: String) {
            val content = writableContent() ?: return
            val member = ListAssignments.addPerson(name, content.people)?.newMember ?: return
            viewModelScope.launch { store.saveHouseholdMember(member.copy(createdAt = clock.instant())) }
        }

        /**
         * More ▸ "Take Turns" (iOS `takeTurns`): everyone's items, collected ones too, move on to the next person who has
         * any, the last back to the first, then "Everyone's moved on to the next person's items" for 2.5 s with the
         * success haptic. Offered once two or more people have items (iOS `ListAssignments.takeTurns`).
         */
        public fun takeTurns() {
            val content = writableContent() ?: return
            val plan = content.takeTurnsPlan ?: return
            viewModelScope.launch { repository.assignAll(content.list, plan) }
            showToast(ListToast(ListToast.Kind.TOOK_TURNS))
        }

        // Adding (iOS `insertItem`, `addItem`, `addOrIncrement`)

        /** The list as the screen shows it, when items can be added to it. */
        private fun writableContent(): ListDetailContent? = state.value.content?.takeIf { !it.isReadOnly }

        /** Added while looking at one person's items: it's theirs too (iOS `activeFilter`). */
        private fun filteredPerson(content: ListDetailContent): AssignablePerson? =
            (content.filter as? PersonFilter.Person)?.let { filter -> content.people.firstOrNull { it.id == filter.key } }

        /**
         * The one way the screen inserts an item (iOS `insertItem`): the person's remembered emoji for the name, the
         * given aisle else the catalog's, the given amount else the remembered one (with Smart Quantity Suggestions
         * on), placed last, and given to the person the list is filtered to, and carrying [link] when it's for one. Only the
         * add panel's own adds [learns] the name for "Your Items"; chips, the More sheet, Bulk Add and frequently bought
         * together don't.
         */
        private suspend fun insert(
            content: ListDetailContent,
            name: String,
            category: AisleCategory? = null,
            amount: AmountDefault? = null,
            learns: Boolean = false,
            link: String? = null,
            linkPrice: LinkPriceBaseline? = null,
        ): ListItem? {
            val emoji = rememberedEmoji.remembered().also { remembered.value = it }
            val history = purchases.records(name)
            val smart = settings[AppSetting.SMART_SUGGESTIONS]
            val now = clock.instant()
            val person = filteredPerson(content)
            val item =
                repository
                    .addItems(content.list) { current, stored ->
                        listOfNotNull(
                            ListAdd.newItem(name, current, stored, emoji, history, smart, category, amount, person, now)?.let {
                                if (link == null) it else it.copy(link = link, linkPrice = linkPrice)
                            },
                        )
                    }.firstOrNull() ?: return null
            added.tryEmit(item.id)
            if (learns) customItems.learn(item.name, item.emoji, item.category, content.list.listType, now)
            return item
        }

        /**
         * An add from the panel (iOS `AddItemPanel.onAdd`): the typed text, an autocomplete suggestion with its
         * aisle, the usual amount or a receipt name. It learns the name for "Your Items" and, on a grocery list,
         * offers what's often bought with it. False, adding nothing, for a blank name or a view-only list (the text
         * is then kept).
         */
        public fun addItem(
            name: String,
            category: AisleCategory? = null,
            amount: AmountDefault? = null,
        ): Boolean {
            val content = writableContent() ?: return false
            if (name.isBlank()) return false
            // A whole https link, with no aisle or amount chosen, is a link item (iOS `AddItemPanel.add`, :2406-2409): the
            // bar waits for it and clears itself ([linkAdded]), so nothing is "added" yet.
            if (category == null && amount == null) {
                LinkUrl.pastedLink(name)?.let { link ->
                    addLink(link)
                    return false
                }
            }
            viewModelScope.launch {
                val item = insert(content, name, category, amount, learns = true) ?: return@launch
                offerBoughtTogether(content.list, item)
            }
            return true
        }

        /**
         * The add bar's submit (F3 §1; iOS `AddItemPanel.submit`): an amount typed with the name ("2 milk", "500g mince",
         * "milk x2") becomes the item's quantity ([TypedAmount]), except on to-do lists; a whole link stays a link
         * item. False, adding nothing, as for [addItem].
         */
        public fun addTyped(text: String): Boolean {
            val list = writableContent()?.list ?: return false
            val typed = if (TypedAmount.applies(list.listType) && LinkUrl.pastedLink(text) == null) TypedAmount.parse(text) else null
            return if (typed != null) addItem(typed.name, amount = AmountDefault(typed.quantity, typed.unit)) else addItem(text)
        }

        /**
         * A whole https link typed or pasted into the add bar (iOS `AddItemPanel.addLink`, ViewsListDetailView.swift:2793-2806):
         * the bar waits (up to 3 s) for the page's title, then the item is added ([addLinkItem]) and [linkAdded] fires.
         * Ignored while another link waits, and on a view-only list.
         */
        public fun addLink(link: String) {
            val content = writableContent() ?: return
            if (panel.value.addingLink) return
            panel.update { it.copy(addingLink = true) }
            viewModelScope.launch {
                val added =
                    try {
                        addLinkItem(content, link)
                    } finally {
                        panel.update { it.copy(addingLink = false) }
                    }
                if (added) linkEvents.tryEmit(Unit)
            }
        }

        /**
         * Adds an item for a pasted link, named after the page title when it arrives within 3 s, else after the host (a title
         * that comes later renames it while the name is untouched). The name isn't learnt for "Your Items". False when
         * nothing was added (iOS `addLinkItem`, ViewsListDetailView.swift:1753-1785).
         */
        private suspend fun addLinkItem(
            content: ListDetailContent,
            link: String,
        ): Boolean {
            val host = LinkUrl.displayHost(link) ?: link
            val preview = linkPreviews.within(link, LINK_TITLE_WAIT)
            // A price read within the preview cache's freshness is the price "when added" (M9e §2.4 rule 1; iOS `addLinkItem`).
            val baseline =
                LinkPriceRules.toSave(
                    preview?.price?.amountMinor,
                    preview?.price?.currency,
                    link,
                    linkPreviews.fetchedAt(link),
                    clock.instant(),
                    existing = null,
                    itemLink = link,
                    isEditable = true,
                )
            val item =
                insert(content, LinkItemNaming.name(preview?.title, host), learns = false, link = link, linkPrice = baseline)
                    ?: return false
            showLinkToast(item)
            if (preview == null) {
                work.launch {
                    val late = linkPreviews.load(link).await()

                    // The late name and the late price are independent: a rename the person made leaves no late name, and the
                    // price is still saved (M9e §2.4 rule 1; iOS `LinkPriceRules.lateEdits`).
                    fun edits(stored: ListItem) =
                        LinkPriceRules.lateEdits(
                            stored.name,
                            host,
                            stored.link,
                            link,
                            late?.title,
                            late?.price?.amountMinor,
                            late?.price?.currency,
                            linkPreviews.fetchedAt(link),
                            clock.instant(),
                            stored.linkPrice,
                            isEditable = true,
                        )
                    // Nothing is saved (no row write, no queued upsert) unless the name or the price is to change.
                    val current = store.items(content.list.key).firstOrNull { it.id == item.id } ?: return@launch
                    if (edits(current).let { it.name == null && it.baseline == null }) return@launch
                    // One write, one push.
                    repository.editItem(content.list, item.id) { latest ->
                        // Re-checked against the row as stored now, which may have changed since it was read.
                        val now = edits(latest)
                        latest.copy(name = now.name ?: latest.name, linkPrice = now.baseline ?: latest.linkPrice)
                    }
                }
            }
            return true
        }

        /**
         * Offers to rename the item just named from its link; a newer toast replaces it, so a delete waiting out its Undo
         * goes ahead and the template toast clears first (iOS `showLinkToast`, ViewsListDetailView.swift:1812-1825). The
         * last of several links added at once is the one named.
         */
        private fun showLinkToast(item: ListItem) {
            undo.commit()
            toastTimer?.cancel()
            toast.value = null
            linkToast.value = item.id
            linkToastTimer?.cancel()
            val millis = (LinkItemNaming.toastSeconds(voiceOver = screenReaderOn) * MILLIS_PER_SECOND).toLong()
            linkToastTimer =
                viewModelScope.launch {
                    delay(millis)
                    hideLinkToast()
                }
        }

        private fun hideLinkToast() {
            linkToastTimer?.cancel()
            linkToastTimer = null
            linkToast.value = null
        }

        /** The screen reader (TalkBack and other touch-exploration services) is on or off: the link toast's time on screen. */
        public fun setScreenReaderOn(on: Boolean) {
            screenReaderOn = on
        }

        /**
         * The toast's Rename or the menu's: hides the toast; true when Item Details should open for [item] with its name
         * selected. False on a view-only list or once the item has gone (iOS `rename`, ViewsListDetailView.swift:1834-1839).
         */
        public fun rename(item: ListItem): Boolean {
            val content = state.value.content ?: return false
            if (content.isReadOnly || content.items.none { it.id == item.id }) return false
            hideLinkToast()
            return true
        }

        /**
         * A product the barcode scanner found (iOS `addItem(name: result.name, category: result.category)`): added with
         * its name and Open Food Facts' aisle (the person's remembered emoji, the usual amount), not learnt for "Your
         * Items", and on a grocery list what's often bought with it is offered. False for a view-only list.
         */
        public fun addScanned(product: BarcodeProduct): Boolean {
            val content = writableContent() ?: return false
            if (product.name.isBlank()) return false
            viewModelScope.launch {
                val item = insert(content, product.name, product.category) ?: return@launch
                offerBoughtTogether(content.list, item)
            }
            return true
        }

        /** A "From receipts:" name: added like typed text, and the strip goes. */
        public fun addReceiptVariant(name: String): Boolean = addItem(name).also { panel.update { it.copy(variants = emptyList()) } }

        /** After an add on a grocery list (iOS `addItem`): items often on the same receipts, unless already on the list. */
        private suspend fun offerBoughtTogether(
            list: ClearList,
            item: ListItem,
        ) {
            if (list.listType != ListType.GROCERY) return
            val now = clock.instant()
            val zone = deviceZone.current()
            val start = now.atZone(zone).minusDays(AddPanel.BOUGHT_TOGETHER_LOOKBACK_DAYS).toInstant()
            val pending = undo.pending.value?.id
            val names = store.items(list.key).filter { it.id != pending }.map { it.name }
            val suggestions = BoughtTogether.afterAdding(item.name, names, receipts.receiptsBetween(start, now), now, zone)
            panel.update { it.copy(boughtTogether = AddPanel.offerAfterAdding(it.boughtTogether, item.name, suggestions)) }
        }

        /** A frequently-bought-together chip: it leaves the strip and is added, which may offer the next ones. */
        public fun addBoughtTogether(suggestion: BoughtTogether.Suggestion): Boolean {
            val content = writableContent() ?: return false
            panel.update { it.copy(boughtTogether = AddPanel.offerWithout(it.boughtTogether, suggestion)) }
            viewModelScope.launch {
                val item = insert(content, suggestion.name) ?: return@launch
                offerBoughtTogether(content.list, item)
            }
            return true
        }

        /** ✕ on the strip. */
        public fun dismissBoughtTogether() {
            panel.update { it.copy(boughtTogether = null) }
        }

        /**
         * A chip or a More row (iOS `addOrIncrement`): one more of the item still to get with that name, else a new
         * item in the chip's aisle. A collected one is left alone.
         */
        private fun addOrIncrement(
            content: ListDetailContent,
            name: String,
            category: AisleCategory,
        ) {
            viewModelScope.launch {
                val pending = undo.pending.value?.id
                val existing = ListAdd.incrementTarget(name, items.value.filter { it.id != pending })
                if (existing != null) repository.bump(content.list, existing.id) else insert(content, name, category)
            }
        }

        /**
         * A Quick Add chip (iOS `quickAdd(chip:)`): adds or bumps it, ticks it for 0.75 s, then retires it so the
         * next chip slides in. A second tap while it's ticked does nothing.
         */
        public fun quickAdd(chip: QuickAddChip) {
            val content = writableContent() ?: return
            if (chip.name in panel.value.tapped) return
            addOrIncrement(content, chip.name, chip.category)
            panel.update { it.copy(tapped = it.tapped + chip.name) }
            viewModelScope.launch {
                delay(AddPanel.CHIP_RETIRE_DELAY)
                panel.update { it.copy(tapped = it.tapped - chip.name) }
                usedChips.update { it + chip.name.lowercase() }
            }
        }

        /** A row of the More sheet (iOS `quickAddFromBank`). */
        public fun addFromBank(item: SuggestionBankItem) {
            val content = writableContent() ?: return
            addOrIncrement(content, item.name, item.category)
        }

        /** Bulk Add's "Add N" (iOS `processBulkAdd`): each name chosen, in order. */
        public fun addBulk(names: List<String>) {
            val content = writableContent() ?: return
            viewModelScope.launch { for (name in names) insert(content, name) }
        }

        // Typing (iOS `AddItemPanel.textChanged`)

        /**
         * The add bar's text went from [old] to [new]. A paste of several items (two or more lines, or three or more
         * comma-separated parts, arriving in one go) returns their names: the screen clears the bar and opens Bulk
         * Add. Otherwise the panel offers autocomplete and the remembered emoji at once, and after a pause the usual
         * amount and, on grocery lists, receipt names. Any text sends frequently bought together away.
         */
        public fun typed(
            old: String,
            new: String,
        ): List<String>? {
            lookup?.cancel()
            val content = state.value.content
            if (new.isNotEmpty()) panel.update { it.copy(boughtTogether = null) }
            val typing = content?.let { AddPanel.typing(new, it.list.listType, remembered.value) }
            if (typing == null) {
                panel.update { it.copy(suggestions = emptyList(), liveEmoji = "", quantity = null, variants = emptyList()) }
                return null
            }
            // Dictation fills the bar in jumps: never a paste (iOS skips the check while recording).
            if (!dictation.state.value.isRecording) {
                // A pasted link is one item, never a bulk paste (iOS `textChanged`, ViewsListDetailView.swift:2821-2825).
                AddBarPaste.link(old, new)?.let { link ->
                    panel.update { it.copy(suggestions = emptyList(), liveEmoji = "", quantity = null, variants = emptyList()) }
                    addLink(link)
                    return null
                }
                AddBarPaste.items(old, new)?.let { pasted ->
                    // The bar is cleared, so the panel shows what it does for no text.
                    panel.update { it.copy(suggestions = emptyList(), liveEmoji = "", quantity = null, variants = emptyList()) }
                    return pasted
                }
            }
            panel.update {
                it.copy(
                    suggestions = typing.suggestions,
                    liveEmoji = typing.liveEmoji,
                    // The hint belongs to the text it was looked up for: a stale one would add the wrong amount.
                    quantity = null,
                    variants = if (typing.wantsReceiptVariants) it.variants else emptyList(),
                )
            }
            val term = typing.term
            val wantsQuantity = settings[AppSetting.SMART_SUGGESTIONS]
            lookup =
                viewModelScope.launch {
                    delay(AddPanel.LOOKUP_DELAY)
                    if (wantsQuantity) {
                        val usual = PurchaseHistory.resolvedDefaults(term, purchases.records(term))
                        if (usual != null && usual.quantity.isFinite() && usual.quantity > 0) panel.update { it.copy(quantity = usual) }
                    }
                    if (!typing.wantsReceiptVariants) return@launch
                    delay(AddPanel.RECEIPT_VARIANTS_DELAY)
                    val lines = receipts.linesContaining(AddPanel.receiptVariantKey(term), AddPanel.RECEIPT_VARIANTS_FETCH_LIMIT)
                    panel.update { it.copy(variants = AddPanel.receiptVariants(term, lines)) }
                }
            return null
        }

        // Voice (iOS `AddItemPanel.toggleDictation`, `stopDictation` and `ListDetailView.addVoiceItems`)

        /**
         * The mic, once the microphone is allowed (iOS `toggleDictation`): records, or stops recording and adds what was
         * heard, each name as its own item.
         */
        public fun toggleDictation(): Unit = dictation.toggle()

        /** The app is leaving the foreground (iOS `scenePhase != .active`): recording stops; what was heard is added. */
        public fun stopDictation(): Unit = dictation.stop()

        /**
         * Dictated items (iOS `addVoiceItems`): each name added as typed text is (the remembered emoji and amount, the
         * filtered person), without learning it or offering what's bought with it, then "Added N items" for 2 s with the
         * success haptic; a second dictation restarts the wait. False, adding nothing, on a view-only list.
         */
        private fun addVoiceItems(names: List<String>): Boolean {
            val content = writableContent() ?: return false
            val adding = names.filter { it.isNotBlank() }
            if (adding.isEmpty()) return false
            viewModelScope.launch { for (name in adding) insert(content, name) }
            voiceAdded.value = VoiceAdded(adding.size)
            voiceAddedTimer?.cancel()
            voiceAddedTimer =
                viewModelScope.launch {
                    delay(VOICE_ADDED_MILLIS)
                    voiceAdded.value = null
                }
            return true
        }

        // Bills (holiday plan M7, iOS ViewsListDetailView.swift:1321-1387)

        /** More's Scan Bill and Bills (n), and the pick banner's bill. */
        public val bills: StateFlow<ListBills> =
            list
                .map { stored -> stored?.list?.let { Triple(it.id, it.isSharedRemotely, it) } }
                .distinctUntilChanged { old, new ->
                    old?.first == new?.first &&
                        old?.second == new?.second &&
                        old?.third?.isTemplate == new?.third?.isTemplate &&
                        old?.third?.isSharedViewer == new?.third?.isSharedViewer
                }.flatMapLatest { target ->
                    if (target == null) {
                        flowOf(ListBills())
                    } else {
                        val (id, shared, current) = target
                        // The list appeared (or became shared): its cached bills are read and pulled (iOS `.task(id: list.id)`, :331-334).
                        if (shared) billsSource.open(id)
                        combine(
                            billsSource.bills(id, shared),
                            billsSource.canCreate(id, shared),
                            billsSource.dismissed,
                            billsSource.offersExpense(id, shared),
                            billsSource.settlementCount(id, shared),
                        ) { bills, canCreate, dismissed, expenseGate, settlements ->
                            val scan = canCreate && !current.isSharedViewer && !current.isTemplate
                            ListBills(
                                count = bills.size,
                                offersScan = scan,
                                offersExpense = scan && expenseGate,
                                hasSettlements = settlements > 0,
                                pick =
                                    if (shared) {
                                        BillText.billToPick(bills, billsSource.myUserId, dismissed)?.let { BillPick(it.id, it.merchant) }
                                    } else {
                                        null
                                    },
                            )
                        }
                    }
                }.stateIn(viewModelScope, SharingStarted.Eagerly, ListBills())

        /** The pick banner's close button: hidden for that bill for good (iOS `BillBannerStore.dismiss`). */
        public fun dismissBillPick(bill: UUID) {
            viewModelScope.launch { billsSource.dismiss(bill) }
        }

        private val requestedBills = Channel<UUID>(Channel.BUFFERED)

        /** A notification tap's bill to open once this list's bills have loaded (iOS `openRequestedBill`, :1360-1375); each arrives once. */
        public val requestedBill: Flow<UUID> = requestedBills.receiveAsFlow()

        init {
            viewModelScope.launch {
                billsSource.openBillId.collectLatest { text ->
                    val id = Ids.parse(text) ?: return@collectLatest
                    val current = list.filterNotNull().first().list ?: return@collectLatest
                    if (!current.isSharedRemotely) return@collectLatest
                    repeat(REQUESTED_BILL_POLLS) {
                        billsSource.sharedBill(id)?.let { bill ->
                            if (bill.listId != current.id) return@collectLatest
                            billsSource.clearOpenBill()
                            requestedBills.send(id)
                            return@collectLatest
                        }
                        delay(REQUESTED_BILL_POLL_MILLIS)
                    }
                    if (billsSource.sharedBill(id) == null) billsSource.clearOpenBill()
                }
            }
        }

        private val openActionRequests = Channel<ListOpenAction>(Channel.BUFFERED)

        /**
         * What a widget link asked of this list once its screen is up (docs/widgets/DESIGN.md W21; iOS `ListOpenAction.consume`): add,
         * shop or review, each once. A request for another list is left alone.
         */
        public val openActions: Flow<ListOpenAction> = openActionRequests.receiveAsFlow()

        init {
            viewModelScope.launch {
                settings.flow(AppSetting.OPEN_LIST_ACTION).collect { stored ->
                    val action = ListOpenAction.forList(stored, listId) ?: return@collect
                    settings.set(AppSetting.OPEN_LIST_ACTION, "")
                    openActionRequests.send(action)
                }
            }
        }

        /** Says why the person can't add here, as the add bar's refusal does (iOS `showTemplateToast(ItemRules.addRefusal)`). */
        public fun showAddRefusal() {
            showToast(ListToast(ListToast.Kind.RULE_REFUSED, text = ItemRuleText.ONLY_ADMINS_ADD))
        }

        // The AI hint (iOS `AIHintBanner` under the header, ViewsListDetailView.swift:433-436)

        /** The hint shows while AI & Automation is on and it hasn't been dismissed (`clearlist.ai.hint.listdetail.dismissed`). */
        public val aiHint: StateFlow<Boolean> =
            combine(settings.flow(AppSetting.AI_ENABLED), settings.flow(AppSetting.AI_HINT_LIST_DETAIL_DISMISSED)) { on, dismissed ->
                on && !dismissed
            }.distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.Eagerly, false)

        /** Dismiss Tip: gone from every list for good, as iOS stores it once for all of them. */
        public fun dismissAiHint() {
            viewModelScope.launch { settings.set(AppSetting.AI_HINT_LIST_DETAIL_DISMISSED, true) }
        }

        // Shake to suggest (iOS `handleShake` and the sheet's `onAdd` and `onDismiss`, ViewsListDetailView.swift:642-663, 1614-1652)

        /** Whether a shake could open the sheet here: Settings ▸ Shake to Suggest is on and this is a grocery list the user can add to. */
        public val listensForShakes: StateFlow<Boolean> =
            combine(settings.flow(AppSetting.SHAKE_ENABLED), state) { enabled, shown ->
                enabled && shown.content?.let { it.list.listType == ListType.GROCERY && !it.isReadOnly } == true
            }.distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.Eagerly, false)

        /**
         * The phone was shaken (iOS `handleShake`): on a grocery list the user can add to, while the screen is in front
         * with nothing over it ([presenting]) and Shake to Suggest is on, and not while there's typing to undo
         * ([addBarBusy]: iOS's shake-to-undo owns the gesture then), once 10 s have passed since the last shake that
         * counted (60 s after three sheets dismissed without adding): "Forgotten something?" with the person's usual buys
         * not on the list, else the commonly forgotten not on it (none left: no sheet, but the shake still counted).
         * True when the shake counted (iOS's medium haptic).
         */
        public fun shaken(
            addBarBusy: Boolean,
            presenting: Boolean,
        ): Boolean {
            val content = writableContent() ?: return false
            if (!settings[AppSetting.SHAKE_ENABLED] || !isShown || content.list.listType != ListType.GROCERY) return false
            if (presenting || shakeSheet.value != null || addBarBusy) return false
            val now = clock.instant()
            val seconds = now.toEpochMilli() / 1_000.0
            if (ShakeSuggest.isCoolingDown(seconds, settings[AppSetting.SHAKE_LAST_TRIGGER], settings[AppSetting.SHAKE_DISMISS_NO_ADD])) {
                return false
            }
            val names = items.value.map { it.name }
            viewModelScope.launch {
                settings.set(AppSetting.SHAKE_LAST_TRIGGER, seconds)
                val records = purchases.all()
                val emoji = rememberedEmoji.remembered().also { remembered.value = it }
                shakeSheet.value = ShakeSuggest.sheet(names, records, emoji, now, deviceZone.current())
            }
            return true
        }

        /**
         * A suggestion's chip (iOS `ShakeSuggestion.markAdded`, then `addItem`): it's marked added and added with its
         * aisle as a single add is (the remembered emoji and amount, what's often bought with it); a second tap adds
         * nothing. True when it was added (iOS's success haptic).
         */
        public fun addShakeSuggestion(index: Int): Boolean {
            val content = writableContent() ?: return false
            val (marked, suggestion) = shakeSheet.value?.markingAdded(index) ?: return false
            shakeSheet.value = marked
            viewModelScope.launch {
                val item = insert(content, suggestion.name, suggestion.category) ?: return@launch
                offerBoughtTogether(content.list, item)
            }
            return true
        }

        /**
         * The sheet went (Dismiss, Done, a drag; iOS `onDismiss`): with nothing added it counts towards the longer
         * cooldown, anything added starts that count again.
         */
        public fun shakeDismissed() {
            val sheet = shakeSheet.value ?: return
            shakeSheet.value = null
            viewModelScope.launch {
                val before = settings[AppSetting.SHAKE_DISMISS_NO_ADD]
                settings.set(AppSetting.SHAKE_DISMISS_NO_ADD, ShakeSuggest.dismissedWithoutAdding(sheet.addedCount, before))
            }
        }

        // Deleting with Undo (iOS `deleteWithUndo`, `undoDelete`, `commitPendingDelete`)

        /**
         * Swipe left or the menu's Delete: the row goes at once and "{name} deleted · Undo" shows for four seconds,
         * after which (or when another item is deleted, the screen goes or the app leaves the foreground) the item is
         * deleted for real; if the app dies first, the next launch finishes it. False on a view-only list.
         */
        public fun deleteItem(item: ListItem): Boolean {
            val content = state.value.content ?: return false
            return undo.delete(item, listIsReadOnly = content.isReadOnly).also { deleted -> if (deleted) hideLinkToast() }
        }

        // The history of removed items and List Rules (docs/groups/DESIGN.md §5.3 7, 9)

        private val historyShown = MutableStateFlow<HistoryState?>(null)

        /** "Done and removed" while its page is open: the server's entries from the last 30 days, worded for the screen; null when closed. */
        public val history: StateFlow<HistoryState?> get() = historyShown

        /** Opens the history and reads its first page; a failure says so and shows what there is (nothing). */
        public fun openHistory() {
            val current = currentList ?: return
            historyShown.value = HistoryState(emptyList(), canEmpty = false)
            viewModelScope.launch { loadHistory(current.id) }
        }

        public fun closeHistory() {
            historyShown.value = null
        }

        private suspend fun loadHistory(id: UUID) {
            try {
                val page = engine.itemHistory(id)
                val day = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()).withZone(deviceZone.current())

                fun on(stamp: String?) = SupabaseTimestamp.parse(stamp)?.let(day::format)
                historyShown.value =
                    HistoryState(
                        rows =
                            page.entries.map {
                                HistoryRowState(
                                    id = it.id,
                                    name = it.name,
                                    emoji = it.emoji.orEmpty(),
                                    kind = it.kind,
                                    addedBy = it.addedBy,
                                    tickedBy = it.checkedBy,
                                    tickedOn = on(it.checkedAt),
                                    removedBy = it.removedBy,
                                    removedOn = on(it.removedAt),
                                    canRestore = it.canRestore,
                                )
                            },
                        canEmpty = page.canEmpty,
                    )
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: GroupError) {
                historyShown.value = HistoryState(emptyList(), canEmpty = false, error = e.text() ?: GroupText.TRY_AGAIN)
            } catch (_: Exception) {
                historyShown.value = HistoryState(emptyList(), canEmpty = false, error = GroupText.OFFLINE)
            }
        }

        /** Restore: one tap puts the item back as it was (an item removed while ticked comes back unticked, D23). */
        public fun restoreFromHistory(id: UUID) {
            val current = currentList ?: return
            viewModelScope.launch {
                try {
                    engine.restoreItems(current.id, listOf(id))
                    loadHistory(current.id)
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: GroupError) {
                    showToast(ListToast(ListToast.Kind.RULE_REFUSED, text = e.text() ?: GroupText.TRY_AGAIN))
                } catch (_: Exception) {
                    showToast(ListToast(ListToast.Kind.RULE_REFUSED, text = GroupText.OFFLINE))
                }
            }
        }

        /** Admins empty the history early, after the page's confirmation (scope 15). */
        public fun emptyHistory() {
            val current = currentList ?: return
            viewModelScope.launch {
                try {
                    engine.emptyItemHistory(current.id)
                    loadHistory(current.id)
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: GroupError) {
                    showToast(ListToast(ListToast.Kind.RULE_REFUSED, text = e.text() ?: GroupText.TRY_AGAIN))
                } catch (_: Exception) {
                    showToast(ListToast(ListToast.Kind.RULE_REFUSED, text = GroupText.OFFLINE))
                }
            }
        }

        /** The owner sets the list's rules ([rules]), or null resets a grouped list to follow its group (D30, D31). */
        public fun setRules(rules: ListRules?) {
            val current = currentList ?: return
            viewModelScope.launch {
                try {
                    engine.setListRules(current.id, rules)
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: GroupError) {
                    showToast(ListToast(ListToast.Kind.RULE_REFUSED, text = e.text() ?: GroupText.TRY_AGAIN))
                } catch (_: Exception) {
                    showToast(ListToast(ListToast.Kind.RULE_REFUSED, text = GroupText.OFFLINE))
                }
            }
        }

        /** An admin approves or rejects waiting ticks, or the ticker withdraws one (docs/groups/DESIGN.md D33). */
        public fun reviewTicks(
            ids: List<UUID>,
            action: ReviewAction,
        ) {
            val current = currentList ?: return
            if (ids.isEmpty()) return
            viewModelScope.launch {
                try {
                    engine.reviewTicks(current.id, ids, action)
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: GroupError) {
                    showToast(ListToast(ListToast.Kind.RULE_REFUSED, text = e.text() ?: GroupText.TRY_AGAIN))
                } catch (_: Exception) {
                    showToast(ListToast(ListToast.Kind.RULE_REFUSED, text = GroupText.OFFLINE))
                }
            }
        }

        /** Undo: the item shows again, unless it or its list went meanwhile. */
        public fun undoDelete() {
            undo.undo()
        }

        /** Ends a waiting delete's window now (the app is leaving the foreground). */
        public fun commitPendingDelete() {
            undo.commit()
        }

        private companion object {
            /** The list opens the tip shows for (iOS `tipShownCount <= 5`). */
            const val MIC_TIP_OPENS = 5

            const val MILLIS_PER_SECOND = 1_000

            /** How long a pasted link waits for its page's title (iOS `limit: .seconds(3)`, ViewsListDetailView.swift:1757). */
            val LINK_TITLE_WAIT = 3.seconds

            /** Past [MIC_TIP_OPENS]: the tip's gone for good once the mic has recorded (iOS `tipShownCount = 6`). */
            const val MIC_TIP_RETIRED = 6

            /** How long "Added N items" stays (iOS `voiceConfirmationTask`'s 2 s). */
            const val VOICE_ADDED_MILLIS = 2_000L

            /** A notification's bill is waited for 20 s: 40 looks, half a second apart (iOS `openRequestedBill`). */
            const val REQUESTED_BILL_POLLS = 40
            const val REQUESTED_BILL_POLL_MILLIS = 500L
        }
    }

/** Dictation as the add panel shows it. */
private data class Voice(
    val dictation: Dictation.State,
    val added: VoiceAdded?,
    val tipShownCount: Int,
)

package com.mwbm.clearlist.feature.itemdetail

import com.mwbm.clearlist.core.data.WhenWhere
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ListExtras
import com.mwbm.clearlist.core.data.inbox.InboxMissing
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.data.BuiltInNames
import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CustomEmojiStore
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.LinkPreviews
import com.mwbm.clearlist.core.data.LinkPriceCheckRecord
import com.mwbm.clearlist.core.data.LinkPriceFetch
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.ReceiptSuggestionStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.Analytics
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.ItemDetail
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ItemStats
import com.mwbm.clearlist.core.featureslogic.LinkPriceCheck
import com.mwbm.clearlist.core.featureslogic.LinkPriceRules
import com.mwbm.clearlist.core.featureslogic.ListAssignments
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.LinkImageFetcher
import com.mwbm.clearlist.core.network.LinkPreview
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** An item's photo: a JPEG, compared by its bytes. */
@Immutable
public class ItemPhotoImage(
    public val jpeg: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is ItemPhotoImage && jpeg.contentEquals(other.jpeg)

    override fun hashCode(): Int = jpeg.contentHashCode()
}

/** A link preview's picture: the page's image bytes (any type but SVG), compared by its bytes. */
@Immutable
public class LinkPicture(
    public val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is LinkPicture && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()
}

/** What Item Details draws (iOS `ItemDetailSheet`'s item and `@State`). */
public data class ItemDetailState(
    /** False until the list and its items have been read once. */
    val loaded: Boolean,
    val list: ClearList?,
    /** The item as stored now; null before it's read and once it has gone. */
    val item: ListItem?,
    /** The item, or its list, was deleted (here or by someone else): the sheet closes (iOS `dismiss()`). */
    val isGone: Boolean,
    val photo: ItemPhotoImage?,
    /** The emoji the person chose per item name: only those show (`ItemEmoji.shown`). */
    val rememberedEmoji: Map<String, String>,
    /** Purchase Intelligence from the receipts on this device, worked out once as the sheet opens; null hides it. */
    val stats: ItemStats?,
    /** Settings ▸ Currency: the price field's symbol and Purchase Intelligence's amounts. */
    val currencyCode: String,
    /**
     * Who the item can be given to, the user first ("Who's getting it"); empty, and the row hidden, where items
     * aren't given out: a view-only copy, a template, or a personal list with nobody but the user (iOS `canAssign`).
     */
    val people: List<AssignablePerson> = emptyList(),
    /** What the link-preview function found on the item's link, once known (iOS `LinkPreviews.shared.previews[link]`); null shows none. */
    val linkPreview: LinkPreview? = null,
    /** The preview's picture, once fetched; null where there is none or it failed (iOS `LinkImageView` shows nothing then). */
    val linkPicture: LinkPicture? = null,
    /** A plan's trip: its lists (the plan's stop among them), the plans of every list in it, and Settings ▸ Shift Later Plans. */
    val trip: PlanTrip? = null,
    /** The Link section's price block (iOS `priceBlock`); null where there is none to show (no link, no baseline, no check to make). */
    val linkPrice: LinkPriceUi? = null,
    /** The item shows but can't be changed (an archived trip, a trip the person can't edit; iOS `forceReadOnly`). */
    val forceReadOnly: Boolean = false,
    /** The names other items of the list give their details, which "Add Detail" suggests (V2 A12). */
    val detailNames: List<ItemDetailsLayout.Label> = emptyList(),
) {
    /** iOS `ListItem.isPlan` (ModelsTrip.swift:68): the item is in a trip's list, so Item Details shows the Plan section. */
    val isPlan: Boolean get() = list?.isTripNode == true && trip != null

    /** iOS `isReadOnly`: a view-only shared copy (or nothing to edit) shows its details but changes nothing. */
    val isReadOnly: Boolean get() = forceReadOnly || item == null || list == null || list.isSharedViewer

    /** The item's emoji as it shows: one someone chose, else none (iOS `ItemEmoji.shown(for:)`). */
    val shownEmoji: String? get() = item?.let { ItemEmoji.shown(it.emoji, it.name, rememberedEmoji) }

    public companion object {
        public val LOADING: ItemDetailState =
            ItemDetailState(
                loaded = false,
                list = null,
                item = null,
                isGone = false,
                photo = null,
                rememberedEmoji = emptyMap(),
                stats = null,
                currencyCode = CurrencyFormat.DEFAULT_CODE,
            )
    }
}

/**
 * What the price block shows for the item's link (M9e §5.2; iOS `priceBlock`, ViewsItemLinkSection.swift:215-244): the
 * baseline that applies to the link, the link's last check with what it found against the baseline, whether a check is
 * running, when the 60 s cooldown ends, and whether a check can be made at all (signed in).
 */
@Immutable
public data class LinkPriceUi(
    /** The starting price, only when it applies to the item's link (§2.5). */
    val baseline: LinkPriceBaseline?,
    /** The link's last Check Price Now answer, until the process ends (§4.2). */
    val record: LinkPriceCheckRecord?,
    /** What [record]'s preview found against the item's baseline; null unless it is a preview. */
    val comparison: LinkPriceCheck.Comparison?,
    /** The check saved the starting price in this presentation, so it reads as the saved sentence (iOS `savedStartingPriceAt`). */
    val startingPriceSaved: Boolean,
    val checking: Boolean,
    /** When the cooldown ends, for the answer that started one (iOS `cooldownEnds`); the button is disabled until then. */
    val coolingDownUntil: Instant?,
    val canCheck: Boolean,
)

/** What the price block reads besides the item: the checks, the ones running, and the record whose check saved the price. */
private data class PriceInputs(
    val records: Map<String, LinkPriceCheckRecord>,
    val checking: Set<String>,
    val savedAt: Instant?,
)

/** A plan's trip as Item Details reads it (iOS `TripTreeReader`, ViewsPlanDetailsSection.swift:69-78). */
public data class PlanTrip(
    val lists: List<ClearList>,
    val items: Map<UUID, List<ListItem>>,
    /** Settings ▸ Lists ▸ Shift Later Plans. */
    val shiftLaterPlans: Boolean = true,
)

/** What the state combines besides the list, the item, the photo, the emoji and the figures. */
private data class Extras(
    val people: People,
    val preview: LinkPreview?,
    val picture: LinkPicture?,
    val prices: PriceInputs,
)

/** The list and the item as last read, with the list's items (who they're given to counts among its people). */
private data class Read(
    val list: ClearList?,
    val item: ListItem?,
    val items: List<ListItem> = emptyList(),
)

/** Who could have the list's items, as the stores and the engine know them. */
private data class People(
    val household: List<HouseholdMember>,
    val members: List<ListMember>,
)

/**
 * Item Details (iOS `ItemDetailSheet`, ViewsItemDetailSheet.swift) for item [itemId] of the list [listId] names, as
 * this account sees it: its name, emoji (remembered for the name), who's getting it, when it's due, amount and unit,
 * aisle, price, notes and photo, Purchase Intelligence and the info rows, and deleting it. Every change goes through [ListRepository], which tells
 * the sync engine, and only a list the person can edit takes them (a viewer's copy is read-only). One per sheet: it
 * goes when the sheet closes.
 *
 * Writes run in order on a scope of their own that closing the sheet doesn't cancel, so a change made just before
 * Done (or a photo still being encoded) is still saved, as iOS edits the model in place. Closing the sheet re-arms the
 * device's due reminders once those writes are done (iOS `onDisappear`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = ItemDetailViewModel.Factory::class)
public class ItemDetailViewModel
    @AssistedInject
    constructor(
        @Assisted("list") private val listId: UUID,
        @Assisted("item") private val itemId: UUID,
        private val store: ListStore,
        private val repository: ListRepository,
        private val engine: SharedListSyncEngine,
        private val auth: AuthClient,
        settings: AppSettings,
        rememberedEmoji: RememberedEmoji,
        private val customEmoji: CustomEmojiStore,
        private val receipts: ReceiptSuggestionStore,
        private val photoEncoder: ItemPhotoEncoder,
        private val dueReminders: DueReminders,
        private val linkPreviews: LinkPreviews,
        private val linkImages: LinkImageFetcher,
        private val clock: Clock,
        /** The phone's zone: due dates and a plan's days are read in it (the app's clock is UTC, so its zone is never this). */
        private val deviceZone: DeviceZone,
        private val prefs: PreferenceStore,
        /** An item's dates and its photo's place (V2 A12). */
        internal val whenWhere: WhenWhere,
    ) : ViewModel() {
        private val accountNow: () -> String = { auth.accountScope }

        /** One thing in several lists (V2 A12). */
        internal val extras: ListExtras = ListExtras(store, repository, prefs, accountNow)

        @AssistedFactory
        public interface Factory {
            public fun create(
                @Assisted("list") listId: UUID,
                @Assisted("item") itemId: UUID,
            ): ItemDetailViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val myUserId: String? = auth.currentUserId
        private val read = MutableStateFlow<Read?>(null)
        private val photo = MutableStateFlow<ItemPhotoImage?>(null)
        private val remembered = MutableStateFlow<Map<String, String>>(emptyMap())
        private val stats = MutableStateFlow<ItemStats?>(null)

        /** The name as the sheet opened (iOS `originalName`): an emptied name is put back on closing. */
        private var originalName: String? = null

        /** The link this view model committed: only such a link may get a baseline from its loaded preview (§2.4 rule 2). */
        private var committedLink: String? = null

        /** The record whose check saved the starting price in this presentation (reopened later, it reads as "same"). */
        private val savedStartingPriceAt = MutableStateFlow<Instant?>(null)

        /** The name last typed, which may not be stored yet. */
        private var typedName: String? = null

        /** Set by the screen that shows the item read-only (iOS `forceReadOnly`). */
        @Volatile
        public var forceReadOnly: Boolean = false

        private val writes = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val writeOrder = Mutex()

        init {
            val list = store.observeList(listId, scope)
            viewModelScope.launch {
                list
                    .flatMapLatest { current ->
                        current?.let {
                            store.observeItems(it.key).map { items ->
                                Read(current, items.firstOrNull { item -> item.id == itemId }, items)
                            }
                        }
                            ?: flowOf(Read(null, null))
                    }.collect { read.value = it }
            }
            viewModelScope.launch {
                list
                    .map { it?.key }
                    .distinctUntilChanged()
                    .flatMapLatest { key -> key?.let { store.observePhoto(it, itemId) } ?: flowOf(null) }
                    .collect { jpeg -> photo.value = jpeg?.let(::ItemPhotoImage) }
            }
            viewModelScope.launch { rememberedEmoji.observe().collect { remembered.value = it } }
            // Once, as iOS's `onAppear` and `.task` do: the name to restore, and Purchase Intelligence.
            viewModelScope.launch {
                val item = read.filterNotNull().first().item ?: return@launch
                originalName = item.name
                val all = receipts.receiptsBetween(Instant.EPOCH, ServerBounds.instant(ServerBounds.LATEST_EPOCH_SECOND))
                // Days counted in the device's calendar, as iOS's `Calendar.current` does (the app's clock is UTC).
                stats.value = Analytics.itemStats(all, ProductName.canonical(item.name), AnalyticsCalendar())
            }
        }

        /** The item's link, which the preview follows (iOS `.task(id: link)`, ViewsItemLinkSection.swift:51-53). */
        private val link: Flow<String?> = read.map { it?.item?.link }.distinctUntilChanged()

        init {
            // Loading is silent: a failed preview just doesn't appear, and nothing renames the item (unlike the add bar's).
            // Once loaded, a link this sheet committed may save its price (iOS `.task(id: link)`, ViewsItemLinkSection.swift:47-50).
            viewModelScope.launch {
                link.collectLatest { link ->
                    if (link != null) saveCommittedLinkPrice(linkPreviews.load(link).await(), link)
                }
            }
        }

        private val priceInputs: Flow<PriceInputs> =
            combine(linkPreviews.lastChecks, linkPreviews.checking, savedStartingPriceAt, ::PriceInputs)

        private val preview: Flow<LinkPreview?> =
            link.flatMapLatest { link -> if (link == null) flowOf(null) else linkPreviews.previews.map { it[link] } }.distinctUntilChanged()

        /** The picture is fetched only for a person who opened the item, and only from a public https link (`LinkImageFetcher`). */
        private val picture: Flow<LinkPicture?> =
            preview
                .map { it?.imageUrl }
                .distinctUntilChanged()
                .flatMapLatest { url ->
                    flow {
                        emit(null)
                        if (url != null) emit(linkImages.fetch(url)?.let(::LinkPicture))
                    }
                }

        /** The plan's trip, followed while its list is one (iOS `TripTreeReader`'s `@Query`). */
        private val trip: Flow<PlanTrip?> =
            store
                .observeList(listId, scope)
                .map { it?.takeIf { list -> list.isTripNode }?.treeRootId }
                .distinctUntilChanged()
                .flatMapLatest { rootId ->
                    if (rootId == null) {
                        flowOf(null)
                    } else {
                        combine(
                            store.observeTree(rootId, scope),
                            store.observeTreeItems(rootId, scope),
                            settings.flow(AppSetting.SHIFT_LATER_PLANS),
                        ) { lists, items, shift -> PlanTrip(lists, items, shift) }
                    }
                }

        private val people =
            combine(store.householdMembers(), engine.members) { household, members ->
                People(household, members[listId].orEmpty().map { ListMember(it.userId, it.role, it.displayName) })
            }

        /** For a linked row of one's own lists: the item it shows, whose price the field shows and edits (`SameItem.amountRow`). */
        private val priced: StateFlow<Pair<ClearList, ListItem>?> =
            combine(read, store.visibleItems(scope)) { current, items ->
                val list = current?.list ?: return@combine null
                val target = current.item?.sameItemId?.takeUnless { list.isSharedRemotely } ?: return@combine null
                items.entries.firstNotNullOfOrNull { (key, held) ->
                    held.firstOrNull { it.id == target }?.let { main -> store.list(key)?.let { it to main } }
                }
            }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

        public val state: StateFlow<ItemDetailState> =
            combine(
                read,
                photo,
                remembered,
                combine(stats, settings.flow(AppSetting.CURRENCY_CODE), ::Pair),
                combine(combine(people, preview, picture, priceInputs, ::Extras), trip, priced, ::Triple),
            ) { current, image, emoji, (figures, currency), (extras, planTrip, main) ->
                val (everyone, found, linkImage, prices) = extras
                ItemDetailState(
                    loaded = current != null,
                    list = current?.list,
                    item = current?.item?.let { item -> main?.let { item.copy(estimatedPrice = it.second.estimatedPrice) } ?: item },
                    isGone = current != null && (current.list == null || current.item == null),
                    photo = image.takeIf { current?.item != null },
                    rememberedEmoji = emoji,
                    stats = figures,
                    currencyCode = currency,
                    people = current?.list?.let { list -> assignable(list, current.items, everyone) }.orEmpty(),
                    linkPreview = found.takeIf { current?.item != null },
                    linkPicture = linkImage.takeIf { current?.item != null },
                    trip = planTrip.takeIf { current?.item != null },
                    linkPrice = current?.item?.let { linkPriceUi(it, prices) },
                    detailNames =
                        current?.item?.let { detailNames(current.items, it, InboxMissing(prefs, accountNow()).of(it.id)) }.orEmpty(),
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ItemDetailState.LOADING)

        /** The block of §5.2: shown when the item has a link and either a baseline applies or a check can be made. */
        private fun linkPriceUi(
            item: ListItem,
            inputs: PriceInputs,
        ): LinkPriceUi? {
            val link = item.link ?: return null
            val baseline = item.linkPrice?.takeIf { it.appliesTo(link) }
            val canCheck = linkPreviews.canFetch
            if (baseline == null && !canCheck) return null
            val record = inputs.records[link]
            val comparison =
                (record?.fetch as? LinkPriceFetch.Preview)?.let {
                    LinkPriceCheck.compare(item.linkPrice, link, it.preview.price?.amountMinor, it.preview.price?.currency)
                }
            return LinkPriceUi(
                baseline = baseline,
                record = record,
                comparison = comparison,
                startingPriceSaved = record != null && inputs.savedAt == record.at,
                checking = link in inputs.checking,
                coolingDownUntil = record?.cooldownEnds,
                canCheck = canCheck,
            )
        }

        /** iOS `canAssign ? everyone : []` (ViewsListDetailView.swift:424-427). */
        private fun assignable(
            list: ClearList,
            items: List<ListItem>,
            everyone: People,
        ): List<AssignablePerson> {
            if (list.isSharedViewer || list.isTemplate) return emptyList()
            val members = everyone.members.takeIf { list.isSharedRemotely }.orEmpty()
            val people = ListAssignments.people(list, items, members, everyone.household, myUserId, engine.myDisplayNameIfLoaded)
            return people.takeIf { ListAssignments.offersAssigning(list, it) }.orEmpty()
        }

        /** The list and item when they can be changed: shown, and not a viewer's copy. */
        private fun editable(): Pair<ClearList, ListItem>? {
            val current = state.value
            if (current.isReadOnly || forceReadOnly) return null
            return checkNotNull(current.list) to checkNotNull(current.item)
        }

        /** Runs [write] after the writes before it, to the end, even once the sheet has gone. */
        private fun write(write: suspend () -> Unit) {
            writes.launch { writeOrder.withLock { write() } }
        }

        private fun edit(change: (ListItem) -> ListItem) {
            val (list, _) = editable() ?: return
            write { repository.editItem(list, itemId, change) }
        }

        // Header

        /** The name field (iOS `TextField("Item name")`): stored as typed; an emptied one is put back on closing. */
        public fun setName(name: String) {
            if (editable() == null) return
            typedName = name
            edit { it.copy(name = name) }
        }

        /**
         * Picks the item's emoji (iOS `chosenEmojiBinding`): remembered for the item's name at once, so the same
         * item gets it when added again, and set on the item; an empty one is forgotten and taken off.
         */
        public fun setEmoji(emoji: String) {
            val (list, item) = editable() ?: return
            val name = ItemDetail.emojiName(typedName ?: item.name, originalName)
            write {
                if (emoji.isEmpty()) customEmoji.remove(name) else customEmoji.save(name, emoji)
                repository.editItem(list, itemId) { it.copy(emoji = emoji) }
            }
        }

        /** "Remove Emoji". */
        public fun removeEmoji(): Unit = setEmoji("")

        // Photo

        /** A photo picked from the library: made upright, at most 1600 px and a megabyte, then kept (iOS `ImagePickerView`). */
        public fun addPhoto(uri: Uri) {
            if (editable() == null) return
            writes.launch {
                // Encoded meanwhile, the other edits go ahead; then stored in turn.
                val jpeg = photoEncoder.encode(uri) ?: return@launch
                writeOrder.withLock {
                    // The item may have gone, or the list become view-only, while it was encoded.
                    val (list, _) = editable() ?: return@withLock
                    repository.setPhoto(list, itemId, jpeg)
                }
            }
        }

        /** ✕ on the photo: "Remove Photo". */
        public fun removePhoto() {
            val (list, _) = editable() ?: return
            write { repository.setPhoto(list, itemId, null) }
        }

        // Details

        /** Plus: one more, or half a kilogram, pound or litre more. */
        public fun increaseQuantity(): Unit = edit { it.copy(quantity = ItemDetail.increased(it.quantity, it.unit)) }

        /** Minus: one less (half for kg, lb, L), never below nothing; nothing at nothing. */
        public fun decreaseQuantity() {
            val (_, item) = editable() ?: return
            if (!ItemDetail.canDecrease(item.quantity)) return
            edit { if (ItemDetail.canDecrease(it.quantity)) it.copy(quantity = ItemDetail.decreased(it.quantity, it.unit)) else it }
        }

        public fun setUnit(unit: String): Unit = edit { it.copy(unit = unit) }

        public fun setCategory(category: AisleCategory): Unit = edit { it.copy(category = category) }

        /**
         * The price field changed (iOS `onChange(of: priceString)`): emptied, no price; a number of zero or more in
         * the locale's way of writing it, that price; anything else changes nothing.
         */
        public fun setPriceText(
            text: String,
            locale: Locale = Locale.getDefault(),
        ) {
            val price =
                when (val change = ItemDetail.priceEdit(text, locale)) {
                    ItemDetail.PriceEdit.Clear -> null
                    is ItemDetail.PriceEdit.Set -> change.price
                    null -> return
                }
            val main = priced.value
            if (main == null) {
                edit { it.copy(estimatedPrice = price) }
            } else if (editable() != null) {
                write { repository.editItem(main.first, main.second.id) { it.copy(estimatedPrice = price) } }
            }
        }

        /** The notes field: emptied, the item has no notes. */
        public fun setNotes(notes: String): Unit = edit { it.copy(notes = ItemDetail.notes(notes)) }

        /** "Due" switched on or off (iOS `dueRow`): on keeps a date it had, else 6 pm today or tomorrow; off clears it. */
        public fun setDue(on: Boolean) {
            val (_, item) = editable() ?: return
            if ((item.dueDate != null) == on) return
            val now = clock.instant()
            edit { it.copy(dueDate = ItemDetail.dueToggled(on, it.dueDate, now, deviceZone.current())) }
        }

        /** "Due by"'s date picked: that day, the time kept. */
        public fun setDueDate(date: LocalDate) {
            edit { item -> item.dueDate?.let { item.copy(dueDate = ItemDetail.dueOn(it, date, deviceZone.current())) } ?: item }
        }

        /** "Due by"'s time picked: that hour and minute, the day kept. */
        public fun setDueTime(
            hour: Int,
            minute: Int,
        ) {
            edit { item -> item.dueDate?.let { item.copy(dueDate = ItemDetail.dueAt(it, hour, minute, deviceZone.current())) } ?: item }
        }

        /** "Who's getting it": the item goes to [person], or to nobody with null (iOS `onAssign`). */
        public fun assign(person: AssignablePerson?) {
            val (list, _) = editable() ?: return
            if (state.value.people.isEmpty()) return
            write { repository.assign(list, itemId, person) }
        }

        // Plan (iOS `PlanDetailsFields`, ViewsPlanDetailsSection.swift; holiday plan M5 design 6.3)

        /** The plan's zone, as its stop reads it (iOS `TripTree.zone(of:in:)`), and the stop's days. */
        private fun planZone(
            list: ClearList,
            trip: PlanTrip,
        ): ZoneId = TripTree.zone(list, trip.lists, deviceZone.current())

        /** Runs [change] on the stop's plans as the screen has them, writing only the items it changed. */
        private fun planEdit(change: (PlanEditing, ListItem) -> List<ListItem>) {
            val (list, item) = editable() ?: return
            val trip = state.value.trip ?: return
            val stopItems = trip.items[list.id].orEmpty().ifEmpty { listOf(item) }
            val zone = planZone(list, trip)
            val editing =
                PlanEditing(
                    stopItems,
                    itemId,
                    zone,
                    TripTree.days(list, trip.lists, deviceZone.current()),
                    trip.shiftLaterPlans,
                ) { TripTime.localDate(clock.instant(), zone) }
            val changed = change(editing, item)
            val before = stopItems.associateBy { it.id }
            for (edited in changed) {
                val original = before[edited.id] ?: continue
                if (original == edited) continue
                write { repository.editItem(list, edited.id) { stored -> PlanEditing.applying(stored, original, edited) } }
            }
        }

        /** "Day": a day of the stop, or Ideas with null. */
        public fun setPlanDay(day: String?): Unit = planEdit { editing, _ -> editing.setDay(day) }

        /** "Time" switched on or off. */
        public fun setPlanTimed(on: Boolean): Unit = planEdit { editing, _ -> editing.setTimed(on) }

        /** "Starts": the minute of the day (0…1439) in the stop's zone. */
        public fun setPlanStart(minute: Int): Unit = planEdit { editing, _ -> editing.setStart(minute) }

        /** "Length": 0 No End, 1 Ends At, 2 Duration. */
        public fun setPlanLength(index: Int): Unit = planEdit { editing, _ -> editing.setLength(PlanLength.entries[index]) }

        /** "Ends": the minute of the day (never before the start). */
        public fun setPlanEnd(minute: Int): Unit = planEdit { editing, _ -> editing.setEnd(minute) }

        /** "Duration": minutes, 15 to 1440 in steps of 15. */
        public fun setPlanDuration(minutes: Int): Unit = planEdit { editing, _ -> editing.setDuration(minutes.coerceIn(15, 1440)) }

        /** A place picked in Find on Map, or null for Remove Place. */
        public fun setPlanPlace(place: Place?): Unit = planEdit { _, item -> listOf(PlanEditing.placed(item, place)) }

        /** "Booking Reference". */
        public fun setPlanBookingRef(text: String): Unit = planEdit { _, item -> listOf(PlanEditing.booked(item, text)) }

        /** "Cost" and "Currency": what [text] and [currency] mean together, or nothing while [text] isn't an amount. */
        public fun setPlanCost(
            text: String,
            currency: String,
            locale: Locale = Locale.getDefault(),
        ): Unit = planEdit { _, item -> listOf(PlanEditing.costed(item, text, currency, locale)) }

        // Link (iOS `ItemLinkSection`, ViewsItemLinkSection.swift)

        /**
         * The link field committed (iOS `ItemLinkSection.commit`): [link] is the normalised https link the section got from
         * `LinkUrl.edit`, or null to remove it. The page's preview loads by itself once it's stored. A viewer's copy
         * changes nothing.
         */
        public fun setLink(link: String?) {
            if (editable() == null) return
            committedLink = link
            // A different link, or none, clears the baseline in the same write (iOS `baselineAfterLinkChange`, §2.6).
            edit { it.copy(link = link, linkPrice = LinkPriceRules.baselineAfterLinkChange(it.link, link, it.linkPrice)) }
        }

        /**
         * The Link section's load returned (iOS `saveCommittedLinkPrice`, ViewsItemLinkSection.swift:219-225): a preview with a
         * price for the link this sheet committed, with a fresh fetch and no baseline that applies, saves it. Never for a link
         * merely on view, so opening Item Details writes nothing; checked again against the stored row as it is written.
         */
        private fun saveCommittedLinkPrice(
            preview: LinkPreview?,
            link: String,
        ) {
            val price = preview?.price
            saveBaseline { stored ->
                LinkPriceRules.toSaveAfterCommit(
                    committedLink,
                    price?.amountMinor,
                    price?.currency,
                    link,
                    linkPreviews.fetchedAt(link),
                    clock.instant(),
                    stored.linkPrice,
                    stored.link,
                    isEditable = true,
                )
            }
        }

        /**
         * Writes the baseline [decide] gives for the stored item, when it gives one and the sheet can edit: nothing is written
         * (no row write, no queued upsert) otherwise. [decide] runs again on the row as it is stored when the write happens.
         */
        private fun saveBaseline(decide: (ListItem) -> LinkPriceBaseline?) {
            val (list, _) = editable() ?: return
            write { savedBaseline(list, decide) }
        }

        /** [saveBaseline]'s write, true when something was written. */
        private suspend fun savedBaseline(
            list: ClearList,
            decide: (ListItem) -> LinkPriceBaseline?,
        ): Boolean {
            val stored = store.items(list.key).firstOrNull { it.id == itemId } ?: return false
            if (decide(stored) == null) return false
            var written = false
            repository.editItem(list, itemId) { latest ->
                decide(latest)?.let { baseline ->
                    written = true
                    latest.copy(linkPrice = baseline)
                } ?: latest
            }
            return written
        }

        /**
         * "Check Price Now" (iOS `checkPrice`, ViewsItemLinkSection.swift:~340): one tap, one request
         * ([LinkPreviews.check]). The only thing it may write is the starting price, and only when the item has none that
         * applies and this person can edit it; a viewer checks and never saves. Never the name, whatever title came back.
         */
        public fun checkPrice() {
            val link = state.value.item?.link ?: return
            writes.launch {
                val answer = linkPreviews.check(link) as? LinkPriceFetch.Preview ?: return@launch
                val price = answer.preview.price
                val (list, _) = editable() ?: return@launch
                val saved =
                    writeOrder.withLock {
                        savedBaseline(list) { item ->
                            LinkPriceRules
                                .toSave(
                                    price?.amountMinor,
                                    price?.currency,
                                    link,
                                    answer.fetchedAt,
                                    clock.instant(),
                                    item.linkPrice,
                                    item.link,
                                    isEditable = true,
                                ).takeIf {
                                    LinkPriceCheck.compare(item.linkPrice, item.link, price?.amountMinor, price?.currency) ==
                                        LinkPriceCheck.Comparison.FirstPrice
                                }
                        }
                    }
                if (saved) savedStartingPriceAt.value = linkPreviews.lastCheck(link)?.at
            }
        }

        // Details (V2 A12)

        /**
         * Keeps the editor's draft as the person's own. A new one the item already has a place for (its link, price or
         * notes; [link], [price] and [notes] are the sheet's names for them) goes there. False when it can't be kept.
         */
        internal fun saveDetail(
            draft: DetailDraft,
            locale: Locale,
            names: BuiltInNames,
        ): Boolean {
            val (_, item) = editable() ?: return false
            val currency = state.value.currencyCode
            val isPlan = state.value.isPlan
            // A linked row's price is its item's: the draft is read against that, and a price it sets goes there.
            val main = priced.value
            val shown = main?.let { item.priced(it.second) } ?: item
            val next = shown.saving(draft, locale, names, currency, isPlan) ?: return false
            detailUndo = item to if (main == null) next else next.priced(item)
            mainPriceUndo =
                main?.takeIf { next.priced(it.second) != next }?.let { (list, held) -> Triple(list, held, held.priced(next)) }
            // Made again from what is stored when it is written, so a change that arrived meanwhile is kept.
            edit { latest ->
                if (main == null) {
                    latest.saving(draft, locale, names, currency, isPlan) ?: latest
                } else {
                    latest.priced(main.second).saving(draft, locale, names, currency, isPlan)?.priced(latest) ?: latest
                }
            }
            mainPriceUndo?.let { (list, _, after) -> write { repository.editItem(list, after.id) { it.priced(after) } } }
            return true
        }

        /** "Remove Detail" or "This is right". */
        internal fun changeDetail(
            part: String,
            change: DetailChange,
        ) {
            val (_, item) = editable() ?: return
            val next = changedFacts(item.factsJson) { it.changed(part, change) } ?: return
            detailUndo = item to item.copy(factsJson = next.text)
            mainPriceUndo = null
            changeFacts(item) { it.changed(part, change) }
        }

        /** The place the person chose, written like any other change to the details. */
        internal fun setFacts(change: (ItemFacts) -> ItemFacts?): Boolean {
            val (_, item) = editable() ?: return false
            val next = changedFacts(item.factsJson, change) ?: return false
            detailUndo = item to item.copy(factsJson = next.text)
            mainPriceUndo = null
            return changeFacts(item, change)
        }

        private var detailUndo: Pair<ListItem, ListItem>? = null

        /** The item's own row before and after a detail priced it from a linked row. */
        private var mainPriceUndo: Triple<ClearList, ListItem, ListItem>? = null

        /** This row holding [other]'s price and budget amount. */
        private fun ListItem.priced(other: ListItem): ListItem =
            copy(estimatedPrice = other.estimatedPrice, costMinor = other.costMinor, currency = other.currency)

        /** Takes back the last change to the details: only what still holds what that change wrote. */
        internal fun undoDetail() {
            val (before, after) = detailUndo ?: return
            detailUndo = null
            mainPriceUndo?.let { (list, held, written) ->
                write { repository.editItem(list, held.id) { if (it.priced(written) == it) it.priced(held) else it } }
            }
            mainPriceUndo = null
            edit { latest ->
                latest.copy(
                    // "" says the details were taken away, so sync removes them everywhere.
                    factsJson = if (latest.factsJson == after.factsJson) before.factsJson ?: "" else latest.factsJson,
                    estimatedPrice = if (latest.estimatedPrice == after.estimatedPrice) before.estimatedPrice else latest.estimatedPrice,
                    costMinor = if (latest.costMinor == after.costMinor) before.costMinor else latest.costMinor,
                    currency = if (latest.currency == after.currency) before.currency else latest.currency,
                    link = if (latest.link == after.link) before.link else latest.link,
                    notes = if (latest.notes == after.notes) before.notes else latest.notes,
                )
            }
        }

        private fun changeFacts(
            item: ListItem,
            change: (ItemFacts) -> ItemFacts?,
        ): Boolean {
            if (changedFacts(item.factsJson, change) == null) return false
            // Made again from what is stored when it is written, so a change that arrived meanwhile is kept.
            edit { latest -> changedFacts(latest.factsJson, change)?.let { latest.copy(factsJson = it.text) } ?: latest }
            return true
        }

        // Delete and closing

        /** "Delete Item", confirmed: sent as a deletion first on a shared list, then gone here (no Undo, as on iOS). */
        public fun delete() {
            val (list, _) = editable() ?: return
            write { repository.deleteItem(list, itemId) }
        }

        /**
         * The sheet closed (iOS `onDisappear`): a name left empty is put back as it was, then, once every change is
         * stored, the device's due reminders are re-armed (a date changed, or anything else).
         */
        public fun dismissed() {
            editable()?.let { (_, item) ->
                ItemDetail.restoredName(typedName ?: item.name, originalName)?.let { restored ->
                    typedName = restored
                    edit { it.copy(name = restored) }
                }
            }
            write { dueReminders.refresh() }
        }
    }

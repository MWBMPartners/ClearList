package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.featureslogic.TripDayLink
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.AuthClient
import kotlinx.coroutines.flow.first
import java.util.Locale
import java.util.UUID

/**
 * What a list's screen is asked to do once it is up (docs/widgets/DESIGN.md W21, W22; iOS `ListOpenAction`): focus the add bar
 * (`clearlist://add`), open Shopping Mode (`shop`) or the Ticks to Approve sheet (`review`). The request is stored beside
 * [AppSetting.OPEN_LIST_ID] as `<list id lowercase>|<action>`, so a request can never act on another list.
 */
public enum class ListOpenAction(
    public val raw: String,
) {
    ADD("add"),
    SHOP("shop"),
    REVIEW("review"),
    ;

    /** The stored text for [listId] ([AppSetting.OPEN_LIST_ACTION]). */
    public fun stored(listId: String): String = "${listId.lowercase(Locale.ROOT)}|$raw"

    public companion object {
        /** The action waiting for [listId] in [stored]; null for another list's, or anything unknown. */
        public fun forList(
            stored: String?,
            listId: UUID,
        ): ListOpenAction? {
            val parts = stored?.split('|') ?: return null
            if (parts.size != 2 || parts[0] != Ids.wire(listId)) return null
            return entries.firstOrNull { it.raw == parts[1] }
        }
    }
}

/** What an open request does on the screen of the list it opened (iOS `ViewsListDetailView.runOpenAction`). */
public enum class OpenOutcome {
    /** The add bar takes focus and the keyboard comes up. */
    FOCUS_ADD,

    /** The person can no longer add: the list opens and says why. */
    REFUSE_ADD,
    OPEN_SHOPPING,
    OPEN_REVIEW,
    NOTHING,
}

/** The facts the screen holds about its list, for [ListOpenAction.outcome]. */
public data class OpenFacts(
    val isViewOnly: Boolean,
    val canAdd: Boolean,
    val isGrocery: Boolean,
    val isTemplate: Boolean,
    val itemsLeft: Int,
    val isSharedRemotely: Boolean,
    val canReview: Boolean,
)

/** Decides what [action] does given [facts]: the rules of iOS's `runOpenAction`. */
public fun ListOpenAction.outcome(facts: OpenFacts): OpenOutcome =
    when (this) {
        ListOpenAction.ADD ->
            when {
                facts.isViewOnly -> OpenOutcome.NOTHING
                facts.canAdd -> OpenOutcome.FOCUS_ADD
                else -> OpenOutcome.REFUSE_ADD
            }
        ListOpenAction.SHOP ->
            if (facts.isGrocery &&
                !facts.isTemplate &&
                !facts.isViewOnly &&
                facts.itemsLeft > 0
            ) {
                OpenOutcome.OPEN_SHOPPING
            } else {
                OpenOutcome.NOTHING
            }
        ListOpenAction.REVIEW -> if (facts.isSharedRemotely && facts.canReview) OpenOutcome.OPEN_REVIEW else OpenOutcome.NOTHING
    }

/** Where `clearlist://directions` goes (docs/widgets/DESIGN.md W21; iOS `DirectionsTarget`). */
public sealed interface DirectionsTarget {
    /** The maps app, with directions to the plan's place. */
    public data class Maps(
        val place: Place,
    ) : DirectionsTarget

    /** The plan has no place: the trip's day, as a Now and next tap opens it ([stopId] is the trip itself when the plan is unknown). */
    public data class Day(
        val tripId: String,
        val stopId: String,
        val day: String?,
    ) : DirectionsTarget

    /** An unknown trip: Home. */
    public data object None : DirectionsTarget
}

/** What the app does for the widget links that need its store and a maps app (iOS `ContentView.handleRoute`). */
public interface WidgetLinks {
    /** Whether [id] is a group this account can read (docs/widgets/DESIGN.md W13). */
    public suspend fun isVisibleGroup(id: UUID): Boolean

    public suspend fun directions(
        trip: UUID,
        plan: UUID,
    ): DirectionsTarget

    /** Opens the maps app with walking directions to [place]. */
    public fun openDirections(place: Place)

    public companion object {
        public val NONE: WidgetLinks =
            object : WidgetLinks {
                override suspend fun isVisibleGroup(id: UUID): Boolean = false

                override suspend fun directions(
                    trip: UUID,
                    plan: UUID,
                ): DirectionsTarget = DirectionsTarget.None

                override fun openDirections(place: Place): Unit = Unit
            }
    }
}

/** The links as the signed-in account's store answers them; [open] shows [WidgetLinks.openDirections]. */
public class StoreWidgetLinks(
    private val store: ListStore,
    private val auth: AuthClient,
    private val open: (Place) -> Unit,
) : WidgetLinks {
    override suspend fun isVisibleGroup(id: UUID): Boolean =
        store.copies(id).any { it.isGroup && !it.isArchived && it.isVisible(auth.accountScope) }

    override suspend fun directions(
        trip: UUID,
        plan: UUID,
    ): DirectionsTarget {
        val scope = auth.accountScope
        val root = store.copies(trip).firstOrNull { it.parentListId == null && !it.isArchived && !it.isTemplate && it.isVisible(scope) }
        if (root == null) return DirectionsTarget.None
        val tripId = Ids.wire(trip)
        val lists: List<ClearList> = store.observeTree(trip, scope).first()
        val byList = store.observeTreeItems(trip, scope).first()
        val (listId, item) =
            byList.entries.firstNotNullOfOrNull { (id, items) -> items.firstOrNull { it.id == plan }?.let { id to it } }
                ?: return DirectionsTarget.Day(tripId, tripId, null)
        if (lists.none { it.id == listId && it.isVisible(scope) }) return DirectionsTarget.Day(tripId, tripId, null)
        item.place?.let { return DirectionsTarget.Maps(it) }
        return DirectionsTarget.Day(tripId, Ids.wire(listId), item.dayDate)
    }

    override fun openDirections(place: Place): Unit = open(place)
}

/** The maps links a directions request opens: Google Maps' walking navigation, then its web page. */
public object DirectionsLink {
    /** `google.navigation:q=<lat>,<lng>&mode=w`: walking, as iOS's link carries no mode (W21). */
    public fun navigationUri(place: Place): String = "google.navigation:q=${place.latitude},${place.longitude}&mode=w"

    /** The same in a browser, for a device without the maps app. */
    public fun webUri(place: Place): String =
        "https://www.google.com/maps/dir/?api=1&destination=${place.latitude},${place.longitude}&travelmode=walking"
}

/** The stored trip day ([AppSetting.OPEN_TRIP_DAY]) for a [DirectionsTarget.Day] that names a day; null otherwise. */
internal fun dayLinkFor(target: DirectionsTarget.Day): String? =
    target.day?.let { TripDayLink.parse(target.stopId, it) }?.let(TripDayLink::stored)

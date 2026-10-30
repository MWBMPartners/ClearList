package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.LocationPermissions
import com.mwbm.clearlist.core.featureslogic.StoreArrival
import com.mwbm.clearlist.core.featureslogic.StoreArrivalNotification
import com.mwbm.clearlist.core.featureslogic.StoreGeofences
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.StoreLocation
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.UUID

/** A position on Earth (iOS `CLLocation`'s coordinate). */
public data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
)

/**
 * The saved stores (iOS `StoreLocation` rows; Room implements it). Device-only on Android: iOS keeps them in its
 * CloudKit store, which Android has no part in (PLAN §6.3).
 */
public interface StoreLocationStore {
    /** Every saved store in iOS's order ([StoreGeofences.ORDER]), now and after each change. */
    public fun stores(): Flow<List<StoreLocation>>

    /** Every saved store, in iOS's order. */
    public suspend fun all(): List<StoreLocation>

    public suspend fun store(id: UUID): StoreLocation?

    public suspend fun add(store: StoreLocation)

    /** Deletes whichever of [ids] are still saved. */
    public suspend fun delete(ids: Collection<UUID>)

    /** Links the store to [listId] (or to none); nothing for a store deleted meanwhile (iOS `ListViewSafety.isAvailable`). */
    public suspend fun setLinkedList(
        id: UUID,
        listId: UUID?,
    )

    /** Records a visit; nothing for a store deleted meanwhile. */
    public suspend fun markVisited(
        id: UUID,
        at: Instant,
    )
}

/** Where the device is and whether the app may know (iOS `CLLocationManager`'s location half; the platform implements it). */
public interface LocationProvider {
    /** Where location access stands now (iOS `authorizationStatus`). */
    public fun access(): LocationAccess

    /** The newest position the device holds (iOS `locationManager.location`), or null; nothing is asked of the GPS. */
    public suspend fun lastFix(): GeoPoint?

    /** A fresh one-shot position (iOS `requestLocation`), or null when access is missing or none could be had. */
    public suspend fun currentFix(): GeoPoint?
}

/**
 * Whether the app has asked for location (iOS knows from `CLAuthorizationStatus.notDetermined`; Android doesn't say, so
 * the app notes it). Device-only, like [NotificationPrompt].
 */
public class LocationPrompt(
    private val prefs: PreferenceStore,
) {
    public companion object {
        public const val KEY: String = "clearlist.location.askedWhenInUse"
    }

    /** True once the app has shown Android's location prompt. */
    public val hasAsked: Boolean get() = prefs.getString(KEY) == "1"

    /** The app is asking now. */
    public fun asking() {
        prefs.putString(KEY, "1")
    }
}

/** The geofences around saved stores (iOS region monitoring; Play services' `GeofencingClient` on Android). */
public fun interface Geofencing {
    /**
     * Replaces every monitored geofence with one per store in [stores], each alerting on entry only (iOS stops every
     * region, then starts one per store). Without background location access there is nothing to monitor with: the
     * old ones go and no new ones are added.
     */
    public suspend fun monitor(stores: List<StoreLocation>)
}

/** Posts an arrival notification (iOS `UNUserNotificationCenter.add`); the platform implements it. */
public fun interface StoreArrivalNotices {
    public fun post(notification: StoreArrivalNotification)
}

/**
 * Saved stores and their arrival alerts (iOS `LocationService`, ServicesLocationService.swift): the geofences around
 * the 20 most recently visited stores ([register]), saving and deleting stores (each re-registering, as iOS does),
 * entering a store's geofence ([entered]: the visit recorded at once, "You're at {store}" unless it alerted in the last
 * two hours), the store nearest a position, and the one-shot position fixes shopping and the store screen ask for.
 * Asking for location access is the screens'. Safe to call from any thread.
 */
public class LocationService(
    private val stores: StoreLocationStore,
    private val provider: LocationProvider,
    private val geofencing: Geofencing,
    private val notices: StoreArrivalNotices,
    /** Every stored copy of a list ([ListStore.copies]): the alert names the one this account sees. */
    private val listCopies: suspend (UUID) -> List<ClearList>,
    /** The account whose lists the alert may name (iOS `isVisibleToCurrentAccount`). */
    private val accountScope: () -> String,
    private val clock: () -> Instant,
) {
    /** One registration at a time, so a remove and an add from two callers never interleave. */
    private val registering = Mutex()

    /** The fix a shop started with (iOS keeps `locationManager.location` fresh with `refreshCurrentLocation`). */
    @Volatile private var latest: GeoPoint? = null

    /** Where location access stands (iOS `authorizationStatus`). */
    public fun access(): LocationAccess = provider.access()

    /** The stores, for Settings ▸ Store Locations. */
    public fun stores(): Flow<List<StoreLocation>> = stores.stores()

    // Geofencing

    /** iOS `registerGeofences`: the geofences become the 20 most recently visited stores with a possible position and radius. */
    public suspend fun register() {
        registering.withLock { geofencing.monitor(StoreGeofences.monitored(stores.all())) }
    }

    /** iOS `saveStore`: a new store at [at], linked to [linkedListId], then the geofences again. */
    public suspend fun saveStore(
        name: String,
        at: GeoPoint,
        linkedListId: UUID?,
    ): StoreLocation {
        val store =
            StoreLocation(
                name = name,
                latitude = at.latitude,
                longitude = at.longitude,
                linkedListId = linkedListId,
                createdAt = clock(),
            )
        stores.add(store)
        register()
        return store
    }

    /** A row's swipe Delete (iOS `deleteStores`): whichever of [ids] are still saved go, then the geofences again. */
    public suspend fun deleteStores(ids: Collection<UUID>) {
        stores.delete(ids)
        register()
    }

    /** The row's Linked List picker; nothing for a store deleted meanwhile. */
    public suspend fun link(
        storeId: UUID,
        listId: UUID?,
    ) {
        stores.setLinkedList(storeId, listId)
    }

    /**
     * iOS `handleRegionEntry`, for each geofence entered ([regionIds], the stores' ids): the visit is saved at once
     * (the app may have been started in the background just for this), and "You're at {store}" is posted unless the
     * store alerted in the last two hours, naming the linked list when this account sees it. Ids of no saved store
     * are ignored.
     */
    public suspend fun entered(regionIds: Collection<String>) {
        for (regionId in regionIds) {
            val id = runCatching { UUID.fromString(regionId) }.getOrNull() ?: continue
            val store = stores.store(id) ?: continue
            val scope = accountScope()
            val listName =
                store.linkedListId?.let { linked ->
                    listCopies(linked).firstOrNull { it.isVisible(scope) }?.name
                }
            val outcome = StoreArrival.entered(store, clock(), listName)
            outcome.store.lastVisitedAt?.let { stores.markVisited(id, it) }
            outcome.notification?.let(notices::post)
        }
    }

    // Positions

    /** iOS `nearbyStore`: the saved store nearest [at] within 200 m, if any. */
    public suspend fun nearbyStore(at: GeoPoint): StoreLocation? = StoreGeofences.nearbyStore(stores.all(), at.latitude, at.longitude)

    /** iOS `refreshCurrentLocation` as a shop starts, so Finish has a recent position: nothing without access. */
    public suspend fun refreshCurrentLocation() {
        if (!LocationPermissions.isAuthorized(provider.access())) return
        provider.currentFix()?.let { latest = it }
    }

    /** iOS `currentLocation`: the shop's own fix, else the newest the device holds. */
    public suspend fun currentLocation(): GeoPoint? = latest ?: provider.lastFix()

    /** A fresh position (iOS `requestCurrentLocation` once access is decided): null without access or a fix. */
    public suspend fun requestCurrentLocation(): GeoPoint? {
        if (!LocationPermissions.isAuthorized(provider.access())) return null
        return provider.currentFix()?.also { latest = it }
    }

    /**
     * After Finish (iOS `finishShopping`): whether to ask "Save Store Location?" — location allowed, a position known,
     * and no saved store within 200 m of it.
     */
    public suspend fun offersToSaveStore(): Boolean {
        if (!LocationPermissions.isAuthorized(provider.access())) return false
        val here = currentLocation() ?: return false
        return nearbyStore(here) == null
    }

    /**
     * "Save Store Location?" ▸ Save (ViewsShoppingModeView.swift:286-300): a fresh position, and the store saved there
     * linked to [linkedListId]; nothing saved when no position can be had.
     */
    public suspend fun saveStoreHere(
        name: String,
        linkedListId: UUID?,
    ): StoreLocation? = requestCurrentLocation()?.let { saveStore(name, it, linkedListId) }
}

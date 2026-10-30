package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.StoreArrivalNotification
import com.mwbm.clearlist.core.featureslogic.StoreGeofences
import com.mwbm.clearlist.core.model.StoreLocation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Saved stores in memory, in iOS's order. */
public class InMemoryStoreLocationStore(
    initial: List<StoreLocation> = emptyList(),
) : StoreLocationStore {
    private val rows = MutableStateFlow(initial.associateBy { it.id })

    override fun stores(): Flow<List<StoreLocation>> = rows.map { it.values.sortedWith(StoreGeofences.ORDER) }

    override suspend fun all(): List<StoreLocation> = rows.value.values.sortedWith(StoreGeofences.ORDER)

    override suspend fun store(id: UUID): StoreLocation? = rows.value[id]

    override suspend fun add(store: StoreLocation) {
        rows.value = rows.value + (store.id to store)
    }

    override suspend fun delete(ids: Collection<UUID>) {
        rows.value = rows.value - ids.toSet()
    }

    override suspend fun setLinkedList(
        id: UUID,
        listId: UUID?,
    ) {
        val store = rows.value[id] ?: return
        rows.value = rows.value + (id to store.copy(linkedListId = listId))
    }

    override suspend fun markVisited(
        id: UUID,
        at: Instant,
    ) {
        val store = rows.value[id] ?: return
        rows.value = rows.value + (id to store.copy(lastVisitedAt = at))
    }
}

/** Location access and positions a test sets; every fresh fix asked for is counted. */
public class FakeLocationProvider(
    @Volatile public var access: LocationAccess = LocationAccess.NOT_DETERMINED,
    @Volatile public var last: GeoPoint? = null,
    /** What the next fresh fix reads; null as if none could be had. */
    @Volatile public var current: GeoPoint? = null,
) : LocationProvider {
    @Volatile public var fixesAsked: Int = 0

    override fun access(): LocationAccess = access

    override suspend fun lastFix(): GeoPoint? = last.takeIf { access == LocationAccess.WHEN_IN_USE || access == LocationAccess.ALWAYS }

    override suspend fun currentFix(): GeoPoint? {
        if (access != LocationAccess.WHEN_IN_USE && access != LocationAccess.ALWAYS) return null
        fixesAsked++
        return current
    }
}

/** The geofences as set, each registration recorded; none without background access, as on Android. */
public class FakeGeofencing(
    private val provider: FakeLocationProvider? = null,
) : Geofencing {
    /** Each registration's stores, in order. */
    public val registrations: MutableList<List<StoreLocation>> = CopyOnWriteArrayList()

    /** The geofences monitored now. */
    public val monitored: List<StoreLocation> get() = registrations.lastOrNull().orEmpty()

    override suspend fun monitor(stores: List<StoreLocation>) {
        registrations += if (provider == null || provider.access == LocationAccess.ALWAYS) stores else emptyList()
    }
}

/** The arrival notifications posted. */
public class RecordingStoreArrivalNotices : StoreArrivalNotices {
    public val posted: MutableList<StoreArrivalNotification> = CopyOnWriteArrayList()

    override fun post(notification: StoreArrivalNotification) {
        posted += notification
    }
}

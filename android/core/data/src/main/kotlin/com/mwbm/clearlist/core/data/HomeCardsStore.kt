package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.Receipt
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * What the cards at the top of Home read and change, besides the lists (Room implements it in `:core:database`):
 * the newest receipt for Buy Again (iOS `HomeView.latestReceiptDescriptor`) and the trips still to offer as packing
 * lists (iOS `pendingTrips`). Both are this device's, whoever is signed in, as on iOS.
 */
public interface HomeCardsStore {
    /** The receipt with the latest date, or null without any; again after every change. */
    public fun latestReceipt(): Flow<Receipt?>

    /** Trips neither dismissed nor made into a list, soonest first. */
    public fun pendingTrips(): Flow<List<DetectedTrip>>

    /** Keeps a trip found in a shared booking (or the calendar), or updates it by id (iOS `modelContext.insert(trip)`). */
    public suspend fun saveTrip(trip: DetectedTrip)

    /**
     * Keeps the calendar's trips never suggested before (iOS `TravelDetectionService.unseenTrips` then `insert`): one per
     * event, none for an event already suggested in any state, so a dismissed or converted suggestion stays gone. Reads
     * and writes in one go, so two scans at once can't both add an event. Returns the trips kept.
     */
    public suspend fun addUnseenCalendarTrips(trips: List<DetectedTrip>): List<DetectedTrip>

    /** The trip card's ✕ (iOS `trip.isDismissed = true`). */
    public suspend fun dismissTrip(id: UUID)

    /** A packing list was made from the trip (iOS `isConvertedToList`, `convertedListID`). */
    public suspend fun markTripConverted(
        id: UUID,
        listId: UUID,
    )
}

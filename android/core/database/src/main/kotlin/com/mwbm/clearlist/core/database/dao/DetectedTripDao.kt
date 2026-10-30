package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.DetectedTripEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Dao
public interface DetectedTripDao {
    @Upsert
    public suspend fun upsert(trip: DetectedTripEntity)

    @Query("SELECT * FROM detected_trips")
    public suspend fun all(): List<DetectedTripEntity>

    /** Trips still to offer, soonest first (iOS `HomeView.pendingTrips`). */
    @Query("SELECT * FROM detected_trips WHERE isDismissed = 0 AND isConvertedToList = 0 ORDER BY startDate")
    public fun observePending(): Flow<List<DetectedTripEntity>>

    /** Every calendar event already suggested as a trip, in any state (iOS `unseenTrips`' `known` fetch). */
    @Query("SELECT calendarEventID FROM detected_trips WHERE calendarEventID IS NOT NULL")
    public suspend fun calendarEventIds(): List<String>

    /** The trip already made from a calendar event, if any. */
    @Query("SELECT * FROM detected_trips WHERE calendarEventID = :calendarEventID")
    public suspend fun forCalendarEvent(calendarEventID: String): List<DetectedTripEntity>

    @Query("DELETE FROM detected_trips WHERE id = :id")
    public suspend fun delete(id: UUID): Int

    /** The trip card's ✕ (iOS `trip.isDismissed = true`). */
    @Query("UPDATE detected_trips SET isDismissed = 1 WHERE id = :id")
    public suspend fun dismiss(id: UUID): Int

    /** A packing list was made from the trip. */
    @Query("UPDATE detected_trips SET isConvertedToList = 1, convertedListID = :listId WHERE id = :id")
    public suspend fun markConverted(
        id: UUID,
        listId: UUID,
    ): Int
}

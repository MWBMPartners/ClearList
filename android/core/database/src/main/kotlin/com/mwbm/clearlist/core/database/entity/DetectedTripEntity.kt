package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.model.TripType
import com.mwbm.clearlist.core.model.WeatherCategory
import java.time.Instant
import java.util.UUID

/** A trip suggested from the calendar or shared booking text (iOS `DetectedTrip`, `ModelsDetectedTrip.swift`). Device-only. */
@Entity(tableName = "detected_trips", indices = [Index("calendarEventID")])
public data class DetectedTripEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val destination: String = "",
    val startDate: Instant = Instant.now(),
    val endDate: Instant = Instant.now(),
    /** Stored raw and read leniently, as on iOS ("Road trip" is a road trip). */
    val tripTypeRaw: String = TripType.GENERAL.raw,
    val weatherCategoryRaw: String = WeatherCategory.MILD.raw,
    /** "calendar" or "shareSheet". */
    val source: String = "calendar",
    val calendarEventID: String? = null,
    val isDismissed: Boolean = false,
    val isConvertedToList: Boolean = false,
    val convertedListID: UUID? = null,
    val detectedAt: Instant = Instant.now(),
    val rawText: String? = null,
)

public fun DetectedTripEntity.toDomain(): DetectedTrip =
    DetectedTrip(
        id = id,
        destination = destination,
        startDate = startDate,
        endDate = endDate,
        tripTypeRaw = tripTypeRaw,
        weatherCategoryRaw = weatherCategoryRaw,
        source = source,
        calendarEventId = calendarEventID,
        isDismissed = isDismissed,
        isConvertedToList = isConvertedToList,
        convertedListId = convertedListID,
        detectedAt = detectedAt,
        rawText = rawText,
    )

public fun DetectedTrip.toEntity(): DetectedTripEntity =
    DetectedTripEntity(
        id = id,
        destination = destination,
        startDate = startDate,
        endDate = endDate,
        tripTypeRaw = tripTypeRaw,
        weatherCategoryRaw = weatherCategoryRaw,
        source = source,
        calendarEventID = calendarEventId,
        isDismissed = isDismissed,
        isConvertedToList = isConvertedToList,
        convertedListID = convertedListId,
        detectedAt = detectedAt,
        rawText = rawText,
    )

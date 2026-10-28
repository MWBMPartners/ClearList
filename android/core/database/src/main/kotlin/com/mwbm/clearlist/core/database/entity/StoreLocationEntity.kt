package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.PrimaryKey
import com.mwbm.clearlist.core.model.StoreLocation
import java.time.Instant
import java.util.UUID

/**
 * A saved store for arrival alerts (iOS `StoreLocation`,
 * `ModelsStoreLocation.swift`). Device-only. [linkedListID] is a plain list
 * id, as on iOS: deleting the list leaves the store, which then suggests nothing.
 */
@Entity(tableName = "store_locations")
public data class StoreLocationEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val name: String = "",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    /** Geofence radius in metres. */
    val radius: Double = 100.0,
    val linkedListID: UUID? = null,
    val createdAt: Instant = Instant.now(),
    val lastVisitedAt: Instant? = null,
)

public fun StoreLocationEntity.toDomain(): StoreLocation =
    StoreLocation(
        id = id,
        name = name,
        latitude = latitude,
        longitude = longitude,
        radius = radius,
        linkedListId = linkedListID,
        createdAt = createdAt,
        lastVisitedAt = lastVisitedAt,
    )

public fun StoreLocation.toEntity(): StoreLocationEntity =
    StoreLocationEntity(
        id = id,
        name = name,
        latitude = latitude,
        longitude = longitude,
        radius = radius,
        linkedListID = linkedListId,
        createdAt = createdAt,
        lastVisitedAt = lastVisitedAt,
    )

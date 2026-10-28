package com.mwbm.clearlist.core.model

import java.time.Instant
import java.util.UUID

/** A saved store for arrival alerts (iOS `StoreLocation`). Device-local. */
public data class StoreLocation(
    val id: UUID = UUID.randomUUID(),
    val name: String,
    val latitude: Double,
    val longitude: Double,
    /** Geofence radius in metres. */
    val radius: Double = 100.0,
    /** On arrival, suggest this list for shopping. */
    val linkedListId: UUID? = null,
    val createdAt: Instant = Instant.now(),
    val lastVisitedAt: Instant? = null,
)

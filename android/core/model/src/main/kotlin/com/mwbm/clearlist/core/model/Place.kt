package com.mwbm.clearlist.core.model

/**
 * A place on a list's event (and, from M5, an item): Apple Maps' name, address, coordinates, place ID and IANA zone
 * (iOS `Place`, ModelsPlace.swift:15-37; docs/plans/designs/M4-places-weather.md §1.1). Stored raw; readers bound it with
 * `ServerBounds.place` and use it only while the event's text names it (`EventPlace.effective`).
 */
public data class Place(
    val name: String,
    val address: String? = null,
    val latitude: Double,
    val longitude: Double,
    /** Apple Maps' place ID (iOS `appleMapsID`); places picked on Android have one only from `geocode`. */
    val appleMapsId: String? = null,
    /** The place's IANA zone (iOS `timeZoneID`), from MapKit on iPhone and the server's lookup on Android. */
    val timeZoneId: String? = null,
)

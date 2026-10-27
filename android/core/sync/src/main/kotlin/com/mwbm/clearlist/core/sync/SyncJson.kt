package com.mwbm.clearlist.core.sync

import kotlinx.serialization.json.Json

/** The JSON settings for server rows: tolerant of new columns, strict about numbers. */
public val SyncJson: Json =
    Json {
        ignoreUnknownKeys = true
        explicitNulls = true
        // NaN and infinity must fail as an encoding error, never reach the server (iOS RequestBodyEncodingTests).
        allowSpecialFloatingPointValues = false
    }

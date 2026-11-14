package com.mwbm.clearlist.core.common

import java.time.ZoneId

/**
 * The zone the phone is in now (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §3.3; iOS
 * `TimeZone.autoupdatingCurrent`, `\.deviceZone`, UtilitiesTripZone.swift). It is not the injected `Clock`'s zone: the app's
 * `Clock` is `Clock.systemUTC()`, which only gives instants, so a screen that read `clock.zone` believed every phone was in
 * UTC. The answer is read on each call, never kept, so it follows a change of the system's zone (Android resets the process's
 * default zone when it changes; `:core:platform`'s `DeviceZoneChanges` tells screens when to read it again).
 */
public fun interface DeviceZone {
    public fun current(): ZoneId

    public companion object {
        /** The system's zone, read at each call. */
        public val system: DeviceZone = DeviceZone { ZoneId.systemDefault() }
    }
}

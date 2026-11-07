package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant

/**
 * Until when an Edge function said it can't answer (its last 503's `retryAfter`): device state, not a setting, as iOS
 * keeps `clearlist.weather.unavailableUntil` in UserDefaults (ServicesWeatherService.swift:480-482, :673-677). Kept in
 * the sync-state [PreferenceStore] (never backed up, never synced, not cleared on sign-out), as seconds since 1970 in
 * Kotlin's locale-free decimal form. While it's closed nothing is asked: the strip hides for weather, and "Find on Map"
 * for places (M4 design §5).
 */
public class ServiceGate(
    private val prefs: PreferenceStore,
    public val key: String,
    private val clock: () -> Instant,
) {
    private val until = MutableStateFlow(prefs.getString(key)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0)

    /** Seconds since 1970 until which the service is unavailable; 0 when it never said so. */
    public val unavailableUntil: StateFlow<Double> = until.asStateFlow()

    /** False while the last 503 holds. */
    public fun isOpen(): Boolean = !(seconds(clock()) < until.value)

    /** Closes the gate for [seconds] from now (the reply's `retryAfter`, already clamped). */
    public fun close(seconds: Double) {
        val value = seconds(clock()) + seconds
        until.value = value
        prefs.putString(key, value.toString())
    }

    private fun seconds(instant: Instant): Double = instant.epochSecond + instant.nano / 1e9
}

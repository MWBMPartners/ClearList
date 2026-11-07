package com.mwbm.clearlist.core.model

/**
 * Settings ▸ Travel ▸ Temperature (iOS `TemperatureUnit`, UtilitiesWeather.swift:74-108). [raw] is what iOS saves under
 * `clearlist.temperatureUnit`. A local preference, not synced, like the other settings. The labels ("Automatic",
 * "Celsius (°C)", "Fahrenheit (°F)") are the settings screen's strings.
 */
public enum class TemperatureUnit(
    public val raw: String,
) {
    /** The locale's weather unit (Android 14's regional preference included). The default. */
    AUTO("auto"),
    CELSIUS("celsius"),
    FAHRENHEIT("fahrenheit"),
    ;

    /**
     * True for Fahrenheit (iOS `resolved(locale:)`, UtilitiesWeather.swift:99-107). [localePrefersFahrenheit] is what
     * Automatic follows (`TemperaturePreference.prefersFahrenheit` in `core/features-logic`).
     */
    public fun resolved(localePrefersFahrenheit: Boolean): Boolean =
        when (this) {
            AUTO -> localePrefersFahrenheit
            CELSIUS -> false
            FAHRENHEIT -> true
        }

    public companion object {
        /** A saved choice; unknown or empty values read as Automatic (iOS `TemperatureUnit.from`, UtilitiesWeather.swift:96). */
        public fun fromRaw(raw: String?): TemperatureUnit = entries.firstOrNull { it.raw == raw } ?: AUTO
    }
}

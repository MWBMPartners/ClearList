package com.mwbm.clearlist.core.model

/** Detected or chosen trip kind (iOS `ModelsEnums.swift` TripType). Local only. */
public enum class TripType(
    public val raw: String,
    public val displayName: String,
    public val emoji: String,
) {
    BEACH("beach", "Beach", "🏖️"),
    CITY("city", "City", "🏙️"),
    BUSINESS("business", "Business", "💼"),
    ADVENTURE("adventure", "Adventure", "🏔️"),
    SKI("ski", "Ski", "⛷️"),
    CAMPING("camping", "Camping", "🏕️"),
    ROAD_TRIP("roadTrip", "Road Trip", "🚗"),
    CRUISE("cruise", "Cruise", "🚢"),
    FAMILY("family", "Family", "👨‍👩‍👧‍👦"),
    GENERAL("general", "General", "✈️"),
    ;

    public companion object {
        public fun fromRaw(raw: String?): TripType? = entries.firstOrNull { it.raw == raw }
    }
}

/** The weather a trip's destination and month suggest (iOS WeatherCategory). Local only. */
public enum class WeatherCategory(
    public val raw: String,
    public val displayName: String,
) {
    TROPICAL("tropical", "Tropical"),
    WARM("warm", "Warm"),
    MILD("mild", "Mild"),
    COLD("cold", "Cold"),
    ARCTIC("arctic", "Arctic"),
    ;

    public companion object {
        public fun fromRaw(raw: String?): WeatherCategory? = entries.firstOrNull { it.raw == raw }
    }
}

/** How often a recurring item comes back (iOS RecurringInterval). Local only. */
public enum class RecurringInterval(
    public val raw: String,
    public val displayName: String,
) {
    WEEKLY("weekly", "Weekly"),
    BIWEEKLY("biweekly", "Every 2 Weeks"),
    MONTHLY("monthly", "Monthly"),
    ;

    public companion object {
        public fun fromRaw(raw: String?): RecurringInterval? = entries.firstOrNull { it.raw == raw }
    }
}

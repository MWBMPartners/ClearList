package com.mwbm.clearlist.core.model

/**
 * How a list row crosses an item out (Settings ▸ Lists ▸ "Cross Out With"; iOS `CrossOutGesture`,
 * UtilitiesCrossOut.swift:12-28). [raw] is what iOS saves under `clearlist.crossOutGesture`. A local preference, not
 * synced, like the other settings. The labels are the settings screen's strings.
 */
public enum class CrossOutGesture(
    public val raw: String,
) {
    /** A double tap crosses out; a single tap opens the item once the double-tap window has passed. The default. */
    DOUBLE_TAP("doubleTap"),

    /** Only the long-press menu crosses out; a tap opens the item at once. */
    LONG_PRESS("longPress"),
    ;

    public companion object {
        /** A saved choice; unknown or empty values read as Double Tap (iOS `CrossOutGesture.from`, UtilitiesCrossOut.swift:26-27). */
        public fun fromRaw(raw: String?): CrossOutGesture = entries.firstOrNull { it.raw == raw } ?: DOUBLE_TAP
    }
}

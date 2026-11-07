package com.mwbm.clearlist.core.designsystem

import androidx.annotation.StringRes

/**
 * The five looks people pick in Settings ▸ Appearance ▸ Style (iOS `AppStyle`, UtilitiesStyle.swift:20-44).
 * [raw] is the value iOS saves under `clearlist.appStyle` (UtilitiesStyle.swift:51).
 */
public enum class ClearlistStyle(
    public val raw: String,
    @param:StringRes public val displayName: Int,
    @param:StringRes public val summary: Int,
) {
    NATIVE("native", R.string.style_native, R.string.style_native_summary),
    LEDGER("ledger", R.string.style_ledger, R.string.style_ledger_summary),
    TINT("tint", R.string.style_tint, R.string.style_tint_summary),
    SOFT("soft", R.string.style_soft, R.string.style_soft_summary),
    COMPACT("compact", R.string.style_compact, R.string.style_compact_summary),
    ;

    public companion object {
        /** A saved style; anything else is Native, as on iOS (UtilitiesStyle.swift:67). */
        public fun fromRaw(raw: String?): ClearlistStyle = entries.firstOrNull { it.raw == raw } ?: NATIVE
    }
}

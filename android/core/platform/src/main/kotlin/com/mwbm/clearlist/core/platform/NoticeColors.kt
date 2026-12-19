package com.mwbm.clearlist.core.platform

import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.graphics.toArgb
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ListColors

/** The colour of the ongoing notices (docs/widgets/DESIGN.md §6.6): a list's colour as the app's style draws it. */
internal object NoticeColors {
    /**
     * `ListColors.of(hex, style, dark).base`: Ledger's ink, Native's darkened or lightened shade, and so on, for [styleRaw]
     * (`AppStyle.raw`; an unknown one is Native). A colour that doesn't parse gives [fallback].
     */
    fun accent(
        context: Context,
        hex: String,
        styleRaw: String,
        fallback: Int,
    ): Int {
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return runCatching { ListColors.of(hex, ClearlistStyle.fromRaw(styleRaw), night).base.toArgb() }.getOrDefault(fallback)
    }
}

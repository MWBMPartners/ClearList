package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.type.AppFont

/** Text iOS sets without a font of its own (pickers' dates and choices, "to", Close): the system font at 17. */
public fun systemText(color: Color): TextStyle = AppFont.app(ClearlistStyle.NATIVE, 17f).copy(color = color)

/** UIKit's `tertiarySystemFill` (the compact date picker's capsule): #767680 at 12%, 24% in dark mode. */
@Composable
@ReadOnlyComposable
public fun tertiaryFill(): Color = Color(0xFF767680).copy(alpha = if (ClearlistTheme.tokens.darkMode) 0.24f else 0.12f)

/** UIKit's (elevated) `systemBackground`, which iOS 26 fills a sheet with where no list draws the style's canvas. */
@Composable
@ReadOnlyComposable
public fun systemSheetBackground(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xFF1C1C1E) else Color.White

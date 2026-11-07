package com.mwbm.clearlist.core.designsystem.component

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

/**
 * How faded a crossed-out item draws (iOS `RowFade`, UtilitiesCrossOut.swift:72-79): 45%, or 70% when the system's
 * high-contrast text setting is on (iOS: Increase Contrast or Reduce Transparency), so the strike stays readable.
 */
public object CrossOutFade {
    public const val CROSSED_OUT: Float = 0.45f
    public const val CROSSED_OUT_HIGH_CONTRAST: Float = 0.7f

    public fun alpha(
        isCrossedOut: Boolean,
        highContrast: Boolean,
    ): Float =
        when {
            !isCrossedOut -> 1f
            highContrast -> CROSSED_OUT_HIGH_CONTRAST
            else -> CROSSED_OUT
        }
}

/** Overrides the system's high-contrast text setting, for tests and screenshots; null reads the device. */
public val LocalHighContrastText: ProvidableCompositionLocal<Boolean?> = staticCompositionLocalOf { null }

/**
 * Whether Settings ▸ Accessibility ▸ High contrast text is on (`Settings.Secure.high_text_contrast_enabled`; Android has
 * no public API for it). It follows the setting live, as SwiftUI's environment does on iOS, so a row already on screen
 * fades again when the setting is toggled (M2 review item 8b).
 */
@Composable
public fun rememberHighContrastText(): Boolean {
    val override = LocalHighContrastText.current
    val resolver = LocalContext.current.applicationContext.contentResolver
    DisposableEffect(resolver, override) {
        if (override != null) return@DisposableEffect onDispose {}
        HighContrastTextSetting.acquire(resolver)
        onDispose { HighContrastTextSetting.release() }
    }
    return override ?: HighContrastTextSetting.enabled.value
}

/**
 * The setting, observed once for the whole app while any row reads it: rows come and go as a list scrolls, and each
 * registering an observer of its own would cost a binder call per row. Main thread only (composition, effects and the
 * observer's main-looper handler).
 */
internal object HighContrastTextSetting {
    val enabled: MutableState<Boolean> = mutableStateOf(false)
    private var readers = 0
    private var observed: Pair<ContentResolver, ContentObserver>? = null

    fun acquire(resolver: ContentResolver) {
        readers += 1
        // The app has one resolver; a new one (a test's fresh application) replaces the old observation.
        if (observed?.first === resolver) return
        observed?.let { (old, observer) -> runCatching { old.unregisterContentObserver(observer) } }
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    enabled.value = read(resolver)
                }
            }
        val uri = Settings.Secure.getUriFor(HIGH_TEXT_CONTRAST_KEY)
        observed = if (runCatching { resolver.registerContentObserver(uri, false, observer) }.isSuccess) resolver to observer else null
        // Read when observing starts, and on every acquire if it couldn't start, so a change made while no row was on
        // screen is never missed.
        enabled.value = read(resolver)
    }

    fun release() {
        readers = (readers - 1).coerceAtLeast(0)
        if (readers > 0) return
        observed?.let { (resolver, observer) -> runCatching { resolver.unregisterContentObserver(observer) } }
        observed = null
    }

    private fun read(resolver: ContentResolver): Boolean =
        runCatching { Settings.Secure.getInt(resolver, HIGH_TEXT_CONTRAST_KEY, 0) == 1 }.getOrDefault(false)
}

private const val HIGH_TEXT_CONTRAST_KEY = "high_text_contrast_enabled"

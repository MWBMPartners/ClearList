package com.mwbm.clearlist.feature.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.mwbm.clearlist.core.data.SignInFlow
import com.mwbm.clearlist.core.data.SignInState
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The sign-in screen the app opens on, in each style, light and dark: src/test/screenshots/signin/signin-<style>-
 * <mode>.png beside docs/ios-reference/components/signin-<style>-<mode>.png (iOS's gate, `-clearlist.skippedAuth
 * NO`). `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class SignInScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun gate() {
        compose.showForCapture(style, dark) { SignInFrame { SignInScreen(SignInState(), SignInActions(continueWithoutSigningIn = {})) } }
        compose.onRoot().captureRoboImage("src/test/screenshots/signin/signin-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/**
 * Its other states in each style (light): "Signing in…" while an answer is exchanged, an error under the buttons, and
 * the sheet Settings and the share sheet open, with Cancel (src/test/screenshots/signin/<state>-<style>-light.png).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class SignInStatesScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(name: String) = compose.onRoot().captureRoboImage("src/test/screenshots/signin/$name-${style.raw}-light.png")

    @Test
    fun signingIn() {
        compose.showForCapture(style, dark = false) {
            SignInFrame { SignInScreen(SignInState(isSigningIn = true), SignInActions(continueWithoutSigningIn = {})) }
        }
        capture("signing-in")
    }

    @Test
    fun error() {
        compose.showForCapture(style, dark = false) {
            SignInFrame {
                SignInScreen(SignInState(errorMessage = SignInFlow.GOOGLE_UNAVAILABLE), SignInActions(continueWithoutSigningIn = {}))
            }
        }
        capture("error")
    }

    @Test
    fun sheet() {
        compose.showForCapture(style, dark = false) {
            CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                    SignInSheet(SignInState(), SignInActions(), onDismiss = {})
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        capture("sheet")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }
    }
}

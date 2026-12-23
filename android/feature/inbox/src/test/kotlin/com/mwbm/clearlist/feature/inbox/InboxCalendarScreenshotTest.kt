package com.mwbm.clearlist.feature.inbox

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.app.ActivityOptionsCompat
import com.mwbm.clearlist.core.data.FakePhoneCalendar
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * Adding to the calendar (A9) in the five styles: light, dark, font scale 2.0 and right to left
 * (src/test/screenshots/inbox-calendar/<state>-<style>-<mode>.png).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxCalendarScreenshotTest(
    private val style: ClearlistStyle,
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private val id = DestinationSamples.ACTION
    private var zone: TimeZone? = null
    private var request = 0

    private val owner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        request = requestCode
                    }
                }
        }

    @Before
    fun londonTime() {
        zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
    }

    @After
    fun restoreZone() {
        TimeZone.setDefault(zone)
    }

    private fun path(name: String) = "src/test/screenshots/inbox-calendar/$name-${style.raw}-$mode.png"

    private fun show(
        host: CalendarHost,
        state: InboxStoreState,
    ) {
        if (mode == "large") RuntimeEnvironment.setFontScale(2f)
        compose.setContentForCapture {
            val direction = if (mode == "rtl") LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                ClearlistTheme(style = style, darkMode = mode == "dark") {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                            InboxSheetContent(
                                host.now(state),
                                host,
                                InboxOpeners(),
                                onDone = {},
                            )
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(2_000)
    }

    private fun busy() =
        CalendarHost().also {
            it.calendar.events += CalendarHost.event(1)
            it.calendar.events += CalendarHost.event(2, "Swimming", minutes = 15)
        }

    private val waiting = DestinationSamples.state(DestinationSamples.booking("applied", DestinationSamples.chosen(true, null, null)))

    /** The line on the suggestion. */
    @Test
    fun line() {
        show(busy(), DestinationSamples.state(DestinationSamples.booking()))
        compose.onNodeWithTag(inboxCalendarClashTag(id)).performScrollTo()
        compose.captureRoot(path("line"))
    }

    /** The one question, after a tap made before the line could be seen. */
    @Test
    fun question() {
        val host =
            CalendarHost(FakePhoneCalendar(read = false, write = false)).also {
                it.calendar.events += CalendarHost.event(2, "Swimming", minutes = 15)
            }
        show(host, waiting)
        // By its action, not by touch: a touch's ripple runs on the real clock and shows through behind the question.
        compose.onNodeWithTag(inboxAddCalendarTag(id)).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(2_000)
        host.calendar.read = true
        compose.runOnIdle { owner.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent()) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureScreen(path("question"))
    }

    private fun addOne(host: CalendarHost) {
        show(host, waiting)
        tap(inboxAddCalendarTag(id))
        host.calendar.events += CalendarHost.event(5)
        compose.runOnIdle { owner.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent()) }
        compose.mainClock.advanceTimeBy(2_000)
    }

    /** Added, then an Undo that finds others invited. */
    @Test
    fun added() {
        val host = CalendarHost()
        addOne(host)
        compose.captureRoot(path("added"))
        host.calendar.events[0] = CalendarHost.event(5).copy(hasGuests = true)
        tap(inboxUndoTag(id))
        compose.captureRoot(path("left-alone"))
    }

    /** An Undo that finds the event changed. */
    @Test
    fun changed() {
        val host = CalendarHost()
        addOne(host)
        host.calendar.events[0] = CalendarHost.event(5, minutes = 60)
        tap(inboxUndoTag(id))
        compose.captureScreen(path("changed"))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { style -> listOf("light", "dark", "large", "rtl").map { arrayOf<Any>(style, it) } }
    }
}

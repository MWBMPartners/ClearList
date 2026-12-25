package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxSaveModel
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A new list from "Save To" (API_CONTRACT §22), in the five styles light, and one dark and one at font scale 2.0
 * (src/test/screenshots/inbox-new-list/<screen>-<style>-<mode>.png).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxNewListScreenshotTest(
    private val style: ClearlistStyle,
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        name: String,
        content: @Composable () -> Unit,
    ) {
        if (mode == "large") RuntimeEnvironment.setFontScale(2f)
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = mode == "dark") {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/inbox-new-list/$name-${style.raw}-$mode.png")
    }

    @Test
    fun picker() =
        shoot("picker") {
            InboxDestinationPicker(
                DestinationSamples.model(suggestion = null),
                Destination(false, "newList", null),
                {},
                {},
                newName = "Pottery",
            )
        }

    @Test
    fun suggestion() {
        val host =
            object : InboxHost by FakeInboxHost() {
                override suspend fun saveModel(action: InboxActionRow) =
                    InboxSaveModel(DestinationSamples.containers, emptyList(), newList = "Pottery")
            }
        val action =
            InboxActionRow(
                id = DestinationSamples.ACTION,
                importId = "i",
                kind = "item.save",
                payload = Json.parseToJsonElement("""{"title":"Blue bowl","new_ids":{"item":"${InboxSamples.id(420)}"},"facts":{"v":1}}"""),
                state = "proposed",
                version = 1,
            )
        shoot("suggestion") {
            Box(Modifier.padding(16.dp)) {
                InboxItemCard(action, InboxRow(id = "i"), host, RowUi(), canChoose = true, finish = {}, onDismiss = {}, onUndo = {})
            }
        }
    }

    @Test
    fun nothingFound() =
        shoot("nothing-found") {
            InboxSheetContent(
                DestinationSamples.state(DestinationSamples.booking()),
                ChoosingHost(DestinationSamples.model(suggestion = null)),
                InboxOpeners(),
                onDone = {},
            )
        }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries.map { arrayOf<Any>(it, "light") } +
                listOf(arrayOf(ClearlistStyle.NATIVE, "dark"), arrayOf(ClearlistStyle.NATIVE, "large"))
    }
}

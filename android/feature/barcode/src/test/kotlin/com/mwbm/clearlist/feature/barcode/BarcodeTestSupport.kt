package com.mwbm.clearlist.feature.barcode

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.BarcodeLookup
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.network.BarcodeLookupClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.testing.screenshot.setContentForCapture

/** A camera with nothing to show (iOS's simulator has none either): [read] stands in for a code coming into view. */
internal class FakeCamera(
    private val access: CameraAccess? = null,
) : BarcodeCamera {
    private var onCode: ((String) -> Unit)? = null

    val isShowing: Boolean get() = onCode != null

    fun read(code: String) {
        checkNotNull(onCode) { "The camera isn't showing" }(code)
    }

    override fun hardware(context: Context): CameraAccess? = access

    @Composable
    override fun Viewfinder(
        modifier: Modifier,
        onCode: (String) -> Unit,
    ) {
        this.onCode = onCode
        Box(modifier.background(Color.Black).testTag("camera"))
    }
}

/** Open Food Facts as a test scripts it: [answer] replies to every lookup, and each path asked for is kept. */
internal class FakeOpenFoodFacts : HttpTransport {
    val paths = mutableListOf<String>()
    var answer: suspend () -> HttpResponse = { HttpResponse(200, PRODUCT) }

    override suspend fun send(
        request: okhttp3.Request,
        timeout: kotlin.time.Duration,
    ): HttpResponse {
        paths += request.url.encodedPath
        return answer()
    }

    val lookup: BarcodeLookup get() = BarcodeLookup(BarcodeLookupClient(this))

    companion object {
        const val PRODUCT: String =
            """{"status":1,"product":{"product_name":"Lurpak Slightly Salted Butter","categories_tags":["en:dairies","en:butters"]}}"""
    }
}

/** An iPhone 17 Pro's screen in dp (402 × 874 pt), at 1.5×, in British English as the iOS references were taken. */
internal const val IPHONE_QUALIFIERS: String = "en-rGB-w402dp-h874dp-hdpi"

/** Shows [content] in [style] as a phone shows it (iOS's status bar and home indicator insets), once its window has drawn. */
internal fun ComposeContentTestRule.showForCapture(
    style: ClearlistStyle,
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    setContentForCapture {
        ClearlistTheme(style = style, darkMode = dark) {
            CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) { content() }
        }
    }
}

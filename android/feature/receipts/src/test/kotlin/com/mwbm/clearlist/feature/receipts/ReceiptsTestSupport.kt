package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.view.View
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import com.mwbm.clearlist.core.data.ClaudeReceiptService
import com.mwbm.clearlist.core.data.ReceiptPhoto
import com.mwbm.clearlist.core.data.ReceiptScanner
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.featureslogic.OcrLine
import com.mwbm.clearlist.core.network.AnthropicReceiptClient
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryAnthropicKeyStore
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import okhttp3.Request
import okio.Buffer
import java.time.Instant
import java.time.ZoneId
import kotlin.time.Duration

/** An iPhone 17 Pro's screen in dp (402 × 874 pt), at 1.5×, in British English as the iOS references were taken. */
internal const val IPHONE_QUALIFIERS: String = "en-rGB-w402dp-h874dp-hdpi"

internal object ReceiptSamples {
    val now: Instant = Instant.parse("2026-10-29T10:00:00Z")
    val london: ZoneId = ZoneId.of("Europe/London")
    val resets: Instant = Instant.parse("2026-11-01T00:00:00Z")
    val threeLeft: ScanBalance = ScanBalance(3, 4, resets)
    val noneLeft: ScanBalance = ScanBalance(0, 4, resets)

    /** The reason the AI read failed when the month's scans are used up, as the scanner shows it. */
    const val LIMIT_MESSAGE: String = "You've used your 4 free AI scans this month. Resets 1 Nov."

    /**
     * The photo the scanner shows while it reads: the till receipt tools/ios_gallery_scanner.patch draws for iOS's
     * references (`StyleGallery.receiptImage()`), 600 × 900, in the platform's monospace.
     */
    fun receiptPhoto(): Bitmap {
        val bitmap = createBitmap(600, 900)
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        val title =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textSize = 64f
                color = android.graphics.Color.BLACK
            }
        val body =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.MONOSPACE
                textSize = 34f
                color = android.graphics.Color.BLACK
            }
        // UIKit draws text from its top; Android from its baseline.
        canvas.drawText("TESCO", 205f, 60f - title.ascent(), title)
        val rows =
            listOf(
                "MILK" to "1.45",
                "BREAD" to "1.40",
                "EGGS" to "3.70",
                "BANANAS" to "0.95",
                "CHEDDAR" to "3.25",
                "" to "",
                "TOTAL" to "10.75",
            )
        rows.forEachIndexed { index, (name, price) ->
            val y = 220f + index * 70f - body.ascent()
            canvas.drawText(name, 50f, y, body)
            canvas.drawText(price, 550f - body.measureText(price), y, body)
        }
        return bitmap
    }

    val tillLines: List<OcrLine> =
        listOf(OcrLine("TESCO", 1f), OcrLine("MILK 1.45", 0.98f), OcrLine("BREAD 1.40", 0.7f), OcrLine("TOTAL 2.85", 1f))

    val edgeReceipt: String =
        """{"receipt":{"storeName":"Tesco","date":"2026-10-14","paymentMethod":"Contactless","subtotal":null,"tax":null,""" +
            """"total":2.85,"items":[{"name":"Tesco Semi Skimmed Milk","normalizedName":"semi skimmed milk","quantity":1,""" +
            """"unitPrice":1.45,"totalPrice":1.45,"confidence":0.97},{"name":"Hovis White Bread","normalizedName":"white bread",""" +
            """"quantity":1,"unitPrice":1.4,"totalPrice":1.4,"confidence":0.95}]},"freeScansRemaining":2,"freeScansPerMonth":4,""" +
            """"resetsAt":"2026-11-01T00:00:00Z"}"""

    val limitReply: String =
        """{"error":"You've used your 4 free AI scans this month.","code":"scan_limit","freeScansRemaining":0,""" +
            """"freeScansPerMonth":4,"resetsAt":"2026-11-01T00:00:00Z"}"""
}

/** The server, scripted: each path answers its replies in turn, held back until a test lets them go. */
internal class ScriptedServer : HttpTransport {
    class Reply(
        val status: Int,
        val body: String,
        val hold: CompletableDeferred<Unit>? = null,
    )

    private val replies = mutableMapOf<String, ArrayDeque<Reply>>()
    val requests: MutableList<Pair<String, String>> = mutableListOf()

    fun reply(
        path: String,
        status: Int,
        body: String,
        hold: CompletableDeferred<Unit>? = null,
    ) {
        replies.getOrPut(path) { ArrayDeque() }.addLast(Reply(status, body, hold))
    }

    override suspend fun send(
        request: Request,
        timeout: Duration,
    ): HttpResponse {
        val path = request.url.encodedPath
        val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
        requests += path to body
        val reply = replies[path]?.removeFirstOrNull() ?: return HttpResponse(404, """{"error":"not scripted"}""")
        reply.hold?.await()
        return HttpResponse(reply.status, reply.body)
    }
}

/** The scanner's reads over [server]: signed in as Sam or not, with or without a personal key. */
internal class ScannerGraph(
    signedIn: Boolean,
    personalKey: String? = null,
    scope: CoroutineScope,
    authScope: CoroutineScope,
) {
    val server = ScriptedServer()
    val keys = InMemoryAnthropicKeyStore().apply { personalKey?.let(::save) }
    private val config = SupabaseConfig("https://example.supabase.co", "anon-key")
    val auth: AuthClient =
        AuthClient(
            config,
            server,
            InMemorySessionStore(
                SupabaseSession("access-1", "refresh-1", ReceiptSamples.now.epochSecond + 3600, "user-sam").takeIf { signedIn },
            ),
            authScope,
            clock = { ReceiptSamples.now },
        )
    private val rpc = SupabaseRpc(config, auth, SupabaseRest(config, auth, InMemoryInviteTokenStore(), clock = { ReceiptSamples.now }))
    val allowance: ScanAllowance = ScanAllowance(auth, rpc::fetchScanBalance, scope)
    private val ai =
        ClaudeReceiptService(
            auth,
            { rpc.parseReceipt(it) },
            keys,
            AnthropicReceiptClient(server, "https://api.anthropic.com/v1/messages"),
            allowance,
            clock = { ReceiptSamples.now },
            zone = { ReceiptSamples.london },
        )
    val scanner: ReceiptScanner = ReceiptScanner(ai, { ReceiptSamples.now }, { ReceiptSamples.london })
}

/** Photos the test hands the scanner: a picked one by its Uri (or none), each reading [lines] on the device. */
internal class FakeImages(
    var lines: List<OcrLine> = ReceiptSamples.tillLines,
) : ReceiptImages {
    val picked: MutableMap<Uri, Bitmap> = mutableMapOf()
    var recognised: Int = 0
    var hold: CompletableDeferred<Unit>? = null

    override suspend fun load(uri: Uri): Bitmap? = picked[uri]

    override fun photo(bitmap: Bitmap): ReceiptPhoto =
        object : ReceiptPhoto {
            override suspend fun uploadJpeg(): ByteArray = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)

            override suspend fun recognisedLines(): List<OcrLine> {
                hold?.await()
                recognised++
                return lines
            }
        }
}

/** The scanner drawn in place over an iPhone 17 Pro's screen: 62 dp for its status bar, 34 for its home indicator. */
@Composable
internal fun Phone(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
        // What the sheet covers: the Analytics tab, here its canvas.
        Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
    }
}

/**
 * Shows [content] in [style], light or [dark], and makes sure its window has drawn it (the design system's
 * `setContentForCapture`, M6b): Robolectric sometimes leaves a Compose window that opens after another undrawn.
 */
internal fun ComposeContentTestRule.showForCapture(
    style: ClearlistStyle,
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    var view: View? = null
    setContent {
        view = LocalView.current
        ClearlistTheme(style = style, darkMode = dark) { Phone(content) }
    }
    runOnUiThread { view?.invalidate() }
    waitForIdle()
}

/** A camera that shows [frame] and hands it back when asked. */
internal class FakeCamera(
    private val frame: Bitmap? = null,
) : CameraSession {
    var captures: Int = 0
    private val image = frame?.asImageBitmap()

    @Composable
    override fun Viewfinder(modifier: Modifier) {
        if (image == null) {
            Box(modifier.background(Color(0xFF202020)))
        } else {
            Image(image, contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
        }
    }

    override suspend fun capture(): Bitmap? {
        captures++
        return frame
    }
}

/**
 * Draws every window again and waits until each has committed a frame of what Compose has now (as Home's screenshots
 * do, `:feature:home` HomeSamples.kt): at API 37 Robolectric draws windows for real on HWUI's render thread, and a
 * capture copies the frame a window last committed, which HWUI can leave uncommitted until the window draws another,
 * so a capture after an animation of layer properties alone could copy a stale frame. A frame that hasn't committed
 * within a few milliseconds is followed by another, which commits it.
 */
internal fun ComposeContentTestRule.awaitWindowsDrawn() {
    val views = onAllNodes(isRoot()).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view }
    for (window in views) {
        var committed = false
        val deadline = System.nanoTime() + DRAWN_TIMEOUT_NANOS
        while (!committed) {
            check(System.nanoTime() < deadline) { "A window committed no frame within ${DRAWN_TIMEOUT_NANOS / 1_000_000} ms" }
            runOnUiThread {
                window.viewTreeObserver.registerFrameCommitCallback { committed = true }
                window.invalidate()
            }
            val next = System.nanoTime() + COMMIT_WAIT_NANOS
            while (!committed && System.nanoTime() < next) {
                waitForIdle()
                if (!committed) Thread.sleep(1)
            }
        }
    }
}

/** How long a frame gets to commit (it takes a millisecond or two) before the window draws another. */
private const val COMMIT_WAIT_NANOS = 20_000_000L
private const val DRAWN_TIMEOUT_NANOS = 5_000_000_000L

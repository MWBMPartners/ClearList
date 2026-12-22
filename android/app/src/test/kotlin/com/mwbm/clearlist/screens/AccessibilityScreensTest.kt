package com.mwbm.clearlist.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult.AccessibilityCheckResultType
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import com.mwbm.clearlist.core.data.ReceiptPhoto
import com.mwbm.clearlist.core.featureslogic.OcrFragment
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.feature.receipts.ReceiptImages
import com.mwbm.clearlist.feature.receipts.ReceiptTextRecognizer
import com.mwbm.clearlist.feature.receipts.ReceiptsModule
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * TalkBack and touch on the main screens (M14a), walking each screen's semantics: every element a person can act on
 * says what it is (a label from inventory §6 or its own text) and, when tapped, what kind of thing it is (a role), each
 * screen has a heading, every touch target is at least 48 dp each way (Android's minimum; iOS's is 44 pt,
 * docs/ACCESSIBILITY.md), and Google's Accessibility Test Framework finds nothing to fix. Scan List's photos and their
 * text are the test's own (Robolectric has no ML Kit or photo library).
 */
@HiltAndroidTest
@UninstallModules(ReceiptsModule::class)
@Config(application = HiltTestApplication::class, qualifiers = "w360dp-h780dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class AccessibilityScreensTest : MainScreensTest() {
    /** Every photo picked opens. */
    @BindValue
    @JvmField
    val images: ReceiptImages =
        object : ReceiptImages {
            override suspend fun load(uri: Uri): Bitmap = createBitmap(8, 8)

            override fun photo(bitmap: Bitmap): ReceiptPhoto = error("Scan List reads the text itself")
        }

    /** Every photo reads as a short shopping list, Milk's emoji the gallery's (none chosen here). */
    @BindValue
    @JvmField
    val recognizer: ReceiptTextRecognizer =
        ReceiptTextRecognizer { listOf("- milk", "• Bread", "2) bananas", "Greek yoghurt").map { OcrFragment(it, 1f, null) } }

    @Test
    fun home() = check(Screen.HOME)

    @Test
    fun list() = check(Screen.LIST)

    @Test
    fun `item details`() = check(Screen.ITEM_DETAILS)

    @Test
    fun settings() = check(Screen.SETTINGS)

    @Test
    fun shopping() = check(Screen.SHOPPING)

    @Test
    fun analytics() = check(Screen.ANALYTICS)

    @Test
    fun `scan text`() = check(Screen.SCAN_TEXT)

    @Test
    fun `scan text preview`() = check(Screen.SCAN_TEXT_PREVIEW)

    @Test
    fun `v2 home`() = check(Screen.V2_HOME)

    @Test
    fun `v2 home section`() = check(Screen.V2_SECTION)

    @Test
    fun `v2 customise home`() = check(Screen.V2_CUSTOMISE)

    @Test
    fun `v2 groups`() = check(Screen.V2_GROUPS)

    @Test
    fun `v2 lists`() = check(Screen.V2_LISTS)

    @Test
    fun `v2 insights`() = check(Screen.V2_INSIGHTS)

    @Test
    fun `v2 home in Ledger`() {
        check(Screen.V2_HOME, AppStyle.LEDGER)
    }

    @Test
    fun `v2 groups in Ledger`() = check(Screen.V2_GROUPS, AppStyle.LEDGER)

    @Test
    fun `v2 lists in Ledger`() = check(Screen.V2_LISTS, AppStyle.LEDGER)

    @Test
    fun `v2 home in Tint`() {
        check(Screen.V2_HOME, AppStyle.TINT)
    }

    @Test
    fun `v2 groups in Tint`() = check(Screen.V2_GROUPS, AppStyle.TINT)

    @Test
    fun `v2 lists in Tint`() = check(Screen.V2_LISTS, AppStyle.TINT)

    @Test
    fun `v2 home in Soft`() {
        check(Screen.V2_HOME, AppStyle.SOFT)
    }

    @Test
    fun `v2 groups in Soft`() = check(Screen.V2_GROUPS, AppStyle.SOFT)

    @Test
    fun `v2 lists in Soft`() = check(Screen.V2_LISTS, AppStyle.SOFT)

    @Test
    fun `v2 home in Compact`() {
        check(Screen.V2_HOME, AppStyle.COMPACT)
    }

    @Test
    fun `v2 groups in Compact`() = check(Screen.V2_GROUPS, AppStyle.COMPACT)

    @Test
    fun `v2 lists in Compact`() = check(Screen.V2_LISTS, AppStyle.COMPACT)

    /** A list's add panel, toolbar and rows are each style's own: every style's list is walked. */
    @Test
    fun `list in Ledger`() = check(Screen.LIST, AppStyle.LEDGER)

    @Test
    fun `list in Tint`() = check(Screen.LIST, AppStyle.TINT)

    @Test
    fun `list in Soft`() = check(Screen.LIST, AppStyle.SOFT)

    @Test
    fun `list in Compact`() = check(Screen.LIST, AppStyle.COMPACT)

    private fun check(
        screen: Screen,
        style: AppStyle = AppStyle.NATIVE,
    ) {
        open(screen, style)
        val nodes = actionable()
        assert(nodes.isNotEmpty()) { "$screen: nothing to act on" }
        val problems =
            nodes.mapNotNull { unlabelled(it) } + nodes.mapNotNull { roleless(it) } + nodes.mapNotNull { tooSmall(it, nodes) } +
                listOfNotNull(headingless())
        assertEquals("$screen in $style:\n" + problems.joinToString("\n"), 0, problems.size)
        compose.enableAccessibilityChecks(validator())
        val roots = compose.onAllNodes(isRoot())
        for (index in roots.fetchSemanticsNodes().indices) roots[index].tryPerformAccessibilityChecks()
    }

    /** What a person can act on, on screen: tapped, held, typed in or toggled. */
    private fun actionable(): List<SemanticsNode> =
        compose
            .onAllNodes(isRoot())
            .fetchSemanticsNodes()
            .flatMap { root -> root.descendants() }
            .filter { node ->
                val config = node.config
                (
                    SemanticsActions.OnClick in config ||
                        SemanticsActions.OnLongClick in config ||
                        SemanticsActions.SetText in config ||
                        SemanticsProperties.ToggleableState in config
                ) &&
                    SemanticsProperties.Disabled !in config &&
                    node.boundsInRoot.width > 0f &&
                    node.boundsInRoot.height > 0f
            }

    private fun SemanticsNode.descendants(): List<SemanticsNode> = children.flatMap { listOf(it) + it.descendants() }

    private fun SemanticsNode.describe(): String {
        val config = config
        val words =
            listOfNotNull(
                config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(),
                config.getOrNull(SemanticsProperties.Text)?.joinToString(),
                config.getOrNull(SemanticsProperties.TestTag)?.let { "#$it" },
                config.getOrNull(SemanticsProperties.Role)?.toString(),
            ).filter { it.isNotBlank() }
        return "${words.joinToString(" ")} at ${boundsInRoot.dp()}"
    }

    private fun Rect.dp(): String =
        with(
            compose.density,
        ) { "(${left.toDp().value.toInt()}, ${top.toDp().value.toInt()}) ${width.toDp().value}×${height.toDp().value} dp" }

    /** No label: no content description, no text, and, for a field, no text or placeholder to read. */
    private fun unlabelled(node: SemanticsNode): String? {
        val config = node.config
        val label =
            config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(config.getOrNull(SemanticsProperties.EditableText)?.text)
        return if (label.none { it.isNotBlank() }) "unlabelled: ${node.describe()}" else null
    }

    /**
     * Tapped with no role: TalkBack says what it is (button, tab, switch, …) as VoiceOver reads iOS's traits. A field
     * and a toggle say it themselves.
     */
    private fun roleless(node: SemanticsNode): String? {
        val config = node.config
        val speaksForItself = SemanticsActions.SetText in config || SemanticsProperties.ToggleableState in config
        val tapped = SemanticsActions.OnClick in config
        return if (tapped && !speaksForItself && SemanticsProperties.Role !in config) "no role: ${node.describe()}" else null
    }

    /** No heading on the screen: iOS's navigation titles and section headers are headers to VoiceOver. */
    private fun headingless(): String? {
        val headings =
            compose
                .onAllNodes(isRoot())
                .fetchSemanticsNodes()
                .flatMap { it.descendants() }
                .filter { SemanticsProperties.Heading in it.config }
        return if (headings.isEmpty()) "no heading" else null
    }

    /**
     * A touch target under 48 dp each way. Compose reaches past an element drawn smaller (ViewConfiguration's
     * `minimumTouchTargetSize`, 48 dp): a touch that close goes to it, even inside a larger clickable around it, but
     * not inside another element, and where two such reaches meet, each gets the half nearer to it. So the reach that
     * counts stops at a neighbour's edge, or halfway to a neighbour that reaches too, and at the window's sides and
     * bottom; not at its top, where the status bar, drawn over edge to edge, takes touches for the app (Robolectric's
     * windows have no status bar for screens to pad below).
     */
    private fun tooSmall(
        node: SemanticsNode,
        all: List<SemanticsNode>,
    ): String? {
        val minimum = with(compose.density) { MINIMUM_TOUCH.toPx() }
        val own = node.layoutBounds()
        // Partly scrolled out of view: what's left of it is the scroll's doing, not its size.
        if (node.boundsInRoot.width < own.width - 1f || node.boundsInRoot.height < own.height - 1f) return null
        val window = node.windowBounds()
        val others = all.filter { it.id != node.id && !it.isAncestorOf(node) && !node.isAncestorOf(it) && it.root === node.root }

        fun reach(size: Float) = ((minimum - size) / 2).coerceAtLeast(0f)
        val (reachX, reachY) = reach(own.width) to reach(own.height)

        /** How far [own] reaches towards [edge], in a direction where [gapTo] gives each neighbour's distance. */
        fun extent(
            reachHere: Float,
            toEdge: Float,
            gaps: List<Pair<Float, Float>>,
        ): Float {
            var extent = minOf(reachHere, toEdge.coerceAtLeast(0f))
            for ((gap, theirReach) in gaps) extent = minOf(extent, if (theirReach > 0f) maxOf(gap / 2, gap - theirReach) else gap)
            return extent.coerceAtLeast(0f)
        }
        val sideBySide = others.map { it.layoutBounds() to it }.filter { (b, _) -> b.top < own.bottom && b.bottom > own.top }
        val stacked = others.map { it.layoutBounds() to it }.filter { (b, _) -> b.left < own.right && b.right > own.left }
        val left =
            extent(
                reachX,
                own.left - window.left,
                sideBySide.filter { it.first.right <= own.left }.map { (b, _) ->
                    own.left -
                        b.right to
                        reach(b.width)
                },
            )
        val right =
            extent(
                reachX,
                window.right - own.right,
                sideBySide.filter { it.first.left >= own.right }.map { (b, _) ->
                    b.left -
                        own.right to
                        reach(b.width)
                },
            )
        val up =
            extent(
                reachY,
                Float.POSITIVE_INFINITY,
                stacked.filter { it.first.bottom <= own.top }.map { (b, _) ->
                    own.top - b.bottom to
                        reach(b.height)
                },
            )
        val down =
            extent(
                reachY,
                window.bottom - own.bottom,
                stacked.filter { it.first.top >= own.bottom }.map { (b, _) ->
                    b.top -
                        own.bottom to
                        reach(b.height)
                },
            )
        val width = own.width + left + right
        val height = own.height + up + down
        return if (width < minimum - 0.5f || height < minimum - 0.5f) {
            with(compose.density) { "${width.toDp().value}×${height.toDp().value} dp to touch: ${node.describe()}" }
        } else {
            null
        }
    }

    /** Where it's laid out, whole, before any clip. */
    private fun SemanticsNode.layoutBounds(): Rect = Rect(positionInRoot, size.toSize())

    /** Its window's bounds: the root's. */
    private fun SemanticsNode.windowBounds(): Rect {
        var root = this
        while (true) root = root.parent ?: break
        return root.boundsInRoot
    }

    private fun SemanticsNode.isAncestorOf(other: SemanticsNode): Boolean {
        var parent = other.parent
        while (parent != null) {
            if (parent.id == id) return true
            parent = parent.parent
        }
        return false
    }

    private fun validator() =
        AccessibilityValidator().setRunChecksFromRootView(true).setThrowExceptionFor(AccessibilityCheckResultType.ERROR)

    private companion object {
        val MINIMUM_TOUCH = 48.dp
    }
}

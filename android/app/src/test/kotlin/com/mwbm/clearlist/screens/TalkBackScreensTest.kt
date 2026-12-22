package com.mwbm.clearlist.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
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
 * What TalkBack does with the main screens' accessibility nodes, as the emulator showed it doing (iteration 115,
 * docs/ACCESSIBILITY.md §5), walked over each screen's unmerged semantics, which Compose hands TalkBack node for node:
 *
 * - **A label read with the words it labels.** A merged element's content description is read *before* the words
 *   of its children, not in place of them, as an iOS `accessibilityLabel` replaces a button's: a list row read
 *   "Milk, details. Milk. Button". Words an element's label says for it are hidden from TalkBack.
 * - **A stop inside a button.** A merged element with nothing to do, inside one that has, is a stop of its own: the
 *   Collected toggle read "Show collected items", then its title again as a heading. iOS's button reads as one.
 * - **Actions TalkBack can't reach.** Its actions menu offers the focused element's actions only, and it focuses
 *   only what is merged, acts or speaks: a sheet's grabber, with Expand, Collapse and Dismiss and no label, was
 *   never focused.
 * - **Text out of order.** TalkBack focuses any text with nothing focusable around it, but Compose orders only what
 *   it marks focusable, which a text with an icon in its line isn't: the mic tip came between a row and its checkbox.
 */
@HiltAndroidTest
@UninstallModules(ReceiptsModule::class)
@Config(application = HiltTestApplication::class, qualifiers = "w360dp-h780dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class TalkBackScreensTest : MainScreensTest() {
    /** Scan List's photo opens, and reads as a short list (Robolectric has no ML Kit or photo library). */
    @BindValue
    @JvmField
    val images: ReceiptImages =
        object : ReceiptImages {
            override suspend fun load(uri: Uri): Bitmap = createBitmap(8, 8)

            override fun photo(bitmap: Bitmap): ReceiptPhoto = error("Scan List reads the text itself")
        }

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

    @Test
    fun `list in Ledger`() = check(Screen.LIST, AppStyle.LEDGER)

    @Test
    fun `list in Compact`() = check(Screen.LIST, AppStyle.COMPACT)

    private fun check(
        screen: Screen,
        style: AppStyle = AppStyle.NATIVE,
    ) {
        open(screen, style)
        val nodes =
            compose
                .onAllNodes(isRoot(), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .flatMap { listOf(it) + it.descendants() }
        val problems =
            nodes.flatMap { readTwice(it) } + nodes.mapNotNull { stopInsideButton(it) } + nodes.mapNotNull { unreachableActions(it) } +
                nodes.mapNotNull { outOfOrder(it) }
        assertEquals("$screen in $style:\n" + problems.joinToString("\n"), 0, problems.size)
    }

    /** A merged element's own label, then a child's words TalkBack reads after it. */
    private fun readTwice(node: SemanticsNode): List<String> {
        val label = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: return emptyList()
        if (!node.merges() || node.hidden()) return emptyList()
        return node.readWith().mapNotNull { child ->
            child.words().takeIf { it.isNotEmpty() }?.let { "\"$label\" is read with \"$it\" after it: ${node.describe()}" }
        }
    }

    /** The nodes TalkBack reads as part of [this]: its descendants down to the next stop of their own. */
    private fun SemanticsNode.readWith(): List<SemanticsNode> =
        shownChildren().filterNot { it.merges() }.flatMap { child ->
            (if (child.hidden()) emptyList() else listOf(child)) + child.readWith()
        }

    /** A merged element with nothing to do inside one that acts: two stops where iOS's button is one. */
    private fun stopInsideButton(node: SemanticsNode): String? {
        if (!node.merges() || node.acts() || node.hidden()) return null
        val button = node.ancestors().firstOrNull { it.merges() && it.acts() } ?: return null
        return "\"${node.words()}\" is a stop of its own inside ${button.describe()}"
    }

    /** Custom actions on something TalkBack never focuses: not merged, and saying nothing on its own. */
    private fun unreachableActions(node: SemanticsNode): String? {
        val actions = node.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        if (actions.isEmpty() || node.merges() || node.hidden()) return null
        val speaksAlone = node.words().isNotEmpty() && node.shownChildren().isEmpty() && node.ancestors().none { it.merges() }
        return if (speaksAlone) null else "${actions.joinToString { it.label }} can't be reached: ${node.describe()}"
    }

    /**
     * Words TalkBack focuses for having nothing focusable around them, which Compose leaves out of its order: a text
     * with something inside it (an icon in its line), so not a leaf. A group with stops inside it (a picker's
     * options) is named on the way in instead.
     */
    private fun outOfOrder(node: SemanticsNode): String? {
        if (node.merges() || node.hidden() || node.words().isEmpty() || node.shownChildren().isEmpty()) return null
        if (node.ancestors().any { it.merges() } || node.descendants().any { it.merges() }) return null
        return "out of TalkBack's order: ${node.describe()}"
    }

    private fun SemanticsNode.merges() = config.isMergingSemanticsOfDescendants

    private fun SemanticsNode.hidden() =
        SemanticsProperties.HideFromAccessibility in config || ancestors().any { SemanticsProperties.HideFromAccessibility in it.config }

    private fun SemanticsNode.acts() =
        SemanticsActions.OnClick in config ||
            SemanticsActions.OnLongClick in config ||
            SemanticsActions.SetText in config ||
            SemanticsProperties.ToggleableState in config

    private fun SemanticsNode.words(): String =
        listOfNotNull(
            config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(),
            config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text },
        ).filter { it.isNotBlank() }.joinToString(" ")

    private fun SemanticsNode.describe(): String {
        val tag = config.getOrNull(SemanticsProperties.TestTag)?.let { " #$it" }.orEmpty()
        return "${words().ifEmpty { "(no words)" }}$tag at $boundsInRoot"
    }

    /** What TalkBack is given: the unmerged tree less what `clearAndSetSemantics` replaced (tests still see it). */
    private fun SemanticsNode.shownChildren(): List<SemanticsNode> = if (config.isClearingSemantics) emptyList() else children

    private fun SemanticsNode.descendants(): List<SemanticsNode> = shownChildren().flatMap { listOf(it) + it.descendants() }

    private fun SemanticsNode.ancestors(): List<SemanticsNode> = generateSequence(parent) { it.parent }.toList()
}

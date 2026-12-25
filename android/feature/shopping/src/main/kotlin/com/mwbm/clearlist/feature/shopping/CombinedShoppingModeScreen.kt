package com.mwbm.clearlist.feature.shopping

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberItemPictures
import com.mwbm.clearlist.core.designsystem.component.rememberSheetClose
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.CombinedItem
import com.mwbm.clearlist.core.featureslogic.CombinedShoppingContent
import com.mwbm.clearlist.core.platform.AskForNotifications

/** What combined shopping mode's controls do. */
@Immutable
public class CombinedShoppingActions(
    /** A merged row swiped right. */
    public val collect: (rowId: String) -> Unit = {},
    /** A collected merged row swiped left. */
    public val uncollect: (rowId: String) -> Unit = {},
    /** The ✕: shopping mode closes, the lists as they are. */
    public val close: () -> Unit = {},
    /** Done Shopping: the summary. */
    public val done: () -> Unit = {},
    public val keepShopping: () -> Unit = {},
    public val finish: () -> Unit = {},
)

/**
 * Combined shopping mode over everything (iOS `CombinedShoppingModeView` in a `fullScreenCover`) on its view model:
 * while it shows, every shared list's channel is held and the screen stays awake if Settings ▸ Keep Screen On says
 * so. The ✕, Finish, or every list going close it ([onClose], once it has slid away); Back closes it too, or with the
 * summary up, goes back to the shop.
 *
 * The trip shows as an ongoing notification (iOS's Live Activity): the first time shopping mode shows, Android 13+
 * asks once for permission to post it, as the app asks only once ([AskForNotifications]); without it shopping goes
 * on with no notification.
 */
@Composable
public fun CombinedShoppingModeScreen(
    viewModel: CombinedShoppingViewModel,
    onClose: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    DisposableEffect(viewModel) {
        viewModel.shown()
        onDispose { viewModel.hidden() }
    }
    AskForNotifications(ask = true)
    val cover = rememberCoverState()
    val close = rememberSheetClose(cover::hide, onClose, remember { mutableStateOf(false) })
    // Every list was removed or became view-only (iOS `dismiss()` once `sourceLists` is empty), or Finish has run.
    LaunchedEffect(state.isGone, state.isFinished) { if (state.isGone || state.isFinished) close() }
    val actions =
        remember(viewModel) {
            CombinedShoppingActions(
                collect = viewModel::collect,
                uncollect = viewModel::uncollect,
                close = close,
                done = viewModel::done,
                keepShopping = viewModel::keepShopping,
                finish = { viewModel.finish() },
            )
        }
    FullScreenCover(cover, onBack = { if (state.showsSummary) viewModel.keepShopping() else close() }) {
        KeepScreenOn(state.keepScreenOn)
        CombinedShoppingMode(state, actions)
    }
}

/**
 * Combined shopping mode for [state] (iOS `CombinedShoppingModeView`'s `ShoppingModeScaffold`): "{emoji} {n} lists
 * combined" (or the one list left's name), the merged rows with the lists they come from, the collected rows and
 * Done Shopping, with the summary over them after Done. [initialShowCollected] opens the collected rows, for
 * screenshots.
 */
@Composable
internal fun CombinedShoppingMode(
    state: CombinedShoppingState,
    actions: CombinedShoppingActions,
    initialShowCollected: Boolean = false,
) {
    val content = state.content
    if (content == null) {
        Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas))
        return
    }
    val name = content.singleListName ?: stringResource(R.string.combined_shopping_lists_combined, content.sourceLists.size)
    val remembered = state.rememberedEmoji
    val pictures = rememberItemPictures()
    val row = { item: CombinedItem ->
        // An emoji chosen on any of its lists, else the drawing.
        val picture =
            item.sources.firstOrNull()?.let { (first, list) ->
                pictures.shown(item.shownEmoji(remembered), first.name, first.category, list.listType)
            }
        ShoppingRowModel(
            key = item.id,
            name = item.name,
            emoji = picture?.emoji,
            drawing = picture?.drawing,
            subtitle = item.shoppingSubtitle,
            quantity = item.quantity,
            unit = item.unit,
            isChecked = item.isChecked,
            canEdit = item.canEdit,
        )
    }
    // Remembered: the summary's spring recomposes this every frame, and the rows don't change with it.
    val sections =
        remember(content, remembered, pictures) {
            content.sections.map { section ->
                section.category to section.items.map(row)
            }
        }
    val collected = remember(content, remembered, pictures) { content.collected.map(row) }
    // The material blurs the shop under the summary (Android 12 and later; earlier ones draw only its wash).
    val blur by animateDpAsState(if (state.showsSummary) MATERIAL_BLUR else 0.dp, ClearlistMotion.iosSpring(0.4, 0.75), label = "material")
    val accent = ClearlistTheme.tokens.listBaseColor(content.accentColorHex)
    Box(Modifier.fillMaxSize()) {
        ShoppingScaffold(
            title = "${content.displayEmoji} $name",
            accent = accent,
            sections = sections,
            collected = collected,
            checkedCount = content.checkedCount,
            totalCount = content.totalCount,
            progress = content.progress,
            flashing = content.flashing,
            // iOS's combined scaffold says nothing about the route it follows.
            showsLearnedRoute = false,
            subtitleStyle = AppTextStyle.CAPTION,
            onCollect = actions.collect,
            onUncollect = actions.uncollect,
            onClose = actions.close,
            onDone = actions.done,
            initialShowCollected = initialShowCollected,
            // Under the summary the shop is out of reach, for TalkBack too.
            modifier =
                Modifier
                    .then(if (blur > 0.dp) Modifier.blur(blur) else Modifier)
                    .then(if (state.showsSummary) Modifier.semantics { hideFromAccessibility() } else Modifier),
        )
        if (state.showsSummary) CombinedSummaryOverlay(content, accent, actions.finish, actions.keepShopping)
    }
}

/**
 * The summary over the whole cover after Done Shopping (iOS `summaryOverlay`): ✅ and the count as solo shopping
 * says it ("{c} of {t}" over "items collected", [SummaryCount]), "From {n} lists", the note that Finish clears
 * permanent lists, then solo's Finish in the list's colour ([SummaryFinishButton]) and Keep Shopping. It fades and
 * scales in, as iOS's transition does. iOS draws it on `ultraThinMaterial`, a blur of the shop behind it with a pale
 * (or, in dark mode, dark) wash: Android blurs the shop
 * ([CombinedShoppingMode]) and draws the wash ([ultraThinMaterial]) over it, and the material's vibrant labels as
 * plain greys.
 */
@Composable
internal fun CombinedSummaryOverlay(
    content: CombinedShoppingContent,
    accent: Color,
    onFinish: () -> Unit,
    onKeepShopping: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val inPlace = LocalSheetsInPlace.current
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val alpha by animateFloatAsState(if (appeared) 1f else 0f, ClearlistMotion.iosSpring(0.4, 0.75), label = "summary")
    val scale by animateFloatAsState(if (appeared) 1f else 0.92f, ClearlistMotion.iosSpring(0.4, 0.75), label = "summary scale")
    val collected = if (content.totalCount == 1) R.string.shopping_summary_item_collected else R.string.shopping_summary_items_collected
    val count = stringResource(R.string.shopping_summary_count, content.checkedCount, content.totalCount)
    val summaryTitle = count + " " + stringResource(collected)
    Box(
        Modifier
            .fillMaxSize()
            .alpha(alpha.coerceIn(0f, 1f))
            .background(ultraThinMaterial())
            // The summary opens by itself: it is its own pane, and TalkBack reads it first (FL2-S1).
            .semantics {
                isTraversalGroup = true
                paneTitle = summaryTitle
            }
            // The shop under it takes no touches.
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() } },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .then(
                    if (inPlace != null) {
                        Modifier.padding(top = inPlace.topInset, bottom = inPlace.bottomInset)
                    } else {
                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                    },
                ).scale(scale),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            BasicText(stringResource(R.string.shopping_summary_emoji), Modifier.clearAndSetSemantics {}, style = appText(64f, colors.text))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                SummaryCount(content.checkedCount, content.totalCount)
                BasicText(
                    pluralStringResource(R.plurals.combined_summary_from, content.sourceLists.size, content.sourceLists.size),
                    style = appText(15f, colors.textSecondary),
                )
                if (content.clearsCollected) {
                    BasicText(
                        stringResource(R.string.combined_summary_clears),
                        Modifier.padding(start = 32.dp, end = 32.dp, top = 4.dp),
                        style = appText(AppTextStyle.FOOTNOTE, colors.textSecondary, FontWeight.Normal).copy(textAlign = TextAlign.Center),
                    )
                }
            }
            SummaryFinishButton(accent, onFinish)
            Box(
                Modifier.heightIn(min = MinTouch).clickable(role = Role.Button, onClick = onKeepShopping),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(R.string.shopping_summary_keep_shopping),
                    style = appText(15f, colors.textSecondary, FontWeight.Medium),
                )
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

/** How far the material blurs what's under it. */
private val MATERIAL_BLUR = 30.dp

/**
 * SwiftUI's `ultraThinMaterial`'s wash over the blurred shop, matched to the combined-summary-*.png references:
 * white reads about 245 and black about 31 under it.
 */
@Composable
private fun ultraThinMaterial(): Color = if (ClearlistTheme.tokens.darkMode) Color(0x8C383838) else Color(0x66E6E6E8)

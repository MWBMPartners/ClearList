package com.mwbm.clearlist.feature.shopping

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.QuantityFormat
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SwipeToConfirmRow
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.ShoppingModeContent
import com.mwbm.clearlist.core.featureslogic.ShoppingSummary
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.launch
import java.util.UUID

/** What shopping mode's controls do. */
@Immutable
public class ShoppingModeActions(
    /** A row swiped right. */
    public val collect: (itemId: UUID) -> Unit = {},
    /** A collected row swiped left. */
    public val uncollect: (itemId: UUID) -> Unit = {},
    public val tellEveryone: () -> Unit = {},
    /** The ✕: shopping mode closes, the list as it is. */
    public val close: () -> Unit = {},
    /** Done Shopping: the summary. */
    public val done: () -> Unit = {},
    public val keepShopping: () -> Unit = {},
    public val finish: () -> Unit = {},
    /**
     * The summary's Scan Receipt on a grocery list (iOS opens the receipt scanner for the list, then finishes): null,
     * and the button not drawn, until the receipt scanner exists (M11b).
     */
    public val scanReceipt: (() -> Unit)? = null,
)

/**
 * Solo shopping mode over everything (iOS `ShoppingModeView` in a `fullScreenCover`) on its view model: while it
 * shows, a shared list shows this user shopping and the screen stays awake if Settings ▸ Keep Screen On says so
 * (iOS `isIdleTimerDisabled`). The ✕, Finish, or the list going close it ([onClose], once it has slid away); Back
 * closes it too, or with the summary up, goes back to the shop.
 */
@Composable
public fun ShoppingModeScreen(
    viewModel: ShoppingModeViewModel,
    onClose: () -> Unit,
    onScanReceipt: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    DisposableEffect(viewModel) {
        viewModel.shown()
        onDispose { viewModel.hidden() }
    }
    val cover = rememberCoverState()
    val scope = rememberCoroutineScope()
    val closed by rememberUpdatedState(onClose)
    var closing by remember { mutableStateOf(false) }
    val close: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                cover.hide()
                closed()
            }
        }
    }
    // Sync or another device removed the list (iOS `dismiss()` when it isn't available), or Finish has run.
    LaunchedEffect(state.isGone, state.isFinished) { if (state.isGone || state.isFinished) close() }
    val actions =
        remember(viewModel, onScanReceipt) {
            ShoppingModeActions(
                collect = viewModel::collect,
                uncollect = viewModel::uncollect,
                tellEveryone = viewModel::tellEveryone,
                close = close,
                done = viewModel::done,
                keepShopping = viewModel::keepShopping,
                finish = { viewModel.finish() },
                scanReceipt = onScanReceipt,
            )
        }
    FullScreenCover(cover, onBack = { if (state.summary != null) viewModel.keepShopping() else close() }) {
        KeepScreenOn(state.keepScreenOn)
        ShoppingMode(state, actions)
    }
}

/** Keeps the screen awake while shown ([keep]; iOS `UIApplication.shared.isIdleTimerDisabled`), and lets it sleep after. */
@Composable
internal fun KeepScreenOn(keep: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, keep) {
        view.keepScreenOn = keep
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * Shopping mode for [state] (iOS `ShoppingModeScaffold` and `ShoppingSummaryView`): the header, progress, the aisles
 * still to get, the collected rows and the bar at the foot, with the summary over them after Done Shopping.
 * [initialShowCollected] opens the collected rows, for screenshots.
 */
@Composable
internal fun ShoppingMode(
    state: ShoppingModeState,
    actions: ShoppingModeActions,
    initialShowCollected: Boolean = false,
) {
    val colors = ClearlistTheme.colors
    val content = state.content
    if (content == null) {
        Box(Modifier.fillMaxSize().background(colors.canvas))
        return
    }
    Box(Modifier.fillMaxSize()) {
        ShoppingModeScaffold(state, content, actions, initialShowCollected)
        state.summary?.let { summary ->
            ShoppingSummaryOverlay(
                summary = summary,
                accent = listAccent(content.list),
                onFinish = actions.finish,
                onKeepShopping = actions.keepShopping,
                onScanReceipt = actions.scanReceipt?.takeIf { summary.isGrocery },
            )
        }
    }
}

/** The list's colour as this style draws it (iOS `accentColor`: `listColors(hex).base`; Ledger's is its ink). */
@Composable
internal fun listAccent(list: ClearList): Color = ClearlistTheme.tokens.listColors(list.accentColorHex).base

@Composable
private fun ShoppingModeScaffold(
    state: ShoppingModeState,
    content: ShoppingModeContent,
    actions: ShoppingModeActions,
    initialShowCollected: Boolean,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val accent = listAccent(content.list)
    val inPlace = LocalSheetsInPlace.current
    var showCollected by rememberSaveable { mutableStateOf(initialShowCollected) }
    Column(Modifier.fillMaxSize().background(colors.canvas)) {
        // The status bar's band (iOS lays the scaffold out in the safe area, its canvas behind the status bar).
        if (inPlace != null) Spacer(Modifier.height(inPlace.topInset)) else Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
        Header(content, state, accent, actions)
        ProgressBar(content)
        if (content.showsLearnedRoute) LearnedRouteIndicator(accent)
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            sections(content, state.rememberedEmoji, actions)
            collected(content, state.rememberedEmoji, showCollected, actions) { showCollected = !showCollected }
            // Breathing room above the bar at the foot.
            item(key = "foot") { Spacer(Modifier.height(100.dp)) }
        }
        BottomBar(content, state.currencyCode, accent, actions)
    }
}

// Header (iOS `headerSection`)

@Composable
private fun Header(
    content: ShoppingModeContent,
    state: ShoppingModeState,
    accent: Color,
    actions: ShoppingModeActions,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                content.list.name,
                Modifier.semantics { heading() },
                style = appText(AppTextStyle.TITLE2, colors.text, FontWeight.Bold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText(
                stringResource(R.string.shopping_mode_count, content.checkedCount, content.totalCount),
                style = appText(AppTextStyle.BODY, colors.textSecondary, FontWeight.Normal),
            )
            if (content.offersTellEveryone) TellEveryone(state, accent, actions.tellEveryone)
        }
        val close = stringResource(R.string.shopping_mode_close)
        Box(
            Modifier
                .size(44.dp)
                .clickable(interactionSource = null, indication = ripple(bounded = false, radius = 22.dp), role = Role.Button) {
                    actions.close()
                }.semantics { contentDescription = close },
            contentAlignment = Alignment.Center,
        ) { Symbol("xmark.circle.fill", 30f, colors.textTertiary.copy(alpha = 0.5f)) }
    }
}

/** "Tell everyone you're shopping" (`megaphone.fill`), then "Everyone knows you're shopping" (`checkmark.circle.fill`). */
@Composable
private fun TellEveryone(
    state: ShoppingModeState,
    accent: Color,
    onTap: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val isDone = state.toldEveryone || state.tellingEveryone
    val title = stringResource(if (state.toldEveryone) R.string.shopping_mode_everyone_knows else R.string.shopping_mode_tell_everyone)
    val tint = if (isDone) colors.textSecondary else accent
    val text = appText(AppTextStyle.SUBHEADLINE, tint, FontWeight.SemiBold)
    Row(
        Modifier
            .padding(top = 4.dp)
            .heightIn(min = 34.dp)
            .clip(StyleMetrics.Capsule)
            .background(accent.copy(alpha = 0.12f), StyleMetrics.Capsule)
            .clickable(enabled = !isDone, role = Role.Button, onClick = onTap)
            .padding(horizontal = 12.dp)
            .testTag("tell-everyone"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(if (state.toldEveryone) "checkmark.circle.fill" else "megaphone.fill", text.fontSize.value, tint)
        BasicText(title, style = text)
    }
}

// Progress (iOS `progressBar`, `learnedRouteIndicator`)

@Composable
private fun ProgressBar(content: ShoppingModeContent) {
    val colors = ClearlistTheme.colors
    val progress by animateFloatAsState(content.progress.toFloat(), ClearlistMotion.standard(), label = "shopping progress")
    val label = stringResource(R.string.shopping_mode_progress)
    val value = stringResource(R.string.shopping_mode_progress_value, content.checkedCount, content.totalCount)
    Box(
        Modifier
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp)
            .fillMaxWidth()
            .height(8.dp)
            .clip(StyleMetrics.Capsule)
            .background(colors.track)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = value
            },
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .clip(StyleMetrics.Capsule)
                .background(colors.accentFill),
        )
    }
}

@Composable
private fun LearnedRouteIndicator(accent: Color) {
    val colors = ClearlistTheme.colors
    // The scaffold's VStack centres it.
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // An Image with no font of its own takes the body size.
        Symbol("mappin.circle.fill", appText(AppTextStyle.BODY, accent, FontWeight.Normal).fontSize.value, accent)
        BasicText(
            stringResource(R.string.shopping_mode_usual_path),
            style = appText(AppTextStyle.CAPTION, colors.textSecondary, FontWeight.Normal),
        )
    }
}

// The rows (iOS `itemList`)

@OptIn(ExperimentalFoundationApi::class)
private fun LazyListScope.sections(
    content: ShoppingModeContent,
    remembered: Map<String, String>,
    actions: ShoppingModeActions,
) {
    for (section in content.sections) {
        stickyHeader(key = "aisle-${section.category.raw}", contentType = "aisle") { SectionHeader(section.category.displayName) }
        for (item in section.items) {
            item(key = item.id.toString(), contentType = "row") {
                Column(Modifier.animateItem()) {
                    SwipeToConfirmRow(
                        isChecked = false,
                        onSwipeConfirm = { actions.collect(item.id) },
                        isEnabled = content.canEdit && !item.isChecked,
                    ) { ShoppingRow(item, ItemEmoji.shown(item.emoji, item.name, remembered), item.id in content.flashing) }
                    Separator()
                }
            }
        }
    }
}

private fun LazyListScope.collected(
    content: ShoppingModeContent,
    remembered: Map<String, String>,
    showCollected: Boolean,
    actions: ShoppingModeActions,
    onToggle: () -> Unit,
) {
    if (content.collected.isEmpty()) return
    item(key = "collected-toggle", contentType = "toggle") { CollectedToggle(content.collected.size, showCollected, onToggle) }
    if (!showCollected) return
    for (item in content.collected) {
        item(key = "collected-${item.id}", contentType = "row") {
            Column(Modifier.animateItem()) {
                SwipeToConfirmRow(
                    isChecked = true,
                    onSwipeConfirm = { actions.uncollect(item.id) },
                    isEnabled = content.canEdit,
                ) { ShoppingRow(item, ItemEmoji.shown(item.emoji, item.name, remembered), isFlashing = false) }
                Separator()
            }
        }
    }
}

/** An aisle's name, 20 bold on the canvas, pinned while its rows scroll under it. */
@Composable
private fun SectionHeader(title: String) {
    val colors = ClearlistTheme.colors
    Row(Modifier.fillMaxWidth().background(colors.canvas).padding(horizontal = 20.dp, vertical = 12.dp)) {
        BasicText(title, Modifier.semantics { heading() }, style = appText(20f, colors.text, FontWeight.Bold))
    }
}

/**
 * One row (iOS `ShoppingModeRow`): the chosen emoji, 40 in a 52 column; the name, title3 bold, struck through once
 * collected; the notes under it; the amount on the right. Just collected, it's washed green for its last half second.
 */
@Composable
private fun ShoppingRow(
    item: ListItem,
    emoji: String?,
    isFlashing: Boolean,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val background by animateColorAsState(
        if (isFlashing) tokens.system.green.copy(alpha = 0.15f) else colors.surface,
        tween(300, easing = ClearlistEasing.EaseOut),
        label = "flash",
    )
    Row(
        Modifier.fillMaxWidth().background(background).padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (emoji != null) {
            Box(Modifier.width(52.dp).alpha(if (item.isChecked) 0.45f else 1f), contentAlignment = Alignment.Center) {
                BasicText(emoji, style = appText(40f, colors.text))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // A collected name in UIKit's secondary label colour (SwiftUI `Color.secondary`, shopping-basket-*.png).
            val name = appText(AppTextStyle.TITLE3, if (item.isChecked) secondaryLabel() else colors.text, FontWeight.Bold)
            BasicText(
                item.name,
                style = if (item.isChecked) name.copy(textDecoration = TextDecoration.LineThrough) else name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            item.notes?.let {
                // `.tertiary` in a full-screen cover is UIKit's tertiary label (the placeholder grey), not the style's.
                BasicText(
                    it,
                    style = appText(AppTextStyle.SUBHEADLINE, tokens.system.placeholder, FontWeight.Normal),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val quantity = QuantityFormat.text(item.quantity, item.unit, LocalLocale.current.platformLocale)
        if (quantity.isNotEmpty()) {
            BasicText(
                quantity,
                style = appText(AppTextStyle.BODY, colors.textSecondary, FontWeight.Medium).copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}

/** UIKit's `secondaryLabel` (SwiftUI `Color.secondary`): #3C3C43 at 60%, or #EBEBF5 at 60% in dark mode. */
@Composable
private fun secondaryLabel(): Color = if (ClearlistTheme.tokens.darkMode) Color(0x99EBEBF5) else Color(0x993C3C43)

/** The 1 pt line under each row, 20 in from the leading edge. */
@Composable
private fun Separator() {
    Box(
        Modifier
            .padding(start = 20.dp)
            .fillMaxWidth()
            .height(1.dp)
            .background(ClearlistTheme.colors.separator),
    )
}

/** "Show Collected (3)" / "Hide Collected" with the green tick and a chevron, on the canvas. */
@Composable
private fun CollectedToggle(
    count: Int,
    showing: Boolean,
    onToggle: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val text = appText(15f, colors.textSecondary, FontWeight.Medium)
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.canvas)
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("checkmark.circle.fill", 15f, tokens.system.green)
        BasicText(
            if (showing) {
                stringResource(
                    R.string.shopping_mode_hide_collected,
                )
            } else {
                stringResource(R.string.shopping_mode_show_collected, count)
            },
            Modifier.weight(1f),
            style = text,
        )
        Symbol(if (showing) "chevron.up" else "chevron.down", 15f, colors.textSecondary)
    }
}

// The foot (iOS `bottomBar`)

@Composable
private fun BottomBar(
    content: ShoppingModeContent,
    currencyCode: String,
    accent: Color,
    actions: ShoppingModeActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val inPlace = LocalSheetsInPlace.current
    // Ledger's black button, Compact's amber; the list's colour elsewhere.
    val doneColor =
        when (tokens.style) {
            ClearlistStyle.LEDGER -> colors.cta
            ClearlistStyle.COMPACT -> colors.accent
            else -> accent
        }
    val basket = content.basketTotal
    val locale = LocalLocale.current.platformLocale
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.separator))
        // The running total of what's collected: only once something collected has a price.
        if (basket != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 20.dp,
                        end = 20.dp,
                        top = 12.dp,
                        bottom = 4.dp,
                    ).semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Symbol("cart.fill", 14f, colors.textSecondary)
                    BasicText(stringResource(R.string.shopping_mode_basket), style = appText(14f, colors.textSecondary, FontWeight.Medium))
                }
                BasicText(CurrencyFormat.asCurrency(basket, currencyCode, locale), style = appDigits(22f, colors.text, FontWeight.Bold))
                content.budget?.let { budget ->
                    Spacer(Modifier.width(8.dp))
                    BasicText(
                        stringResource(R.string.shopping_mode_of_budget, CurrencyFormat.asCurrencyWhole(budget, currencyCode, locale)),
                        style = appText(14f, colors.textSecondary),
                    )
                }
            }
        }
        AccentButton(
            stringResource(R.string.shopping_mode_done),
            actions.done,
            Modifier.padding(start = 20.dp, end = 20.dp, top = if (basket == null) 14.dp else 8.dp),
            color = doneColor,
            symbol = "checkmark.circle.fill",
        )
        Spacer(Modifier.height(28.dp))
        // The bar's surface runs on under the navigation bar or home indicator.
        if (inPlace !=
            null
        ) {
            Spacer(Modifier.height(inPlace.bottomInset))
        } else {
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}

// The summary (iOS `ShoppingSummaryView`)

/**
 * The card over the dimmed shop after Done Shopping: ✅, "{c} of {t}", "items collected", the permanent list's note,
 * then Scan Receipt (grocery lists, when the scanner is there), Finish and Keep Shopping. A tap on the dim keeps
 * shopping. The card scales in and its parts fade in one after the other, as on iOS.
 */
@Composable
internal fun ShoppingSummaryOverlay(
    summary: ShoppingSummary,
    accent: Color,
    onFinish: () -> Unit,
    onKeepShopping: () -> Unit,
    onScanReceipt: (() -> Unit)?,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val emojiScale by animateFloatAsState(if (appeared) 1f else 0.3f, ClearlistMotion.iosSpring(0.5, 0.6), label = "summary emoji")
    val countAlpha by animateFloatAsState(if (appeared) 1f else 0f, tween(300, 180, ClearlistEasing.EaseOut), label = "summary count")
    val buttonsAlpha by animateFloatAsState(if (appeared) 1f else 0f, tween(300, 320, ClearlistEasing.EaseOut), label = "summary buttons")
    val cardScale by animateFloatAsState(if (appeared) 1f else 0.88f, ClearlistMotion.iosSpring(0.45, 0.72), label = "summary card")
    val keepShopping = stringResource(R.string.shopping_summary_keep_shopping)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(interactionSource = null, indication = null, onClick = onKeepShopping)
                .semantics {
                    contentDescription = keepShopping
                    role = Role.Button
                },
        )
        Column(
            Modifier
                .padding(horizontal = 32.dp)
                .scale(cardScale)
                .background(colors.surface, RoundedCornerShape(24.dp))
                .padding(40.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(stringResource(R.string.shopping_summary_emoji), Modifier.scale(emojiScale), style = appText(80f, colors.text))
            Column(
                Modifier.alpha(countAlpha),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BasicText(
                    stringResource(R.string.shopping_summary_count, summary.collectedCount, summary.totalCount),
                    style = appText(32f, colors.text, FontWeight.Bold),
                )
                BasicText(stringResource(R.string.shopping_summary_items_collected), style = appText(18f, colors.textSecondary))
                if (summary.clearsCollected) {
                    BasicText(
                        stringResource(R.string.shopping_summary_clears),
                        Modifier.padding(top = 4.dp),
                        style =
                            appText(AppTextStyle.FOOTNOTE, colors.textSecondary, FontWeight.Normal)
                                .copy(textAlign = TextAlign.Center),
                    )
                }
            }
            Column(
                Modifier.alpha(buttonsAlpha),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (onScanReceipt != null) {
                    Row(
                        Modifier
                            .clip(StyleMetrics.Capsule)
                            .background(accent.copy(alpha = 0.12f))
                            .clickable(role = Role.Button, onClick = onScanReceipt)
                            .padding(horizontal = 32.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Symbol("doc.text.viewfinder", 16f, accent)
                        BasicText(stringResource(R.string.shopping_summary_scan_receipt), style = appText(16f, accent, FontWeight.SemiBold))
                    }
                }
                BasicText(
                    stringResource(R.string.shopping_summary_finish),
                    Modifier
                        .clip(StyleMetrics.Capsule)
                        .background(accent)
                        .clickable(role = Role.Button, onClick = onFinish)
                        .padding(horizontal = 52.dp, vertical = 14.dp),
                    style = appText(17f, if (tokens.style == ClearlistStyle.LEDGER) colors.onCta else Color.White, FontWeight.SemiBold),
                )
                Box(
                    Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onKeepShopping),
                    contentAlignment = Alignment.Center,
                ) { BasicText(keepShopping, style = appText(15f, colors.textSecondary, FontWeight.Medium)) }
            }
        }
    }
}

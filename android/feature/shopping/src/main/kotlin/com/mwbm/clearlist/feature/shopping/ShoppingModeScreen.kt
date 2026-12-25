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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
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
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.CrossOutFade
import com.mwbm.clearlist.core.designsystem.component.ItemPicture
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.PromptTextField
import com.mwbm.clearlist.core.designsystem.component.SwipeToConfirmRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.isLargeText
import com.mwbm.clearlist.core.designsystem.component.rememberHighContrastText
import com.mwbm.clearlist.core.designsystem.component.rememberItemPictures
import com.mwbm.clearlist.core.designsystem.component.rememberSheetClose
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.ShoppingModeContent
import com.mwbm.clearlist.core.featureslogic.ShoppingSummary
import com.mwbm.clearlist.core.featureslogic.StoreLocations
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.AskForNotifications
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
     * The summary's Scan Receipt on a grocery list (iOS opens the receipt scanner for the list, then finishes;
     * `StartShopping` does so through [ShoppingModeViewModel.scanReceipt]): null, and the button not drawn, without one.
     */
    public val scanReceipt: (() -> Unit)? = null,
    /** "Save Store Location?" ▸ Save with the name typed. */
    public val saveStore: (String) -> Unit = {},
    /** "Save Store Location?" ▸ Not Now. */
    public val notNow: () -> Unit = {},
)

/**
 * Solo shopping mode over everything (iOS `ShoppingModeView` in a `fullScreenCover`) on its view model: while it
 * shows, a shared list shows this user shopping and the screen stays awake if Settings ▸ Keep Screen On says so
 * (iOS `isIdleTimerDisabled`). The ✕, Finish, or the list going close it ([onClose], once it has slid away); Back
 * closes it too, or with the summary up, goes back to the shop.
 *
 * The trip shows as an ongoing notification (iOS's Live Activity): the first time shopping mode shows, Android 13+
 * asks once for permission to post it, as the app asks only once ([AskForNotifications]); without it shopping goes
 * on with no notification.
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
    AskForNotifications(ask = true)
    val cover = rememberCoverState()
    val close = rememberSheetClose(cover::hide, onClose, remember { mutableStateOf(false) })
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
                saveStore = viewModel::saveStore,
                notNow = viewModel::notNow,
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
                ink = ClearlistTheme.tokens.listColors(content.list.accentColorHex).ink,
                onFinish = actions.finish,
                onKeepShopping = actions.keepShopping,
                onScanReceipt = actions.scanReceipt?.takeIf { summary.isGrocery },
            )
        }
        if (state.savingStore) SaveStorePrompt(actions.saveStore, actions.notNow)
    }
}

/**
 * "Save Store Location?" (ViewsShoppingModeView.swift:303-329), over the summary after Finish: a "Store name" field,
 * Save (off while the name is blank) and Not Now; either closes shopping mode. [initialName] for screenshots.
 */
@Composable
internal fun SaveStorePrompt(
    onSave: (String) -> Unit,
    onNotNow: () -> Unit,
    initialName: String = "",
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    val canSave = StoreLocations.savedName(name) != null
    Prompt(
        stringResource(R.string.shopping_save_store_title),
        onDismiss = onNotNow,
        buttons = {
            PromptButton(stringResource(R.string.shopping_save_store_not_now), onNotNow)
            PromptButton(stringResource(R.string.shopping_save_store_save), { onSave(name) }, enabled = canSave)
        },
    ) {
        PromptMessage(stringResource(R.string.shopping_save_store_message))
        Spacer(Modifier.height(16.dp))
        PromptTextField(name, { name = it }, stringResource(R.string.shopping_save_store_name), onDone = { if (canSave) onSave(name) })
    }
}

/** The list's colour as this style draws it (iOS `accentColor`: `listColors(hex).base`; Ledger's is its ink). */
@Composable
internal fun listAccent(list: ClearList): Color = ClearlistTheme.tokens.listBaseColor(list.accentColorHex)

@Composable
private fun ShoppingModeScaffold(
    state: ShoppingModeState,
    content: ShoppingModeContent,
    actions: ShoppingModeActions,
    initialShowCollected: Boolean,
) {
    val accent = listAccent(content.list)
    // The list's colour as text (`ListColors.ink`): the base shade of a light list colour is 2.4–4.4:1 on white.
    val ink = ClearlistTheme.tokens.listColors(content.list.accentColorHex).ink
    val remembered = state.rememberedEmoji
    val pictures = rememberItemPictures()
    val row = { item: ListItem ->
        val chosen = ItemEmoji.shown(item.emoji, item.name, remembered)
        val picture = pictures.shown(chosen, item.name, item.category, content.list.listType)
        ShoppingRowModel(
            key = item.id.toString(),
            name = item.name,
            emoji = picture?.emoji,
            drawing = picture?.drawing,
            subtitle = item.notes,
            quantity = item.quantity,
            unit = item.unit,
            isChecked = item.isChecked,
            canEdit = content.canEdit,
            isCrossedOut = item.isCrossedOut,
        )
    }
    ShoppingScaffold(
        title = content.list.name,
        accent = accent,
        sections = content.sections.map { section -> section.category to section.items.map(row) },
        collected = content.collected.map(row),
        checkedCount = content.checkedCount,
        totalCount = content.totalCount,
        progress = content.progress,
        flashing = content.flashing.mapTo(HashSet()) { it.toString() },
        showsLearnedRoute = content.showsLearnedRoute,
        subtitleStyle = AppTextStyle.SUBHEADLINE,
        onCollect = { actions.collect(UUID.fromString(it)) },
        onUncollect = { actions.uncollect(UUID.fromString(it)) },
        onClose = actions.close,
        onDone = actions.done,
        initialShowCollected = initialShowCollected,
        basket = content.basketTotal?.let { ShoppingBasket(it, content.budget, state.currencyCode) },
        headerAction =
            if (content.offersTellEveryone) {
                { TellEveryone(state, accent, ink, actions.tellEveryone) }
            } else {
                null
            },
    )
}

/** One row as shopping mode draws it, solo or combined (iOS `ShoppingModeItem`). [key] is unique on the screen. */
@Immutable
internal data class ShoppingRowModel(
    val key: String,
    val name: String,
    /** An emoji someone chose for it, if any. */
    val emoji: String?,
    /** Else the drawing for its name, if it has one. */
    val drawing: String? = null,
    /** The line under the name: a solo item's notes, a merged row's lists. */
    val subtitle: String?,
    val quantity: Double,
    val unit: String,
    val isChecked: Boolean,
    /** It can be collected or put back (iOS `canEdit`). */
    val canEdit: Boolean,
    /** Crossed out: struck through and faded, still on the list (iOS `ShoppingModeItem.isCrossedOut`). */
    val isCrossedOut: Boolean = false,
)

/** The running total of what's collected, beside the list's budget (solo shopping only, iOS `showsBasket`). */
@Immutable
internal data class ShoppingBasket(
    val total: Double,
    val budget: Double?,
    val currencyCode: String,
)

/**
 * Header, progress bar, aisle sections, collected rows and the Done bar shared by solo and combined shopping (iOS
 * `ShoppingModeScaffold`): each mode supplies its own rows and actions. [sections] are the rows still to get plus any
 * still [flashing] after a check-off, by aisle; [collected] opens under Show Collected ([initialShowCollected] opens
 * it, for screenshots); [basket] shows the running total; [headerAction] goes under the count.
 */
@Composable
internal fun ShoppingScaffold(
    title: String,
    accent: Color,
    sections: List<Pair<AisleCategory, List<ShoppingRowModel>>>,
    collected: List<ShoppingRowModel>,
    checkedCount: Int,
    totalCount: Int,
    progress: Double,
    flashing: Set<String>,
    showsLearnedRoute: Boolean,
    subtitleStyle: AppTextStyle,
    onCollect: (key: String) -> Unit,
    onUncollect: (key: String) -> Unit,
    onClose: () -> Unit,
    onDone: () -> Unit,
    initialShowCollected: Boolean,
    modifier: Modifier = Modifier,
    basket: ShoppingBasket? = null,
    headerAction: (@Composable () -> Unit)? = null,
) {
    val colors = ClearlistTheme.colors
    val inPlace = LocalSheetsInPlace.current
    var showCollected by rememberSaveable { mutableStateOf(initialShowCollected) }
    Column(modifier.fillMaxSize().background(colors.canvas)) {
        // The status bar's band (iOS lays the scaffold out in the safe area, its canvas behind the status bar).
        if (inPlace != null) Spacer(Modifier.height(inPlace.topInset)) else Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
        Header(title, checkedCount, totalCount, onClose, headerAction)
        ProgressBar(checkedCount, totalCount, progress)
        if (showsLearnedRoute) LearnedRouteIndicator(accent)
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            sections(sections, flashing, subtitleStyle, onCollect)
            collected(collected, subtitleStyle, showCollected, onUncollect) { showCollected = !showCollected }
            // Breathing room above the bar at the foot.
            item(key = "foot") { Spacer(Modifier.height(100.dp)) }
        }
        BottomBar(basket, accent, onDone)
    }
}

// Header (iOS `headerSection`)

@Composable
private fun Header(
    title: String,
    checkedCount: Int,
    totalCount: Int,
    onClose: () -> Unit,
    headerAction: (@Composable () -> Unit)?,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                title,
                Modifier.semantics { heading() },
                style = appText(AppTextStyle.TITLE2, colors.text, FontWeight.Bold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText(
                pluralStringResource(R.plurals.shopping_mode_count, totalCount, checkedCount, totalCount),
                style = appText(AppTextStyle.BODY, colors.textSecondary, FontWeight.Normal),
            )
            headerAction?.invoke()
        }
        val close = stringResource(R.string.shopping_mode_close)
        Box(
            Modifier
                .size(MinTouch)
                .clickable(interactionSource = null, indication = ripple(bounded = false, radius = 24.dp), role = Role.Button) {
                    onClose()
                }.semantics { contentDescription = close },
            contentAlignment = Alignment.Center,
        ) {
            // The only way out of the cover: a control's 3:1 at least (the tertiary grey at half strength was 1.7:1).
            Symbol("xmark.circle.fill", 30f, colors.textSecondary)
        }
    }
}

/** "Tell everyone you're shopping" (`megaphone.fill`), then "Everyone knows you're shopping" (`checkmark.circle.fill`). */
@Composable
private fun TellEveryone(
    state: ShoppingModeState,
    accent: Color,
    ink: Color,
    onTap: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val isDone = state.toldEveryone || state.tellingEveryone
    val title = stringResource(if (state.toldEveryone) R.string.shopping_mode_everyone_knows else R.string.shopping_mode_tell_everyone)
    val tint = if (isDone) colors.textSecondary else ink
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
private fun ProgressBar(
    checkedCount: Int,
    totalCount: Int,
    fraction: Double,
) {
    val colors = ClearlistTheme.colors
    val progress by animateFloatAsState(fraction.toFloat(), ClearlistMotion.standard(), label = "shopping progress")
    val label = stringResource(R.string.shopping_mode_progress)
    val value = pluralStringResource(R.plurals.shopping_mode_progress_value, totalCount, checkedCount, totalCount)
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
    sections: List<Pair<AisleCategory, List<ShoppingRowModel>>>,
    flashing: Set<String>,
    subtitleStyle: AppTextStyle,
    onCollect: (String) -> Unit,
) {
    for ((category, rows) in sections) {
        stickyHeader(key = "aisle-${category.raw}", contentType = "aisle") { SectionHeader(category.displayName) }
        for (row in rows) {
            item(key = row.key, contentType = "row") {
                Column(Modifier.animateItem()) {
                    SwipeToConfirmRow(
                        isChecked = false,
                        onSwipeConfirm = { onCollect(row.key) },
                        isEnabled = row.canEdit && !row.isChecked,
                    ) { ShoppingRow(row, row.key in flashing, subtitleStyle) }
                    Separator()
                }
            }
        }
    }
}

private fun LazyListScope.collected(
    collected: List<ShoppingRowModel>,
    subtitleStyle: AppTextStyle,
    showCollected: Boolean,
    onUncollect: (String) -> Unit,
    onToggle: () -> Unit,
) {
    if (collected.isEmpty()) return
    item(key = "collected-toggle", contentType = "toggle") { CollectedToggle(collected.size, showCollected, onToggle) }
    if (!showCollected) return
    for (row in collected) {
        item(key = "collected-${row.key}", contentType = "row") {
            Column(Modifier.animateItem()) {
                SwipeToConfirmRow(
                    isChecked = true,
                    onSwipeConfirm = { onUncollect(row.key) },
                    isEnabled = row.canEdit,
                ) { ShoppingRow(row, isFlashing = false, subtitleStyle) }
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
 * collected; the subtitle under it in [subtitleStyle] (subheadline for a solo item's notes, caption for a merged
 * row's lists); the amount on the right. Just collected, it's washed green for its last half second.
 */
@Composable
private fun ShoppingRow(
    row: ShoppingRowModel,
    isFlashing: Boolean,
    subtitleStyle: AppTextStyle,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val background by animateColorAsState(
        if (isFlashing) tokens.system.green.copy(alpha = 0.15f) else colors.surface,
        tween(300, easing = ClearlistEasing.EaseOut),
        label = "flash",
    )
    // Crossed out: struck through and faded, 0.45 or 0.7 in high-contrast text (iOS `ShoppingModeRow.fade`).
    val fade by animateFloatAsState(
        CrossOutFade.alpha(row.isCrossedOut, rememberHighContrastText()),
        tween(CROSS_OUT_MILLIS, easing = ClearlistEasing.EaseInOut),
        label = "crossed out",
    )
    // At the largest text the amount goes under the name, as on the list.
    val large = isLargeText()
    val quantity = @Composable {
        val amount = QuantityFormat.text(row.quantity, row.unit, LocalLocale.current.platformLocale)
        if (amount.isNotEmpty()) {
            BasicText(
                amount,
                Modifier.alpha(fade),
                style = appText(AppTextStyle.BODY, colors.textSecondary, FontWeight.Medium).copy(fontFeatureSettings = "tnum"),
            )
        }
    }
    Row(
        Modifier.fillMaxWidth().background(background).padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ItemPicture(row.emoji, row.drawing, 44f, Modifier.alpha(if (row.isChecked) 0.45f else fade))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // A collected name in the style's secondary text (UIKit's secondary label was 3.4:1 on the canvas).
            val name = appText(AppTextStyle.TITLE3, if (row.isChecked) colors.textSecondary else colors.text, FontWeight.Bold)
            BasicText(
                row.name,
                Modifier.alpha(fade),
                style = if (row.isChecked || row.isCrossedOut) name.copy(textDecoration = TextDecoration.LineThrough) else name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            row.subtitle?.let {
                // The style's secondary text: `.tertiary` in a full-screen cover is UIKit's tertiary label (1.7:1).
                BasicText(
                    it,
                    Modifier.alpha(fade),
                    style = appText(subtitleStyle, colors.textSecondary, FontWeight.Normal),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (large) quantity()
        }
        if (!large) quantity()
    }
}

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
    val state = stringResource(if (showing) R.string.shopping_mode_expanded else R.string.shopping_mode_collapsed)
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.canvas)
            .clickable(role = Role.Button, onClick = onToggle)
            // Whether the section is open, which iOS says as the value (FL2-S12).
            .semantics { stateDescription = state }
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
    basket: ShoppingBasket?,
    accent: Color,
    onDone: () -> Unit,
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
                BasicText(
                    CurrencyFormat.asCurrency(basket.total, basket.currencyCode, locale),
                    style = appDigits(22f, colors.text, FontWeight.Bold),
                )
                basket.budget?.let { budget ->
                    Spacer(Modifier.width(8.dp))
                    BasicText(
                        stringResource(
                            R.string.shopping_mode_of_budget,
                            CurrencyFormat.asCurrencyWhole(budget, basket.currencyCode, locale),
                        ),
                        style = appText(14f, colors.textSecondary),
                    )
                }
            }
        }
        AccentButton(
            stringResource(R.string.shopping_mode_done),
            onDone,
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
    /** Text and icons on the list's wash (Scan Receipt's capsule): the list's `ink` (iOS `ink`). */
    ink: Color,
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
                // The real Keep Shopping is on the card: the dim isn't a second one for TalkBack (FL2-S1).
                .clearAndSetSemantics {},
        )
        // The summary opens by itself when the last item is collected: it is its own pane (TalkBack announces its title and
        // reads it first), and its count is a live region (iOS `isModal` and `ScreenChanged`).
        val collected = if (summary.totalCount == 1) R.string.shopping_summary_item_collected else R.string.shopping_summary_items_collected
        val count = stringResource(R.string.shopping_summary_count, summary.collectedCount, summary.totalCount)
        val summaryTitle = count + " " + stringResource(collected)
        Column(
            Modifier
                .padding(horizontal = 32.dp)
                .scale(cardScale)
                .semantics {
                    isTraversalGroup = true
                    paneTitle = summaryTitle
                }.background(colors.surface, RoundedCornerShape(24.dp))
                // At the largest text and font scale the card is taller than the screen: it scrolls (FL2-S3).
                .verticalScroll(rememberScrollState())
                .padding(40.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(
                stringResource(R.string.shopping_summary_emoji),
                Modifier.scale(emojiScale).clearAndSetSemantics {},
                style = appText(80f, colors.text),
            )
            Column(
                Modifier.alpha(countAlpha),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SummaryCount(summary.collectedCount, summary.totalCount)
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
                        Symbol("doc.text.viewfinder", 16f, ink)
                        BasicText(stringResource(R.string.shopping_summary_scan_receipt), style = appText(16f, ink, FontWeight.SemiBold))
                    }
                }
                SummaryFinishButton(accent, onFinish)
                Box(
                    Modifier.heightIn(min = MinTouch).clickable(role = Role.Button, onClick = onKeepShopping),
                    contentAlignment = Alignment.Center,
                ) { BasicText(keepShopping, style = appText(15f, colors.textSecondary, FontWeight.Medium)) }
            }
        }
    }
}

/**
 * The summary's count (iOS `ShoppingSummaryCount`): "3 of 4" over "items collected" ("item collected" for a total of
 * one). Solo and combined shopping both say it this way.
 */
@Composable
internal fun SummaryCount(
    collectedCount: Int,
    totalCount: Int,
) {
    val colors = ClearlistTheme.tokens.colors
    Column(
        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(
            stringResource(R.string.shopping_summary_count, collectedCount, totalCount),
            style = appText(32f, colors.text, FontWeight.Bold),
        )
        // iOS: `totalCount == 1 ? "item collected" : "items collected"`.
        val collected = if (totalCount == 1) R.string.shopping_summary_item_collected else R.string.shopping_summary_items_collected
        BasicText(stringResource(collected), style = appText(18f, colors.textSecondary))
    }
}

/** The summary's Finish (iOS `ShoppingSummaryFinishButton`): a capsule in the list's colour with its own ink. */
@Composable
internal fun SummaryFinishButton(
    accent: Color,
    onFinish: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val finishInk = if (tokens.style == ClearlistStyle.LEDGER) tokens.colors.onCta else Contrast.textOn(accent)
    BasicText(
        stringResource(R.string.shopping_summary_finish),
        Modifier
            .clip(StyleMetrics.Capsule)
            .background(accent)
            .clickable(role = Role.Button, onClick = onFinish)
            .padding(horizontal = 52.dp, vertical = 14.dp),
        // White or black, whichever reads on the list's colour: a light teal or yellow can't take white (FL2-S2).
        style = appText(17f, finishInk, FontWeight.SemiBold),
    )
}

/** iOS `.animation(.easeInOut(duration: 0.2), value: item.isCrossedOut)`: the fade when a row is crossed out or restored. */
private const val CROSS_OUT_MILLIS = 200

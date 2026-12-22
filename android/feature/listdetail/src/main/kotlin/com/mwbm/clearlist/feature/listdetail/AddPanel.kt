package com.mwbm.clearlist.feature.listdetail

import android.icu.text.ListFormatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.AddItemBar
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.QuickAddChipsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.ToastVisibility
import com.mwbm.clearlist.core.designsystem.component.UndoBar
import com.mwbm.clearlist.core.designsystem.component.glassPill
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.AddPanel
import com.mwbm.clearlist.core.featureslogic.AmountDefault
import com.mwbm.clearlist.core.featureslogic.BoughtTogether
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.designsystem.R as DesignR

/** The add bar's text and focus, which the screen owns (iOS `AddItemPanel`'s `text` and `@FocusState`). */
internal class AddBarInput(
    val text: String,
    val focused: Boolean,
    val focusRequester: FocusRequester,
    /** Every change of the text, typed or not, so the panel follows it. */
    val onTextChange: (String) -> Unit,
    val onFocusChange: (Boolean) -> Unit,
    /** An add from the panel: the screen clears the text and keeps the keyboard up when it's added. */
    val onAdd: (name: String, category: AisleCategory?, amount: AmountDefault?) -> Unit,
    /** The add bar's submit: the typed text, with any amount typed with the name (F3 §1). */
    val onSubmit: () -> Unit,
    val onAddReceiptVariant: (String) -> Unit,
    val onAddBoughtTogether: (BoughtTogether.Suggestion) -> Unit,
    val onMore: () -> Unit,
    /** The mic: dictation, once the microphone is allowed (the screen asks first). */
    val onMicTap: () -> Unit = {},
)

/**
 * The foot of the screen (iOS `bottomBar`, ViewsListDetailView.swift:1440-1530, with `AddItemPanel`, 2147-2218):
 * Start Shopping on a grocery list with something to get (once shopping mode exists, M10); the Quick Add chips
 * while the bar isn't focused; while it is, autocomplete, the usual amount and receipt names; frequently bought
 * together until the next item is typed; "Added N items" after dictation; the deleted item's Undo; the add bar, or
 * for a view-only copy "View only — ask the owner for edit access"; and the mic tip the first five times a list with items
 * opens.
 */
@Composable
internal fun BottomBar(
    content: ListDetailContent,
    pendingDelete: ListItem?,
    toast: ListToast?,
    linkToast: ListItem?,
    panel: AddPanelState,
    input: AddBarInput,
    actions: ListDetailActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val list = content.list
    val accent = listAccent(list)
    // The list's colour as text (`ListColors.ink`): its base shade is 2.4–4.4:1 on white for light colours.
    val ink = tokens.listColors(list.accentColorHex).ink
    Column(
        Modifier
            .fillMaxWidth()
            .background(rowsBackground(list))
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
    ) {
        val startShopping = actions.onStartShopping?.takeIf { content.offersStartShopping }
        if (startShopping != null) StartShopping(content, startShopping)
        if (content.isReadOnly) {
            ToastMessage(toast)
            HorizontalDivider(color = colors.separator, thickness = 0.5.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 14.dp)
                    .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("eye", 13f, colors.textSecondary)
                BasicText(stringResource(R.string.viewer_footer), style = appText(13f, colors.textSecondary, FontWeight.Medium))
            }
            // No mic tip: a viewer can't add (ViewsListDetailView.swift:1548).
            return@Column
        }
        // The chips give way to the typing strips while the bar is focused (spring 0.38, 0.78).
        PanelVisibility(!input.focused, ClearlistMotion.iosSpring(0.38, 0.78)) {
            QuickAddChipsRow(panel.chips, panel.tappedChips, accent, ink, onTap = actions.quickAdd, onMoreTap = input.onMore)
        }
        val strips = tween<IntSize>(STRIP_MILLIS, easing = ClearlistEasing.EaseInOut)
        PanelVisibility(input.focused && panel.suggestions.isNotEmpty(), strips) {
            SuggestionStrip(Latest(panel.suggestions)) { input.onAdd(it.name, it.category, null) }
        }
        val usual = panel.quantitySuggestion?.takeIf { panel.smartSuggestions && input.focused }
        PanelVisibility(usual != null, strips) {
            QuantitySuggestionBar(Latest(usual) ?: return@PanelVisibility, ink) { amount -> input.onAdd(input.text, null, amount) }
        }
        PanelVisibility(input.focused && panel.receiptVariants.isNotEmpty(), strips) {
            ReceiptVariantStrip(Latest(panel.receiptVariants), accent, ink, input.onAddReceiptVariant)
        }
        // The toasts, just above the add bar.
        val offer = panel.boughtTogether?.takeIf { input.text.isEmpty() }
        PanelVisibility(offer != null, strips) {
            val shown = Latest(offer) ?: return@PanelVisibility
            BoughtTogetherStrip(shown, accent, ink, input.onAddBoughtTogether, actions.dismissBoughtTogether)
        }
        ToastVisibility(panel.voiceAdded != null) {
            val added = Latest(panel.voiceAdded) ?: return@ToastVisibility
            VoiceAddedBanner(added.count)
        }
        ToastVisibility(pendingDelete != null) {
            val item = Latest(pendingDelete) ?: return@ToastVisibility
            // Removed here only: say where else it still is (V2 A12).
            val smart = LocalListSmart.current
            val locale = LocalConfiguration.current.locales[0]
            val stillIn by produceState<String?>(null, item.id, smart) {
                value =
                    smart
                        ?.extras
                        ?.stillIn(item)
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { ListFormatter.getInstance(locale).format(it) }
            }
            val deleted = stringResource(DesignR.string.item_deleted, item.name)
            UndoBar(
                stillIn?.let { "$deleted. " + stringResource(R.string.places_still_in, it) } ?: deleted,
                onUndo = actions.undoDelete,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
        ToastVisibility(linkToast != null) {
            val item = Latest(linkToast) ?: return@ToastVisibility
            LinkNamedToast(
                onRename = { actions.onRenameItem?.invoke(item) },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
        ToastMessage(toast)
        AddItemBar(
            input.text,
            input.onTextChange,
            onSubmit = input.onSubmit,
            listColorHex = list.accentColorHex,
            liveEmoji = panel.liveEmoji,
            isRecording = panel.isRecording,
            isBusy = panel.addingLink,
            onMicTap = input.onMicTap,
            onCameraTap = actions.onScanText ?: {},
            onBarcodeTap = actions.onScanBarcode ?: {},
            focusRequester = input.focusRequester,
            onFocusChange = input.onFocusChange,
        )
        // From the first item on: an empty list's own message already points at the add bar.
        MicTip(panel.showsMicTip && !input.focused && !content.isEmpty)
    }
}

/** The last non-null [value], so a strip keeps its content while it slides away. */
@Composable
private fun <T> Latest(value: T): T {
    var last by remember { mutableStateOf(value) }
    if (value != null && (value !is Collection<*> || value.isNotEmpty())) last = value
    return last
}

/** A strip of the panel coming and going: iOS's `.move(edge: .bottom).combined(with: .opacity)` in a stack. */
@Composable
private fun PanelVisibility(
    visible: Boolean,
    spec: FiniteAnimationSpec<IntSize>,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible,
        enter = expandVertically(spec, expandFrom = Alignment.Top) + fadeIn(),
        exit = shrinkVertically(spec, shrinkTowards = Alignment.Top) + fadeOut(),
    ) { content() }
}

/** "Start Shopping" (`cart`, 15 semibold): the list's colour, Tint's ink, Ledger's text. */
@Composable
private fun StartShopping(
    content: ListDetailContent,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val listColors = tokens.listColors(content.list.accentColorHex)
    val color =
        when (tokens.style) {
            ClearlistStyle.TINT -> listColors.ink
            ClearlistStyle.LEDGER -> tokens.colors.text
            else -> listColors.base
        }
    Row(
        Modifier
            .fillMaxWidth()
            // Android's 48 dp to touch; iOS's is its text and 10 above and below (M14a).
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("cart", 15f, color)
        BasicText(stringResource(R.string.start_shopping), style = appText(15f, color, FontWeight.SemiBold))
    }
}

/** Autocomplete (iOS `SuggestionStrip`, ViewsListDetailView.swift:3111-3137): catalog names as pills. */
@Composable
private fun SuggestionStrip(
    suggestions: List<ItemCatalog.Suggestion>,
    onSelect: (ItemCatalog.Suggestion) -> Unit,
) {
    LazyRow(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(suggestions) { suggestion -> PillChip(suggestion.name, onClick = { onSelect(suggestion) }) }
    }
}

/**
 * "You usually buy 2 kg — tap to use" (iOS `QuantitySuggestionBar`, ViewsListDetailView.swift:3330-3358), in the
 * list's colour as text ([ink]): tapping adds the typed item with that amount.
 */
@Composable
private fun QuantitySuggestionBar(
    amount: AmountDefault,
    ink: Color,
    onTap: (AmountDefault) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onTap(amount) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("clock.arrow.circlepath", 11f, ink)
        BasicText(stringResource(R.string.quantity_suggestion, AddPanel.quantityText(amount, locale)), style = appText(13f, ink))
    }
}

/**
 * "From receipts:" (iOS `ReceiptVariantStrip`, ViewsListDetailView.swift:3147-3186): below a hairline, the receipt
 * names containing the text, in the list's colour as text ([ink]) on pills of it; tapping one adds it.
 */
@Composable
private fun ReceiptVariantStrip(
    variants: List<String>,
    accent: Color,
    ink: Color,
    onSelect: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column {
        HorizontalDivider(color = colors.separator, thickness = HAIRLINE)
        LazyRow(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item {
                Row(
                    Modifier.padding(end = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Symbol("clock.arrow.circlepath", 11f, colors.textSecondary)
                    BasicText(
                        stringResource(R.string.receipt_variants_title),
                        style = appText(12f, colors.textSecondary, FontWeight.Medium),
                    )
                }
            }
            items(variants) { variant ->
                BasicText(
                    variant,
                    Modifier
                        .clip(ClearlistTheme.metrics.chip.shape)
                        .glassPill(accent)
                        .clickable(role = Role.Button) { onSelect(variant) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    style = appText(13f, ink, FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * "Often with Pasta:" (iOS `FrequentlyBoughtStrip`, ViewsListDetailView.swift:3195-3250): below a hairline, items
 * often on the same receipts as the one just added, in the list's colour as text ([ink]) on its 8% wash, and ✕.
 */
@Composable
private fun BoughtTogetherStrip(
    offer: AddPanel.BoughtTogetherOffer,
    accent: Color,
    ink: Color,
    onSelect: (BoughtTogether.Suggestion) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val dismiss = stringResource(R.string.bought_together_dismiss)
    Column {
        HorizontalDivider(color = colors.separator, thickness = HAIRLINE)
        LazyRow(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Symbol("cart.badge.plus", 11f, colors.textSecondary)
                    BasicText(
                        stringResource(R.string.bought_together_title, offer.sourceName),
                        style = appText(12f, colors.textSecondary, FontWeight.Medium),
                        maxLines = 1,
                    )
                }
            }
            items(offer.items, key = { it.normalizedName }) { item ->
                BasicText(
                    item.name,
                    Modifier
                        .clip(StyleMetrics.Capsule)
                        .background(accent.copy(alpha = 0.08f), StyleMetrics.Capsule)
                        .clickable(role = Role.Button) { onSelect(item) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    style = appText(13f, ink, FontWeight.Medium),
                    maxLines = 1,
                )
            }
            item {
                // The cards' ✕ (iOS `CardDismissButton`): a 24 dp circle in a 48 dp target, reaching 8 dp into the strip's
                // padding above and below.
                Box(
                    Modifier
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            val trim = 8.dp.roundToPx()
                            layout(placeable.width, (placeable.height - 2 * trim).coerceAtLeast(0)) { placeable.placeRelative(0, -trim) }
                        }.size(48.dp)
                        .clip(CircleShape)
                        .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onDismiss)
                        .semantics { contentDescription = dismiss },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(24.dp).background(tokens.system.fill, CircleShape), contentAlignment = Alignment.Center) {
                        Symbol("xmark", 11f, colors.textSecondary, scales = false)
                    }
                }
            }
        }
    }
}

/** How long the typing strips take to come and go (iOS `.easeInOut(duration: 0.18)`). */
private const val STRIP_MILLIS = 180

/** UIKit's `Divider`: one pixel at 3×. */
private val HAIRLINE = (1f / 3f).dp

/**
 * The toast just above the add bar, or the viewer's footer (iOS `templateToast`, :1233-1243): "Saved {name} as a
 * template", Mute Alerts' answer, Take Turns' or the chores cheer, each with iOS's tick.
 */
@Composable
private fun ToastMessage(toast: ListToast?) {
    ToastVisibility(toast != null) {
        val shown = Latest(toast) ?: return@ToastVisibility
        val message =
            when (shown.kind) {
                ListToast.Kind.TEMPLATE_SAVED -> stringResource(R.string.template_saved, shown.listName.orEmpty())
                ListToast.Kind.ALERTS_MUTED -> stringResource(R.string.alerts_muted)
                ListToast.Kind.ALERTS_ON -> stringResource(R.string.alerts_on)
                ListToast.Kind.ALERTS_FAILED -> stringResource(R.string.alerts_failed)
                ListToast.Kind.TOOK_TURNS -> stringResource(R.string.took_turns)
                ListToast.Kind.CHORES_DONE_MINE -> stringResource(R.string.chores_done_mine)
                ListToast.Kind.CHORES_DONE -> stringResource(R.string.chores_done, shown.personName.orEmpty())
                ListToast.Kind.RULE_REFUSED -> shown.text.orEmpty()
            }
        ToastCard(message, "checkmark.circle.fill", Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
    }
}

/**
 * "Named from the link" with a Rename button, in the app's one toast (iOS `LinkNamedToast`, ViewsListDetailView.swift:3287-3297;
 * `link-toast` and `link-toast-rename`). The text is announced as the toast arrives (a polite live region).
 */
@Composable
private fun LinkNamedToast(
    onRename: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ToastCard(
        stringResource(R.string.link_toast),
        symbol = "link",
        modifier = modifier.testTag("link-toast"),
        action = ToastAction(stringResource(R.string.link_toast_rename), "link-toast-rename", onRename),
    )
}

/** A toast's one button: its label, its test tag and what it does. */
private class ToastAction(
    val label: String,
    val tag: String,
    val onClick: () -> Unit,
)

/**
 * The app's one toast (iOS `ToastBar`, ViewsComponentsListDeletionUndo.swift), drawn as the design system's `UndoBar`:
 * [symbol], [message] on up to two lines and, when there is one, a single [action] with a 44 dp target in the accent,
 * on a floating surface card. TalkBack reads the message as it arrives (a polite live region).
 */
@Composable
private fun ToastCard(
    message: String,
    symbol: String,
    modifier: Modifier = Modifier,
    action: ToastAction? = null,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier
            .fillMaxWidth()
            .dropShadow(shape, Shadow(radius = 12.dp, color = Color.Black.copy(alpha = 0.15f), offset = DpOffset(0.dp, 4.dp)))
            .background(colors.surface, shape)
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)
            .heightIn(min = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(symbol, AppFont.size(tokens.style, AppTextStyle.BODY), colors.textSecondary)
        BasicText(
            message,
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = AppFont.app(tokens.style, AppTextStyle.SUBHEADLINE, FontWeight.Medium).copy(color = colors.text),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (action != null) {
            // SwiftUI's Spacer(minLength: 8) before the button, inside HStack(spacing: 12).
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = action.onClick)
                    .testTag(action.tag),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    action.label,
                    style = AppFont.app(tokens.style, AppTextStyle.SUBHEADLINE, FontWeight.Bold).copy(color = tokens.brand),
                )
            }
        }
    }
}

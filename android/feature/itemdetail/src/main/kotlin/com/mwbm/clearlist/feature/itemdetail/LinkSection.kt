package com.mwbm.clearlist.feature.itemdetail

import android.content.ClipData
import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.mwbm.clearlist.core.common.LinkUrl
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.data.LinkPriceCheckRecord
import com.mwbm.clearlist.core.data.LinkPriceFetch
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberLinkIcon
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.platform.openLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * The Link section of Item Details (iOS `ItemLinkSection`, ViewsItemLinkSection.swift): add, paste, edit, open, copy
 * and remove the item's https link, with a [preview] card (picture, title and price) when the link-preview function has one.
 * Nothing shows for a view-only copy without a link. A copy that has one can open and copy it. Loading the preview is the
 * view model's, silent: one that fails just doesn't appear.
 *
 * What the field commits goes through [LinkUrl.edit]: empty removes the link, a valid one (a scheme-less one gets
 * `https://`) is stored normalised, and anything else shows the error and keeps the old link. Done on the keyboard, the
 * paste button, or leaving the field commit; leaving an existing link's field empty removes the link (as iOS does). [onSetLink] stores the link, or removes it with null.
 */
@Composable
internal fun LinkSection(
    link: String?,
    preview: LinkPreview?,
    picture: LinkPicture?,
    accent: Color,
    /** The list's colour as text (`ListColors.ink`): its base shade is 2.4–4.4:1 on white for light colours. */
    ink: Color,
    readOnly: Boolean,
    onSetLink: (String?) -> Unit,
    linkPrice: LinkPriceUi? = null,
    onCheckPrice: () -> Unit = {},
    locale: Locale = Locale.getDefault(),
    zone: ZoneId = ZoneId.systemDefault(),
) {
    if (link == null && readOnly) return
    var editing by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    var showsError by rememberSaveable { mutableStateOf(false) }

    fun commit() {
        // The editor closing drops its focus, which commits again: only an open editor commits.
        if (!editing) return
        when (val edit = LinkUrl.edit(draft)) {
            LinkUrl.Edit.Clear -> {
                if (link != null) onSetLink(null)
                editing = false
                showsError = false
            }
            is LinkUrl.Edit.Set -> {
                if (edit.link != link) onSetLink(edit.link)
                editing = false
                showsError = false
            }
            LinkUrl.Edit.Invalid -> showsError = true
        }
    }

    // Leaving the field commits what was typed; an emptied field of an existing link removes it, a new empty one just
    // waits so Paste still lands (iOS :103-108).
    fun onBlur() {
        if (draft.isNotEmpty() || link != null) commit()
    }
    Section(stringResource(R.string.item_link)) {
        Card(Arrangement.spacedBy(0.dp)) {
            when {
                editing && !readOnly ->
                    LinkEditor(draft, showsError, onDraft = { draft = it }, onCommit = ::commit, onBlur = ::onBlur, onPasted = {
                        draft = it
                        commit()
                    })
                link != null ->
                    LinkRow(
                        link,
                        preview,
                        picture,
                        accent,
                        ink,
                        readOnly,
                        linkPrice,
                        locale,
                        zone,
                        onCheckPrice,
                        onEdit = {
                            draft = link
                            showsError = false
                            editing = true
                        },
                        onRemove = {
                            onSetLink(null)
                            editing = false
                        },
                    )
                else ->
                    AddLinkButton(accent, ink) {
                        draft = ""
                        showsError = false
                        editing = true
                    }
            }
        }
    }
}

/** "Add Link" (iOS :52-66): in the list's [ink] on the accent's tint at 8%, as Add Photo is. */
@Composable
private fun AddLinkButton(
    accent: Color,
    ink: Color,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("item-link-add")
            .clip(shape)
            .background(accent.copy(alpha = 0.08f), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("link", 15f, ink)
        BasicText(stringResource(R.string.item_add_link), style = appText(15f, ink, FontWeight.Medium))
    }
}

/** The field, the paste button and the error (iOS `editor`, :70-110). */
@Composable
private fun LinkEditor(
    draft: String,
    showsError: Boolean,
    onDraft: (String) -> Unit,
    onCommit: () -> Unit,
    onBlur: () -> Unit,
    onPasted: (String) -> Unit,
) {
    val labels = systemLabels()
    val tokens = ClearlistTheme.tokens
    val focus = remember { FocusRequester() }
    var wasFocused by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                draft,
                onDraft,
                Modifier
                    .weight(1f)
                    .testTag("item-link-field")
                    .focusRequester(focus)
                    .onFocusChanged {
                        // Done on the keyboard, or tapping away, commits what was typed, and an empty draft clears the link (iOS :105-108).
                        if (wasFocused && !it.isFocused) onBlur()
                        wasFocused = it.isFocused
                    },
                textStyle = appText(16f, labels.primary),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onDone = { onCommit() }),
                cursorBrush = SolidColor(tokens.colors.accent),
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (draft.isEmpty()) {
                            BasicText(
                                stringResource(R.string.item_link_placeholder),
                                style = appText(16f, tokens.system.placeholder),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        field()
                    }
                },
            )
            val paste = stringResource(R.string.item_link_paste)
            Box(
                Modifier
                    .size(TOUCH)
                    .testTag("item-link-paste")
                    .clickable(role = Role.Button) {
                        scope.launch {
                            val text =
                                clipboard
                                    .getClipEntry()
                                    ?.clipData
                                    ?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)
                                    ?.coerceToText(context)
                                    ?.toString()
                            if (text != null) onPasted(text)
                        }
                    }.semantics { contentDescription = paste },
                contentAlignment = Alignment.Center,
            ) { Symbol("doc.on.clipboard", 18f, tokens.colors.accent) }
        }
        if (showsError) {
            BasicText(
                stringResource(R.string.item_link_invalid),
                Modifier.testTag("item-link-error"),
                style = appText(13f, WarningText.color()),
            )
        }
    }
}

/** The link as stored: its icon, host and address, Open Link and the menu, then the preview card (iOS `linkRow`, :114-190). */
@Composable
private fun LinkRow(
    link: String,
    preview: LinkPreview?,
    picture: LinkPicture?,
    accent: Color,
    ink: Color,
    readOnly: Boolean,
    linkPrice: LinkPriceUi?,
    locale: Locale,
    zone: ZoneId,
    onCheckPrice: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    val labels = systemLabels()
    val tokens = ClearlistTheme.tokens
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val host = LinkUrl.displayHost(link)
    var menuOpen by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            LinkIcon(preview)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(
                    host ?: link,
                    style = appText(15f, labels.primary, FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    link,
                    style = appText(13f, labels.secondary),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
            if (host != null) {
                val open = stringResource(R.string.item_open_link)
                Box(
                    Modifier
                        .size(TOUCH)
                        .testTag("item-link-open")
                        .clickable(role = Role.Button) { context.openLink(link) }
                        .semantics { contentDescription = open },
                    contentAlignment = Alignment.Center,
                ) { Symbol("arrow.up.right.square", 18f, accent) }
            }
            val options = stringResource(R.string.item_link_options)
            Box {
                Box(
                    Modifier
                        .size(TOUCH)
                        .testTag("item-link-menu")
                        .clickable(role = Role.Button) { menuOpen = true }
                        .semantics { contentDescription = options },
                    contentAlignment = Alignment.Center,
                ) { Symbol("ellipsis.circle", 18f, labels.secondary) }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    shape = RoundedCornerShape(14.dp),
                    containerColor = tokens.colors.surface,
                ) {
                    if (!readOnly) {
                        LinkMenuItem(stringResource(R.string.item_edit_link), "pencil", tokens.colors.text) {
                            menuOpen = false
                            onEdit()
                        }
                    }
                    LinkMenuItem(stringResource(R.string.item_copy_link), "doc.on.doc", tokens.colors.text) {
                        menuOpen = false
                        scope.launch {
                            clipboard.setClipEntry(
                                androidx.compose.ui.platform
                                    .ClipEntry(ClipData.newPlainText(link, link)),
                            )
                        }
                    }
                    if (!readOnly) {
                        // The destructive one, last and on its own (iOS's Divider).
                        HorizontalDivider()
                        LinkMenuItem(stringResource(R.string.item_remove_link), "trash", tokens.system.red) {
                            menuOpen = false
                            onRemove()
                        }
                    }
                }
            }
        }
        if (host != null && preview != null) LinkPreviewCard(preview, picture, ink) { context.openLink(link) }
        if (linkPrice != null) LinkPriceBlock(linkPrice, readOnly, accent, ink, locale, zone, onCheckPrice)
    }
}

@Composable
private fun LinkMenuItem(
    title: String,
    symbol: String,
    color: Color,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { BasicText(title, style = appText(17f, color), maxLines = 1) },
        onClick = onClick,
        trailingIcon = { Symbol(symbol, 17f, color) },
    )
}

/** The site's cached icon at 20 dp (radius 4), else a link glyph (iOS `icon(for:)`, :192-208). Decorative. */
@Composable
private fun LinkIcon(preview: LinkPreview?) {
    val icon = preview?.icon
    val bitmap = rememberLinkIcon(icon?.base64, 20) { icon?.bytes() }
    if (bitmap != null) {
        Image(bitmap, contentDescription = null, modifier = Modifier.size(20.dp).clip(RoundedCornerShape(4.dp)).clearAndSetSemantics {})
    } else {
        Box(Modifier.size(20.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            Symbol("link", 16f, systemLabels().secondary)
        }
    }
}

/** The page's picture, title and price (in the list's [ink]); tapping it opens the link (iOS `LinkPreviewCard`, :382-432). */
@Composable
private fun LinkPreviewCard(
    preview: LinkPreview,
    picture: LinkPicture?,
    ink: Color,
    onOpen: () -> Unit,
) {
    val hint = stringResource(R.string.item_link_preview_hint)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("item-link-preview")
            .clickable(onClickLabel = hint, role = Role.Button, onClick = onOpen),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (picture != null) LinkPictureView(picture)
        BasicText(
            preview.title,
            style = appText(15f, ClearlistTheme.colors.text, FontWeight.SemiBold),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        preview.price?.let { price ->
            BasicText(MinorUnits.text(price.amountMinor, price.currency), style = appText(15f, ink, FontWeight.SemiBold))
        }
    }
}

/**
 * The price block under the card (iOS `priceBlock`, `resultView` and `checkButton`, ViewsItemLinkSection.swift:227-342; M9e §5.2-§5.4):
 * the result of the last check or else the starting price, and Check Price Now. The result is one merged node, announced
 * when it changes (a polite live region, iOS's announcement); its arrow is decorative.
 */
@Composable
private fun LinkPriceBlock(
    price: LinkPriceUi,
    readOnly: Boolean,
    accent: Color,
    ink: Color,
    locale: Locale,
    zone: ZoneId,
    onCheck: () -> Unit,
) {
    val resources = LocalContext.current.resources
    // Moves on when the cooldown ends, so the button re-enables (iOS `waitOutCooldown`).
    var coolingDown by remember(price.coolingDownUntil) { mutableStateOf(price.coolingDownUntil?.isAfter(Instant.now()) == true) }
    LaunchedEffect(price.coolingDownUntil) {
        val ends = price.coolingDownUntil ?: return@LaunchedEffect
        val left = Duration.between(Instant.now(), ends)
        if (!left.isNegative && !left.isZero) delay(maxOf(left.toMillis(), MIN_WAIT_MILLIS))
        coolingDown = false
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val record = price.record
        val baseline = price.baseline
        if (record != null) {
            LinkPriceResult(price, record, readOnly, accent, locale, zone)
        } else if (baseline != null) {
            BasicText(
                LinkPriceText.baselineLine(resources, baseline, locale, zone),
                Modifier.testTag("item-link-price-baseline"),
                style = priceText(13f, systemLabels().secondary),
            )
        }
        if (price.canCheck) CheckPriceButton(price.checking, coolingDown, accent, ink, onCheck)
    }
}

@Composable
private fun LinkPriceResult(
    price: LinkPriceUi,
    record: LinkPriceCheckRecord,
    readOnly: Boolean,
    accent: Color,
    locale: Locale,
    zone: ZoneId,
) {
    val context = LocalContext.current
    val resources = context.resources
    val labels = systemLabels()
    val fetch = record.fetch
    val comparison = price.comparison
    if (fetch is LinkPriceFetch.Preview && comparison != null) {
        val lines =
            LinkPriceText.lines(resources, comparison, fetch.preview.price, !readOnly, price.startingPriceSaved, locale, zone)
        // The app's times, with the device's 12/24-hour choice (as Item Details' due time).
        val checkedAt = LinkPriceText.checkedAt(resources, record.at, locale, zone, DateFormat.is24HourFormat(context))
        val tokens = ClearlistTheme.tokens
        Column(
            Modifier
                .fillMaxWidth()
                .testTag("item-link-price-result")
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = LinkPriceText.announcement(lines, checkedAt)
                },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BasicText(lines.first, style = priceText(15f, labels.primary, FontWeight.SemiBold))
            lines.second?.let { second ->
                val color =
                    when (lines.mark) {
                        LinkPriceText.Mark.UP -> WarningText.color()
                        LinkPriceText.Mark.DOWN -> tokens.colors.text
                        null -> tokens.colors.textSecondary
                    }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    // A drop's arrow in the accent, a rise's in the warning colour with its words (§5.3; iOS :258-263).
                    when (lines.mark) {
                        LinkPriceText.Mark.DOWN -> Symbol("arrow.down", 13f, accent)
                        LinkPriceText.Mark.UP -> Symbol("arrow.up", 13f, WarningText.color())
                        null -> Unit
                    }
                    BasicText(second, style = priceText(13f, color))
                }
            }
            BasicText(checkedAt, style = priceText(13f, labels.secondary))
        }
    } else {
        LinkPriceText.failure(resources, fetch, record.at)?.let { message ->
            BasicText(
                message,
                Modifier
                    .fillMaxWidth()
                    .testTag("item-link-price-result")
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = priceText(13f, labels.secondary),
            )
        }
    }
}

/** "Check Price Now" in the Add Link style, or "Checking price…" while a check runs; dimmed and disabled through the cooldown. */
@Composable
private fun CheckPriceButton(
    checking: Boolean,
    coolingDown: Boolean,
    accent: Color,
    ink: Color,
    onCheck: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val base =
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(accent.copy(alpha = 0.08f), shape)
    if (checking) {
        Row(
            base
                .testTag("item-link-price-checking")
                .semantics(mergeDescendants = true) {}
                .padding(vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), color = accent, strokeWidth = 2.dp)
            BasicText(stringResource(R.string.item_link_checking_price), style = priceText(15f, ink, FontWeight.Medium))
        }
    } else {
        Row(
            base
                .alpha(if (coolingDown) 0.5f else 1f)
                .testTag("item-link-check-price")
                .clickable(enabled = !coolingDown, role = Role.Button, onClick = onCheck)
                .padding(vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("arrow.triangle.2.circlepath", 15f, ink)
            BasicText(stringResource(R.string.item_link_check_price), style = priceText(15f, ink, FontWeight.Medium))
        }
    }
}

/**
 * The price block's words. Their paragraph takes its direction from the words, as iOS's text does: in a right-to-left layout
 * an English sentence keeps its full stop (and "Checking price…" its ellipsis) at its end, where the layout's direction put
 * them at the start; a right-to-left language still reads right to left.
 */
@Composable
@ReadOnlyComposable
private fun priceText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = appText(size, color, weight).copy(textDirection = TextDirection.Content)

private const val MIN_WAIT_MILLIS = 50L

/** The preview's picture, 160 tall with 12 corners; absent (no placeholder) when there is none (iOS `LinkImageView`, :249-279). */
@Composable
private fun LinkPictureView(picture: LinkPicture) {
    val context = LocalContext.current
    val loader = LocalPhotoImageLoader.current ?: SingletonImageLoader.get(context)
    val request = remember(picture, context) { ImageRequest.Builder(context).data(picture.bytes).build() }
    AsyncImage(
        request,
        contentDescription = null,
        imageLoader = loader,
        modifier =
            Modifier
                .fillMaxWidth()
                .height(160.dp)
                .clip(RoundedCornerShape(12.dp))
                .clearAndSetSemantics {},
        contentScale = ContentScale.Crop,
    )
}

/** Android's minimum touch target (iOS's buttons are 44 pt): docs/ACCESSIBILITY.md. */
private val TOUCH = 48.dp

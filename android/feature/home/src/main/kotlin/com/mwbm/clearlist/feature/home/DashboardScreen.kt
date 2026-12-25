package com.mwbm.clearlist.feature.home

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.ask.AskCommandCard
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.LabelValueRow
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SmartCapture
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.TabHeader
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.AskConsent
import com.mwbm.clearlist.core.featureslogic.HomeCard
import com.mwbm.clearlist.core.featureslogic.HomeCardKind
import com.mwbm.clearlist.core.featureslogic.HomeFeed
import com.mwbm.clearlist.core.featureslogic.HomeFeedPrefs
import com.mwbm.clearlist.core.featureslogic.HomeNews
import com.mwbm.clearlist.core.featureslogic.HomeSection
import com.mwbm.clearlist.core.featureslogic.WidgetTimelines
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.ZoneId
import java.util.UUID

/**
 * V2's Home (iOS `DashboardView`, ViewsDashboardView.swift): quick add, then what [HomeFeed] works out from this
 * device's lists. It never calls a model. [onOpenList] opens a list over Home, so Back returns here. [home] gives the
 * pinned rows their words and quick add its lists.
 */
@Composable
public fun DashboardScreen(
    viewModel: DashboardViewModel,
    home: HomeViewModel,
    ask: AskViewModel,
    onOpenList: (UUID) -> Unit,
    onOpenSettings: () -> Unit,
    onGoToLists: () -> Unit,
    tabBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    inbox: HomeInbox = HomeInbox.Hidden,
    onGoToGroups: () -> Unit = {},
    onShare: (UUID) -> Unit = {},
    /** "Cook it again" opens its recipe. */
    onOpenRecipe: (UUID) -> Unit = {},
    /** The Balances sheet of a list, shared or not. */
    balancesSheet: @Composable (UUID, Boolean, () -> Unit) -> Unit = { _, _, _ -> },
    /** What an Ask card opens for review (feature/listdetail's screens). */
    askReview: AskReviewScreen = { _, _, _ -> },
    /** The Receipts page searched for some words, or one receipt: from a receipt card. */
    onOpenReceipts: (AskCommandCard.Press.Receipts) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lists by home.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        ask.refresh()
        onPauseOrDispose {}
    }
    // The next plan and midnight change Home without a save.
    LaunchedEffect(state.now, state.facts) {
        val zone = ZoneId.systemDefault()
        val next =
            listOfNotNull(
                WidgetTimelines.todayDates(state.facts.nowNext, state.now, zone).firstOrNull { it > state.now },
                HomeFeed.nextChange(state.facts, state.now),
            ).minOrNull()
        if (state.loaded && next != null) {
            delay(Duration.between(state.now, next).toMillis().coerceAtLeast(MIN_WAIT))
            viewModel.refresh()
        }
    }
    AnnounceNewAttention(state)
    var customising by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptics = rememberClearlistHaptics()

    val smart by ask.smart.collectAsStateWithLifecycle()
    val askStatus by ask.home.status.collectAsStateWithLifecycle()
    val command by ask.home.card.collectAsStateWithLifecycle()
    val voice by ask.voice.collectAsStateWithLifecycle()
    val openRequest by ask.home.openRequest.collectAsStateWithLifecycle()
    LaunchedEffect(openRequest) {
        openRequest?.let {
            ask.home.opened()
            onOpenList(it)
        }
    }
    val receiptsRequest by ask.home.receiptsRequest.collectAsStateWithLifecycle()
    LaunchedEffect(receiptsRequest) {
        receiptsRequest?.let {
            ask.home.receiptsOpened()
            onOpenReceipts(it)
        }
    }
    val askAvailable = smart && AskConsent.offersAsk(askStatus)
    var balancesFor by remember { mutableStateOf<UUID?>(null) }
    val actions =
        DashboardActions(
            open = { card ->
                val id = card.listID?.let(::uuidOrNull)
                if (card.kind == HomeCardKind.INBOX) {
                    inbox.onOpen()
                } else if (card.kind == HomeCardKind.COOK_AGAIN) {
                    card.itemID?.let(::uuidOrNull)?.let(onOpenRecipe)
                } else if (id != null) {
                    viewModel.open(card, id, onOpenList)
                }
            },
            openList = onOpenList,
            accept = { card ->
                val list = lists.content.lists.firstOrNull { it.id.toString().equals(card.listID, ignoreCase = true) }
                if (list != null) {
                    scope.launch {
                        if (ask.home.addPlain(capitalised(card.name), list.id)) {
                            haptics(ClearlistHaptic.SUCCESS)
                            viewModel.refresh()
                        }
                    }
                }
            },
            change = viewModel::change,
            openSettings = onOpenSettings,
            goToLists = onGoToLists,
            customise = { customising = true },
            inbox = inbox,
        )
    val press = { pressed: AskCommandCard.Press ->
        val box = lists.quickAddTarget?.id
        when (pressed) {
            is AskCommandCard.Press.Open -> onOpenList(pressed.listId)
            is AskCommandCard.Press.Share -> onShare(pressed.listId)
            is AskCommandCard.Press.Balances -> balancesFor = pressed.listId
            AskCommandCard.Press.Lists -> onGoToLists()
            AskCommandCard.Press.Groups -> onGoToGroups()
            is AskCommandCard.Press.Receipts -> onOpenReceipts(pressed)
            else -> if (box != null) ask.press(pressed, box)
        }
        viewModel.refresh()
    }
    // With V2 off the box only adds items (D48).
    val add: suspend (String, UUID, Boolean) -> Boolean = { text, listId, spoken ->
        val taken = if (smart) ask.submit(text, listId, spoken) else ask.home.addPlain(text, listId, spoken)
        viewModel.refresh()
        taken
    }
    DashboardFrame(
        state,
        lists,
        actions,
        kept = KeptRow.of(lists, home::isKept),
        quickAdd = {
            QuickAddState(
                lists.quickAddLists,
                lists.quickAddTarget,
                home::chooseQuickAddList,
                keepsTyping = { ask.home.keepsTyping },
                onAdd = { text, list -> add(text, list.id, false) },
                voice =
                    QuickAddVoice(
                        voice,
                        toggle = ask::dictateQuickAdd,
                        stop = ask::stopDictating,
                        refused = ask::dictationRefused,
                        onAdd = { text, list -> add(text, list.id, true) },
                    ),
            )
        },
        onAsk =
            { text: String ->
                ask.askFirst(text)
            }.takeIf { askAvailable },
        command = command,
        onPress = press,
        smart = smart,
        tabBar = tabBar,
        modifier = modifier,
    )
    AskNotifications(command?.needsNotifications == true, ask.home::notificationsAllowed, ask.home::notificationsRefused)
    AskPresenter(
        ask,
        onOpenList = onOpenList,
        onAddAsItem = { text -> lists.quickAddTarget?.id?.let { ask.addAsItem(text, it) } },
        review = askReview,
    )
    balancesFor?.let { id ->
        val list = lists.content.lists.firstOrNull { it.id == id }
        balancesSheet(id, list?.isSharedRemotely == true) { balancesFor = null }
    }
    if (customising) {
        CustomiseHomeSheet(state.prefs, viewModel::change, viewModel::reset, onDismiss = { customising = false })
    }
}

private const val MIN_WAIT = 1_000L

private val URGENT = setOf(HomeCardKind.CANCEL_BY, HomeCardKind.CLASH, HomeCardKind.OVERDUE, HomeCardKind.OVER_BUDGET)

/** Says a Needs attention card that appears while Home is open (BRIEF §6): not the first load, not a changed card. */
@Composable
private fun AnnounceNewAttention(state: DashboardState) {
    val news = remember { HomeNews() }
    var new by remember { mutableStateOf(emptyList<HomeCard>()) }
    LaunchedEffect(state) {
        if (state.loaded) new = news.news(HomeFeed.make(state.facts, state.prefs, state.now, ZoneId.systemDefault(), limited = false))
    }
    if (new.isEmpty()) return
    val titles = new.map { cardTitle(it) }.joinToString(", ")
    val words = stringResource(R.string.dashboard_new_attention, titles)
    val view = LocalView.current
    LaunchedEffect(new) {
        @Suppress("DEPRECATION")
        view.announceForAccessibility(words)
    }
}

/** iOS's accessibility sizes: from here a row's parts stack, and nothing is cut to a number of lines. */
private const val LARGE_TEXT = 1.5f

@Composable
internal fun largeText(): Boolean = LocalDensity.current.fontScale >= LARGE_TEXT

@Composable
private fun cardLines(): Int = if (largeText()) Int.MAX_VALUE else 2

/** A plan's next step is its own line. */
@Composable
private fun detailLines(): Int = if (largeText()) Int.MAX_VALUE else 3

private fun uuidOrNull(text: String): UUID? =
    try {
        UUID.fromString(text)
    } catch (_: IllegalArgumentException) {
        null
    }

internal class DashboardActions(
    val open: (HomeCard) -> Unit = {},
    val openList: (UUID) -> Unit = {},
    val accept: (HomeCard) -> Unit = {},
    val change: ((HomeFeedPrefs) -> HomeFeedPrefs) -> Unit = {},
    val openSettings: () -> Unit = {},
    val goToLists: () -> Unit = {},
    val customise: () -> Unit = {},
    val inbox: HomeInbox = HomeInbox.Hidden,
)

/** Home's "Kept for later" row: the list and how many of its things aren't ticked. */
internal data class KeptRow(
    val listId: UUID,
    val name: String,
    val count: Int,
) {
    companion object {
        /** The private "Kept for later" list, once something is in it (iOS `keptList`). */
        fun of(
            lists: HomeState,
            isKept: (ClearList) -> Boolean,
        ): KeptRow? {
            val list = lists.content.lists.firstOrNull(isKept) ?: return null
            val items = lists.content.stats(list).items
            return KeptRow(list.id, list.name, items.count { !it.isChecked }).takeIf { items.isNotEmpty() }
        }
    }
}

/** The tab for [state]; [initialSection] opens a section's own screen. */
@Composable
internal fun DashboardFrame(
    state: DashboardState,
    lists: HomeState,
    actions: DashboardActions,
    quickAdd: (@Composable () -> QuickAddState)?,
    tabBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onAsk: ((String) -> Unit)? = null,
    smart: Boolean = true,
    command: AskCommandCard? = null,
    onPress: (AskCommandCard.Press) -> Unit = {},
    initialSection: HomeSection? = null,
    zone: ZoneId = ZoneId.systemDefault(),
    kept: KeptRow? = null,
) {
    val tokens = ClearlistTheme.tokens
    var sectionRaw by rememberSaveable { mutableStateOf(initialSection?.raw) }
    val section = sectionRaw?.let(HomeSection::fromRaw)
    var explained by remember { mutableStateOf<HomeCard?>(null) }
    BackHandler(enabled = section != null) { sectionRaw = null }
    val feed =
        remember(state, section) {
            HomeFeed.make(state.facts, state.prefs, state.now, zone, limited = section == null)
        }
    Column(modifier.fillMaxSize().background(tokens.colors.canvas).testTag("dashboard")) {
        if (section == null) {
            DashboardHeader(actions)
        } else {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // "chevron.left" mirrors right to left; iOS's "chevron.backward" has no drawable here.
                StyleIconButton("chevron.left", stringResource(R.string.archive_back), { sectionRaw = null }, Modifier.testTag("home-back"))
                BasicText(
                    sectionTitle(section),
                    Modifier.weight(1f).testTag("home-section-title").semantics { heading() },
                    style = appText(20f, tokens.colors.text, FontWeight.Bold),
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState(), enabled = true)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                if (section != null) {
                    val cards =
                        feed.blocks
                            .firstOrNull { it.section == section }
                            ?.cards
                            .orEmpty()
                    CardList(section, cards, 0, state, lists, actions, { explained = it }, {})
                } else {
                    if (quickAdd != null && lists.quickAddLists.isNotEmpty()) {
                        QuickAdd(quickAdd(), onAsk, command, onPress, smart)
                    } else {
                        SmartCapture(null, titled = true)
                    }
                    for (block in feed.blocks) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val recent = block.section == HomeSection.PINNED && block.cards.firstOrNull()?.kind == HomeCardKind.RECENT
                            StyleSectionTitle(
                                if (recent) stringResource(R.string.dashboard_recent) else sectionTitle(block.section),
                                Modifier.padding(horizontal = 4.dp),
                            )
                            val showMore = { sectionRaw = block.section.raw }
                            CardList(block.section, block.cards, block.more, state, lists, actions, { explained = it }, showMore)
                        }
                    }
                    if (feed.blocks.isEmpty() && state.loaded) NothingNeedsYou(actions.goToLists)
                    kept?.let { KeptForLater(it) { actions.openList(it.listId) } }
                    TextRow(
                        stringResource(R.string.dashboard_customise),
                        actions.customise,
                        Modifier.testTag("home-customise"),
                        symbol = "slider.horizontal.below.rectangle",
                    )
                }
            }
        }
        if (!tokens.metrics.usesSystemTabBar) tabBar()
    }
    explained?.let { card ->
        AlertDialog(
            onDismissRequest = { explained = null },
            title = { Text(cardTitle(card)) },
            text = { Text(kindWhy(card.kind)) },
            confirmButton = { TextButton({ explained = null }) { Text(stringResource(R.string.dashboard_ok)) } },
        )
    }
}

@Composable
private fun DashboardHeader(actions: DashboardActions) {
    val inbox = actions.inbox
    TabHeader(stringResource(R.string.dashboard_title)) {
        if (inbox.shown) InboxToolbarButton(inbox, native = ClearlistTheme.style == ClearlistStyle.NATIVE)
        StyleIconButton(
            "slider.horizontal.3",
            stringResource(R.string.dashboard_settings),
            actions.openSettings,
            Modifier.testTag("home-settings"),
        )
    }
}

/** The private place for what has no other home (V2 A12; iOS `keptRow`). */
@Composable
private fun KeptForLater(
    kept: KeptRow,
    onOpen: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .styledCard()
            .clickable(role = Role.Button, onClick = onOpen)
            .testTag("home-kept")
            .heightIn(min = 52.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(26.dp), contentAlignment = Alignment.Center) { Symbol("tray", 17f, colors.textSecondary) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(kept.name, style = appText(16f, colors.text, FontWeight.Medium))
            BasicText(stringResource(R.string.dashboard_kept, kept.count), style = appText(13f, colors.textSecondary))
        }
        Symbol("chevron.forward", 13f, colors.textTertiary)
    }
}

@Composable
private fun QuickAdd(
    state: QuickAddState,
    onAsk: ((String) -> Unit)?,
    command: AskCommandCard?,
    onPress: (AskCommandCard.Press) -> Unit,
    smart: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.weight(1f)) {
                CompactQuickAdd(
                    state,
                    placeholder = stringResource(if (smart) R.string.ask_add_prompt else R.string.home_quick_add),
                    fieldLabel = stringResource(if (smart) R.string.ask_field_label else R.string.home_quick_add_label),
                    onAsk = onAsk,
                )
            }
            // The camera and add button (A12, UNI-01), beside the quick add.
            SmartCapture(null)
        }
        command?.let { AskCommandCardView(it, onPress) }
    }
}

/**
 * A reminder was just set: asks for notifications where Android still can, and says so when they stay off (iOS
 * `requestAuthorizationIfNeeded`).
 */
@Composable
internal fun AskNotifications(
    wanted: Boolean,
    onAllowed: () -> Unit,
    onRefused: () -> Unit,
) {
    val context = LocalContext.current
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) onAllowed() else onRefused()
        }
    LaunchedEffect(wanted) {
        if (!wanted) return@LaunchedEffect
        val notifications = context.getSystemService(NotificationManager::class.java)
        val asks =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        when {
            asks -> launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            notifications?.areNotificationsEnabled() == false -> onRefused()
            else -> onAllowed()
        }
    }
}

@Composable
private fun CardList(
    section: HomeSection,
    cards: List<HomeCard>,
    more: Int,
    state: DashboardState,
    lists: HomeState,
    actions: DashboardActions,
    onExplain: (HomeCard) -> Unit,
    onMore: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    // Tint's list rows are cards themselves, so they don't go in another one (iOS `ownCards`).
    val ownCards = ClearlistTheme.style == ClearlistStyle.TINT && section == HomeSection.PINNED
    Column(if (ownCards) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().styledCard()) {
        cards.forEachIndexed { index, card ->
            if (index > 0 && !ownCards) HorizontalDivider(Modifier.padding(start = 14.dp), color = colors.separator)
            if (card.kind == HomeCardKind.PINNED || card.kind == HomeCardKind.RECENT) {
                val list = lists.content.lists.firstOrNull { it.id.toString().equals(card.listID, ignoreCase = true) }
                if (list != null) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { actions.open(card) }
                            .semantics(mergeDescendants = true) {}
                            .testTag("home-card-${card.id}")
                            .heightIn(min = 48.dp)
                            .padding(horizontal = if (ownCards) 0.dp else 14.dp, vertical = if (ownCards) 4.dp else 6.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) { HomeListRow(lists.summary(list), state.now) }
                }
            } else {
                CardRow(card, state, actions, onExplain)
            }
        }
        if (more > 0) {
            if (!ownCards) HorizontalDivider(Modifier.padding(start = 14.dp), color = colors.separator)
            val spoken = stringResource(R.string.dashboard_more_in, more, sectionTitle(section))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onMore)
                    .semantics { contentDescription = spoken }
                    .testTag("home-more-${section.raw}")
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicText(
                    stringResource(R.string.dashboard_more, more),
                    // The row's label says it, with the section.
                    Modifier.semantics { hideFromAccessibility() },
                    style = appText(14f, colors.accent, FontWeight.Medium),
                )
            }
        }
    }
}

/** One card: what it is, why now, and a menu to put it off or stop it. A suggestion has its own Add button. */
@Composable
private fun CardRow(
    card: HomeCard,
    state: DashboardState,
    actions: DashboardActions,
    onExplain: (HomeCard) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val title = cardTitle(card)
    val detail = cardDetail(card, state.now)
    val time = cardTime(card)
    var menuOpen by remember { mutableStateOf(false) }
    val urgent = card.kind in URGENT
    val dismiss = stringResource(R.string.dashboard_dismiss)
    val snooze = stringResource(R.string.dashboard_snooze)
    val mute = stringResource(R.string.dashboard_mute, kindName(card.kind))
    val why = stringResource(R.string.dashboard_why)
    val doDismiss = { actions.change { it.dismiss(card, state.now) } }
    val doSnooze = { actions.change { it.snooze(card, state.now, ZoneId.systemDefault()) } }
    val doMute = { actions.change { it.mute(card.kind) } }
    // At large text the words take the whole line: the icon goes above them, Add and the menu below.
    val large = largeText()
    val addButton: @Composable (Modifier) -> Unit = { modifier ->
        if (card.kind == HomeCardKind.LOW_STOCK) {
            val spoken = stringResource(R.string.dashboard_add_to, card.name, card.otherName.orEmpty())
            Box(
                modifier
                    .clickable(role = Role.Button) { actions.accept(card) }
                    .semantics { contentDescription = spoken }
                    .testTag("home-add-${card.id}")
                    .heightIn(min = 48.dp)
                    .widthIn(min = 52.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(R.string.dashboard_add),
                    Modifier.semantics { hideFromAccessibility() },
                    style = appText(15f, colors.accent, FontWeight.SemiBold),
                )
            }
        }
    }
    val menu: @Composable () -> Unit = {
        Box {
            val moreFor = stringResource(R.string.dashboard_more_for, title)
            Box(
                Modifier
                    .size(48.dp)
                    .clickable(role = Role.Button) { menuOpen = true }
                    .semantics { contentDescription = moreFor }
                    .testTag("home-menu-${card.id}"),
                contentAlignment = Alignment.Center,
            ) { Symbol("ellipsis", 15f, colors.textTertiary) }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                MenuItem(dismiss, "xmark") {
                    menuOpen = false
                    doDismiss()
                }
                MenuItem(snooze, "moon.zzz") {
                    menuOpen = false
                    doSnooze()
                }
                MenuItem(mute, "eye.slash") {
                    menuOpen = false
                    doMute()
                }
                HorizontalDivider()
                MenuItem(why, "questionmark.circle") {
                    menuOpen = false
                    onExplain(card)
                }
            }
        }
    }
    val icon: @Composable () -> Unit = {
        Box(Modifier.width(26.dp), contentAlignment = Alignment.Center) {
            Symbol(kindSymbol(card.kind), 17f, if (urgent) WarningText.color() else colors.textSecondary)
        }
    }
    val words: @Composable () -> Unit = {
        BasicText(title, style = appText(16f, colors.text, FontWeight.Medium), maxLines = cardLines(), overflow = TextOverflow.Ellipsis)
        if (detail.isNotEmpty() || time != null) {
            val parts: @Composable () -> Unit = {
                time?.let { BasicText(it, style = appText(13f, colors.textSecondary)) }
                BasicText(detail, style = appText(13f, colors.textSecondary), maxLines = detailLines(), overflow = TextOverflow.Ellipsis)
            }
            if (large) Column { parts() } else Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { parts() }
        }
    }
    val opens =
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { actions.open(card) }
            .semantics(mergeDescendants = true) {
                customActions =
                    listOf(
                        CustomAccessibilityAction(dismiss) {
                            doDismiss()
                            true
                        },
                        CustomAccessibilityAction(snooze) {
                            doSnooze()
                            true
                        },
                        CustomAccessibilityAction(mute) {
                            doMute()
                            true
                        },
                        CustomAccessibilityAction(why) {
                            onExplain(card)
                            true
                        },
                    )
            }.testTag("home-card-${card.id}")
            .heightIn(min = 52.dp)
            .padding(vertical = 8.dp)
    if (large) {
        Column(Modifier.fillMaxWidth().padding(start = 14.dp)) {
            Column(opens.padding(end = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                icon()
                words()
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                addButton(Modifier)
                Spacer(Modifier.weight(1f))
                menu()
            }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).then(opens),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icon()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { words() }
            }
            addButton(Modifier)
            menu()
        }
    }
}

@Composable
private fun MenuItem(
    text: String,
    symbol: String,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(text) },
        onClick = onClick,
        leadingIcon = { Symbol(symbol, 17f, ClearlistTheme.colors.text) },
    )
}

@Composable
private fun TextRow(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    symbol: String? = null,
) {
    val colors = ClearlistTheme.colors
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        symbol?.let { Symbol(it, 15f, colors.accent) }
        BasicText(text, style = appText(15f, colors.accent, FontWeight.Medium))
    }
}

@Composable
private fun NothingNeedsYou(onGoToLists: () -> Unit) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(
            stringResource(R.string.dashboard_empty_title),
            Modifier.semantics { heading() },
            style = appText(20f, colors.text, FontWeight.SemiBold).copy(textAlign = TextAlign.Center),
        )
        BasicText(
            stringResource(R.string.dashboard_empty_text),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
        TextRow(stringResource(R.string.dashboard_go_to_lists), onGoToLists)
    }
}

/** Customise Home (iOS `CustomiseHomeSheet`): the sections shown, the kinds stopped, and Reset Home. */
@Composable
private fun CustomiseHomeSheet(
    prefs: HomeFeedPrefs,
    onChange: ((HomeFeedPrefs) -> HomeFeedPrefs) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    ClearlistBottomSheet(onDismissRequest = onDismiss) {
        CustomiseHome(prefs, onChange, onReset, onDismiss)
    }
}

@Composable
internal fun CustomiseHome(
    prefs: HomeFeedPrefs,
    onChange: ((HomeFeedPrefs) -> HomeFeedPrefs) -> Unit,
    onReset: () -> Unit,
    onDone: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val done = stringResource(R.string.dashboard_done)
    Column(Modifier.fillMaxWidth()) {
        // The bar keeps its title to a line beside Done, so at large text the title has its own.
        val large = largeText()
        SheetBar(
            title = if (large) "" else stringResource(R.string.dashboard_customise),
            height = 56.dp,
            trailing = { SheetButton(done, appText(17f, colors.accent, FontWeight.SemiBold), onClick = onDone) },
        )
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            if (large) {
                BasicText(
                    stringResource(R.string.dashboard_customise),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() },
                    style = appText(17f, colors.text, FontWeight.SemiBold),
                )
            }
            CustomiseSections(prefs, onChange, onReset)
        }
    }
}

@Composable
private fun CustomiseSections(
    prefs: HomeFeedPrefs,
    onChange: ((HomeFeedPrefs) -> HomeFeedPrefs) -> Unit,
    onReset: () -> Unit,
) {
    val sections =
        FormSection(
            stringResource(R.string.dashboard_show_on_home),
            HomeSection.entries.map { section ->
                { position ->
                    FormToggleRow(
                        position,
                        sectionTitle(section),
                        section !in prefs.hiddenSections,
                        { shown -> onChange { it.show(section, shown) } },
                        Modifier.testTag("customise-${section.raw}"),
                    )
                }
            },
            footer = stringResource(R.string.dashboard_footer),
        )
    val muted = HomeCardKind.entries.filter { it in prefs.mutedKinds }
    val stopped =
        FormSection(
            stringResource(R.string.dashboard_stopped),
            muted.map { kind ->
                { position ->
                    val name = kindName(kind)
                    val again = stringResource(R.string.dashboard_show_again)
                    FormRow(position, Modifier.clickable(role = Role.Button) { onChange { it.unmute(kind) } }) {
                        // "Show Again" goes under a name whose longest word won't fit beside it.
                        LabelValueRow(Modifier.weight(1f), label = { BasicText(name, style = formBody(ClearlistTheme.colors.text)) }) {
                            BasicText(again, style = formBody(ClearlistTheme.colors.text))
                        }
                    }
                }
            },
        )
    val red = ClearlistTheme.tokens.system.red
    val resetLabel = stringResource(R.string.dashboard_reset)
    val reset =
        FormSection(
            null,
            listOf { position ->
                FormRow(position, Modifier.clickable(role = Role.Button, onClick = onReset).testTag("home-reset")) {
                    BasicText(resetLabel, style = formBody(red))
                }
            },
            footer = stringResource(R.string.dashboard_reset_footer),
        )
    FormSections(listOf(sections, stopped, reset))
}

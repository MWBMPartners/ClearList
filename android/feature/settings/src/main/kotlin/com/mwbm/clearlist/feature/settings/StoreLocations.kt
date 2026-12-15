package com.mwbm.clearlist.feature.settings

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormMetrics
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.PromptTextField
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTertiaryLabel
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.LocationPermissions
import com.mwbm.clearlist.core.featureslogic.LocationProblem
import com.mwbm.clearlist.core.featureslogic.LocationRequest
import com.mwbm.clearlist.core.featureslogic.StoreAccessBanner
import com.mwbm.clearlist.core.featureslogic.StoreLink
import com.mwbm.clearlist.core.featureslogic.StoreLocationRow
import com.mwbm.clearlist.core.featureslogic.StoreLocations
import com.mwbm.clearlist.core.platform.AndroidLocationAccess
import com.mwbm.clearlist.core.platform.LocalNotificationPrompt
import java.time.ZoneId
import java.util.UUID

// Settings ▸ Store Locations (iOS `StoreLocationsView`, ViewsStoreLocationsView.swift), measured against
// docs/ios-reference/stores/stores-*.

/** What Store Locations' controls do: the view model's, except asking Android, which [StoreLocationsRoute] does. */
@Immutable
internal class StoreLocationsActions(
    /** The banner's button. */
    val enableArrivalAlerts: () -> Unit = {},
    /** The toolbar's +: true when Add Store may open. */
    val add: () -> Boolean = { true },
    /** Add Store ▸ Use Current Location with the name typed. */
    val useCurrentLocation: (String) -> Unit = {},
    /** "Location Unavailable" ▸ Open Settings: the app's page in Android's settings. */
    val openSettings: () -> Unit = {},
    /** "Location Unavailable" closed. */
    val dismissProblem: () -> Unit = {},
    val link: (storeId: UUID, listId: UUID?) -> Unit = { _, _ -> },
    val delete: (UUID) -> Unit = {},
    /** The background-location disclosure's Continue: Android's "Allow all the time" request follows. */
    val continueBackgroundLocation: () -> Unit = {},
    /** The disclosure's Not Now (or Back): nothing is asked. */
    val declineBackgroundLocation: () -> Unit = {},
)

/**
 * Settings ▸ Store Locations on its own view model, made as the page is pushed and cleared once it has been popped.
 * Location access is read from Android as the page shows and comes back (from Android's settings, say) and after each
 * prompt; the prompts the view model asks for are shown here: notifications first when arrival alerts are being turned
 * on (iOS asks for both), then foreground location, or background location ("Allow all the time", Android 10+, which
 * Android 11+ shows as the app's location page in its settings). Every background request waits behind the app's own
 * disclosure of what it is for (Google Play's prominent disclosure; Android only), and goes only once it is continued.
 */
@Composable
internal fun StoreLocationsRoute(onBack: () -> Unit) {
    val viewModel = pageViewModel<StoreLocationsViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val read = { AndroidLocationAccess.read(context, viewModel.askedBefore, activity) }
    // While Android's prompts are up (and between notifications' and location's), the page doesn't read access as it
    // comes back: a request in flight would read as a refusal Android won't ask about again.
    val prompting = remember { BooleanArray(1) }
    LifecycleResumeEffect(viewModel) {
        if (!prompting[0]) viewModel.accessChanged(read())
        onPauseOrDispose {}
    }
    val answered: () -> Unit = {
        prompting[0] = false
        viewModel.promptAnswered(read())
    }
    val askForeground = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answered() }
    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { answered() }
    val askLocation: (LocationRequest) -> Unit = { request ->
        when (request) {
            LocationRequest.ASK_WHEN_IN_USE -> {
                prompting[0] = true
                viewModel.locationAsked()
                askForeground.launch(AndroidLocationAccess.foregroundPermissions)
            }
            LocationRequest.ASK_ALWAYS ->
                if (AndroidLocationAccess.hasBackgroundPermission) {
                    // The disclosure first; its Continue asks Android (continueBackgroundLocation below).
                    prompting[0] = true
                    viewModel.discloseBackgroundLocation()
                } else {
                    answered()
                }
        }
    }
    // Arrival alerts need notifications too (iOS asks for them with location): asked once, then location.
    val notificationPrompt = LocalNotificationPrompt.current
    var afterNotifications by remember { mutableStateOf<LocationRequest?>(null) }
    val askNotifications =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
            notificationPrompt?.answered(allowed)
            val next = afterNotifications
            afterNotifications = null
            if (next != null) askLocation(next) else prompting[0] = false
        }
    val asking by rememberUpdatedState(askLocation)
    LaunchedEffect(state.ask) {
        val ask = state.ask ?: return@LaunchedEffect
        viewModel.askShown()
        if (ask.notifications &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            notificationPrompt != null &&
            !notificationPrompt.hasAsked
        ) {
            notificationPrompt.asking()
            prompting[0] = true
            afterNotifications = ask.location
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            asking(ask.location)
        }
    }
    val actions =
        remember(viewModel, context) {
            StoreLocationsActions(
                enableArrivalAlerts = viewModel::enableArrivalAlerts,
                add = viewModel::addTapped,
                useCurrentLocation = viewModel::useCurrentLocation,
                openSettings = {
                    try {
                        context.startActivity(AndroidLocationAccess.settingsIntent(context))
                    } catch (_: ActivityNotFoundException) {
                        // No settings app to open.
                    }
                },
                dismissProblem = viewModel::problemDismissed,
                link = viewModel::link,
                delete = viewModel::delete,
                continueBackgroundLocation = {
                    viewModel.backgroundDisclosureContinued()
                    prompting[0] = true
                    askBackground.launch(AndroidLocationAccess.BACKGROUND_PERMISSION)
                },
                declineBackgroundLocation = {
                    viewModel.backgroundDisclosureDeclined()
                    prompting[0] = false
                    viewModel.accessChanged(read())
                },
            )
        }
    StoreLocationsPage(state, actions, onBack)
}

/**
 * Store Locations, pushed from Settings ▸ Features: "Store Locations" with Back and +; the banner while location isn't
 * allowed ("Location Access Required" / Enable Location) or arrival alerts can't fire ("Arrival Alerts Off" / Turn On
 * Arrival Alerts); then the saved stores ("Saved Stores": a red pin, the name, how long ago it was last visited, and its
 * Linked List picker; a swipe deletes, at once as iOS's `onDelete` does) or "No Saved Stores". + opens "Add Store",
 * which saves where the phone is under the name typed. [initialAdding] and [initialName] open it as screenshots need it.
 */
@Composable
internal fun StoreLocationsPage(
    state: StoreLocationsState,
    actions: StoreLocationsActions,
    onBack: () -> Unit,
    scroll: ScrollState = rememberScrollState(),
    initialAdding: Boolean = false,
    initialName: String = "",
    zone: ZoneId = ZoneId.systemDefault(),
) {
    var adding by rememberSaveable { mutableStateOf(initialAdding) }
    var name by rememberSaveable { mutableStateOf(initialName) }
    val title = stringResource(R.string.stores_title)
    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        SheetBar(
            title,
            BAR_HEIGHT,
            BAR_CENTRE,
            leading = { SheetBackButton(stringResource(R.string.currency_back), onBack) },
            trailing = { SheetIconButton("plus", stringResource(R.string.stores_add)) { if (actions.add()) adding = true } },
        )
        Column(Modifier.weight(1f).verticalScroll(scroll)) {
            if (state.loaded) {
                val sections = listOfNotNull(bannerSection(state, actions), storesSection(state, actions, zone))
                // An inset-grouped List starting without a header leaves more room under the bar than a Form's
                // first header does (stores-required-*, stores-empty-*: the card 39 below the bar).
                if (sections.first().header == null) Spacer(Modifier.height(LIST_TOP_WITHOUT_HEADER - FORM_FIRST_TOP))
                FormSections(sections)
            }
            Spacer(Modifier.height(footInset() + 32.dp))
        }
    }
    if (adding) {
        AddStorePrompt(
            name,
            onName = { name = it },
            onUse = {
                actions.useCurrentLocation(name)
                adding = false
                name = ""
            },
            onCancel = {
                adding = false
                name = ""
            },
        )
    }
    state.problem?.let { LocationProblemPrompt(it, actions) }
    if (state.backgroundDisclosure) BackgroundLocationDisclosure(actions)
}

/**
 * Android only: what the app does with location in the background, in the app and before Android's "Allow all the
 * time" request, as Google Play's prominent-disclosure rules want (the data, that it's used while the app is closed,
 * and for which feature), with Continue to go on to Android's request and Not Now to ask nothing. Back or a tap outside
 * is Not Now: only Continue counts as consent.
 */
@Composable
internal fun BackgroundLocationDisclosure(actions: StoreLocationsActions) {
    Prompt(
        stringResource(R.string.stores_background_title),
        onDismiss = actions.declineBackgroundLocation,
        buttons = {
            PromptButton(stringResource(R.string.stores_background_not_now), actions.declineBackgroundLocation)
            PromptButton(stringResource(R.string.stores_background_continue), actions.continueBackgroundLocation)
        },
    ) { PromptMessage(stringResource(R.string.stores_background_message)) }
}

/** iOS's "Add Store" alert (:138-148): why, the "Store name" field, Use Current Location and Cancel. */
@Composable
internal fun AddStorePrompt(
    name: String,
    onName: (String) -> Unit,
    onUse: () -> Unit,
    onCancel: () -> Unit,
) {
    Prompt(
        stringResource(R.string.stores_add_title),
        onDismiss = onCancel,
        buttons = {
            PromptButton(stringResource(R.string.settings_cancel), onCancel)
            PromptButton(stringResource(R.string.stores_use_current_location), onUse)
        },
    ) {
        PromptMessage(stringResource(R.string.stores_add_message))
        Spacer(Modifier.height(16.dp))
        PromptTextField(name, onName, stringResource(R.string.stores_store_name), onDone = onUse)
    }
}

/** "Location Unavailable" (:149-165): why, Open Settings unless there was simply no position, and OK. */
@Composable
internal fun LocationProblemPrompt(
    problem: LocationProblem,
    actions: StoreLocationsActions,
) {
    Prompt(
        stringResource(R.string.stores_unavailable_title),
        onDismiss = actions.dismissProblem,
        buttons = {
            if (problem != LocationProblem.NO_FIX) {
                PromptButton(stringResource(R.string.stores_open_settings), {
                    actions.dismissProblem()
                    actions.openSettings()
                })
            }
            PromptButton(stringResource(R.string.stores_ok), actions.dismissProblem)
        },
    ) { PromptMessage(stringResource(problem.messageRes())) }
}

private fun LocationProblem.messageRes(): Int =
    when (this) {
        LocationProblem.DENIED -> R.string.stores_problem_denied
        LocationProblem.NEEDS_ALWAYS -> R.string.stores_problem_needs_always
        LocationProblem.NO_FIX -> R.string.stores_problem_no_fix
    }

/**
 * The banner (:48-89): its title with `location.slash` or `bell.slash` (15, medium) as a `Label`, why (the caption,
 * secondary), and its button (15, in the label colour as iOS 26 draws it), 8 apart, 4 more above and below than a row;
 * none once arrival alerts can fire.
 */
@Composable
private fun bannerSection(
    state: StoreLocationsState,
    actions: StoreLocationsActions,
): FormSection? {
    val banner = LocationPermissions.banner(state.access)
    if (banner == StoreAccessBanner.NONE) return null
    val required = banner == StoreAccessBanner.LOCATION_REQUIRED
    val title = stringResource(if (required) R.string.stores_access_required else R.string.stores_alerts_off)
    val message = stringResource(if (required) R.string.stores_access_required_message else R.string.stores_alerts_off_message)
    val button = stringResource(if (required) R.string.stores_enable_location else R.string.stores_turn_on_alerts)
    return FormSection(
        null,
        listOf { position ->
            val colors = ClearlistTheme.colors
            FormRow(position, vertical = BANNER_ROW_PADDING) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(FormMetrics.LabelIconWidth), contentAlignment = Alignment.CenterStart) {
                            Symbol(if (required) "location.slash" else "bell.slash", 15f, colors.text)
                        }
                        BasicText(title, style = textStyle(AppTextStyle.SUBHEADLINE, colors.text).copy(fontWeight = FontWeight.Medium))
                    }
                    BasicText(message, style = textStyle(AppTextStyle.CAPTION, formSecondaryText()))
                    // iOS 26 draws a plain Button in a List row in the label colour (stores-required-*).
                    BasicText(
                        button,
                        Modifier.clickable(role = Role.Button, onClick = actions.enableArrivalAlerts),
                        style = textStyle(AppTextStyle.SUBHEADLINE, colors.text),
                    )
                }
            }
        },
    )
}

/** "Saved Stores" and their rows, or "No Saved Stores" (:91-116). */
@Composable
private fun storesSection(
    state: StoreLocationsState,
    actions: StoreLocationsActions,
    zone: ZoneId,
): FormSection {
    if (state.rows.isEmpty()) {
        return FormSection(null, listOf { position -> EmptyStores(position) })
    }
    return FormSection(
        stringResource(R.string.stores_saved),
        state.rows.map { row -> { position: RowPosition -> StoreRow(position, row, state, actions, zone) } },
    )
}

/**
 * "No Saved Stores" (iOS's `ContentUnavailableView` in its row, :93-99): `mappin.circle` (44, secondary), the title (22 bold,
 * a heading) and the hint (15, secondary), centred, as the app's other empty states draw it.
 */
@Composable
private fun EmptyStores(position: RowPosition) {
    FormRow(position, vertical = EMPTY_ROW_PADDING) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Symbol("mappin.circle", 44f, formSecondaryText())
            Spacer(Modifier.height(14.dp))
            BasicText(
                stringResource(R.string.stores_empty_title),
                Modifier.semantics { heading() },
                style = appText(22f, ClearlistTheme.colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                stringResource(R.string.stores_empty_message),
                style = appText(15f, formSecondaryText()).copy(textAlign = TextAlign.Center),
            )
        }
    }
}

/**
 * A saved store (:170-200): `mappin.circle.fill` in red, the name (15 semibold), and the time since its last visit
 * (the caption, tertiary) at the trailing edge; under them, 6 apart, its Linked List picker. A swipe deletes it.
 */
@Composable
private fun StoreRow(
    position: RowPosition,
    row: StoreLocationRow,
    state: StoreLocationsState,
    actions: StoreLocationsActions,
    zone: ZoneId,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val store = row.store
    SwipeFormRow(
        position,
        listOf(SwipeAction(stringResource(R.string.stores_delete), "trash", tokens.system.red) { actions.delete(store.id) }),
        vertical = STORE_ROW_PADDING,
        allowsFullSwipe = true,
    ) {
        // The row reads as one element (the name and the last visit) with Delete as its action; the picker is its own.
        // iOS's VStack spacing is 6, but its picker line is only as tall as its caption label: 1 here, the body-sized
        // choice making up the rest (stores-*: the name and "Linked List" 22 apart).
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Symbol("mappin.circle.fill", 17f, tokens.system.red)
                Spacer(Modifier.width(PIN_GAP))
                BasicText(
                    store.name,
                    Modifier.weight(1f),
                    style = appText(15f, colors.text, FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                store.lastVisitedAt?.let { visited ->
                    Spacer(Modifier.width(8.dp))
                    BasicText(
                        StoreLocations.visitText(visited, state.now, zone),
                        style = textStyle(AppTextStyle.CAPTION, formTertiaryLabel()),
                    )
                }
            }
            LinkedListPicker(row) { actions.link(store.id, it) }
        }
    }
}

/**
 * "Linked List" (:185-196): iOS 26's menu `Picker`: the title in the caption font, and at the trailing edge the
 * choice in the body font and the accent with `chevron.up.chevron.down`. A tap opens None, the grocery lists, and "Unavailable List"
 * for a link to any other list, the chosen one ticked.
 */
@Composable
private fun LinkedListPicker(
    row: StoreLocationRow,
    onPick: (UUID?) -> Unit,
) {
    val colors = ClearlistTheme.colors
    var open by remember { mutableStateOf(false) }
    val title = stringResource(R.string.stores_linked_list)
    val chosen = linkName(row.selected)
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.DropdownList) { open = true }
                .clearAndSetSemantics {
                    contentDescription = title
                    stateDescription = chosen
                    role = Role.DropdownList
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(title, Modifier.weight(1f), style = textStyle(AppTextStyle.CAPTION, colors.text))
            // iOS 26's menu picker draws its choice in the body font whatever the label's (stores-*).
            BasicText(chosen, style = formBody(colors.accent), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(4.dp))
            Symbol("chevron.up.chevron.down", 13f, colors.accent)
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.widthIn(min = 220.dp),
            shape = RoundedCornerShape(MENU_RADIUS),
            containerColor = colors.surface,
        ) {
            for (link in row.links) {
                val picked = link == row.selected
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
                                if (picked) Symbol("checkmark", 14f, colors.text)
                            }
                            BasicText(linkName(link), style = appText(17f, colors.text), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    onClick = {
                        open = false
                        onPick(link.listId)
                    },
                    modifier = Modifier.semantics { selected = picked },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun linkName(link: StoreLink): String =
    when (link) {
        StoreLink.None -> stringResource(R.string.stores_linked_none)
        is StoreLink.Linked -> link.name
        is StoreLink.Unavailable -> stringResource(R.string.stores_linked_unavailable)
    }

/** The Activity hosting [this], for asking whether Android would show a refused prompt again. */
private fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

/** The banner's row: iOS's 4 above and below inside the List's own. */
private val BANNER_ROW_PADDING = 18.5.dp
private val EMPTY_ROW_PADDING = 27.dp
private val STORE_ROW_PADDING = 15.5.dp
private val LIST_TOP_WITHOUT_HEADER = 39.dp

/** Where [FormSections] puts a first section without a header. */
private val FORM_FIRST_TOP = 14.dp
private val PIN_GAP = 8.dp
private val MENU_RADIUS = 22.dp

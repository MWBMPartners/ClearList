package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.featureslogic.LearnedRoutes

// Settings ▸ Learned Shopping Routes and Data (ViewsSettingsView.swift:478-549, :807-861).

/** A learned route's row, by its stored store name (iOS gives the rows no identifier). */
internal fun routeTag(storeName: String): String = "learned-route-$storeName"

/**
 * Learned Shopping Routes (:465-518): the routes this device has learned, most recently updated first, each its store
 * capitalised over "N shops learned" with its confidence badge, swiped to Reset (which asks first, [onReset]); with
 * none yet, how routes are learned. The footer shows only with routes.
 */
@Composable
internal fun routesSection(
    rows: DataRows,
    onReset: (LearnedRoutes.Row) -> Unit,
): FormSection {
    val reset = stringResource(R.string.settings_routes_reset)
    val red = ClearlistTheme.tokens.system.red
    val content: List<@Composable (RowPosition) -> Unit> =
        if (rows.routes.isEmpty()) {
            listOf { position ->
                FormRow(position, Modifier.semantics(mergeDescendants = true) {}, vertical = EMPTY_ROW_PADDING) {
                    Box(Modifier.width(EMPTY_ICON_WIDTH), contentAlignment = Alignment.CenterStart) {
                        Symbol("mappin.and.ellipse", 17f, formSecondaryText())
                    }
                    BasicText(
                        stringResource(R.string.settings_routes_empty),
                        Modifier.weight(1f),
                        style = textStyle(AppTextStyle.SUBHEADLINE, formSecondaryText()),
                    )
                }
            }
        } else {
            rows.routes.map { route ->
                { position: RowPosition ->
                    SwipeFormRow(
                        position,
                        trailing = listOf(SwipeAction(reset, "trash", red) { onReset(route) }),
                        Modifier.testTag(routeTag(route.storeName)),
                        vertical = ROUTE_ROW_PADDING,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText(route.title, style = appText(15f, ClearlistTheme.colors.text, FontWeight.Medium))
                            BasicText(
                                pluralStringResource(R.plurals.settings_routes_trips, route.tripCount, route.tripCount),
                                style = textStyle(AppTextStyle.CAPTION, formSecondaryText()),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        ConfidenceBadge(route)
                    }
                }
            }
        }
    return FormSection(
        stringResource(R.string.settings_routes),
        content,
        footer = stringResource(R.string.settings_routes_footer).takeIf { rows.routes.isNotEmpty() },
    )
}

/**
 * iOS `confidenceBadge`: "92%" at 12 semibold rounded on a capsule at 12%. 80% and over in the style's secondary text
 * (green text didn't pass contrast, nor the form's half-strength grey) on a grey tint; below, the warning colour that
 * passes contrast, on the orange tint.
 */
@Composable
private fun ConfidenceBadge(route: LearnedRoutes.Row) {
    val system = ClearlistTheme.tokens.system
    val (color: Color, tint: Color) =
        when (route.badge) {
            LearnedRoutes.Badge.GREEN -> ClearlistTheme.colors.textSecondary to formSecondaryText()
            LearnedRoutes.Badge.ORANGE, LearnedRoutes.Badge.RED -> WarningText.color() to system.orange
        }
    BasicText(
        stringResource(R.string.settings_routes_percent, route.percent),
        Modifier
            .background(tint.copy(alpha = 0.12f), StyleMetrics.Capsule)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        style = appText(12f, color, FontWeight.SemiBold, FontDesign.ROUNDED),
    )
}

/**
 * Data: Export Spending…, which opens Export Spending; Export All Lists (Text) with how many lists, off without any; and
 * last, as destructive, Clear Purchase History in red with its count ("N records", or "Empty", "Cleared" once cleared
 * here), off with nothing to clear and asking first ([onClearHistory]). iOS's iCloud Sync row reports the iCloud account
 * and CloudKit store, which Android doesn't have (PLAN §6.3): Android shows no row in its place, and so no footer.
 */
@Composable
internal fun dataSection(
    rows: DataRows,
    actions: SettingsActions,
    onClearHistory: () -> Unit,
): FormSection {
    val value = appText(13f, formSecondaryText())
    val history =
        when {
            rows.historyCount > 0 -> pluralStringResource(R.plurals.settings_history_records, rows.historyCount, rows.historyCount)
            rows.historyCleared -> stringResource(R.string.settings_history_cleared)
            else -> stringResource(R.string.settings_history_empty)
        }
    val listCount = pluralStringResource(R.plurals.settings_export_lists_count, rows.listCount, rows.listCount)
    return FormSection(
        stringResource(R.string.settings_data),
        listOf(
            { position -> ActionRow(position, stringResource(R.string.settings_export_spending), actions.exportSpending) },
            { position ->
                ActionRow(
                    position,
                    stringResource(R.string.settings_export_lists),
                    actions.exportLists,
                    enabled = rows.canExportLists,
                    value = listCount,
                    valueStyle = value,
                )
            },
            { position ->
                ActionRow(
                    position,
                    stringResource(R.string.settings_clear_history),
                    onClearHistory,
                    enabled = rows.canClearHistory,
                    titleStyle = formBody(ClearlistTheme.tokens.system.red),
                    value = history,
                    valueStyle = value,
                )
            },
        ),
    )
}

// Measured on settings-1-native-light and settings-routes-native-light (iPhone 17 Pro): the hint's row 65.5 tall, its
// text 26.5 after the icon's start; a route's row 63.5 tall.
private val EMPTY_ROW_PADDING = 12.5.dp
private val EMPTY_ICON_WIDTH = 26.5.dp
private val ROUTE_ROW_PADDING = 15.5.dp

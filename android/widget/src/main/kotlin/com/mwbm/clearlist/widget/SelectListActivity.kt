package com.mwbm.clearlist.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.lifecycleScope
import com.mwbm.clearlist.core.designsystem.AppLocales
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ChoresModel
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetGroupSnapshot
import com.mwbm.clearlist.widget.chores.ChoresWidget
import com.mwbm.clearlist.widget.group.GroupWidget
import com.mwbm.clearlist.widget.inbox.InboxWidget
import com.mwbm.clearlist.widget.theme.WidgetStateKeys
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.today.TodayWidget
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Select List (iOS `SelectListIntent`, the widget's configuration): which list a widget shows. Android 12 and later
 * place the widget showing the primary list, as iOS's default, and open this when the person reconfigures it; earlier
 * releases open it as the widget is placed, where leaving without a choice doesn't place it. Choosing a list saves it
 * for this widget, redraws it and closes. The Style row (Match App, Material You or one of the five styles) is kept as
 * it is picked, and redraws the widget at once; on a lock screen host a Hide switch joins it.
 *
 * Every widget's configuration is this screen, by its provider ([ConfigKind]): the Now and Next, Today and Smart Inbox widgets
 * have the Style row alone ([TodayConfigActivity] is theirs and Today's), the Group widget chooses a group
 * (iOS `SelectGroupIntent`, from the groups the account can read), and Chores has its "Show" row.
 */
public open class SelectListActivity : ComponentActivity() {
    /** In the app's locale (AppLocales, M14b). */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        AppLocales.applyTo(this, newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == null || widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val manager = AppWidgetManager.getInstance(this)
        val kind = ConfigKind.forProvider(manager.getAppWidgetInfo(widgetId)?.provider?.className)
        // Until a list or group is chosen, leaving doesn't place a widget (Android 11 and earlier); a widget that has a default does.
        setResult(
            if (kind == ConfigKind.LIST ||
                kind == ConfigKind.GROUP ||
                kind == ConfigKind.NOW_NEXT
            ) {
                RESULT_CANCELED
            } else {
                RESULT_OK
            },
            result(widgetId),
        )
        enableEdgeToEdge()
        val graph = EntryPointAccessors.fromApplication(applicationContext, WidgetEntryPoint::class.java)
        val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(widgetId)
        // The Hide switch belongs to a lock screen host (DESIGN W25).
        val keyguard =
            manager.getAppWidgetOptions(widgetId).getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, -1) ==
                AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD
        setContent {
            // iOS's configuration is the system's own screen, in Native's look whatever the app's style.
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = isSystemInDarkTheme()) {
                val data by produceState<WidgetData?>(null) { graph.widgetLists().data.collect { value = it } }
                val groups by produceState(emptyList<WidgetGroupSnapshot>()) { graph.widgetLists().groups.collect { value = it } }
                val configured by produceState<String?>(null) { value = WidgetUpdates.configuredList(this@SelectListActivity, glanceId) }
                var style by remember { mutableStateOf(WidgetStyleChoice.MATCH_APP) }
                var hide by remember { mutableStateOf(false) }
                var group by remember { mutableStateOf<String?>(null) }
                var show by remember { mutableStateOf(ChoresModel.Mode.AUTOMATIC) }
                LaunchedEffect(Unit) {
                    val saved = getAppWidgetState<Preferences>(applicationContext, PreferencesGlanceStateDefinition, glanceId)
                    style = WidgetStyleChoice.fromRaw(saved[WidgetStateKeys.STYLE])
                    hide = saved[WidgetStateKeys.HIDE_LOCKED] == true
                    group = saved[WidgetStateKeys.GROUP_ID]
                    show = saved[WidgetStateKeys.CHORES_SHOW]?.let(ChoresModel.Mode::fromRaw) ?: ChoresModel.Mode.AUTOMATIC
                }
                val current = data
                if (current != null) {
                    SelectListScreen(
                        lists = current.lists,
                        selectedId = current.resolve(configured)?.id,
                        style = style,
                        onStyle = { choice ->
                            style = choice
                            val app = applicationContext
                            lifecycleScope.launch {
                                updateAppWidgetState(app, glanceId) { it[WidgetStateKeys.STYLE] = choice.raw }
                                redraw(app, glanceId, kind)
                                // A style on its own is a complete choice for a widget with no list to pick.
                                if (kind.styleOnly) {
                                    setResult(RESULT_OK, result(widgetId))
                                    finish()
                                }
                            }
                        },
                        showHideOnLockScreen = keyguard,
                        hideOnLockScreen = hide,
                        onHideOnLockScreen = { on ->
                            hide = on
                            val app = applicationContext
                            lifecycleScope.launch {
                                updateAppWidgetState(app, glanceId) { it[WidgetStateKeys.HIDE_LOCKED] = on }
                                redraw(app, glanceId, kind)
                            }
                        },
                        kind = kind,
                        groups = groups,
                        selectedGroupId = (group ?: groups.firstOrNull()?.id),
                        onSelectGroup = { id ->
                            val app = applicationContext
                            lifecycleScope.launch {
                                updateAppWidgetState(app, glanceId) { it[WidgetStateKeys.GROUP_ID] = id }
                                setResult(RESULT_OK, result(widgetId))
                                finish()
                                withContext(NonCancellable) { redraw(app, glanceId, kind) }
                            }
                        },
                        choresShow = show,
                        onChoresShow = { mode ->
                            show = mode
                            val app = applicationContext
                            lifecycleScope.launch {
                                updateAppWidgetState(app, glanceId) { it[WidgetStateKeys.CHORES_SHOW] = mode.raw }
                                setResult(RESULT_OK, result(widgetId))
                                redraw(app, glanceId, kind)
                            }
                        },
                        onSelect = { id ->
                            val app = applicationContext
                            lifecycleScope.launch {
                                updateAppWidgetState(app, glanceId) { it[ClearlistWidget.LIST_ID] = id }
                                setResult(RESULT_OK, result(widgetId))
                                finish()
                                // The widget redraws on the new list even as this screen goes.
                                withContext(NonCancellable) {
                                    ClearlistWidget().update(app, glanceId)
                                    WidgetUpdates.scheduleNextRedraw(app, current, graph.clock().instant())
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    /** Draws the widget again with what was just saved. */
    private suspend fun redraw(
        app: Context,
        glanceId: GlanceId,
        kind: ConfigKind,
    ) {
        when (kind) {
            ConfigKind.LIST -> ClearlistWidget().update(app, glanceId)
            ConfigKind.NOW_NEXT -> TripNowNextWidget().update(app, glanceId)
            ConfigKind.TODAY -> TodayWidget().update(app, glanceId)
            ConfigKind.GROUP -> GroupWidget().update(app, glanceId)
            ConfigKind.CHORES -> ChoresWidget().update(app, glanceId)
            ConfigKind.INBOX -> InboxWidget().update(app, glanceId)
        }
    }

    private fun result(widgetId: Int) = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
}

package com.mwbm.clearlist.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.lifecycle.lifecycleScope
import com.mwbm.clearlist.core.designsystem.AppLocales
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.WidgetData
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Select List (iOS `SelectListIntent`, the widget's configuration): which list a widget shows. Android 12 and later
 * place the widget showing the primary list, as iOS's default, and open this when the person reconfigures it; earlier
 * releases open it as the widget is placed, where leaving without a choice doesn't place it. Choosing a list saves it
 * for this widget, redraws it and closes.
 */
public class SelectListActivity : ComponentActivity() {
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
        // Until a list is chosen, leaving doesn't place a widget (Android 11 and earlier).
        setResult(RESULT_CANCELED, result(widgetId))
        enableEdgeToEdge()
        val graph = EntryPointAccessors.fromApplication(applicationContext, WidgetEntryPoint::class.java)
        val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(widgetId)
        setContent {
            // iOS's configuration is the system's own screen, in Native's look whatever the app's style.
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = isSystemInDarkTheme()) {
                val data by produceState<WidgetData?>(null) { graph.widgetLists().data.collect { value = it } }
                val configured by produceState<String?>(null) { value = WidgetUpdates.configuredList(this@SelectListActivity, glanceId) }
                val current = data
                if (current != null) {
                    SelectListScreen(
                        lists = current.lists,
                        selectedId = current.resolve(configured)?.id,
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

    private fun result(widgetId: Int) = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
}

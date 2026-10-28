package com.mwbm.clearlist

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import dagger.hilt.android.AndroidEntryPoint

/** The single Activity. Until the app shell lands (M5e) it shows only the app name, in the default (Native) style. */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            ClearlistTheme {
                Box(
                    Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas).safeDrawingPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        stringResource(R.string.app_name),
                        style = AppFont.app(AppTextStyle.BODY).copy(color = ClearlistTheme.colors.text),
                    )
                }
            }
        }
    }
}

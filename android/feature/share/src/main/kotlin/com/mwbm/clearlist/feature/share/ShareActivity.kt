package com.mwbm.clearlist.feature.share

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import com.mwbm.clearlist.core.designsystem.AppLocales
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.SharedContent
import dagger.hilt.android.AndroidEntryPoint

/**
 * "Add to Clearlist" over the app that shared (iOS ClearlistShare's `ShareViewController`): the shared text or link
 * read from the share's intent, the sheet shown until the items are added, the packing list made, or Cancel. The
 * extension is the system's own, not the app's style, so it draws as Native in the system's light or dark.
 */
@AndroidEntryPoint
public class ShareActivity : ComponentActivity() {
    private val viewModel: ShareViewModel by viewModels()

    /** In the app's locale, as iOS's extension runs in its own bundle's English (AppLocales, M14b). */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        AppLocales.applyTo(this, newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel.start(SharedIntent.content(intent))
        setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = isSystemInDarkTheme()) {
                ShareScreen(viewModel, onClose = ::finish)
            }
        }
    }
}

/** What a share's intent carries (Android's equivalent of iOS's `NSExtensionItem` and its attachments). */
internal object SharedIntent {
    fun content(intent: Intent?): SharedContent {
        if (intent?.action != Intent.ACTION_SEND) return SharedContent(null, null)
        val text =
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                ?: intent.clipData
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.text
                    ?.toString()
        // Browsers give the page's title as the subject; some apps a title.
        val subject = (intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT) ?: intent.getCharSequenceExtra(Intent.EXTRA_TITLE))?.toString()
        return if (intent.type == "text/uri-list") SharedContent.ofUriList(text, subject) else SharedContent.ofText(text, subject)
    }
}

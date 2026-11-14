package com.mwbm.clearlist.feature.share

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import com.mwbm.clearlist.core.data.BookingInboxStore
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
        viewModel.start(SharedIntent.content(intent), SharedIntent.booking(intent, contentResolver, packageName))
        setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = isSystemInDarkTheme()) {
                ShareScreen(viewModel, onClose = ::finish, onOpenApp = ::openApp)
            }
        }
    }

    /**
     * "Import into a Trip" kept the booking in the inbox: the app opens at once with its Import Booking screen, and this sheet
     * is done (M9b design §1.12, D11; iOS can't open its app from a share extension). No deep link is exported: the extra names
     * an inbox file, and the app also looks in the inbox when it starts, so a share the system drops still shows.
     */
    private fun openApp(id: String) {
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            startActivity(launch.putExtra(BookingInboxStore.EXTRA_ID, id))
        }
        finish()
    }
}

/** What a share's intent carries (Android's equivalent of iOS's `NSExtensionItem` and its attachments). */
internal object SharedIntent {
    /** The booking a share could import (M9b §1.12): its text (a PDF share has none), or the one PDF it carries. */
    fun booking(
        intent: Intent?,
        resolver: ContentResolver,
        ownPackage: String,
    ): ShareBooking {
        if (intent?.action != Intent.ACTION_SEND) return ShareBooking(null, null)
        if (intent.type == PDF_TYPE) {
            @Suppress("DEPRECATION")
            val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return ShareBooking(null, null)
            // Only another app's content: never a file of this app's own, which a hostile sender could name.
            if (uri.scheme != ContentResolver.SCHEME_CONTENT || isOwnContent(uri, ownPackage)) return ShareBooking(null, null)
            return ShareBooking(null, SharedPdf.of(uri, resolver))
        }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        return ShareBooking(text, null)
    }

    /**
     * Whether [uri] names one of this app's own providers (every one is `<package>.<name>`), or no provider at all. An authority may
     * carry a user id, `0@com.mwbm.clearlist.exports`, as a share from a work profile does: the resolver strips it before it finds
     * the provider (`ContentProvider.getAuthorityWithoutUserId`), so the check reads what follows the last `@`, or a hostile
     * sender could still name this app's own files (M9b T11).
     */
    fun isOwnContent(
        uri: Uri,
        ownPackage: String,
    ): Boolean {
        val authority = uri.authority?.substringAfterLast('@')?.takeIf { it.isNotEmpty() } ?: return true
        return authority.startsWith(ownPackage, ignoreCase = true)
    }

    const val PDF_TYPE: String = "application/pdf"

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

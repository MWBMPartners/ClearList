package com.mwbm.clearlist.feature.inbox

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import android.graphics.Color as AndroidColor

/*
 * An import's original, shown inside the app (iOS shows it in Quick Look, ServicesInboxOriginal.swift): a PDF page by page, an image,
 * or plain text. The file is a private temporary one; the owner removes it when this closes.
 */

/** What an original's file turned into. */
internal sealed interface OriginalPages {
    data class Pages(
        val bitmaps: List<Bitmap>,
    ) : OriginalPages

    data class Text(
        val text: String,
    ) : OriginalPages

    data object Unreadable : OriginalPages
}

/** Reads [file] by its extension, off the main thread: at most [MAX_PAGES] pages, at [widthPx] wide. */
internal suspend fun readOriginal(
    file: File,
    widthPx: Int,
): OriginalPages =
    withContext(Dispatchers.IO) {
        runCatching {
            when (file.extension.lowercase()) {
                "pdf" -> pdf(file, widthPx)
                "txt" -> OriginalPages.Text(file.readText().take(MAX_TEXT))
                else ->
                    BitmapFactory
                        .decodeFile(
                            file.path,
                            BitmapFactory.Options().apply {
                                inSampleSize = sampleSize(file, widthPx)
                            },
                        )?.let { OriginalPages.Pages(listOf(it)) }
                        ?: OriginalPages.Unreadable
            }
        }.getOrDefault(OriginalPages.Unreadable)
    }

private fun sampleSize(
    file: File,
    widthPx: Int,
): Int {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= widthPx) sample *= 2
    return sample
}

private fun pdf(
    file: File,
    widthPx: Int,
): OriginalPages {
    val bitmaps = ArrayList<Bitmap>()
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
        PdfRenderer(descriptor).use { renderer ->
            for (index in 0 until minOf(renderer.pageCount, MAX_PAGES)) {
                renderer.openPage(index).use { page ->
                    val height = (widthPx.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(widthPx, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(AndroidColor.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmaps += bitmap
                }
            }
        }
    }
    return OriginalPages.Pages(bitmaps)
}

private const val MAX_PAGES = 20
private const val MAX_TEXT = 200_000

/** The original over everything, with Close; [onClose] runs when it goes (the caller removes the file then). */
@Composable
internal fun InboxOriginalViewer(
    file: File,
    onClose: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val width = LocalContext.current.resources.displayMetrics.widthPixels
    var pages by remember(file) { mutableStateOf<OriginalPages?>(null) }
    LaunchedEffect(file) { pages = readOriginal(file, width) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(colors.canvas).statusBarsPadding()) {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.CenterEnd) {
                SheetButton(stringResource(R.string.inbox_original_close), appText(17f, colors.text), onClick = onClose)
            }
            when (val shown = pages) {
                null -> Unit
                OriginalPages.Unreadable ->
                    BasicText(
                        stringResource(R.string.inbox_original_unsupported),
                        Modifier.padding(24.dp),
                        style = appText(15f, colors.textSecondary),
                    )
                is OriginalPages.Text ->
                    BasicText(
                        shown.text,
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        style = appText(15f, colors.text),
                    )
                is OriginalPages.Pages ->
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(shown.bitmaps) { index, bitmap ->
                            val description = stringResource(R.string.inbox_original_page, index + 1)
                            Image(bitmap.asImageBitmap(), description, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                        }
                    }
            }
        }
    }
}

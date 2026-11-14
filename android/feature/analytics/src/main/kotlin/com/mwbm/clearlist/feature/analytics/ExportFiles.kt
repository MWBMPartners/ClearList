package com.mwbm.clearlist.feature.analytics

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject

/** A written export, ready for the share sheet: its content Uri, MIME type and file name. */
@Immutable
public data class ExportedFile(
    val uri: Uri,
    val mimeType: String,
    val name: String,
)

/** Where an export is written (iOS writes `FileManager.default.temporaryDirectory/<name>`, ViewsExportSheet.swift:188). */
public fun interface ExportFiles {
    /** Writes [bytes] as [name], replacing an earlier export of that name; throws [IOException] when it can't. */
    public suspend fun write(
        name: String,
        bytes: ByteArray,
        mimeType: String,
    ): ExportedFile
}

/**
 * The app's cache (`cacheDir/exports`), shared through [ExportFileProvider]: written whole to a temporary file and then
 * renamed over the last one (iOS's `.atomic`), off the main thread.
 */
public class CacheExportFiles internal constructor(
    private val context: Context,
    private val io: CoroutineDispatcher,
) : ExportFiles {
    @Inject
    public constructor(
        @ApplicationContext context: Context,
    ) : this(context, Dispatchers.IO)

    override suspend fun write(
        name: String,
        bytes: ByteArray,
        mimeType: String,
    ): ExportedFile =
        withContext(io) {
            val directory = File(context.cacheDir, ExportFileProvider.DIRECTORY)
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("couldn't make $directory")
            val file = File(directory, name)
            val partial = File(directory, "$name.partial")
            partial.writeBytes(bytes)
            if (!partial.renameTo(file)) {
                partial.delete()
                throw IOException("couldn't replace $file")
            }
            ExportedFile(ExportFileProvider.uriFor(context, file), mimeType, name)
        }
}

/**
 * Shares the app's exports (`cacheDir/exports/`, res/xml/export_paths.xml, named in the manifest) with the app the
 * person picks, read-only and only through the share sheet's grant; nothing else in the app's storage is reachable
 * through it. Its own class, so no other module's FileProvider can collide with it in the merged manifest. A CSV is
 * typed `text/csv` whatever the platform's MIME table says (older releases' have `text/comma-separated-values`), and a calendar
 * file `text/calendar`.
 */
public class ExportFileProvider : FileProvider() {
    override fun getType(uri: Uri): String? =
        when (uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()) {
            "csv" -> CSV
            "txt" -> TEXT
            "ics" -> CALENDAR
            else -> super.getType(uri)
        }

    public companion object {
        /** The cache's folder that exports go in (`<cache-path name="exports" path="exports/">`). */
        public const val DIRECTORY: String = "exports"
        public const val CSV: String = "text/csv"
        public const val TEXT: String = "text/plain"

        /** A calendar file (M9b's trip and day export), typed `text/calendar` whatever the platform's MIME table says. */
        public const val CALENDAR: String = "text/calendar"

        /** The provider's authority: the app's id with `.exports` (AndroidManifest.xml). */
        public fun authority(context: Context): String = "${context.packageName}.exports"

        public fun uriFor(
            context: Context,
            file: File,
        ): Uri = getUriForFile(context, authority(context), file)
    }
}

/**
 * The Android share sheet for [file] (iOS `ShareSheetView(items: [url])`): `ACTION_SEND` with the file as its stream and
 * its type, read access granted to whichever app is picked (the clip carries the grant through the chooser).
 */
public fun shareIntent(file: ExportedFile): Intent {
    val send =
        Intent(Intent.ACTION_SEND)
            .setType(file.mimeType)
            .putExtra(Intent.EXTRA_STREAM, file.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, file.uri)
    return Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

/** The exports' file store (public so the app's tests can swap it). */
@Module
@InstallIn(SingletonComponent::class)
public interface ExportModule {
    @Binds
    public fun exportFiles(files: CacheExportFiles): ExportFiles
}

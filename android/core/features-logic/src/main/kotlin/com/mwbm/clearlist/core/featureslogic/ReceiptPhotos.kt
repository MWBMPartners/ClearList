package com.mwbm.clearlist.core.featureslogic

import java.time.Instant

// Find Receipts in Photos (iOS ServicesReceiptPhotoDetector.swift): what the photo library lets the app read, which
// Android permissions stand for iOS's Photos access, and which of the recent photos the detector looks at.

/** What the app may read of the photo library, as iOS's `PHAuthorizationStatus` gives it to the detector. */
public enum class PhotoLibraryAccess {
    /** Never asked: the detector asks (iOS `.notDetermined`). */
    NOT_DETERMINED,

    /** Every photo (iOS `.authorized`). */
    AUTHORIZED,

    /** Only the photos the person picked (iOS `.limited`; Android 14's "Select photos"). */
    LIMITED,

    /** Asked and refused, or taken back in Settings (iOS `.denied`): the detector does nothing. */
    DENIED,
    ;

    /** The detector reads the library only when it may (iOS `status == .authorized || status == .limited`). */
    public val canRead: Boolean get() = this == AUTHORIZED || this == LIMITED
}

/**
 * The Android permissions that stand for iOS's Photos access. The scan reads the newest photos on its own, so it needs
 * the media permission (the photo picker only returns what the person picks, and is the scanner's Upload Photo):
 * `READ_MEDIA_IMAGES` from Android 13, with `READ_MEDIA_VISUAL_USER_SELECTED` from 14 so the system can offer "Select
 * photos" (iOS's limited library); `READ_EXTERNAL_STORAGE` before 13. iOS asks once, while its status is
 * `.notDetermined`; Android can't tell "never asked" from "refused", so the app remembers that it asked.
 */
public object PhotoLibraryPermissions {
    public const val READ_MEDIA_IMAGES: String = "android.permission.READ_MEDIA_IMAGES"
    public const val READ_MEDIA_VISUAL_USER_SELECTED: String = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
    public const val READ_EXTERNAL_STORAGE: String = "android.permission.READ_EXTERNAL_STORAGE"

    private const val TIRAMISU = 33
    private const val UPSIDE_DOWN_CAKE = 34

    /** What the app asks for on Android [sdk]. */
    public fun requested(sdk: Int): List<String> =
        when {
            sdk >= UPSIDE_DOWN_CAKE -> listOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED)
            sdk >= TIRAMISU -> listOf(READ_MEDIA_IMAGES)
            else -> listOf(READ_EXTERNAL_STORAGE)
        }

    /** The access on Android [sdk] given what's [granted] and whether the app has [asked] before. */
    public fun access(
        sdk: Int,
        granted: Set<String>,
        asked: Boolean,
    ): PhotoLibraryAccess =
        when {
            sdk >= TIRAMISU && READ_MEDIA_IMAGES in granted -> PhotoLibraryAccess.AUTHORIZED
            sdk >= UPSIDE_DOWN_CAKE && READ_MEDIA_VISUAL_USER_SELECTED in granted -> PhotoLibraryAccess.LIMITED
            sdk < TIRAMISU && READ_EXTERNAL_STORAGE in granted -> PhotoLibraryAccess.AUTHORIZED
            asked -> PhotoLibraryAccess.DENIED
            else -> PhotoLibraryAccess.NOT_DETERMINED
        }
}

/** A photo in the library: its id (what Dismiss and Scan remember), where to read it, and when it was taken. */
public data class LibraryPhoto(
    val id: String,
    val uri: String,
    val createdAt: Instant,
)

/** A media row as the library reports it: its uri, when it was taken (if it says) and when it was added. */
public data class MediaRow(
    val uri: String,
    val takenAtMillis: Long?,
    val addedAtSeconds: Long,
)

/** Which photos the detector looks at (iOS's `PHFetchOptions`: created in the last 7 days, newest first, 20 at most). */
public object RecentPhotos {
    /** At most this many (iOS `fetchLimit = 20`). */
    public const val LIMIT: Int = 20

    /** [rows] created at or after [since], newest first, at most [limit]; a photo's creation is when it was taken, else added. */
    public fun pick(
        rows: List<MediaRow>,
        since: Instant,
        limit: Int = LIMIT,
    ): List<LibraryPhoto> =
        rows
            .map { row ->
                val created =
                    row.takenAtMillis?.takeIf { it > 0 }?.let(Instant::ofEpochMilli) ?: Instant.ofEpochSecond(row.addedAtSeconds)
                LibraryPhoto(row.uri, row.uri, created)
            }.filter { it.createdAt >= since }
            .sortedByDescending { it.createdAt }
            .take(limit)
}

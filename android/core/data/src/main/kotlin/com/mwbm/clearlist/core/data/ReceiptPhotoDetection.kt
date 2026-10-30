package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.featureslogic.LibraryPhoto
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryAccess
import com.mwbm.clearlist.core.featureslogic.ReceiptPhotoDetector
import com.mwbm.clearlist.core.featureslogic.RecentPhotos
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * The device's photo library as the receipt detector reads it (Android implements it over MediaStore and ML Kit):
 * the access it has now, the newest photos, and each one's text.
 */
public interface ReceiptPhotoLibrary {
    /** What the app may read now, given whether it has [asked] before. */
    public fun access(asked: Boolean): PhotoLibraryAccess

    /** The photos created at or after [since], newest first, at most [limit] (iOS's `PHFetchOptions`). */
    public suspend fun recentPhotos(
        since: Instant,
        limit: Int,
    ): List<LibraryPhoto>

    /** The text read from [photo] at 1200 points (iOS's fast Vision read), or null when it can't be loaded. */
    public suspend fun recognisedText(photo: LibraryPhoto): List<String>?
}

/** What the detector shows (iOS `ReceiptPhotoDetector`'s `@Published` state). */
public data class ReceiptPhotoState(
    /** The photo found (iOS `detectedImage`, `detectedAssetIdentifier`); kept after Scan, for the scanner. */
    val detected: LibraryPhoto? = null,
    /** The receipt-detected card shows (iOS `showBanner`). */
    val showBanner: Boolean = false,
    /** The library has to be asked for: the screen shows the system prompt, then calls [ReceiptPhotoDetection.accessAnswered]. */
    val accessRequest: Int? = null,
)

/**
 * Find Receipts in Photos (iOS `ReceiptPhotoDetector`, ServicesReceiptPhotoDetector.swift:34-245; its heuristic is
 * `:core:features-logic`'s [ReceiptPhotoDetector]), for one Home: once while it's shown, with Settings ▸ Find Receipts
 * in Photos on, it reads the photos of the last 7 days (20 at most, newest first) that weren't offered before, and
 * offers the first that reads like a receipt in the current currency. After a find it waits a day before looking again
 * (a week after 5 dismissals in a row); turning the setting on looks at once. While the library hasn't been asked for,
 * it asks (the screen shows the prompt) and goes on with the answer. Turning the setting off mid-scan stops it.
 */
public class ReceiptPhotoDetection(
    private val settings: AppSettings,
    private val library: ReceiptPhotoLibrary,
    private val preferences: PreferenceStore,
    private val clock: Clock,
    private val scope: CoroutineScope,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val locale: () -> Locale = Locale::getDefault,
) {
    private val mutableState = MutableStateFlow(ReceiptPhotoState())
    public val state: StateFlow<ReceiptPhotoState> = mutableState.asStateFlow()

    private var hasRunThisLaunch = false
    private var scanJob: Job? = null
    private var generation = 0
    private var requests = 0
    private var answer: CompletableDeferred<Unit>? = null

    private val isEnabled: Boolean get() = settings[AppSetting.AUTO_DETECT_RECEIPTS]

    /** Home shown (iOS `.task { scanRecentPhotosIfNeeded() }`): looks once, unless it's too soon after the last find. */
    public fun scanRecentPhotosIfNeeded(force: Boolean = false) {
        if (!isEnabled || hasRunThisLaunch) return
        hasRunThisLaunch = true
        // After 5 dismissals in a row, only once a week; else once a day (counted from the last find).
        val dismissals = settings[AppSetting.RECEIPT_DISMISSAL_COUNT]
        val last = settings[AppSetting.LAST_RECEIPT_DETECTION_DATE]
        if (!force && last != null) {
            val wait = if (dismissals >= SLOW_AFTER_DISMISSALS) WEEK else DAY
            if (Duration.between(last, clock.instant()) < wait) return
        }
        val current = generation
        scanJob = scope.launch { performScan(current) }
    }

    /** Settings ▸ Find Receipts in Photos changed (iOS `preferenceDidChange`): on looks at once, off clears the card. */
    public fun preferenceDidChange(enabled: Boolean) {
        scanJob?.cancel()
        scanJob = null
        generation++
        hasRunThisLaunch = false
        answer?.cancel()
        answer = null
        mutableState.update { it.copy(accessRequest = null) }
        if (enabled) {
            scanRecentPhotosIfNeeded(force = true)
        } else {
            mutableState.value = ReceiptPhotoState()
        }
    }

    /** The system prompt for [request] has closed, whatever the answer (iOS `requestAuthorization` returning). */
    public fun accessAnswered(request: Int) {
        if (mutableState.value.accessRequest == request) answer?.complete(Unit)
    }

    private suspend fun canContinue(current: Int): Boolean = isEnabled && coroutineContext.isActive && current == generation

    private suspend fun performScan(current: Int) {
        if (!canContinue(current)) return
        var access = library.access(asked())
        if (access == PhotoLibraryAccess.NOT_DETERMINED) {
            preferences.putString(ACCESS_ASKED_KEY, "true")
            val waiting = CompletableDeferred<Unit>().also { answer = it }
            val request = ++requests
            mutableState.update { it.copy(accessRequest = request) }
            try {
                waiting.await()
            } finally {
                if (answer === waiting) answer = null
                mutableState.update { if (it.accessRequest == request) it.copy(accessRequest = null) else it }
            }
            access = library.access(asked())
        }
        if (!canContinue(current) || !access.canRead) return

        val since =
            clock
                .instant()
                .atZone(zone())
                .minusDays(WINDOW_DAYS)
                .toInstant()
        val dismissed = settings[AppSetting.DISMISSED_RECEIPT_PHOTOS].toSet()
        val code = settings[AppSetting.CURRENCY_CODE]
        val markers = ReceiptPhotoDetector.currencyMarkers(code, CurrencyFormat.symbol(code, locale()))
        for (photo in library.recentPhotos(since, RecentPhotos.LIMIT)) {
            if (!canContinue(current)) return
            if (photo.id in dismissed) continue
            val lines = library.recognisedText(photo) ?: continue
            if (!canContinue(current)) return
            if (ReceiptPhotoDetector.looksLikeReceipt(lines, markers)) {
                settings.set(AppSetting.LAST_RECEIPT_DETECTION_DATE, clock.instant())
                mutableState.value = ReceiptPhotoState(detected = photo, showBanner = true)
                return
            }
        }
    }

    private fun asked(): Boolean = preferences.getString(ACCESS_ASKED_KEY) == "true"

    /** The card's ✕ (iOS `dismissDetected`): never offered again, one more dismissal in a row. */
    public fun dismissDetected() {
        val photo = mutableState.value.detected ?: return
        mutableState.value = ReceiptPhotoState()
        scope.launch {
            recordDismissed(photo.id)
            settings.set(AppSetting.RECEIPT_DISMISSAL_COUNT, settings[AppSetting.RECEIPT_DISMISSAL_COUNT] + 1)
        }
    }

    /** The card's Scan (iOS `acceptDetected`): the photo for the scanner, never offered again, the dismissals reset. */
    public fun acceptDetected(): LibraryPhoto? {
        val photo = mutableState.value.detected
        mutableState.update { it.copy(showBanner = false) }
        scope.launch {
            settings.set(AppSetting.RECEIPT_DISMISSAL_COUNT, 0)
            if (photo != null) recordDismissed(photo.id)
        }
        return photo
    }

    /** Remembers [id] as the newest offered, keeping the 300 newest (iOS `recordDismissed`). */
    private suspend fun recordDismissed(id: String) {
        val ordered = settings[AppSetting.DISMISSED_RECEIPT_PHOTOS].filterNot { it == id } + id
        settings.set(AppSetting.DISMISSED_RECEIPT_PHOTOS, ordered.takeLast(MAX_DISMISSED))
    }

    public companion object {
        /** Where the app remembers it has asked for the library (Android can't tell "never asked" from "refused"). */
        public const val ACCESS_ASKED_KEY: String = "android.photoLibrary.asked"

        /** iOS `maxDismissedIdentifiers`. */
        public const val MAX_DISMISSED: Int = 300
        private const val SLOW_AFTER_DISMISSALS = 5
        private const val WINDOW_DAYS = 7L
        private val DAY: Duration = Duration.ofDays(1)
        private val WEEK: Duration = Duration.ofDays(7)
    }
}

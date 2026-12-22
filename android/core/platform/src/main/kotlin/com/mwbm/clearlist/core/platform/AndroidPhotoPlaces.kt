package com.mwbm.clearlist.core.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.mwbm.clearlist.core.data.NearbyPlace
import com.mwbm.clearlist.core.data.PhotoPlaces
import com.mwbm.clearlist.core.featureslogic.PlaceMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.cos

/**
 * One position reading for a photo (approximate or exact, as the person allowed), and the phone's own map service for places
 * near it (iOS `MKLocalSearch`). Nothing here goes to ClearList's servers.
 */
public class AndroidPhotoPlaces(
    private val context: Context,
) : PhotoPlaces {
    override fun isAllowed(): Boolean =
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    @SuppressLint("MissingPermission")
    override suspend fun reading(): PlaceMatch.Fix? {
        if (!isAllowed()) return null
        val cancellation = CancellationTokenSource()
        val request =
            CurrentLocationRequest
                .Builder()
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .setMaxUpdateAgeMillis(MAX_AGE_MILLIS)
                .setDurationMillis(TIMEOUT_MILLIS)
                .build()
        return suspendCancellableCoroutine { waiting ->
            waiting.invokeOnCancellation { cancellation.cancel() }
            LocationServices
                .getFusedLocationProviderClient(context)
                .getCurrentLocation(request, cancellation.token)
                .addOnCompleteListener { task ->
                    val at = if (task.isSuccessful) task.result else null
                    waiting.resume(
                        at?.takeIf { it.hasAccuracy() }?.let {
                            PlaceMatch.Fix(it.latitude, it.longitude, it.accuracy.toDouble(), it.time / 1000)
                        },
                    )
                }
        }
    }

    override suspend fun search(
        name: String,
        near: PlaceMatch.Fix,
    ): List<NearbyPlace> {
        if (!Geocoder.isPresent()) return emptyList()
        val degrees = REACH_METRES / METRES_PER_DEGREE
        val across = degrees / cos(Math.toRadians(near.lat)).coerceAtLeast(0.1)
        return withTimeoutOrNull(TIMEOUT_MILLIS) { found(name, near, degrees, across) }.orEmpty().mapNotNull { address ->
            if (!address.hasLatitude() || !address.hasLongitude()) return@mapNotNull null
            val line = address.getAddressLine(0)
            val title = address.featureName?.takeIf { feature -> feature.any(Char::isLetter) } ?: name
            NearbyPlace(title, line, address.latitude, address.longitude)
        }
    }

    private suspend fun found(
        name: String,
        near: PlaceMatch.Fix,
        up: Double,
        across: Double,
    ): List<Address> {
        val geocoder = Geocoder(context, Locale.getDefault())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return suspendCancellableCoroutine { waiting ->
                geocoder.getFromLocationName(
                    name,
                    RESULTS,
                    near.lat - up,
                    near.lon - across,
                    near.lat + up,
                    near.lon + across,
                    object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) = waiting.resume(addresses)

                        override fun onError(errorMessage: String?) = waiting.resume(emptyList())
                    },
                )
            }
        }
        return withContext(Dispatchers.IO) {
            try {
                @Suppress("DEPRECATION")
                geocoder
                    .getFromLocationName(name, RESULTS, near.lat - up, near.lon - across, near.lat + up, near.lon + across)
                    .orEmpty()
            } catch (_: IOException) {
                emptyList()
            }
        }
    }

    private companion object {
        const val MAX_AGE_MILLIS = 10_000L
        const val TIMEOUT_MILLIS = 15_000L
        const val REACH_METRES = 500.0
        const val METRES_PER_DEGREE = 111_000.0
        const val RESULTS = 8
    }
}

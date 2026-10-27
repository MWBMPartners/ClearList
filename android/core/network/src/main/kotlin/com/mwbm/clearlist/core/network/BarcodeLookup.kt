package com.mwbm.clearlist.core.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.text.BreakIterator
import kotlin.time.Duration.Companion.seconds

/** What a barcode lookup came back with; the app reads [Found.body] with `BarcodeProducts.fromResponse`. */
public sealed interface BarcodeLookupResult {
    public data class Found(
        val body: String,
    ) : BarcodeLookupResult

    /** Not a usable code, or not a 200 reply. */
    public data object NotFound : BarcodeLookupResult

    /** The connection failed. */
    public data object NetworkError : BarcodeLookupResult
}

/** Looks a scanned barcode up on Open Food Facts (iOS `BarcodeScannerService.lookup`). */
public class BarcodeLookupClient(
    private val transport: HttpTransport,
    private val base: String = BASE_URL,
) {
    public companion object {
        public const val BASE_URL: String = "https://world.openfoodfacts.org/api/v2/product"
        public const val FIELDS: String = "product_name,product_name_en,categories_tags"
        public const val USER_AGENT: String = "ClearList/1.0 (Android; github.com/xm987/ClearList)"

        /**
         * The request URL, or null for a code that can't be one: blank or over 64
         * characters. Code 128 can carry any text, so everything but letters and
         * digits is escaped and "/", "?" or "#" can't reshape the request.
         */
        public fun url(
            barcode: String,
            base: String = BASE_URL,
        ): HttpUrl? {
            val code = barcode.trim()
            if (code.isEmpty() || graphemes(code) > 64) return null
            val segment =
                buildString {
                    for (byte in code.toByteArray(Charsets.UTF_8)) {
                        val value = byte.toInt() and 0xFF
                        val char = value.toChar()
                        if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9') append(char) else append("%%%02X".format(value))
                    }
                }
            return "$base/$segment.json"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("fields", FIELDS)
                .build()
        }

        private fun graphemes(text: String): Int {
            val iterator = BreakIterator.getCharacterInstance().apply { setText(text) }
            var count = 0
            while (iterator.next() != BreakIterator.DONE) count++
            return count
        }
    }

    public suspend fun lookup(barcode: String): BarcodeLookupResult {
        val url = url(barcode, base) ?: return BarcodeLookupResult.NotFound
        val request =
            Request
                .Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
        return try {
            val response = transport.send(request, 10.seconds)
            if (response.status == 200) BarcodeLookupResult.Found(response.body) else BarcodeLookupResult.NotFound
        } catch (_: IOException) {
            BarcodeLookupResult.NetworkError
        }
    }
}

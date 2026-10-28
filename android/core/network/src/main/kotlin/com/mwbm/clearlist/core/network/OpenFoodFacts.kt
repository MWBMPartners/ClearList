package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

/** A product from an Open Food Facts search (iOS `OpenFoodFactsProduct`). */
public data class OffProduct(
    val code: String? = null,
    val productName: String? = null,
    val brands: String? = null,
    val nutriscoreGrade: String? = null,
    val novaGroup: Int? = null,
    val nutriments: OffNutriments? = null,
)

/** Per-100 g figures; each finite and within its plausible range, else null. */
public data class OffNutriments(
    val energyKcal100g: Double? = null,
    val proteins100g: Double? = null,
    val fat100g: Double? = null,
    val saturatedFat100g: Double? = null,
    val carbohydrates100g: Double? = null,
    val sugars100g: Double? = null,
    val fiber100g: Double? = null,
    val salt100g: Double? = null,
)

/** The Open Food Facts search request and its reply (iOS `NutritionService`'s network half). */
public object OpenFoodFacts {
    /** The uk. subdomain scopes results to UK products; the anonymous API rejects explicit country filters with HTTP 503. */
    public const val SEARCH_ENDPOINT: String = "https://uk.openfoodfacts.org/cgi/search.pl"

    /** Open Food Facts asks every client to name itself. */
    public const val USER_AGENT: String = "Clearlist Android App - github.com/clearlist"

    /** The v1 full-text search (the v2 search endpoint ignores `search_terms`), five UK products, only the fields read. */
    public fun searchUrl(
        term: String,
        endpoint: String = SEARCH_ENDPOINT,
    ): HttpUrl =
        endpoint
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("search_terms", term)
            .addQueryParameter("search_simple", "1")
            .addQueryParameter("action", "process")
            .addQueryParameter("json", "1")
            .addQueryParameter("page_size", "5")
            .addQueryParameter("fields", "code,product_name,brands,nutriscore_grade,nova_group,nutriments")
            .build()

    /**
     * The products in a search reply. Odd fields (numbers as strings, "n/a",
     * a missing block) read as null, as on iOS; a reply that isn't an object
     * with a `products` list of objects is an [IOException].
     */
    public fun decodeSearch(body: String): List<OffProduct> {
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: throw IOException("Not a search reply")
        val products = root["products"] as? JsonArray ?: throw IOException("No products")
        return products.map { element -> product(element as? JsonObject ?: throw IOException("Product isn't an object")) }
    }

    private fun product(obj: JsonObject): OffProduct =
        OffProduct(
            code = obj.string("code"),
            productName = obj.string("product_name"),
            brands = obj.string("brands"),
            nutriscoreGrade = obj.string("nutriscore_grade"),
            novaGroup = obj.lenientDouble("nova_group", 4.0)?.let { if (it % 1.0 == 0.0) it.toInt() else null },
            nutriments = (obj["nutriments"] as? JsonObject)?.let(::nutriments),
        )

    private fun nutriments(obj: JsonObject): OffNutriments {
        val kcal = NutritionCache.MAX_CALORIES_PER_100G
        val grams = NutritionCache.MAX_GRAMS_PER_100G
        return OffNutriments(
            energyKcal100g = obj.lenientDouble("energy-kcal_100g", kcal),
            proteins100g = obj.lenientDouble("proteins_100g", grams),
            fat100g = obj.lenientDouble("fat_100g", grams),
            saturatedFat100g = obj.lenientDouble("saturated-fat_100g", grams),
            carbohydrates100g = obj.lenientDouble("carbohydrates_100g", grams),
            sugars100g = obj.lenientDouble("sugars_100g", grams),
            fiber100g = obj.lenientDouble("fiber_100g", grams),
            salt100g = obj.lenientDouble("salt_100g", grams),
        )
    }

    /** The cache row for the first product with calories, or an empty-result row so the name isn't searched again. */
    public fun cacheRow(
        products: List<OffProduct>,
        normalizedItemName: String,
        now: Instant = Instant.now(),
    ): NutritionCache {
        val product =
            products.firstOrNull { it.nutriments?.energyKcal100g != null }
                ?: return NutritionCache(normalizedItemName = normalizedItemName, isEmptyResult = true, fetchedAt = now)
        val n = product.nutriments
        return NutritionCache(
            normalizedItemName = normalizedItemName,
            barcode = product.code,
            caloriesPer100g = n?.energyKcal100g,
            proteinPer100g = n?.proteins100g,
            fatPer100g = n?.fat100g,
            saturatedFatPer100g = n?.saturatedFat100g,
            carbsPer100g = n?.carbohydrates100g,
            sugarsPer100g = n?.sugars100g,
            fiberPer100g = n?.fiber100g,
            saltPer100g = n?.salt100g,
            nutriScore = NutriScore.fromApi(product.nutriscoreGrade),
            novaGroup = product.novaGroup,
            productName = product.productName,
            brandName = product.brands,
            fetchedAt = now,
        )
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** A number, or a string holding one as Swift's `Double(String)` reads it; finite and in 0…[limit], else null. */
    private fun JsonObject.lenientDouble(
        key: String,
        limit: Double,
    ): Double? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        val value = if (primitive.isString) swiftDouble(primitive.content) else primitive.doubleOrNull
        return NutritionCache.plausible(value, limit)
    }

    /** Swift's `Double(String)`: no surrounding spaces and no Java type suffix ("89f"), which Java would accept. */
    private fun swiftDouble(text: String): Double? {
        if (text.isEmpty() || text.first().isWhitespace() || text.last().isWhitespace() || text.last() in "fFdD") return null
        return text.toDoubleOrNull()
    }
}

/** At most [maxRequests] searches per [windowMillis], as Open Food Facts asks (iOS `RateLimiter`). */
public class RateLimiter(
    private val maxRequests: Int = 10,
    private val windowMillis: Long = 60_000,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val mutex = Mutex()
    private val timestamps = ArrayDeque<Long>()

    /** Waits for a slot. Cancelling the waiting coroutine cancels the wait. */
    public suspend fun waitForSlot() {
        while (true) {
            val wait =
                mutex.withLock {
                    val now = nowMillis()
                    while (timestamps.isNotEmpty() && now - timestamps.first() >= windowMillis) timestamps.removeFirst()
                    if (timestamps.size < maxRequests) {
                        timestamps.addLast(now)
                        return
                    }
                    maxOf(100L, windowMillis - (now - timestamps.first()) + 100)
                }
            sleep(wait)
        }
    }
}

/** What a search came back with. */
public sealed interface OffSearchResult {
    public data class Found(
        val products: List<OffProduct>,
    ) : OffSearchResult

    /** A non-200 reply, a network failure or an unreadable reply: never cached as "no data". */
    public data object Failed : OffSearchResult
}

/** Runs the search over [transport], rate limited. */
public class OpenFoodFactsClient(
    private val transport: HttpTransport,
    private val limiter: RateLimiter = RateLimiter(),
    private val endpoint: String = OpenFoodFacts.SEARCH_ENDPOINT,
) {
    public suspend fun search(term: String): OffSearchResult {
        limiter.waitForSlot()
        val request =
            Request
                .Builder()
                .url(OpenFoodFacts.searchUrl(term, endpoint))
                .header("User-Agent", OpenFoodFacts.USER_AGENT)
                .build()
        return try {
            val response = transport.send(request, 15.seconds)
            if (response.status != 200) OffSearchResult.Failed else OffSearchResult.Found(OpenFoodFacts.decodeSearch(response.body))
        } catch (_: IOException) {
            OffSearchResult.Failed
        }
    }
}

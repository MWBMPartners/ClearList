package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.network.SupabaseConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Where `inbox-ingest` is (iOS `InboxEndpoint`). The anon key is public: the capture key is the credential. */
public class InboxEndpoint(
    public val url: String,
    /** The public Supabase anon key, the `apikey` header. */
    public val anonKey: String,
) {
    public companion object {
        public fun of(config: SupabaseConfig): InboxEndpoint = InboxEndpoint("${config.functionsUrl}/inbox-ingest", config.anonKey)

        public val PRODUCTION: InboxEndpoint = of(SupabaseConfig.PRODUCTION)
    }
}

/** Retry timing (iOS `InboxBackoff`). */
public object InboxBackoff {
    public val base: Duration = 30.seconds
    public val cap: Duration = 1.hours

    /** After this long a still-failing item becomes `failed` so the app can ask. */
    public val giveUpAfter: Duration = 24.hours

    /** 30 s, 60 s, 120 s ... capped at an hour, for the nth failure (1 is the first). */
    public fun delay(afterFailures: Int): Duration {
        val exponent = maxOf(0, min(afterFailures - 1, 20))
        return minOf(base * 2.0.pow(exponent), cap)
    }
}

/** What a response means for the items it carried (iOS `InboxUploadOutcome`). Pure, so tests cover every status. */
public sealed interface InboxUploadOutcome {
    /** 200 or 202. [imports] maps `item_id` to the server's import id where the body names one. */
    public data class Confirmed(
        val imports: Map<UUID, UUID>,
    ) : InboxUploadOutcome

    /** 401: keep the items, flag the key. */
    public data object Unauthenticated : InboxUploadOutcome

    /** Back off and send again. [after] is the server's `Retry-After`, if any. */
    public data class Retry(
        val after: Duration?,
        val code: String,
    ) : InboxUploadOutcome

    /** Never retry: the item fails with this code. */
    public data class Rejected(
        val code: String,
    ) : InboxUploadOutcome

    public companion object {
        public fun map(
            status: Int,
            body: String?,
            retryAfter: String?,
        ): InboxUploadOutcome {
            val code = errorCode(body)
            val after =
                retryAfter
                    ?.trim()
                    ?.toDoubleOrNull()
                    ?.takeIf { it.isFinite() && it >= 0 }
                    ?.seconds
            return when (status) {
                200, 202 -> Confirmed(importIds(body))
                401 -> Unauthenticated
                403, 429 -> Retry(after, code ?: if (status == 429) "rate_limited" else "not_enabled")
                408, 425, in 500..599 -> Retry(after, code ?: "unavailable")
                400, 409, 413, 415 ->
                    Rejected(
                        code ?: if (status == 413) {
                            "too_large"
                        } else if (status == 415) {
                            "unsupported_type"
                        } else {
                            "invalid_envelope"
                        },
                    )
                else -> Retry(null, code ?: "unavailable")
            }
        }

        private fun parse(body: String?): JsonObject? =
            if (body.isNullOrBlank()) null else runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()

        /** The error body is `{"error": code, ...}`; only the code is used, never the message. */
        private fun errorCode(body: String?): String? {
            val code = (parse(body)?.get("error") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            return code.takeIf { it.length <= 64 && it.all { char -> char.isLowerCase() || char == '_' } }
        }

        /**
         * Reads `{"imports":[{"item_id","import_id"}]}` (or `items`, or `id` for the import id). A body that doesn't parse still
         * confirms the items: the 2xx is the confirmation, the id is a bonus.
         */
        public fun importIds(body: String?): Map<UUID, UUID> {
            val root = parse(body) ?: return emptyMap()
            val rows = (root["imports"] as? JsonArray) ?: (root["items"] as? JsonArray) ?: return emptyMap()
            val result = LinkedHashMap<UUID, UUID>()
            for (row in rows) {
                val obj = row as? JsonObject ?: continue
                val item = Ids.parse(string(obj, "item_id")) ?: continue
                val import = Ids.parse(string(obj, "import_id") ?: string(obj, "id")) ?: continue
                result[item] = import
            }
            return result
        }

        private fun string(
            obj: JsonObject,
            key: String,
        ): String? = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}

/** One send: a body file and its headers. */
public class InboxRequest(
    public val url: String,
    public val headers: Map<String, String>,
    public val contentType: String,
    public val body: File,
)

/** The reply, with its body capped at 256 KiB and `Retry-After` kept. */
public class InboxResponse(
    public val status: Int,
    public val body: String?,
    public val retryAfter: String?,
)

/** Sends one request. A lost connection or timeout is an [IOException]; cancellation cancels the call. */
public fun interface InboxHttp {
    public suspend fun post(request: InboxRequest): InboxResponse
}

/** [InboxHttp] over OkHttp: the body streams from its file. */
public class OkHttpInboxHttp(
    private val client: OkHttpClient = OkHttpClient(),
    private val timeout: Duration = 10.minutes,
) : InboxHttp {
    override suspend fun post(request: InboxRequest): InboxResponse =
        suspendCancellableCoroutine { continuation ->
            val builder =
                Request
                    .Builder()
                    .url(request.url)
                    .post(request.body.asRequestBody(request.contentType.toMediaType()))
            request.headers.forEach { (name, value) -> builder.header(name, value) }
            val call = client.newCall(builder.build())
            call.timeout().timeout(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        continuation.resumeWithException(e)
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        // Responses are small JSON; anything bigger is not ours to hold.
                        val read =
                            runCatching {
                                response.use { InboxResponse(it.code, it.peekBody(MAX_REPLY).string(), it.header("Retry-After")) }
                            }
                        read.fold(continuation::resume, continuation::resumeWithException)
                    }
                },
            )
        }

    private companion object {
        const val MAX_REPLY = 256L * 1024
    }
}

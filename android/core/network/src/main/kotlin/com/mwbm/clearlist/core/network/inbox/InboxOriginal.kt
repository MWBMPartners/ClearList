package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/*
 * Shows an import's retained original inside the app (S1-L8; iOS `InboxOriginalFetcher`, ServicesInboxOriginal.swift). The signed
 * link is a bearer URL valid for about a minute, so it never goes to another app: it is checked against the project's own storage
 * host, fetched here (no redirects, no cookies, no cache), kept in a private temporary file and shown by the app. The file is removed
 * when the preview closes. Nothing here logs a URL.
 */

/** Why an original wasn't shown (iOS `InboxOriginalError`). */
public enum class InboxOriginalError {
    NOT_ALLOWED,
    FAILED,
    TOO_LARGE,
    UNSUPPORTED,
}

public class InboxOriginalException(
    public val error: InboxOriginalError,
) : Exception(error.name)

/** What a download answered: its status and type, and the file it was written to (the fetcher takes it from there). */
public class InboxDownload(
    public val status: Int,
    public val contentType: String?,
    public val file: File,
)

public class InboxOriginalFetcher(
    /** The host the signed links may point at: the project's own. */
    public val storageHost: String,
    /** Largest original shown (the server keeps files under 10 MB). */
    public val maxBytes: Long = 12L * 1024 * 1024,
    /** The seam: a link in, the downloaded file and its answer out. */
    private val download: suspend (url: String) -> InboxDownload,
    public val directory: File,
) {
    /** https, the storage host, the default port, no credentials. */
    public fun isAllowed(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme?.lowercase() == "https" &&
            storageHost.isNotEmpty() &&
            host == storageHost.lowercase() &&
            uri.userInfo == null &&
            (uri.port == -1 || uri.port == 443)
    }

    /** Downloads [url] to a private file under [directory] and returns it. */
    public suspend fun fetch(url: String): File {
        if (!isAllowed(url)) throw InboxOriginalException(InboxOriginalError.NOT_ALLOWED)
        val downloaded =
            try {
                download(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw InboxOriginalException(InboxOriginalError.FAILED)
            }
        try {
            if (downloaded.status != 200) throw InboxOriginalException(InboxOriginalError.FAILED)
            val extension = fileExtension(downloaded.contentType) ?: throw InboxOriginalException(InboxOriginalError.UNSUPPORTED)
            if (downloaded.file.length() > maxBytes) throw InboxOriginalException(InboxOriginalError.TOO_LARGE)
            val target = File(directory, "${UUID.randomUUID()}.$extension")
            try {
                directory.mkdirs()
                if (!downloaded.file.renameTo(target)) {
                    downloaded.file.copyTo(target, overwrite = true)
                }
            } catch (e: IOException) {
                target.delete()
                throw InboxOriginalException(InboxOriginalError.FAILED)
            }
            return target
        } finally {
            downloaded.file.delete()
        }
    }

    /** Removes every file a preview left (launch, or after one closes). */
    public fun removeAll() {
        directory.deleteRecursively()
    }

    public companion object {
        /** The file extension a viewer needs, for the types the inbox keeps; null for anything else. */
        public fun fileExtension(mime: String?): String? =
            when (mime?.substringBefore(';')?.trim()?.lowercase()) {
                "application/pdf" -> "pdf"
                "image/jpeg" -> "jpg"
                "image/png" -> "png"
                "image/heic" -> "heic"
                "image/heif" -> "heif"
                "text/plain" -> "txt"
                else -> null
            }
    }
}

/** The download the app uses: one request with no redirects, cookies or cache, written to [scratch] and cut at [maxBytes] + 1. */
public class OkHttpInboxDownload(
    client: OkHttpClient,
    private val scratch: File,
    private val maxBytes: Long = 12L * 1024 * 1024,
) {
    private val plain: OkHttpClient =
        client
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .cache(null)
            .build()

    public fun download(url: String): InboxDownload {
        scratch.mkdirs()
        val file = File(scratch, "dl-${UUID.randomUUID()}")
        try {
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("Cache-Control", "no-store")
                    .get()
                    .build()
            plain.newCall(request).execute().use { response ->
                val body = response.body
                file.outputStream().use { out ->
                    var left = maxBytes + 1
                    val buffer = ByteArray(16 * 1024)
                    body.byteStream().use { input ->
                        while (left > 0) {
                            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            left -= read
                        }
                    }
                }
                return InboxDownload(response.code, response.header("Content-Type"), file)
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }
}

/** The signed link to an import's retained original, good for about a minute (iOS `InboxSettingsAPI.originalLink`). */
public class InboxOriginalLinks(
    /** `POST /functions/v1/<name>` as the signed-in account. */
    private val edge: suspend (name: String, body: JsonObject) -> HttpResponse,
) {
    public suspend fun originalLink(importId: UUID): String {
        val reply =
            try {
                edge(
                    FUNCTION,
                    buildJsonObject {
                        put("op", "original")
                        put("import_id", Ids.wire(importId))
                    },
                )
            } catch (e: Throwable) {
                throw InboxApiError.from(e)
            }
        if (reply.status !in 200..299) throw InboxApiError.from(reply.status, reply.body)
        val url =
            ((runCatching { Json.parseToJsonElement(reply.body) }.getOrNull() as? JsonObject)?.get("url") as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
        val uri = url?.let { runCatching { URI(it) }.getOrNull() }
        if (uri == null || uri.scheme?.lowercase() != "https" || uri.host.isNullOrEmpty()) throw InboxApiError.Malformed
        return url
    }

    public companion object {
        public const val FUNCTION: String = "inbox-api"
    }
}

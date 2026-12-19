package com.mwbm.clearlist.wear.standalone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One HTTPS call as the standalone client makes it. */
data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
)

data class HttpResponse(
    val status: Int,
    val body: String,
)

/** The network, so the standalone client can be driven by a fake in tests (no test may reach a real server). */
fun interface HttpTransport {
    /** Sends [request]; throws [IOException] when no answer came (the connection, a timeout). */
    suspend fun send(request: HttpRequest): HttpResponse
}

/** The real thing: `HttpURLConnection`, 30 s as the phone's REST calls are (API_CONTRACT §0.1). */
class UrlConnectionTransport(
    private val timeoutMillis: Int = 30_000,
) : HttpTransport {
    override suspend fun send(request: HttpRequest): HttpResponse =
        withContext(Dispatchers.IO) {
            val connection = URL(request.url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = request.method
                connection.connectTimeout = timeoutMillis
                connection.readTimeout = timeoutMillis
                request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                request.body?.let {
                    connection.doOutput = true
                    connection.outputStream.use { out -> out.write(it.toByteArray(Charsets.UTF_8)) }
                }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                HttpResponse(status, stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty())
            } finally {
                connection.disconnect()
            }
        }
}

/** The project's constants (API_CONTRACT §0): the URL and the public anon key, the same as the phone's. */
object WearBackend {
    const val URL: String = "https://awflqeelefizohkgcopn.supabase.co"
    const val ANON_KEY: String =
        "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF3ZmxxZWVsZWZpem9oa2djb3BuIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NzQ1NTYxMTAsImV4cCI6MjA5MDEzMjExMH0.HcuCph7ASp6ct330gjTTiL5qgTDcHUNJLToOzJfJQ5M"
}

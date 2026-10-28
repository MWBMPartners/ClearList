package com.mwbm.clearlist.core.network

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A reply with its body read. Callers decide what a status means. */
public data class HttpResponse(
    val status: Int,
    val body: String,
)

/** Sends one request. A lost connection or timeout is an [IOException]; cancellation cancels the call. */
public fun interface HttpTransport {
    public suspend fun send(
        request: Request,
        timeout: Duration,
    ): HttpResponse

    public companion object {
        /** iOS `URLRequest(timeoutInterval: 30)` for REST and auth; Edge functions pass their own. */
        public val DEFAULT_TIMEOUT: Duration = 30.seconds
    }
}

public class OkHttpTransport(
    private val client: OkHttpClient = OkHttpClient(),
) : HttpTransport {
    override suspend fun send(
        request: Request,
        timeout: Duration,
    ): HttpResponse =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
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
                        val read = runCatching { response.use { HttpResponse(it.code, it.body.string()) } }
                        read.fold(continuation::resume, continuation::resumeWithException)
                    }
                },
            )
        }
}

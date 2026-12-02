package org.ole.planet.myplanet.data.api

import java.io.IOException
import java.security.cert.CertificateException
import javax.inject.Inject
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.math.pow
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.ole.planet.myplanet.services.BroadcastService
import org.ole.planet.myplanet.utils.TimeProvider

object NoNetworkRetry

class RetryInterceptor @Inject constructor(
    private val broadcastService: BroadcastService,
    private val timeProvider: TimeProvider
) : Interceptor {
    private val maxRetries = 3
    var initialDelay = 1000L
    private val factor = 2.0

    companion object {
        private const val MAX_BACKOFF_SLICE_MS = 250L
        private val READ_ONLY_POST_PATH_SUFFIXES = listOf("/_find", "/_all_docs", "/_bulk_get")
    }

    private fun isRetrySafe(request: Request): Boolean {
        if (request.method != "POST") return true
        return READ_ONLY_POST_PATH_SUFFIXES.any { request.url.encodedPath.endsWith(it) }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val retryAllowed = isRetrySafe(request)
        val retryNetworkErrors = request.tag(NoNetworkRetry::class.java) == null
        var tryCount = 0
        var response: Response? = null
        var lastError: IOException?

        while (true) {
            response?.close()
            response = null

            try {
                response = chain.proceed(request)
                lastError = null
                // Success (any non-5xx) is returned immediately.
                if (response.code !in 500..599) {
                    return response
                }
            } catch (e: IOException) {
                if (!retryNetworkErrors || isCertificateError(e)) throw e
                lastError = e
            }

            if (!retryAllowed || tryCount >= maxRetries) {
                break
            }
            tryCount++

            val delay = (initialDelay * factor.pow(tryCount - 1)).toLong()

            broadcastService.trySendRetryEvent(request.url.encodedPath, tryCount, delay)

            backoff(chain, delay)
        }

        // Retries exhausted: return the last 5xx response, or rethrow the last network error.
        return response ?: throw (lastError ?: IOException("Request failed without a response"))
    }

    private fun isCertificateError(e: IOException): Boolean =
        e is SSLPeerUnverifiedException || (e is SSLHandshakeException && e.cause is CertificateException)

    private fun backoff(chain: Interceptor.Chain, delayMillis: Long) {
        val deadline = timeProvider.now() + delayMillis
        try {
            while (true) {
                if (chain.call().isCanceled()) {
                    throw IOException("Call cancelled during retry delay")
                }
                val remaining = deadline - timeProvider.now()
                if (remaining <= 0) {
                    return
                }
                timeProvider.sleep(minOf(remaining, MAX_BACKOFF_SLICE_MS))
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted during retry delay", e)
        }
    }
}

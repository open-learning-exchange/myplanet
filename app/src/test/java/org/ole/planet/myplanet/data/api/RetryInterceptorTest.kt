package org.ole.planet.myplanet.data.api

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.net.SocketTimeoutException
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.services.BroadcastService
import org.ole.planet.myplanet.utils.TestTimeProvider
import org.ole.planet.myplanet.utils.TimeProvider

class RetryInterceptorTest {
    private lateinit var broadcastService: BroadcastService
    private lateinit var timeProvider: TimeProvider
    private lateinit var retryInterceptor: RetryInterceptor

    @Before
    fun setUp() {
        broadcastService = mockk(relaxed = true)
        timeProvider = TestTimeProvider()
        retryInterceptor = RetryInterceptor(broadcastService, timeProvider)
        retryInterceptor.initialDelay = 10L
    }

    private fun notCancelledCall(): Call = mockk { every { isCanceled() } returns false }

    private fun createResponse(request: Request, code: Int): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .build()
    }

    @Test
    fun testSuccessfulResponseNoRetries() {
        val request = Request.Builder().url("http://example.com").build()
        val response = createResponse(request, 200)

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } returns response

        val result = retryInterceptor.intercept(chain)

        assertEquals(200, result.code)
        verify(exactly = 1) { chain.proceed(request) }
        verify(exactly = 0) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testRetriesUpToMaxRetriesOn5xxError() {
        val request = Request.Builder().url("http://example.com").build()
        val errorResponse = createResponse(request, 500)

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } returns errorResponse
        every { chain.call() } returns notCancelledCall()

        val result = retryInterceptor.intercept(chain)

        assertEquals(500, result.code)
        // 1 initial + 3 retries = 4
        verify(exactly = 4) { chain.proceed(request) }
        verify(exactly = 3) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testSuccessAfterOneRetry() {
        val request = Request.Builder().url("http://example.com").build()
        val errorResponse = createResponse(request, 500)
        val successResponse = createResponse(request, 200)

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } returnsMany listOf(errorResponse, successResponse)
        every { chain.call() } returns notCancelledCall()

        val result = retryInterceptor.intercept(chain)

        assertEquals(200, result.code)
        verify(exactly = 2) { chain.proceed(request) }
        verify(exactly = 1) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testCertificateErrorsAreNotRetried() {
        val request = Request.Builder().url("https://example.com").build()
        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } throws javax.net.ssl.SSLPeerUnverifiedException("Hostname not verified")
        every { chain.call() } returns notCancelledCall()

        try {
            retryInterceptor.intercept(chain)
            fail("Expected the certificate error to be thrown")
        } catch (e: IOException) {
            assertTrue(e is javax.net.ssl.SSLPeerUnverifiedException)
        }

        verify(exactly = 1) { chain.proceed(request) }
        verify(exactly = 0) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testHandshakeFailingOnACertificateIsNotRetried() {
        val request = Request.Builder().url("https://example.com").build()
        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } throws javax.net.ssl.SSLHandshakeException("bad cert").apply {
            initCause(java.security.cert.CertificateException("untrusted"))
        }
        every { chain.call() } returns notCancelledCall()

        try {
            retryInterceptor.intercept(chain)
            fail("Expected the handshake error to be thrown")
        } catch (_: IOException) {
        }

        verify(exactly = 1) { chain.proceed(request) }
    }

    @Test
    fun testRetriesUpToMaxRetriesOnIOException() {
        val request = Request.Builder().url("http://example.com").build()

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } throws SocketTimeoutException("timeout")
        every { chain.call() } returns notCancelledCall()

        try {
            retryInterceptor.intercept(chain)
            fail("Expected IOException after retries are exhausted")
        } catch (e: IOException) {
            assertTrue(e is SocketTimeoutException)
        }

        // 1 initial + 3 retries = 4
        verify(exactly = 4) { chain.proceed(request) }
        verify(exactly = 3) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testNoNetworkRetryTagFailsNetworkErrorsImmediately() {
        val request = Request.Builder().url("http://example.com").tag(NoNetworkRetry::class.java, NoNetworkRetry).build()

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } throws SocketTimeoutException("timeout")

        try {
            retryInterceptor.intercept(chain)
            fail("Expected the network error to surface without retries")
        } catch (e: IOException) {
            assertTrue(e is SocketTimeoutException)
        }

        verify(exactly = 1) { chain.proceed(request) }
        verify(exactly = 0) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testNoNetworkRetryTagStillRetries5xx() {
        val request = Request.Builder().url("http://example.com").tag(NoNetworkRetry::class.java, NoNetworkRetry).build()
        val errorResponse = createResponse(request, 503)

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } returns errorResponse
        every { chain.call() } returns notCancelledCall()

        val result = retryInterceptor.intercept(chain)

        assertEquals(503, result.code)
        verify(exactly = 4) { chain.proceed(request) }
    }

    @Test
    fun testSuccessAfterIOException() {
        val request = Request.Builder().url("http://example.com").build()
        val successResponse = createResponse(request, 200)

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } throws SocketTimeoutException("timeout") andThen successResponse
        every { chain.call() } returns notCancelledCall()

        val result = retryInterceptor.intercept(chain)

        assertEquals(200, result.code)
        verify(exactly = 2) { chain.proceed(request) }
        verify(exactly = 1) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testDocumentCreatingPostIsNotRetriedOnIOException() {
        val request = Request.Builder()
            .url("http://example.com/submissions")
            .post("{}".toRequestBody())
            .build()

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } throws SocketTimeoutException("timeout")
        every { chain.call() } returns notCancelledCall()

        try {
            retryInterceptor.intercept(chain)
            fail("Expected IOException without retries")
        } catch (e: IOException) {
            assertTrue(e is SocketTimeoutException)
        }

        verify(exactly = 1) { chain.proceed(request) }
        verify(exactly = 0) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testDocumentCreatingPostIsNotRetriedOn5xx() {
        val request = Request.Builder()
            .url("http://example.com/submissions")
            .post("{}".toRequestBody())
            .build()
        val errorResponse = createResponse(request, 502)

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } returns errorResponse
        every { chain.call() } returns notCancelledCall()

        val result = retryInterceptor.intercept(chain)

        assertEquals(502, result.code)
        verify(exactly = 1) { chain.proceed(request) }
        verify(exactly = 0) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testReadOnlyFindPostIsStillRetried() {
        val request = Request.Builder()
            .url("http://example.com/submissions/_find")
            .post("{}".toRequestBody())
            .build()
        val successResponse = createResponse(request, 200)

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } throws SocketTimeoutException("timeout") andThen successResponse
        every { chain.call() } returns notCancelledCall()

        val result = retryInterceptor.intercept(chain)

        assertEquals(200, result.code)
        verify(exactly = 2) { chain.proceed(request) }
        verify(exactly = 1) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testRetryEventUrlContainsOnlyEncodedPath() {
        val request = Request.Builder()
            .url("http://satellite:1234@host:5984/db/_find?x=y")
            .post("{}".toRequestBody())
            .build()
        val response503 = createResponse(request, 503)
        val response200 = createResponse(request, 200)

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } returns response503 andThen response200
        every { chain.call() } returns notCancelledCall()

        val result = retryInterceptor.intercept(chain)

        assertEquals(200, result.code)
        verify(exactly = 1) { broadcastService.trySendRetryEvent("/db/_find", 1, 10L) }
    }

    @Test
    fun testInterruptedExceptionDuringDelay() {
        val request = Request.Builder().url("http://example.com").build()
        val errorResponse = createResponse(request, 500)

        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } returns errorResponse
        every { chain.call() } returns notCancelledCall()

        val interruptingTimeProvider = object : TimeProvider {
            override fun now(): Long = 0L
            override fun elapsedRealtime(): Long = 0L
            override fun sleep(millis: Long) {
                throw InterruptedException()
            }
        }

        val interceptor = RetryInterceptor(broadcastService, interruptingTimeProvider)
        interceptor.initialDelay = 2000L

        try {
            interceptor.intercept(chain)
            fail("Expected IOException due to interruption")
        } catch (e: IOException) {
            assertEquals("Interrupted during retry delay", e.message)
            assertTrue(e.cause is InterruptedException)
            assertTrue(Thread.interrupted())
        } finally {
            Thread.interrupted()
        }

        verify(exactly = 1) { chain.proceed(request) }
        verify(exactly = 1) { broadcastService.trySendRetryEvent(any(), any(), any()) }
    }

    @Test
    fun testCancelledCallAbortsBackoffWithoutBlocking() {
        val request = Request.Builder().url("http://example.com").build()
        val errorResponse = createResponse(request, 500)

        val cancelledCall = mockk<Call> { every { isCanceled() } returns true }
        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } returns errorResponse
        every { chain.call() } returns cancelledCall

        retryInterceptor.initialDelay = 60_000L

        val start = System.currentTimeMillis()
        try {
            retryInterceptor.intercept(chain)
            fail("Expected IOException because the call was cancelled")
        } catch (e: IOException) {
            assertEquals("Call cancelled during retry delay", e.message)
        }
        val elapsed = System.currentTimeMillis() - start

        verify(exactly = 1) { chain.proceed(request) }
        assertTrue("Backoff should not have slept for the full delay", elapsed < 5_000L)
    }

    @Test
    fun testCallCancelledDuringBackoffSleep() {
        val request = Request.Builder().url("http://example.com").build()
        val errorResponse = createResponse(request, 500)

        var callCount = 0
        val mockCall = mockk<Call> {
            every { isCanceled() } answers {
                callCount++
                // Returns true on the second check, simulating cancellation after the first sleep slice.
                callCount > 1
            }
        }
        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(request) } returns errorResponse
        every { chain.call() } returns mockCall

        retryInterceptor.initialDelay = 10L // Small delay to avoid burning real wall clock time

        try {
            retryInterceptor.intercept(chain)
            fail("Expected IOException because the call was cancelled")
        } catch (e: IOException) {
            assertEquals("Call cancelled during retry delay", e.message)
        }
    }
}

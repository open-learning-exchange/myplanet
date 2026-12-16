package org.ole.planet.myplanet.services.upload

import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.model.Feedback
import org.ole.planet.myplanet.model.Submission
import org.ole.planet.myplanet.repository.UploadRepository
import org.ole.planet.myplanet.repository.UploadedItemResult
import org.ole.planet.myplanet.services.retry.RetryQueue
import org.ole.planet.myplanet.utils.TestDispatcherProvider
import org.ole.planet.myplanet.utils.UrlUtils
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class UploadCoordinatorTest {

    private val uploadRepository: UploadRepository = mockk(relaxed = true)
    private val retryQueue: RetryQueue = mockk(relaxed = true)

    private lateinit var uploadCoordinator: UploadCoordinator

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0

        mockkObject(UrlUtils)
        every { UrlUtils.getUrl() } returns "http://mock.url"
        every { UrlUtils.header } returns "mockHeader"
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `upload parallelizes batch items bounded by semaphore and preserves result ordering`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val items = (1..10).map { i -> Submission(id = "local-$i", _id = "db-$i") }

        val activeRequests = AtomicInteger(0)
        var maxConcurrentRequests = 0

        coEvery { uploadRepository.putUpload(any(), any()) } coAnswers {
            val current = activeRequests.incrementAndGet()
            if (current > maxConcurrentRequests) {
                maxConcurrentRequests = current
            }
            delay(10.milliseconds)
            activeRequests.decrementAndGet()

            val url = invocation.args[0] as String
            val id = url.substringAfterLast("db-")
            val resp = JsonObject().apply {
                addProperty("id", "remote-$id")
                addProperty("rev", "1-rev")
            }
            Response.success(resp)
        }

        val config = UploadConfig(
            modelClass = Submission::class,
            endpoint = "test_endpoint",
            fetchPendingItems = { items },
            serializer = PayloadSerializer.Simple { JsonObject() },
            idExtractor = { it.id },
            dbIdExtractor = { it._id },
            batchSize = 10,
            markUploaded = { emptyList() }
        )

        val result = uploadCoordinator.upload(config)

        assertTrue(result is UploadResult.Success)
        val success = result as UploadResult.Success
        assertEquals(10, success.data)
        assertEquals(10, success.items.size)

        // Verify order is strictly preserved: local-1 to local-10
        items.indices.forEach { index ->
            assertEquals("local-${index + 1}", success.items[index].localId)
            assertEquals("remote-${index + 1}", success.items[index].remoteId)
        }

        // Concurrency should saturate Semaphore limit (6)
        assertEquals("expected the semaphore to be saturated", 6, maxConcurrentRequests)
    }

    @Test
    fun `upload 409 without a merge leaves item pending and never overwrites the server`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val item = Submission(id = "local-1", _id = "db-1")
        coEvery { uploadRepository.putUpload(any(), any()) } returns Response.error(409, "".toResponseBody(null))

        var markUploadedCalled = false
        val config = UploadConfig(
            modelClass = Submission::class,
            endpoint = "test_endpoint",
            fetchPendingItems = { listOf(item) },
            serializer = PayloadSerializer.Simple { JsonObject().apply { addProperty("answer", "local edit") } },
            idExtractor = { it.id },
            dbIdExtractor = { it._id },
            markUploaded = { markUploadedCalled = true; emptyList() }
        )

        val result = uploadCoordinator.upload(config)

        assertTrue(result is UploadResult.Failure)
        val error = (result as UploadResult.Failure).errors.single()
        assertEquals("local-1", error.itemId)
        assertEquals(409, error.httpCode)
        assertFalse("A conflict is not retried blindly", error.retryable)
        assertFalse("A conflicting item must not be marked uploaded", markUploadedCalled)
        coVerify(exactly = 1) { uploadRepository.putUpload(any(), any()) }
        coVerify(exactly = 0) { uploadRepository.fetchExistingDoc(any()) }
    }

    @Test
    fun `upload 409 with a merge keeps the server's newer edits`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        fun reply(user: String, message: String, time: Long) = JsonObject().apply {
            addProperty("user", user)
            addProperty("message", message)
            addProperty("time", time)
        }
        val original = reply("learner", "The video won't play", 1L)
        val adminReply = reply("admin", "Fixed, please retry", 2L)
        val learnerReply = reply("learner", "Works now, thanks", 3L)

        val localDoc = JsonObject().apply {
            addProperty("_id", "fb-1")
            addProperty("_rev", "1-stale-rev")
            addProperty("status", "Open")
            addProperty("priority", "No")
            add("messages", JsonArray().apply { add(original); add(learnerReply) })
        }
        val serverDoc = JsonObject().apply {
            addProperty("_id", "fb-1")
            addProperty("_rev", "2-admin-rev")
            addProperty("status", "Open")
            addProperty("priority", "Yes")
            add("messages", JsonArray().apply { add(original); add(adminReply) })
        }

        val item = TestRoomItem("local-fb-1", null)
        coEvery { uploadRepository.postUpload(any(), any()) } returns Response.error(409, "".toResponseBody(null))
        coEvery { uploadRepository.fetchExistingDoc("http://mock.url/feedback/fb-1") } returns Response.success(serverDoc)
        val sent = slot<JsonObject>()
        coEvery { uploadRepository.putUpload("http://mock.url/feedback/fb-1", capture(sent)) } returns Response.success(
            JsonObject().apply {
                addProperty("id", "fb-1")
                addProperty("rev", "3-merged-rev")
            }
        )

        val config = RoomUploadConfig(
            endpoint = "feedback",
            modelClassName = "Feedback",
            fetchPendingItems = { listOf(item) },
            serializer = PayloadSerializer.Simple { localDoc },
            idExtractor = { it.id },
            mergeConflict = Feedback::mergeConflict,
            markUploaded = { emptyList() }
        )

        val result = uploadCoordinator.uploadRoom(config)

        assertTrue(result is UploadResult.Success)
        assertEquals("3-merged-rev", (result as UploadResult.Success).items.single().remoteRev)

        val merged = sent.captured
        assertEquals("2-admin-rev", merged.get("_rev").asString)
        assertEquals("fb-1", merged.get("_id").asString)
        assertEquals("Server-side field edits survive", "Yes", merged.get("priority").asString)
        assertEquals(
            "The admin's reply and the learner's reply both survive",
            JsonArray().apply { add(original); add(adminReply); add(learnerReply) },
            merged.getAsJsonArray("messages")
        )
    }

    @Test
    fun `upload 409 leaves item pending when the merge declines`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val item = Submission(id = "local-1", _id = "db-1")
        coEvery { uploadRepository.putUpload(any(), any()) } returns Response.error(409, "".toResponseBody(null))
        coEvery { uploadRepository.fetchExistingDoc("http://mock.url/test_endpoint/db-1") } returns Response.success(
            JsonObject().apply {
                addProperty("_id", "db-1")
                addProperty("_rev", "2-existing-rev")
            }
        )

        var markUploadedCalled = false
        val config = UploadConfig(
            modelClass = Submission::class,
            endpoint = "test_endpoint",
            fetchPendingItems = { listOf(item) },
            serializer = PayloadSerializer.Simple { JsonObject() },
            idExtractor = { it.id },
            dbIdExtractor = { it._id },
            mergeConflict = { _, _ -> null },
            markUploaded = { markUploadedCalled = true; emptyList() }
        )

        val result = uploadCoordinator.upload(config)

        assertTrue(result is UploadResult.Failure)
        assertEquals(409, (result as UploadResult.Failure).errors.single().httpCode)
        assertFalse(markUploadedCalled)
        coVerify(exactly = 1) { uploadRepository.putUpload(any(), any()) }
    }

    @Test
    fun `upload 409 leaves item pending when the merged upload also conflicts`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val item = Submission(id = "local-1", _id = "db-1")
        coEvery { uploadRepository.putUpload(any(), any()) } returns Response.error(409, "".toResponseBody(null))
        coEvery { uploadRepository.fetchExistingDoc("http://mock.url/test_endpoint/db-1") } returns Response.success(
            JsonObject().apply {
                addProperty("_id", "db-1")
                addProperty("_rev", "2-existing-rev")
            }
        )

        var markUploadedCalled = false
        val config = UploadConfig(
            modelClass = Submission::class,
            endpoint = "test_endpoint",
            fetchPendingItems = { listOf(item) },
            serializer = PayloadSerializer.Simple { JsonObject() },
            idExtractor = { it.id },
            dbIdExtractor = { it._id },
            mergeConflict = { _, server -> server },
            markUploaded = { markUploadedCalled = true; emptyList() }
        )

        val result = uploadCoordinator.upload(config)

        assertTrue(result is UploadResult.Failure)
        val failure = result as UploadResult.Failure
        assertEquals("local-1", failure.errors[0].itemId)
        assertEquals(409, failure.errors[0].httpCode)
        assertFalse("A conflicting item must not be marked uploaded", markUploadedCalled)
        coVerify(exactly = 2) { uploadRepository.putUpload(any(), any()) }
    }

    @Test
    fun `upload 409 conflict recovery handles network IOException as retryable`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val item = Submission(id = "local-1", _id = "db-1")

        val conflictResponse = Response.error<JsonObject>(409, "".toResponseBody(null))
        coEvery { uploadRepository.putUpload(any(), any()) } returns conflictResponse
        coEvery { uploadRepository.fetchExistingDoc("http://mock.url/test_endpoint/db-1") } throws IOException("Network down during 409 recovery")

        val config = UploadConfig(
            modelClass = Submission::class,
            endpoint = "test_endpoint",
            fetchPendingItems = { listOf(item) },
            serializer = PayloadSerializer.Simple { JsonObject() },
            idExtractor = { it.id },
            dbIdExtractor = { it._id },
            mergeConflict = { _, server -> server },
            markUploaded = { emptyList() }
        )

        val result = uploadCoordinator.upload(config)

        assertTrue(result is UploadResult.Failure)
        val failure = result as UploadResult.Failure
        assertEquals(1, failure.errors.size)
        assertEquals("local-1", failure.errors[0].itemId)
        assertTrue("Error should be retryable when fetch step throws IOException", failure.errors[0].retryable)
    }

    @Test
    fun `uploadRoom parallelizes batch items bounded by semaphore and preserves result ordering`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val items = (1..10).map { i -> TestRoomItem("room-local-$i", null) }

        val activeRequests = AtomicInteger(0)
        var maxConcurrentRequests = 0

        coEvery { uploadRepository.postUpload(any(), any()) } coAnswers {
            val current = activeRequests.incrementAndGet()
            if (current > maxConcurrentRequests) {
                maxConcurrentRequests = current
            }
            delay(10.milliseconds)
            activeRequests.decrementAndGet()

            val reqBody = invocation.args[1] as JsonObject
            val idx = reqBody.get("idx").asInt
            val resp = JsonObject().apply {
                addProperty("id", "room-remote-$idx")
                addProperty("rev", "1-room-rev")
            }
            Response.success(resp)
        }

        val config = RoomUploadConfig(
            endpoint = "test_room_endpoint",
            modelClassName = "TestRoomItem",
            fetchPendingItems = { items },
            serializer = PayloadSerializer.Simple { item ->
                JsonObject().apply {
                    addProperty("idx", item.id.substringAfterLast("room-local-").toInt())
                }
            },
            idExtractor = { it.id },
            batchSize = 10,
            markUploaded = { emptyList() }
        )

        val result = uploadCoordinator.uploadRoom(config)

        assertTrue(result is UploadResult.Success)
        val success = result as UploadResult.Success
        assertEquals(10, success.data)
        assertEquals(10, success.items.size)

        items.indices.forEach { index ->
            assertEquals("room-local-${index + 1}", success.items[index].localId)
            assertEquals("room-remote-${index + 1}", success.items[index].remoteId)
        }

        assertEquals("expected the semaphore to be saturated", 6, maxConcurrentRequests)
    }

    @Test
    fun `uploadRoom 409 conflict recovery handles network IOException as retryable`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val item = TestRoomItem("room-local-1", null)

        val conflictResponse = Response.error<JsonObject>(409, "".toResponseBody(null))
        coEvery { uploadRepository.postUpload(any(), any()) } returns conflictResponse
        coEvery { uploadRepository.fetchExistingDoc("http://mock.url/test_room_endpoint/room-local-1") } throws IOException("Network down during 409 recovery")

        val config = RoomUploadConfig(
            endpoint = "test_room_endpoint",
            modelClassName = "TestRoomItem",
            fetchPendingItems = { listOf(item) },
            serializer = PayloadSerializer.Simple { JsonObject() },
            idExtractor = { it.id },
            mergeConflict = { _, server -> server },
            markUploaded = { emptyList() }
        )

        val result = uploadCoordinator.uploadRoom(config)

        assertTrue(result is UploadResult.Failure)
        val failure = result as UploadResult.Failure
        assertEquals(1, failure.errors.size)
        assertEquals("room-local-1", failure.errors[0].itemId)
        assertTrue("Error should be retryable when fetch step throws IOException", failure.errors[0].retryable)
    }

    @Test
    fun `upload propagates cancellation when coroutine is cancelled`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val item = Submission(id = "local-1")

        coEvery { uploadRepository.postUpload(any(), any()) } coAnswers {
            delay(100.milliseconds)
            Response.success(JsonObject())
        }

        val config = UploadConfig(
            modelClass = Submission::class,
            endpoint = "test_endpoint",
            fetchPendingItems = { listOf(item) },
            serializer = PayloadSerializer.Simple { JsonObject() },
            idExtractor = { it.id },
            markUploaded = { emptyList() }
        )

        val job = async {
            uploadCoordinator.upload(config)
        }

        delay(10.milliseconds)
        job.cancel(CancellationException("Test cancellation"))

        try {
            job.await()
            assertTrue("Expected CancellationException but job completed normally", false)
        } catch (e: Exception) {
            assertTrue("Expected CancellationException but got ${e.javaClass.simpleName}", e is CancellationException)
        }
    }

    // --- retry-queue guard (folded in from #16486, fixes #16464) ---

    @Test
    fun `uploadRoom does not queue retries when all uploads succeed`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val items = listOf(sampleItem("local-1"), sampleItem("local-2"))
        coEvery { uploadRepository.postUpload(any(), any()) } returns successResponse("remote-1", "rev-1") andThen successResponse("remote-2", "rev-2")

        val config = roomConfig(items)
        uploadCoordinator.uploadRoom(config)
        advanceUntilIdle()

        coVerify(exactly = 0) {
            retryQueue.queueFailedOperation(any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `uploadRoom does not queue retries when failures are non-retryable`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val items = listOf(sampleItem("local-1"), sampleItem("local-2"))
        coEvery { uploadRepository.postUpload(any(), any()) } returns errorResponse(404)

        val config = roomConfig(items)
        uploadCoordinator.uploadRoom(config)
        advanceUntilIdle()

        coVerify(exactly = 0) {
            retryQueue.queueFailedOperation(any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `uploadRoom queues retries only for retryable failures`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val items = listOf(sampleItem("local-1"), sampleItem("local-2"))
        coEvery { uploadRepository.postUpload(any(), any()) } returns errorResponse(500)

        val config = roomConfig(items)
        uploadCoordinator.uploadRoom(config)
        advanceUntilIdle()

        coVerify(exactly = 2) {
            retryQueue.queueFailedOperation(
                uploadType = "SampleItem",
                error = any(),
                payload = any(),
                endpoint = "samples",
                httpMethod = "POST",
                dbId = null,
                modelClassName = "SampleItem"
            )
        }
    }

    @Test
    fun `upload queues retryable failures per batch when batch 1 fails retryably and batch 2 succeeds`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val items = listOf(
            Submission(id = "local-1"),
            Submission(id = "local-2"),
            Submission(id = "local-3"),
            Submission(id = "local-4")
        )

        coEvery { uploadRepository.postUpload(any(), match { it.get("localId")?.asString in listOf("local-1", "local-2") }) } returns errorResponse(500)
        coEvery { uploadRepository.postUpload(any(), match { it.get("localId")?.asString == "local-3" }) } returns successResponse("remote-3", "rev-3")
        coEvery { uploadRepository.postUpload(any(), match { it.get("localId")?.asString == "local-4" }) } returns successResponse("remote-4", "rev-4")

        val config = submissionConfig(items).copy(batchSize = 2)
        val result = uploadCoordinator.upload(config)
        advanceUntilIdle()

        assertTrue(result is UploadResult.PartialSuccess)
        val partial = result as UploadResult.PartialSuccess
        assertEquals(2, partial.succeeded.size)
        assertEquals(2, partial.failed.size)

        coVerify(exactly = 1) {
            retryQueue.queueFailedOperation(
                uploadType = "Submission",
                error = match { it.itemId == "local-1" },
                payload = match { it.get("localId")?.asString == "local-1" },
                endpoint = "submissions",
                httpMethod = "POST",
                dbId = null,
                modelClassName = "Submission"
            )
        }
        coVerify(exactly = 1) {
            retryQueue.queueFailedOperation(
                uploadType = "Submission",
                error = match { it.itemId == "local-2" },
                payload = match { it.get("localId")?.asString == "local-2" },
                endpoint = "submissions",
                httpMethod = "POST",
                dbId = null,
                modelClassName = "Submission"
            )
        }
        coVerify(exactly = 0) {
            retryQueue.queueFailedOperation(
                uploadType = any(),
                error = match { it.itemId in listOf("local-3", "local-4") },
                payload = any(),
                endpoint = any(),
                httpMethod = any(),
                dbId = any(),
                modelClassName = any()
            )
        }
    }

    @Test
    fun `upload does not queue retries when failures are non-retryable`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val items = listOf(Submission(id = "local-1"), Submission(id = "local-2"))
        coEvery { uploadRepository.postUpload(any(), any()) } returns errorResponse(404)

        val config = submissionConfig(items)
        uploadCoordinator.upload(config)
        advanceUntilIdle()

        coVerify(exactly = 0) {
            retryQueue.queueFailedOperation(any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `upload queues retries only for retryable failures`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(testDispatcher)
        )

        val items = listOf(Submission(id = "local-1"), Submission(id = "local-2"))
        coEvery { uploadRepository.postUpload(any(), any()) } returns errorResponse(500)

        val config = submissionConfig(items)
        uploadCoordinator.upload(config)
        advanceUntilIdle()

        coVerify(exactly = 2) {
            retryQueue.queueFailedOperation(
                uploadType = "Submission",
                error = any(),
                payload = any(),
                endpoint = "submissions",
                httpMethod = "POST",
                dbId = null,
                modelClassName = "Submission"
            )
        }
    }

    private data class SampleItem(val id: String, val payload: JsonObject)

    private fun sampleItem(localId: String): SampleItem =
        SampleItem(localId, JsonObject().apply { addProperty("localId", localId) })

    private fun clientIdConfig(items: List<TestRoomItem>, payload: () -> JsonObject) = RoomUploadConfig(
        endpoint = "courses_progress",
        modelClassName = "CourseProgress",
        fetchPendingItems = { items },
        serializer = PayloadSerializer.Simple { payload() },
        idExtractor = { it.id },
        dbIdExtractor = { it.dbId },
        clientDocId = true,
        markUploaded = { emptyList() }
    )

    @Test
    fun `clientDocId creates the doc under the local id`() = runTest {
        uploadCoordinator = UploadCoordinator(uploadRepository, retryQueue, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
        val sent = slot<JsonObject>()
        coEvery { uploadRepository.postUpload("http://mock.url/courses_progress", capture(sent)) } returns successResponse("local-1", "1-a")

        val result = uploadCoordinator.uploadRoom(clientIdConfig(listOf(TestRoomItem("local-1", null))) { JsonObject() })

        assertTrue(result is UploadResult.Success)
        assertEquals("local-1", sent.captured.get("_id").asString)
    }

    @Test
    fun `clientDocId resend after a lost response overwrites its own doc instead of duplicating it`() = runTest {
        uploadCoordinator = UploadCoordinator(uploadRepository, retryQueue, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
        coEvery { uploadRepository.postUpload(any(), any()) } returns errorResponse(409)
        coEvery { uploadRepository.fetchExistingDoc("http://mock.url/courses_progress/local-1") } returns Response.success(
            JsonObject().apply {
                addProperty("_id", "local-1")
                addProperty("_rev", "1-first-send")
                addProperty("passed", false)
            }
        )
        val sent = slot<JsonObject>()
        coEvery { uploadRepository.putUpload("http://mock.url/courses_progress/local-1", capture(sent)) } returns successResponse("local-1", "2-b")

        val result = uploadCoordinator.uploadRoom(
            clientIdConfig(listOf(TestRoomItem("local-1", null))) { JsonObject().apply { addProperty("passed", true) } }
        )

        assertTrue(result is UploadResult.Success)
        val uploaded = (result as UploadResult.Success).items.single()
        assertEquals("local-1", uploaded.remoteId)
        assertEquals("2-b", uploaded.remoteRev)
        assertEquals("1-first-send", sent.captured.get("_rev").asString)
        assertEquals("The current local content wins", true, sent.captured.get("passed").asBoolean)
        coVerify(exactly = 1) { uploadRepository.postUpload(any(), any()) }
    }

    @Test
    fun `clientDocId leaves the item pending when the server doc was edited since the first send`() = runTest {
        uploadCoordinator = UploadCoordinator(uploadRepository, retryQueue, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
        coEvery { uploadRepository.postUpload(any(), any()) } returns errorResponse(409)
        coEvery { uploadRepository.fetchExistingDoc("http://mock.url/courses_progress/local-1") } returns Response.success(
            JsonObject().apply {
                addProperty("_id", "local-1")
                addProperty("_rev", "2-graded")
                addProperty("grade", 90)
            }
        )

        val result = uploadCoordinator.uploadRoom(clientIdConfig(listOf(TestRoomItem("local-1", null))) { JsonObject() })

        assertTrue(result is UploadResult.Failure)
        assertEquals(409, (result as UploadResult.Failure).errors.single().httpCode)
        coVerify(exactly = 0) { uploadRepository.putUpload(any(), any()) }
    }

    @Test
    fun `clientDocId falls back to mergeConflict when the server doc was edited since the first send`() = runTest {
        uploadCoordinator = UploadCoordinator(uploadRepository, retryQueue, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
        coEvery { uploadRepository.postUpload(any(), any()) } returns errorResponse(409)
        coEvery { uploadRepository.fetchExistingDoc("http://mock.url/courses_progress/local-1") } returns Response.success(
            JsonObject().apply {
                addProperty("_id", "local-1")
                addProperty("_rev", "2-graded")
                addProperty("grade", 90)
            }
        )
        val sent = slot<JsonObject>()
        coEvery { uploadRepository.putUpload("http://mock.url/courses_progress/local-1", capture(sent)) } returns successResponse("local-1", "3-c")

        val result = uploadCoordinator.uploadRoom(
            clientIdConfig(listOf(TestRoomItem("local-1", null))) { JsonObject().apply { addProperty("grade", 0) } }
                .copy(mergeConflict = { _, server -> server })
        )

        assertTrue(result is UploadResult.Success)
        assertEquals("2-graded", sent.captured.get("_rev").asString)
        assertEquals("The server's grade survives", 90, sent.captured.get("grade").asInt)
    }

    @Test
    fun `clientDocId leaves updates to existing docs untouched`() = runTest {
        uploadCoordinator = UploadCoordinator(uploadRepository, retryQueue, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
        val sent = slot<JsonObject>()
        coEvery { uploadRepository.putUpload("http://mock.url/courses_progress/server-9", capture(sent)) } returns successResponse("server-9", "3-c")

        uploadCoordinator.uploadRoom(clientIdConfig(listOf(TestRoomItem("local-1", "server-9"))) { JsonObject() })

        assertFalse(sent.captured.has("_id"))
        coVerify(exactly = 0) { uploadRepository.postUpload(any(), any()) }
    }

    @Test
    fun `without clientDocId the server still picks the id`() = runTest {
        uploadCoordinator = UploadCoordinator(uploadRepository, retryQueue, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
        val sent = slot<JsonObject>()
        coEvery { uploadRepository.postUpload(any(), capture(sent)) } returns successResponse("srv", "1-a")

        uploadCoordinator.uploadRoom(clientIdConfig(listOf(TestRoomItem("local-1", null))) { JsonObject() }.copy(clientDocId = false))

        assertFalse(sent.captured.has("_id"))
    }

    private fun successResponse(id: String, rev: String): Response<JsonObject> =
        Response.success(JsonObject().apply {
            addProperty("id", id)
            addProperty("rev", rev)
        })

    private fun errorResponse(code: Int): Response<JsonObject> =
        Response.error(code, "error".toResponseBody(null))

    private fun roomConfig(items: List<SampleItem>) = RoomUploadConfig(
        endpoint = "samples",
        modelClassName = "SampleItem",
        fetchPendingItems = { items },
        serializer = PayloadSerializer.Simple { it.payload },
        idExtractor = { it.id },
        dbIdExtractor = null,
        markUploaded = { _: List<UploadedItemResult> -> emptyList() }
    )

    private fun submissionConfig(items: List<Submission>) = UploadConfig(
        modelClass = Submission::class,
        endpoint = "submissions",
        fetchPendingItems = { items },
        serializer = PayloadSerializer.Simple { JsonObject().apply { addProperty("localId", it.id) } },
        idExtractor = { it.id },
        dbIdExtractor = null,
        markUploaded = { emptyList() }
    )

    private data class TestRoomItem(val id: String, val dbId: String?)

    @Test
    fun `overlapping runs of the same upload post each new document once`() = runTest {
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(StandardTestDispatcher(testScheduler))
        )
        val pending = mutableSetOf("local-1", "local-2", "local-3")
        val posts = AtomicInteger(0)
        coEvery { uploadRepository.postUpload(any(), any()) } coAnswers {
            val n = posts.incrementAndGet()
            delay(50.milliseconds)
            Response.success(JsonObject().apply {
                addProperty("id", "remote-$n")
                addProperty("rev", "1-rev")
            })
        }
        val config = RoomUploadConfig(
            endpoint = "overlap_endpoint",
            modelClassName = "Overlap",
            fetchPendingItems = { pending.toList() },
            serializer = PayloadSerializer.Simple { JsonObject() },
            idExtractor = { it },
            markUploaded = { results ->
                results.forEach { pending.remove(it.localId) }
                emptyList()
            }
        )

        val first = async { uploadCoordinator.uploadRoom(config) }
        val second = async { uploadCoordinator.uploadRoom(config) }
        advanceUntilIdle()

        assertEquals(3, posts.get())
        assertTrue(first.await() is UploadResult.Success)
        assertTrue(second.await() is UploadResult.Empty)
    }

    @Test
    fun `different uploads still run side by side`() = runTest {
        uploadCoordinator = UploadCoordinator(
            uploadRepository = uploadRepository,
            retryQueue = retryQueue,
            dispatcherProvider = TestDispatcherProvider(StandardTestDispatcher(testScheduler))
        )
        val active = AtomicInteger(0)
        var maxActive = 0
        coEvery { uploadRepository.postUpload(any(), any()) } coAnswers {
            maxActive = maxOf(maxActive, active.incrementAndGet())
            delay(50.milliseconds)
            active.decrementAndGet()
            Response.success(JsonObject().apply { addProperty("id", "r"); addProperty("rev", "1") })
        }
        fun config(endpoint: String) = RoomUploadConfig(
            endpoint = endpoint,
            modelClassName = "Side",
            fetchPendingItems = { listOf("only") },
            serializer = PayloadSerializer.Simple { JsonObject() },
            idExtractor = { it },
            markUploaded = { emptyList() }
        )

        val a = async { uploadCoordinator.uploadRoom(config("side_a")) }
        val b = async { uploadCoordinator.uploadRoom(config("side_b")) }
        advanceUntilIdle()
        a.await(); b.await()

        assertEquals(2, maxActive)
    }
}

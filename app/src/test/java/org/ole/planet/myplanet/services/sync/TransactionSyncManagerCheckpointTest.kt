package org.ole.planet.myplanet.services.sync

import android.content.SharedPreferences
import com.google.gson.JsonObject
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject as KJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.data.api.ApiInterface
import org.ole.planet.myplanet.model.ApkLog
import org.ole.planet.myplanet.repository.ActivitiesRepository
import org.ole.planet.myplanet.repository.ChatSyncWriter
import org.ole.planet.myplanet.repository.CoursesRepository
import org.ole.planet.myplanet.repository.DiagnosticsRepository
import org.ole.planet.myplanet.repository.EventsSyncWriter
import org.ole.planet.myplanet.repository.FeedbackSyncWriter
import org.ole.planet.myplanet.repository.HealthRepository
import org.ole.planet.myplanet.repository.NotificationsRepository
import org.ole.planet.myplanet.repository.ProgressRepository
import org.ole.planet.myplanet.repository.RatingsRepository
import org.ole.planet.myplanet.repository.SubmissionsRepository
import org.ole.planet.myplanet.repository.SurveysRepository
import org.ole.planet.myplanet.repository.TagsRepository
import org.ole.planet.myplanet.repository.TeamsSyncRepository
import org.ole.planet.myplanet.repository.UserRepository
import org.ole.planet.myplanet.repository.UserSyncRepository
import org.ole.planet.myplanet.repository.VoicesRepository
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.SyncTimeLogger
import org.ole.planet.myplanet.utils.TestTimeProvider
import org.ole.planet.myplanet.utils.UrlUtils
import org.robolectric.RobolectricTestRunner
import retrofit2.Response

/**
 * Covers the checkpoint/cancellation behaviour added to [TransactionSyncManager.syncDb] for
 * background heavy-table sync (see the resume/interrupt handling in `HeavyTableSyncWorker`).
 * Robolectric supplies working `android.util.Log`/`SystemClock` shadows that syncDb relies on.
 */
@RunWith(RobolectricTestRunner::class)
class TransactionSyncManagerCheckpointTest {

    private lateinit var transactionSyncManager: TransactionSyncManager
    private val apiInterface: ApiInterface = mockk()
    private val sharedPrefManager: SharedPrefManager = mockk()
    private val ratingsRepository: RatingsRepository = mockk()
    private val prefs: SharedPreferences = mockk()
    private val editor: SharedPreferences.Editor = mockk()
    private val putValues = mutableListOf<Int>()
    private val diagnosticsRepository: DiagnosticsRepository = mockk()
    private val loggedTypes = mutableListOf<String>()
    private val loggedErrors = mutableListOf<String>()

    // Plain Dispatchers.Unconfined + runBlocking (no TestDispatcher/runTest): syncDb only needs
    // its withContext(io) to run inline, and this avoids runTest's uncaught-exception detector
    // flagging the CancellationException/RuntimeException these tests deliberately drive.
    private val dispatcherProvider: DispatcherProvider = mockk()

    private val putStrings = mutableMapOf<String, String?>()

    private fun rowsResponse(count: Int): Response<KJsonObject> = idsResponse((0 until count).map { "rating_$it" })

    private fun idsResponse(ids: List<String>): Response<KJsonObject> {
        val body = buildJsonObject {
            putJsonArray("rows") {
                ids.forEach { id ->
                    add(buildJsonObject {
                        put("id", id)
                        put("doc", buildJsonObject { put("_id", id) })
                    })
                }
            }
        }
        val response = mockk<Response<KJsonObject>>()
        every { response.isSuccessful } returns true
        every { response.body() } returns body
        every { response.code() } returns 200
        return response
    }

    private fun errorResponse(code: Int): Response<KJsonObject> {
        val response = mockk<Response<KJsonObject>>()
        every { response.isSuccessful } returns false
        every { response.body() } returns null
        every { response.code() } returns code
        return response
    }

    @Before
    fun setup() {
        mockkObject(UrlUtils)
        every { UrlUtils.getUrl() } returns "http://mockurl"
        every { UrlUtils.header } returns "Basic mockHeader"

        val mockSyncTimeLogger = mockk<SyncTimeLogger>(relaxed = true)
        every { mockSyncTimeLogger.logApiCall(any(), any(), any(), any()) } returns Unit
        every { mockSyncTimeLogger.logDbOperation(any(), any(), any(), any()) } returns Unit
        every { mockSyncTimeLogger.logDetail(any(), any()) } returns Unit

        every { dispatcherProvider.io } returns Dispatchers.Unconfined
        every { dispatcherProvider.main } returns Dispatchers.Unconfined

        every { sharedPrefManager.rawPreferences } returns prefs
        every { prefs.getInt(any(), any()) } returns 0
        every { prefs.getString(any(), any()) } returns null
        every { prefs.edit() } returns editor
        every { editor.putInt(any(), capture(putValues)) } returns editor
        every { editor.putString(any(), any()) } answers {
            putStrings[firstArg()] = secondArg()
            editor
        }
        every { editor.remove(any()) } returns editor
        every { editor.apply() } returns Unit
        coEvery {
            diagnosticsRepository.saveLogToRoom(capture(loggedTypes), capture(loggedErrors), any())
        } returns true

        transactionSyncManager = TransactionSyncManager(
            apiInterface,
            mockk(relaxed = true),
            mockk<VoicesRepository>(relaxed = true),
            mockk<ChatSyncWriter>(relaxed = true),
            mockk<FeedbackSyncWriter>(relaxed = true),
            sharedPrefManager,
            mockk<UserRepository>(relaxed = true),
            mockk<UserSyncRepository>(relaxed = true),
            mockk<ActivitiesRepository>(relaxed = true),
            mockk<Lazy<TeamsSyncRepository>>(relaxed = true),
            mockk<NotificationsRepository>(relaxed = true),
            mockk<TagsRepository>(relaxed = true),
            ratingsRepository,
            mockk<SubmissionsRepository>(relaxed = true),
            mockk<CoursesRepository>(relaxed = true),
            mockk<EventsSyncWriter>(relaxed = true),
            mockk<HealthRepository>(relaxed = true),
            mockk<ProgressRepository>(relaxed = true),
            mockk<SurveysRepository>(relaxed = true),
            dispatcherProvider,
            mockk<org.ole.planet.myplanet.services.UserSessionManager>(relaxed = true),
            mockSyncTimeLogger,
            diagnosticsRepository,
            TestTimeProvider(1234L)
        )
    }

    @After
    fun tearDown() {
        unmockkObject(UrlUtils)
    }

    @Test
    fun `checkpoint persists the committed batch boundary`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returnsMany
            listOf(rowsResponse(20), rowsResponse(0))
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } returns Unit

        val total = transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(20, total)
        // The post-commit write persists skip=20, proving progress is checkpointed
        // only after the batch actually lands.
        assertTrue("expected a checkpoint at the committed boundary 20", putValues.contains(20))
    }

    // runBlocking (not runTest) so the RuntimeException that syncDb catches internally isn't
    // re-flagged by runTest's uncaught-exception detection as it unwinds the withContext child.
    @Test
    fun `checkpoint does not advance past a batch that failed to commit`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns rowsResponse(20)
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } throws RuntimeException("insert boom")

        val total = transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(TransactionSyncManager.SYNC_FAILED, total)
        // Only the pre-batch skip=0 should have been written; the fetched-but-uncommitted
        // page must not move the checkpoint to 20.
        assertTrue(putValues.contains(0))
        assertFalse("checkpoint must not advance for an uncommitted batch", putValues.contains(20))
    }

    @Test
    fun `server error is reported as a failure rather than an empty table`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns errorResponse(500)

        val total = transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(TransactionSyncManager.SYNC_FAILED, total)
    }

    @Test
    fun `missing table on the server is treated as empty`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns errorResponse(404)

        val total = transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(0, total)
    }

    // runBlocking (not runTest) so throwing/rethrowing a CancellationException across the
    // withContext boundary isn't misread by runTest's uncaught-exception detection.
    @Test
    fun `cancellation propagates instead of being swallowed`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } throws
            CancellationException("worker stopped")

        try {
            transactionSyncManager.syncDb("ratings", useCheckpoint = true)
            fail("expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected: the generic catch(Exception) must not swallow cancellation
        }
    }

    @Test
    fun `server error failure is recorded with its status and position`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returnsMany
            listOf(rowsResponse(20), errorResponse(503))
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } returns Unit

        val total = transactionSyncManager.syncDb("ratings")

        assertEquals(TransactionSyncManager.SYNC_FAILED, total)
        assertEquals(listOf(ApkLog.ERROR_TYPE_SYNC_TABLE), loggedTypes)
        val detail = loggedErrors.single()
        assertTrue(detail, detail.contains("'ratings'"))
        assertTrue(detail, detail.contains("(full sync)"))
        assertTrue(detail, detail.contains("Cause: HTTP 503"))
        assertTrue(detail, detail.contains("At: batch 2 (skip=20, pageSize=20)"))
        assertTrue(detail, detail.contains("Docs synced before failure: 20"))
    }

    @Test
    fun `exception failure is recorded with its type and message`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns rowsResponse(20)
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } throws RuntimeException("insert boom")

        val total = transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(TransactionSyncManager.SYNC_FAILED, total)
        val detail = loggedErrors.single()
        assertTrue(detail, detail.contains("(background heavy-table sync)"))
        assertTrue(detail, detail.contains("Cause: RuntimeException: insert boom"))
        assertTrue(detail, detail.contains("At: batch 1 (skip=0, pageSize=20)"))
    }

    @Test
    fun `missing table and successful pull record nothing`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returnsMany
            listOf(errorResponse(404), rowsResponse(5))
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } returns Unit

        transactionSyncManager.syncDb("ratings")
        transactionSyncManager.syncDb("ratings")

        assertTrue(loggedErrors.isEmpty())
    }

    @Test
    fun `tablet_users and notifications are pulled in pages of 200`() = runBlocking {
        val urls = mutableListOf<String>()
        coEvery { apiInterface.postDoc(any(), any(), capture(urls), any()) } returns rowsResponse(0)

        transactionSyncManager.syncDb("tablet_users")
        transactionSyncManager.syncDb("notifications")

        assertEquals(2, urls.size)
        urls.forEach { assertTrue(it, it.contains("limit=200&")) }
    }

    @Test
    fun `a checkpoint saved before startkey paging resumes from its offset`() = runBlocking {
        val urls = mutableListOf<String>()
        every { prefs.getInt("heavy_sync_skip_notifications", 0) } returns 400
        coEvery { apiInterface.postDoc(any(), any(), capture(urls), any()) } returns rowsResponse(0)

        transactionSyncManager.syncDb("notifications", useCheckpoint = true)

        assertTrue(urls.single(), urls.single().contains("skip=400"))
    }

    @Test
    fun `a checkpointed full-sync table failure is not labelled as background sync`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns errorResponse(503)

        transactionSyncManager.syncDb("notifications", useCheckpoint = true)

        assertTrue(loggedErrors.single(), loggedErrors.single().contains("(full sync)"))
    }

    @Test
    fun `clearCheckpoint removes the table's saved page`() {
        transactionSyncManager.clearCheckpoint("tablet_users")

        verify { editor.remove("heavy_sync_skip_tablet_users") }
        verify { editor.remove("heavy_sync_skip_after_tablet_users") }
    }

    @Test
    fun `pages after the first start from the last pulled id instead of an offset`() = runBlocking {
        val urls = mutableListOf<String>()
        val firstPage = (0 until 20).map { "rating_%02d".format(it) }
        coEvery { apiInterface.postDoc(any(), any(), capture(urls), any()) } returnsMany
            listOf(idsResponse(firstPage), idsResponse(listOf("rating_19")))
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } returns Unit

        transactionSyncManager.syncDb("ratings")

        assertTrue(urls[0], urls[0].contains("limit=20&skip=0"))
        // startkey is inclusive, so the page asks for one row more and must not fall back to skip
        assertTrue(urls[1], urls[1].contains("limit=21&startkey=%22rating_19%22"))
        assertFalse(urls[1], urls[1].contains("skip="))
    }

    @Test
    fun `the already-pulled start row is not inserted again`() = runBlocking {
        val inserted = mutableListOf<List<JsonObject>>()
        val firstPage = (0 until 20).map { "rating_%02d".format(it) }
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returnsMany
            listOf(idsResponse(firstPage), idsResponse(listOf("rating_19", "rating_20", "rating_21")))
        coEvery { ratingsRepository.insertRatingsFromSync(capture(inserted)) } returns Unit

        val total = transactionSyncManager.syncDb("ratings")

        assertEquals(22, total)
        assertEquals(listOf("rating_20", "rating_21"), inserted[1].map { it.get("_id").asString })
    }

    @Test
    fun `a page whose start row was deleted keeps every row it returns`() = runBlocking {
        val inserted = mutableListOf<List<JsonObject>>()
        val firstPage = (0 until 20).map { "rating_%02d".format(it) }
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returnsMany
            listOf(idsResponse(firstPage), idsResponse(listOf("rating_20", "rating_21")))
        coEvery { ratingsRepository.insertRatingsFromSync(capture(inserted)) } returns Unit

        transactionSyncManager.syncDb("ratings")

        assertEquals(listOf("rating_20", "rating_21"), inserted[1].map { it.get("_id").asString })
    }

    @Test
    fun `the checkpoint records the last pulled id`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returnsMany
            listOf(rowsResponse(20), errorResponse(503))
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } returns Unit

        transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals("rating_19", putStrings["heavy_sync_skip_after_ratings"])
    }

    @Test
    fun `a checkpointed pull resumes after the saved id`() = runBlocking {
        val urls = mutableListOf<String>()
        every { prefs.getInt("heavy_sync_skip_notifications", 0) } returns 400
        every { prefs.getString("heavy_sync_skip_after_notifications", null) } returns "notif 399"
        coEvery { apiInterface.postDoc(any(), any(), capture(urls), any()) } returns rowsResponse(0)

        transactionSyncManager.syncDb("notifications", useCheckpoint = true)

        assertTrue(urls.single(), urls.single().contains("limit=201&startkey=%22notif%20399%22"))
    }

    @Test
    fun `a completed checkpointed pull clears the saved id`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns rowsResponse(5)
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } returns Unit

        transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        verify { editor.remove("heavy_sync_skip_after_ratings") }
    }
}

package org.ole.planet.myplanet.services.sync

import android.content.SharedPreferences
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.coVerify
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
    private val puts = mutableListOf<Pair<String, String?>>()
    private val stored = mutableMapOf<String, String?>()
    private val diagnosticsRepository: DiagnosticsRepository = mockk()
    private val loggedTypes = mutableListOf<String>()
    private val loggedErrors = mutableListOf<String>()

    // Plain Dispatchers.Unconfined + runBlocking (no TestDispatcher/runTest): syncDb only needs
    // its withContext(io) to run inline, and this avoids runTest's uncaught-exception detector
    // flagging the CancellationException/RuntimeException these tests deliberately drive.
    private val dispatcherProvider: DispatcherProvider = mockk()

    private fun rowsResponse(count: Int, first: Int = 0): Response<KJsonObject> =
        okResponse(buildJsonObject {
            putJsonArray("rows") {
                for (i in first until first + count) {
                    add(buildJsonObject {
                        put("id", "rating_$i")
                        put("doc", buildJsonObject { put("_id", "rating_$i") })
                    })
                }
            }
        })

    private fun changesResponse(live: List<String>, deleted: List<String>, lastSeq: String): Response<KJsonObject> =
        okResponse(buildJsonObject {
            putJsonArray("results") {
                live.forEach { id ->
                    add(buildJsonObject {
                        put("id", id)
                        put("doc", buildJsonObject { put("_id", id) })
                    })
                }
                deleted.forEach { id ->
                    add(buildJsonObject {
                        put("id", id)
                        put("deleted", true)
                        put("doc", buildJsonObject { put("_id", id); put("_deleted", true) })
                    })
                }
            }
            put("last_seq", lastSeq)
        })

    private fun okResponse(body: KJsonObject): Response<KJsonObject> {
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
        every { prefs.getString(any(), any()) } answers { stored[firstArg()] ?: secondArg() }
        every { prefs.edit() } returns editor
        every { editor.putString(any(), any()) } answers {
            puts.add(firstArg<String>() to secondArg<String?>())
            stored[firstArg()] = secondArg()
            editor
        }
        every { editor.remove(any()) } answers {
            stored.remove(firstArg<String>())
            editor
        }
        every { editor.apply() } returns Unit
        coEvery { apiInterface.getJsonObject(any(), any()) } returns
            okResponse(buildJsonObject { put("update_seq", "seq-0") })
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
        assertTrue(puts.toString(), puts.contains("heavy_sync_last_id_ratings" to "rating_19"))
    }

    @Test
    fun `the next page starts at the last id and drops the repeated row`() = runBlocking {
        val urls = mutableListOf<String>()
        val inserted = mutableListOf<Int>()
        coEvery { apiInterface.postDoc(any(), any(), capture(urls), any()) } returnsMany
            listOf(rowsResponse(20), rowsResponse(5, first = 19))
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } answers { inserted.add(firstArg<List<*>>().size) }

        val total = transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(24, total)
        assertEquals(listOf(20, 4), inserted)
        assertFalse(urls[0], urls[0].contains("startkey"))
        assertTrue(urls[1], urls[1].contains("startkey=%22rating_19%22"))
        assertFalse(urls[1], urls[1].contains("skip="))
    }

    @Test
    fun `a finished first pull of a heavy table hands over to the changes feed`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns rowsResponse(5)
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } returns Unit

        transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        // The cursor is the database's state from before the first page, not after the last
        assertTrue(puts.toString(), puts.contains("heavy_sync_since_ratings" to "seq-0"))
        verify { editor.remove("heavy_sync_last_id_ratings") }
        verify { editor.remove("heavy_sync_snapshot_ratings") }
    }

    @Test
    fun `a heavy table with a cursor pulls only changes and drops deleted docs`() = runBlocking {
        val urls = mutableListOf<String>()
        stored["heavy_sync_source_ratings"] = "http://mockurl"
        stored["heavy_sync_since_ratings"] = "seq-5"
        coEvery { apiInterface.postDoc(any(), any(), capture(urls), any()) } returns
            changesResponse(live = listOf("rating_a"), deleted = listOf("rating_gone"), lastSeq = "seq-6")
        val inserted = mutableListOf<Int>()
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } answers { inserted.add(firstArg<List<*>>().size) }
        coEvery { ratingsRepository.deleteRatingsFromSync(any()) } returns Unit

        val total = transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(1, total)
        assertTrue(urls.single(), urls.single().contains("/ratings/_changes?") && urls.single().contains("since=seq-5"))
        assertEquals(listOf(1), inserted)
        coVerify { ratingsRepository.deleteRatingsFromSync(listOf("rating_gone")) }
        assertTrue(puts.toString(), puts.contains("heavy_sync_since_ratings" to "seq-6"))
        coVerify(exactly = 0) { apiInterface.getJsonObject(any(), any()) }
    }

    @Test
    fun `clearing local data during a full pull stops it without saving a position`() = runBlocking {
        val urls = mutableListOf<String>()
        coEvery { apiInterface.postDoc(any(), any(), capture(urls), any()) } returns rowsResponse(20)
        // What clearAllData does to the preferences while the page is being written
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } answers { stored.clear() }

        transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(1, urls.size)
        assertTrue(stored.toString(), stored.isEmpty())
    }

    @Test
    fun `clearing local data during a changes pull leaves no cursor behind`() = runBlocking {
        stored["heavy_sync_source_ratings"] = "http://mockurl"
        stored["heavy_sync_since_ratings"] = "seq-5"
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns
            changesResponse(live = listOf("rating_a"), deleted = emptyList(), lastSeq = "seq-6")
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } answers { stored.clear() }

        transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertTrue(stored.toString(), stored.isEmpty())
    }

    @Test
    fun `a heavy pull resumed without its snapshot starts again from the first page`() = runBlocking {
        val urls = mutableListOf<String>()
        stored["heavy_sync_source_ratings"] = "http://mockurl"
        stored["heavy_sync_last_id_ratings"] = "rating_9"
        coEvery { apiInterface.postDoc(any(), any(), capture(urls), any()) } returns rowsResponse(5)
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } returns Unit

        transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertFalse(urls.single(), urls.single().contains("startkey"))
        assertEquals("seq-0", stored["heavy_sync_since_ratings"])
    }

    @Test
    fun `positions saved against another server start the table over`() = runBlocking {
        val urls = mutableListOf<String>()
        stored["heavy_sync_source_ratings"] = "https://clone.example"
        stored["heavy_sync_since_ratings"] = "clone-seq"
        coEvery { apiInterface.postDoc(any(), any(), capture(urls), any()) } returns rowsResponse(5)
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } returns Unit

        transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertTrue(urls.single(), urls.single().contains("/ratings/_all_docs?"))
        assertEquals("http://mockurl", stored["heavy_sync_source_ratings"])
        assertEquals("seq-0", stored["heavy_sync_since_ratings"])
    }

    @Test
    fun `a heavy table that disappears mid-pull is not handed over as complete`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returnsMany
            listOf(rowsResponse(20), errorResponse(404))
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } returns Unit

        val total = transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(TransactionSyncManager.SYNC_FAILED, total)
        assertEquals("rating_19", stored["heavy_sync_last_id_ratings"])
        assertFalse(stored.toString(), stored.containsKey("heavy_sync_since_ratings"))
    }

    @Test
    fun `a full-sync table never saves a changes cursor`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns rowsResponse(5)

        transactionSyncManager.syncDb("notifications", useCheckpoint = true)

        assertTrue(puts.toString(), puts.none { it.first.startsWith("heavy_sync_since_") })
        coVerify(exactly = 0) { apiInterface.getJsonObject(any(), any()) }
    }

    // runBlocking (not runTest) so the RuntimeException that syncDb catches internally isn't
    // re-flagged by runTest's uncaught-exception detection as it unwinds the withContext child.
    @Test
    fun `checkpoint does not advance past a batch that failed to commit`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns rowsResponse(20)
        coEvery { ratingsRepository.insertRatingsFromSync(any()) } throws RuntimeException("insert boom")

        val total = transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(TransactionSyncManager.SYNC_FAILED, total)
        assertTrue("checkpoint must not advance for an uncommitted batch", puts.none { it.first == "heavy_sync_last_id_ratings" })
    }

    @Test
    fun `server error is reported as a failure rather than an empty table`() = runBlocking {
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns errorResponse(500)

        val total = transactionSyncManager.syncDb("ratings", useCheckpoint = true)

        assertEquals(TransactionSyncManager.SYNC_FAILED, total)
    }

    @Test
    fun `missing table on the server is treated as empty`() = runBlocking {
        coEvery { apiInterface.getJsonObject(any(), any()) } returns errorResponse(404)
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
        assertTrue(detail, detail.contains("At: batch 2 (after=rating_19, pageSize=20)"))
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
        assertTrue(detail, detail.contains("At: batch 1 (after=start, pageSize=20)"))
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
        urls.forEach { assertTrue(it, it.contains("limit=200")) }
    }

    @Test
    fun `a checkpointed pull resumes from the saved page`() = runBlocking {
        val urls = mutableListOf<String>()
        stored["heavy_sync_last_id_notifications"] = "notification_399"
        coEvery { apiInterface.postDoc(any(), any(), capture(urls), any()) } returns rowsResponse(0)

        transactionSyncManager.syncDb("notifications", useCheckpoint = true)

        assertTrue(urls.single(), urls.single().contains("startkey=%22notification_399%22"))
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

        verify { editor.remove("heavy_sync_last_id_tablet_users") }
    }
}

package org.ole.planet.myplanet.services.upload

import androidx.room.withTransaction
import dagger.Lazy
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.ole.planet.myplanet.data.room.AppDatabase
import org.ole.planet.myplanet.model.ApkLog
import org.ole.planet.myplanet.model.CourseActivity
import org.ole.planet.myplanet.model.NewsLog
import org.ole.planet.myplanet.model.Rating
import org.ole.planet.myplanet.model.ResourceActivity
import org.ole.planet.myplanet.model.SearchActivity
import org.ole.planet.myplanet.repository.ActivitiesRepository
import org.ole.planet.myplanet.repository.ApkLogUpload
import org.ole.planet.myplanet.repository.DiagnosticsRepository
import org.ole.planet.myplanet.repository.ProgressRepository
import org.ole.planet.myplanet.repository.SubmissionsRepository
import org.ole.planet.myplanet.repository.SurveysRepository
import org.ole.planet.myplanet.repository.TeamsSyncRepository
import org.ole.planet.myplanet.repository.UploadedItemResult
import org.ole.planet.myplanet.repository.VoicesRepository
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.NetworkUtils
import org.ole.planet.myplanet.utils.VersionUtils

class UploadConfigsTest {
    private val activitiesRepository: ActivitiesRepository = mockk(relaxed = true)
    private val voicesRepository: VoicesRepository = mockk(relaxed = true)
    private val diagnosticsRepository: DiagnosticsRepository = mockk(relaxed = true)
    private val sharedPrefManager: SharedPrefManager = mockk(relaxed = true)
    private val submissionsRepository: SubmissionsRepository = mockk(relaxed = true)
    private val surveysRepository: SurveysRepository = mockk(relaxed = true)
    private val progressRepository: ProgressRepository = mockk(relaxed = true)
    private val appDatabase: AppDatabase = mockk(relaxed = true)
    private lateinit var uploadConfigs: UploadConfigs

    companion object {
        @JvmStatic
        @BeforeClass
        fun setupClass() {
            mockkObject(VersionUtils)
            mockkObject(NetworkUtils)
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() {
            unmockkObject(VersionUtils)
            unmockkObject(NetworkUtils)
        }
    }

    @Before
    fun setup() {
        clearAllMocks()

        every { VersionUtils.getAndroidId(any()) } returns "test-android-id"
        every { NetworkUtils.getDeviceName() } returns "test-device-name"
        every { NetworkUtils.getUniqueIdentifier() } returns "test-unique-id"

        every { sharedPrefManager.getCustomDeviceName() } returns "test-custom-device"

        mockkStatic("androidx.room.RoomDatabaseKt")
        val transactionBlock = slot<suspend () -> Any?>()
        coEvery { appDatabase.withTransaction(capture(transactionBlock)) } coAnswers {
            transactionBlock.captured.invoke()
        }

        uploadConfigs = UploadConfigs(
            context = mockk(relaxed = true),
            appDatabase = appDatabase,
            voicesRepository = voicesRepository,
            submissionsRepository = submissionsRepository,
            activitiesRepository = activitiesRepository,
            teamsSyncRepository = mockk<Lazy<TeamsSyncRepository>>(relaxed = true),
            sharedPrefManager = sharedPrefManager,
            userRepository = mockk(relaxed = true),
            surveysRepository = surveysRepository,
            feedbackRepository = mockk(relaxed = true),
            ratingsRepository = mockk(relaxed = true),
            eventsRepository = mockk(relaxed = true),
            resourcesRepository = mockk(relaxed = true),
            diagnosticsRepository = diagnosticsRepository,
            progressRepository = progressRepository
        )
    }

    @After
    fun tearDown() {
        unmockkStatic("androidx.room.RoomDatabaseKt")
        clearAllMocks()
    }

    @Test
    fun `configs prone to duplicate creates use client doc ids`() {
        assertTrue(uploadConfigs.CourseProgress.clientDocId)
        assertTrue(uploadConfigs.TeamActivities.clientDocId)
        assertTrue(uploadConfigs.Rating.clientDocId)
        assertTrue(uploadConfigs.Submissions.clientDocId)
        assertTrue(uploadConfigs.ExamResults.clientDocId)
        assertFalse(uploadConfigs.Feedback.clientDocId)
    }

    @Test
    fun `SearchActivity config fetches pending Room rows from DAO`() = runTest {
        val pending = listOf(SearchActivity(id = "local-1", text = "math"))
        coEvery { activitiesRepository.getPendingSearchActivityUploads() } returns pending

        val result = uploadConfigs.SearchActivity.fetchPendingItems()

        assertEquals(pending, result)
    }

    @Test
    fun `SearchActivity config marks successful uploads with remote id and rev`() = runTest {
        val result = UploadedItemResult(
            localId = "local-1",
            remoteId = "remote-1",
            remoteRev = "1-rev",
            response = mockk(relaxed = true)
        )
        coEvery {
            activitiesRepository.markSearchActivityUploaded(localId = "local-1", remoteId = "remote-1", rev = "1-rev")
        } returns true

        val failures = uploadConfigs.SearchActivity.markUploaded(listOf(result))

        assertTrue(failures.isEmpty())
        coVerify {
            activitiesRepository.markSearchActivityUploaded(localId = "local-1", remoteId = "remote-1", rev = "1-rev")
        }
    }

    @Test
    fun `SearchActivity config reports rows that cannot be marked uploaded`() = runTest {
        val result = UploadedItemResult(
            localId = "missing-local",
            remoteId = "remote-1",
            remoteRev = "1-rev",
            response = mockk(relaxed = true)
        )
        coEvery {
            activitiesRepository.markSearchActivityUploaded(localId = "missing-local", remoteId = "remote-1", rev = "1-rev")
        } returns false

        val failures = uploadConfigs.SearchActivity.markUploaded(listOf(result))

        assertEquals(listOf(result), failures)
    }

    @Test
    fun `CourseActivities config fetches pending Room rows from DAO`() = runTest {
        val pending = listOf(CourseActivity().apply { id = "course-local-1" })
        coEvery { activitiesRepository.getPendingCourseActivityUploads() } returns pending

        val result = uploadConfigs.CourseActivities.fetchPendingItems()

        assertEquals(pending, result)
    }

    @Test
    fun `CourseActivities config marks successful uploads with remote id and rev`() = runTest {
        val result = UploadedItemResult(
            localId = "course-local-1",
            remoteId = "course-remote-1",
            remoteRev = "1-rev",
            response = mockk(relaxed = true)
        )
        coEvery {
            activitiesRepository.markCourseActivityUploaded(
                localId = "course-local-1",
                remoteId = "course-remote-1",
                rev = "1-rev"
            )
        } returns true

        val failures = uploadConfigs.CourseActivities.markUploaded(listOf(result))

        assertTrue(failures.isEmpty())
        coVerify {
            activitiesRepository.markCourseActivityUploaded(
                localId = "course-local-1",
                remoteId = "course-remote-1",
                rev = "1-rev"
            )
        }
    }
    @Test
    fun `ResourceActivities config fetches pending Room rows from DAO`() = runTest {
        val pending = listOf(ResourceActivity().apply { id = "resource-local-1" })
        coEvery { activitiesRepository.getPendingResourceActivityUploads() } returns pending

        val result = uploadConfigs.ResourceActivities.fetchPendingItems()

        assertEquals(pending, result)
    }

    @Test
    fun `ResourceActivitiesSync config fetches pending sync Room rows from DAO`() = runTest {
        val pending = listOf(ResourceActivity().apply { id = "resource-sync-local-1"; type = "sync" })
        coEvery { activitiesRepository.getPendingResourceActivitySyncUploads() } returns pending

        val result = uploadConfigs.ResourceActivitiesSync.fetchPendingItems()

        assertEquals(pending, result)
    }

    @Test
    fun `NewsActivities config fetches pending Room rows from DAO`() = runTest {
        val pending = listOf(NewsLog().apply { id = "news-local-1" })
        coEvery { voicesRepository.getPendingNewsLogUploads() } returns pending

        val result = uploadConfigs.NewsActivities.fetchPendingItems()

        assertEquals(pending, result)
    }

    @Test
    fun `NewsActivities serializer includes customDeviceName`() = runTest {
        val newsLog = NewsLog().apply { userId = "user1"; type = "news"; time = 100L }
        val serializer = uploadConfigs.NewsActivities.serializer as PayloadSerializer.Simple
        val json = serializer.serialize(newsLog)

        assertEquals("user1", json.get("user").asString)
        assertEquals("test-custom-device", json.get("customDeviceName").asString)
    }

    @Test
    fun `SearchActivity serializer includes androidId and customDeviceName`() = runTest {
        val search = SearchActivity(id = "s1", text = "query")
        val serializer = uploadConfigs.SearchActivity.serializer as PayloadSerializer.Simple
        val json = serializer.serialize(search)

        assertEquals("query", json.get("text").asString)
        assertEquals("test-android-id", json.get("androidId").asString)
        assertEquals("test-custom-device", json.get("customDeviceName").asString)
    }

    @Test
    fun `Rating serializer includes customDeviceName`() = runTest {
        val rating = Rating().apply { rate = 5; user = "{}" }
        val serializer = uploadConfigs.Rating.serializer as PayloadSerializer.Simple
        val json = serializer.serialize(rating)

        assertEquals(5, json.get("rate").asInt)
        assertEquals("test-custom-device", json.get("customDeviceName").asString)
    }

    @Test
    fun `customDeviceName resolves dynamically when sharedPrefManager value changes`() = runTest {
        val newsLog = NewsLog().apply { userId = "user1"; type = "news"; time = 100L }
        val serializer = uploadConfigs.NewsActivities.serializer as PayloadSerializer.Simple

        val json1 = serializer.serialize(newsLog)
        assertEquals("test-custom-device", json1.get("customDeviceName").asString)

        every { sharedPrefManager.getCustomDeviceName() } returns "updated-custom-device"

        val json2 = serializer.serialize(newsLog)
        assertEquals("updated-custom-device", json2.get("customDeviceName").asString)
    }

    @Test
    fun `CrashLog config fetches pending Room rows from DAO`() = runTest {
        val pending = listOf(ApkLog().apply { id = "log-local-1" })
        coEvery { diagnosticsRepository.getPendingApkLogs() } returns pending

        val result = uploadConfigs.CrashLog.fetchPendingItems()

        assertEquals(pending, result)
    }

    @Test
    fun `CrashLog config marks successful uploads using single batched call`() = runTest {
        val result1 = UploadedItemResult(
            localId = "log-local-1",
            remoteId = "log-remote-1",
            remoteRev = "1-rev",
            response = mockk(relaxed = true)
        )
        val result2 = UploadedItemResult(
            localId = "log-local-2",
            remoteId = "log-remote-2",
            remoteRev = "2-rev",
            response = mockk(relaxed = true)
        )

        val expectedUpdates = listOf(
            ApkLogUpload("log-local-1", "1-rev"),
            ApkLogUpload("log-local-2", "2-rev")
        )
        coEvery { diagnosticsRepository.markApkLogsUploaded(expectedUpdates) } returns emptySet()

        val failures = uploadConfigs.CrashLog.markUploaded(listOf(result1, result2))

        assertTrue(failures.isEmpty())
        coVerify(exactly = 1) { diagnosticsRepository.markApkLogsUploaded(expectedUpdates) }
    }

    @Test
    fun `CrashLog config returns failed item results when diagnosticsRepository reports unapplied ids`() = runTest {
        val result1 = UploadedItemResult(
            localId = "log-local-1",
            remoteId = "log-remote-1",
            remoteRev = "1-rev",
            response = mockk(relaxed = true)
        )
        val result2 = UploadedItemResult(
            localId = "log-local-2",
            remoteId = "log-remote-2",
            remoteRev = "2-rev",
            response = mockk(relaxed = true)
        )

        val expectedUpdates = listOf(
            ApkLogUpload("log-local-1", "1-rev"),
            ApkLogUpload("log-local-2", "2-rev")
        )
        coEvery { diagnosticsRepository.markApkLogsUploaded(expectedUpdates) } returns setOf("log-local-2")

        val failures = uploadConfigs.CrashLog.markUploaded(listOf(result1, result2))

        assertEquals(listOf(result2), failures)
        coVerify(exactly = 1) { diagnosticsRepository.markApkLogsUploaded(expectedUpdates) }
    }

    @Test
    fun `AdoptedSurveys persistUploaded delegates to surveysRepository markExamsUploaded`() = runTest {
        val results = listOf(UploadedItemResult("exam-1", "remote-1", "rev-1", mockk(relaxed = true)))
        val expectedFailures = listOf(UploadedItemResult("exam-2", "remote-2", "rev-2", mockk(relaxed = true)))
        coEvery { surveysRepository.markExamsUploaded(results) } returns expectedFailures

        val failures = uploadConfigs.AdoptedSurveys.persistUploaded(mockk(relaxed = true), results)

        assertEquals(expectedFailures, failures)
        coVerify(exactly = 1) { surveysRepository.markExamsUploaded(results) }
    }

    @Test
    fun `Submissions persistUploaded delegates to submissionsRepository markSubmissionsUploaded`() = runTest {
        val results = listOf(UploadedItemResult("sub-1", "remote-1", "rev-1", mockk(relaxed = true)))
        val expectedFailures = listOf(UploadedItemResult("sub-2", "remote-2", "rev-2", mockk(relaxed = true)))
        coEvery { submissionsRepository.markSubmissionsUploaded(results) } returns expectedFailures

        val failures = uploadConfigs.Submissions.persistUploaded(mockk(relaxed = true), results)

        assertEquals(expectedFailures, failures)
        coVerify(exactly = 1) { submissionsRepository.markSubmissionsUploaded(results) }
    }

    @Test
    fun `ExamResults persistUploaded delegates to submissionsRepository markSubmissionsUploaded`() = runTest {
        val results = listOf(UploadedItemResult("sub-1", "remote-1", "rev-1", mockk(relaxed = true)))
        val expectedFailures = listOf(UploadedItemResult("sub-2", "remote-2", "rev-2", mockk(relaxed = true)))
        coEvery { submissionsRepository.markSubmissionsUploaded(results) } returns expectedFailures

        val failures = uploadConfigs.ExamResults.persistUploaded(mockk(relaxed = true), results)

        assertEquals(expectedFailures, failures)
        coVerify(exactly = 1) { submissionsRepository.markSubmissionsUploaded(results) }
    }

    @Test
    fun `CourseProgress markUploaded runs inside a single withTransaction and returns only the failed results`() = runTest {
        val uploaded = UploadedItemResult("progress-1", "remote-1", "1-rev", mockk(relaxed = true))
        val failed = UploadedItemResult("progress-2", "remote-2", "2-rev", mockk(relaxed = true))
        coEvery {
            progressRepository.markCourseProgressUploaded("progress-1", "remote-1", "1-rev")
        } returns true
        coEvery {
            progressRepository.markCourseProgressUploaded("progress-2", "remote-2", "2-rev")
        } returns false

        val failures = uploadConfigs.CourseProgress.markUploaded(listOf(uploaded, failed))

        assertEquals(listOf(failed), failures)
        coVerify(exactly = 1) { appDatabase.withTransaction(any()) }
        coVerify(exactly = 1) { progressRepository.markCourseProgressUploaded("progress-1", "remote-1", "1-rev") }
        coVerify(exactly = 1) { progressRepository.markCourseProgressUploaded("progress-2", "remote-2", "2-rev") }
    }

}

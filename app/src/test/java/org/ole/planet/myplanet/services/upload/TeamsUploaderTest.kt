package org.ole.planet.myplanet.services.upload

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.unmockkObject
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.repository.TeamUploadData
import org.ole.planet.myplanet.repository.TeamsSyncRepository
import org.ole.planet.myplanet.repository.UploadRepository
import org.ole.planet.myplanet.services.retry.RetryQueue
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.TestDispatcherProvider
import org.ole.planet.myplanet.utils.UrlUtils
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class TeamsUploaderTest {

    private val context: Context = mockk(relaxed = true)
    private val teamsSyncRepository: Lazy<TeamsSyncRepository> = mockk(relaxed = true)
    private val uploadRepository: UploadRepository = mockk(relaxed = true)
    private val retryQueue: RetryQueue = mockk(relaxed = true)

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var teamsUploader: TeamsUploader

    @Before
    fun setup() {
        mockkStatic(Log::class)
        mockkStatic(Uri::class)
        every { Uri.encode(any()) } answers { firstArg() }
        mockkObject(FileUtils)
        every { FileUtils.getMimeType(any()) } returns "image/png"
        mockkObject(UrlUtils)
        every { UrlUtils.getUrl() } returns "http://mock.url"
        every { UrlUtils.header } returns "Basic mock-header"
        every { Log.d(any(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        teamsUploader = TeamsUploader(
            context,
            teamsSyncRepository,
            uploadRepository,
            retryQueue,
            TestDispatcherProvider(testDispatcher)
        )
    }

    @After
    fun tearDown() {
        unmockkAll()
        unmockkObject(UrlUtils)
    }

    @Test
    fun `uploadTeams handles bulk success`() = runTest(testDispatcher) {
        val mockTeam1 = TeamUploadData("team1", JsonObject(), false, null)
        val mockTeam2 = TeamUploadData("team2", JsonObject(), false, null)
        val mockTeam3 = TeamUploadData("team3", JsonObject(), true, null)
        val mockRepo = mockk<TeamsSyncRepository>(relaxed = true)
        every { teamsSyncRepository.get() } returns mockRepo
        coEvery { mockRepo.getTeamsForUpload() } returns listOf(mockTeam1, mockTeam2, mockTeam3)

        val bulkResponse = JsonArray().apply {
            add(JsonObject().apply { addProperty("id", "team1"); addProperty("rev", "rev1") })
            add(JsonObject().apply { addProperty("id", "team2"); addProperty("error", "conflict") })
            add(JsonObject().apply { addProperty("id", "team3"); addProperty("rev", "rev3") })
        }
        coEvery { uploadRepository.postUploadArray(any(), any()) } returns Response.success(bulkResponse)

        coEvery { retryQueue.queueFailedOperation(any(), any(), any(), any(), any(), any(), any()) } returns Unit
        coEvery { mockRepo.markTeamsUploaded(any()) } returns Unit
        coEvery { mockRepo.deleteLocalTeamRecords(any()) } returns Unit

        teamsUploader.uploadTeams()
        advanceUntilIdle()

        coVerify(exactly = 1) { uploadRepository.postUploadArray("http://mock.url/teams/_bulk_docs", any()) }
        coVerify(exactly = 1) { mockRepo.markTeamsUploaded(mapOf("team1" to "rev1")) }
        coVerify(exactly = 1) { mockRepo.deleteLocalTeamRecords(listOf("team3")) }
        coVerify(exactly = 0) { retryQueue.queueFailedOperation(uploadType = "MyTeam", error = any(), payload = any(), endpoint = "teams", httpMethod = "POST", dbId = "team2", modelClassName = "MyTeam") }
    }

    @Test
    fun `uploadTeams keys uploadedTeams by local team id when response id differs`() = runTest(testDispatcher) {
        val mockTeam = TeamUploadData("localTeam1", JsonObject(), false, null)
        val mockRepo = mockk<TeamsSyncRepository>(relaxed = true)
        every { teamsSyncRepository.get() } returns mockRepo
        coEvery { mockRepo.getTeamsForUpload() } returns listOf(mockTeam)

        val bulkResponse = JsonArray().apply {
            add(JsonObject().apply { addProperty("id", "serverGeneratedId1"); addProperty("rev", "rev1") })
        }
        coEvery { uploadRepository.postUploadArray(any(), any()) } returns Response.success(bulkResponse)
        coEvery { mockRepo.markTeamsUploaded(any()) } returns Unit

        teamsUploader.uploadTeams()
        advanceUntilIdle()

        coVerify(exactly = 1) { mockRepo.markTeamsUploaded(mapOf("localTeam1" to "rev1")) }
    }

    @Test
    fun `uploadTeams handles bulk network failure`() = runTest(testDispatcher) {
        val mockRepo = mockk<TeamsSyncRepository>(relaxed = true)
        every { teamsSyncRepository.get() } returns mockRepo

        val mockTeam = TeamUploadData("team1", JsonObject(), false, null)
        coEvery { mockRepo.getTeamsForUpload() } returns listOf(mockTeam)

        val errorBody = okhttp3.ResponseBody.create(null, "Error")
        coEvery { uploadRepository.postUploadArray(any(), any()) } returns Response.error(500, errorBody)
        coEvery { retryQueue.queueFailedOperation(any(), any(), any(), any(), any(), any(), any()) } returns Unit

        teamsUploader.uploadTeams()
        advanceUntilIdle()

        coVerify(exactly = 1) { uploadRepository.postUploadArray("http://mock.url/teams/_bulk_docs", any()) }
        coVerify(exactly = 1) { retryQueue.queueFailedOperation(uploadType = "MyTeam", error = any(), payload = any(), endpoint = "teams", httpMethod = "POST", dbId = "team1", modelClassName = "MyTeam") }
    }

    @Test
    fun `uploadTeams handles bulk exception`() = runTest(testDispatcher) {
        val mockRepo = mockk<TeamsSyncRepository>(relaxed = true)
        every { teamsSyncRepository.get() } returns mockRepo

        val mockTeam = TeamUploadData("team1", JsonObject(), false, null)
        coEvery { mockRepo.getTeamsForUpload() } returns listOf(mockTeam)

        coEvery { uploadRepository.postUploadArray(any(), any()) } throws IOException("Network down")
        coEvery { retryQueue.queueFailedOperation(any(), any(), any(), any(), any(), any(), any()) } returns Unit

        teamsUploader.uploadTeams()
        advanceUntilIdle()

        coVerify(exactly = 1) { uploadRepository.postUploadArray("http://mock.url/teams/_bulk_docs", any()) }
        coVerify(exactly = 1) { retryQueue.queueFailedOperation(uploadType = "MyTeam", error = any(), payload = any(), endpoint = "teams", httpMethod = "POST", dbId = "team1", modelClassName = "MyTeam") }
    }

    @Test
    fun `uploadTeamImageAttachment propagates CancellationException`() = runTest(testDispatcher) {
        val mockTeam = TeamUploadData("team1", JsonObject(), false, "image.png")
        val mockRepo = mockk<TeamsSyncRepository>(relaxed = true)
        every { teamsSyncRepository.get() } returns mockRepo
        coEvery { mockRepo.getTeamsForUpload() } returns listOf(mockTeam)

        val bulkResponse = JsonArray().apply {
            add(JsonObject().apply { addProperty("id", "team1"); addProperty("rev", "rev1") })
        }
        coEvery { uploadRepository.postUploadArray(any(), any()) } returns Response.success(bulkResponse)

        mockkObject(MyTeam)
        val mockFile = mockk<File>()
        every { MyTeam.getAttachmentFile(context, "team1", "image.png") } returns mockFile
        every { mockFile.exists() } returns true

        val cancelExc = CancellationException("Upload cancelled")
        coEvery { uploadRepository.uploadResource(any(), any(), any()) } throws cancelExc

        var caught: Exception? = null
        try {
            teamsUploader.uploadTeams()
        } catch (e: Exception) {
            caught = e
        } finally {
            unmockkObject(MyTeam)
        }

        assertTrue("Expected CancellationException, got $caught", caught is CancellationException || (caught != null && caught.cause is CancellationException))
        coVerify(exactly = 0) { mockRepo.markTeamsUploaded(any()) }
    }

    @Test
    fun `uploadTeamImageAttachment falls back to old rev on ordinary exception`() = runTest(testDispatcher) {
        val mockTeam = TeamUploadData("team1", JsonObject(), false, "image.png")
        val mockRepo = mockk<TeamsSyncRepository>(relaxed = true)
        every { teamsSyncRepository.get() } returns mockRepo
        coEvery { mockRepo.getTeamsForUpload() } returns listOf(mockTeam)

        val bulkResponse = JsonArray().apply {
            add(JsonObject().apply { addProperty("id", "team1"); addProperty("rev", "rev1") })
        }
        coEvery { uploadRepository.postUploadArray(any(), any()) } returns Response.success(bulkResponse)

        mockkObject(MyTeam)
        val mockFile = mockk<File>()
        every { MyTeam.getAttachmentFile(context, "team1", "image.png") } returns mockFile
        every { mockFile.exists() } returns true

        coEvery { uploadRepository.uploadResource(any(), any(), any()) } throws IOException("Attachment upload failed")
        coEvery { mockRepo.markTeamsUploaded(any()) } returns Unit

        teamsUploader.uploadTeams()
        advanceUntilIdle()

        coVerify(exactly = 1) { mockRepo.markTeamsUploaded(mapOf("team1" to "rev1")) }

        unmockkObject(MyTeam)
    }

    @Test
    fun `server-only cover is kept with an attachment stub`() = runTest(testDispatcher) {
        val serialized = JsonObject().apply { addProperty("_id", "team1"); addProperty("_rev", "1-a") }
        val team = TeamUploadData("team1", serialized, false, "cover.webp")
        val mockRepo = mockk<TeamsSyncRepository>(relaxed = true)
        every { teamsSyncRepository.get() } returns mockRepo
        coEvery { mockRepo.getTeamsForUpload() } returns listOf(team)

        mockkObject(MyTeam)
        val missingFile = mockk<File>()
        every { MyTeam.getAttachmentFile(context, "team1", "cover.webp") } returns missingFile
        every { missingFile.exists() } returns false

        val body = slot<JsonObject>()
        coEvery { uploadRepository.postUploadArray(any(), capture(body)) } returns Response.success(JsonArray())

        teamsUploader.uploadTeams()
        advanceUntilIdle()
        unmockkObject(MyTeam)

        val doc = body.captured.getAsJsonArray("docs")[0].asJsonObject
        assertTrue(doc.getAsJsonObject("_attachments").getAsJsonObject("cover.webp").get("stub").asBoolean)
        assertFalse("stub must not leak into the stored payload", serialized.has("_attachments"))
        coVerify(exactly = 0) { uploadRepository.uploadResource(any(), any(), any()) }
    }

    @Test
    fun `locally picked cover is re-uploaded instead of stubbed`() = runTest(testDispatcher) {
        val serialized = JsonObject().apply { addProperty("_id", "team1"); addProperty("_rev", "1-a") }
        val team = TeamUploadData("team1", serialized, false, "cover.webp")
        val mockRepo = mockk<TeamsSyncRepository>(relaxed = true)
        every { teamsSyncRepository.get() } returns mockRepo
        coEvery { mockRepo.getTeamsForUpload() } returns listOf(team)

        mockkObject(MyTeam)
        val localFile = File.createTempFile("cover", ".webp").apply { deleteOnExit() }
        every { MyTeam.getAttachmentFile(context, "team1", "cover.webp") } returns localFile

        val body = slot<JsonObject>()
        val bulkResponse = JsonArray().apply {
            add(JsonObject().apply { addProperty("id", "team1"); addProperty("rev", "2-b") })
        }
        coEvery { uploadRepository.postUploadArray(any(), capture(body)) } returns Response.success(bulkResponse)
        coEvery { uploadRepository.uploadResource(any(), any(), any()) } returns
            Response.success(JsonObject().apply { addProperty("rev", "3-c") })

        teamsUploader.uploadTeams()
        advanceUntilIdle()
        unmockkObject(MyTeam)

        val doc = body.captured.getAsJsonArray("docs")[0].asJsonObject
        assertFalse(doc.has("_attachments"))
        coVerify(exactly = 1) { uploadRepository.uploadResource(any(), "http://mock.url/teams/team1/cover.webp", any()) }
        coVerify(exactly = 1) { mockRepo.markTeamsUploaded(mapOf("team1" to "3-c")) }
    }

    private fun transaction(names: List<String>, removed: List<String> = emptyList(), rev: String? = "1-a") = TeamUploadData(
        "tx1",
        JsonObject().apply { addProperty("_id", "tx1"); rev?.let { addProperty("_rev", it) }; addProperty("docType", "transaction") },
        false,
        names.firstOrNull(),
        names,
        removed
    )

    private fun stubServerReceipts(vararg names: String, rev: String = "1-a") {
        val attachments = JsonObject().apply { names.forEach { add(it, JsonObject().apply { addProperty("stub", true) }) } }
        coEvery { uploadRepository.fetchExistingDoc("http://mock.url/teams/tx1") } returns Response.success(
            JsonObject().apply { addProperty("_id", "tx1"); addProperty("_rev", rev); add("_attachments", attachments) }
        )
    }

    private fun stubLocalReceipts() {
        mockkObject(MyTeam)
        val file = File.createTempFile("receipt", ".jpg").apply { deleteOnExit() }
        every { MyTeam.getAttachmentFile(context, "tx1", any()) } returns file
    }

    private suspend fun upload(team: TeamUploadData): Pair<TeamsSyncRepository, JsonObject?> {
        val mockRepo = mockk<TeamsSyncRepository>(relaxed = true)
        every { teamsSyncRepository.get() } returns mockRepo
        coEvery { mockRepo.getTeamsForUpload() } returns listOf(team)
        val body = slot<JsonObject>()
        coEvery { uploadRepository.postUploadArray(any(), capture(body)) } returns Response.success(JsonArray().apply {
            add(JsonObject().apply { addProperty("id", "tx1"); addProperty("rev", "2-b") })
        })
        teamsUploader.uploadTeams()
        val doc = if (body.isCaptured) body.captured.getAsJsonArray("docs")[0].asJsonObject else null
        return mockRepo to doc
    }

    private fun revision(rev: String) = Response.success(JsonObject().apply { addProperty("rev", rev) })

    @Test
    fun `editing a transaction keeps its receipts without uploading them again`() = runTest(testDispatcher) {
        stubLocalReceipts()
        stubServerReceipts("a.jpg", "b.jpg")

        val (repo, doc) = upload(transaction(listOf("a.jpg", "b.jpg")))

        assertEquals(listOf("a.jpg", "b.jpg"), MyTeam.getAttachmentNames(doc!!))
        coVerify(exactly = 0) { uploadRepository.uploadResource(any(), any(), any()) }
        coVerify { repo.markTeamsUploaded(mapOf("tx1" to "2-b")) }
    }

    @Test
    fun `a receipt the app never knew about survives an edit`() = runTest(testDispatcher) {
        stubLocalReceipts()
        stubServerReceipts("a.jpg", "b.jpg")

        val (_, doc) = upload(transaction(listOf("a.jpg")))

        assertEquals(listOf("a.jpg", "b.jpg"), MyTeam.getAttachmentNames(doc!!))
    }

    @Test
    fun `only the removed receipt is dropped and the new one is uploaded`() = runTest(testDispatcher) {
        stubLocalReceipts()
        stubServerReceipts("a.jpg", "b.jpg")
        coEvery { uploadRepository.uploadResource(any(), any(), any()) } returns revision("3-c")

        val (repo, doc) = upload(transaction(listOf("b.jpg", "new.jpg"), removed = listOf("a.jpg")))

        assertEquals(listOf("b.jpg"), MyTeam.getAttachmentNames(doc!!))
        coVerify(exactly = 1) { uploadRepository.uploadResource(any(), any(), any()) }
        coVerify { uploadRepository.uploadResource(any(), "http://mock.url/teams/tx1/new.jpg", any()) }
        coVerify { repo.markTeamsUploaded(mapOf("tx1" to "3-c")) }
    }

    @Test
    fun `removing the last receipt sends no attachments`() = runTest(testDispatcher) {
        stubLocalReceipts()
        stubServerReceipts("a.jpg")

        val (_, doc) = upload(transaction(emptyList(), removed = listOf("a.jpg")))

        assertFalse(doc!!.has("_attachments"))
    }

    @Test
    fun `a new transaction uploads both receipts on successive revisions`() = runTest(testDispatcher) {
        stubLocalReceipts()
        coEvery { uploadRepository.uploadResource(any(), "http://mock.url/teams/tx1/a.jpg", any()) } returns revision("3-c")
        coEvery { uploadRepository.uploadResource(any(), "http://mock.url/teams/tx1/b.jpg", any()) } returns revision("4-d")

        val (repo, _) = upload(transaction(listOf("a.jpg", "b.jpg"), rev = null))

        coVerify { repo.markTeamsUploaded(mapOf("tx1" to "4-d")) }
        coVerify(exactly = 0) { uploadRepository.fetchExistingDoc(any()) }
    }

    @Test
    fun `a failed receipt upload stays pending with the new revision`() = runTest(testDispatcher) {
        stubLocalReceipts()
        coEvery { uploadRepository.uploadResource(any(), any(), any()) } throws IOException("offline")

        val (repo, _) = upload(transaction(listOf("a.jpg"), rev = null))

        coVerify(exactly = 0) { repo.markTeamsUploaded(any()) }
        coVerify { repo.saveTeamRevisions(mapOf("tx1" to "2-b")) }
    }

    @Test
    fun `an edit waits when receipts cannot be read or the server moved on`() = runTest(testDispatcher) {
        coEvery { uploadRepository.fetchExistingDoc(any()) } throws IOException("offline")
        assertEquals(null, upload(transaction(listOf("a.jpg"))).second)

        stubServerReceipts("a.jpg", rev = "9-z")
        val (repo, doc) = upload(transaction(listOf("a.jpg")))

        assertEquals(null, doc)
        coVerify(exactly = 0) { repo.markTeamsUploaded(any()) }
    }
}

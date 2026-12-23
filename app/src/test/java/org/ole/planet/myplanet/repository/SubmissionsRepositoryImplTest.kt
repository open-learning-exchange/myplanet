package org.ole.planet.myplanet.repository

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import javax.inject.Provider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.data.room.dao.AnswerDao
import org.ole.planet.myplanet.data.room.dao.ExamDao
import org.ole.planet.myplanet.data.room.dao.QuestionDao
import org.ole.planet.myplanet.data.room.dao.SubmissionDao
import org.ole.planet.myplanet.data.room.dao.SubmitPhotosDao
import org.ole.planet.myplanet.data.room.dao.SubmitPhotosDao.UploadedPhoto
import org.ole.planet.myplanet.model.Answer
import org.ole.planet.myplanet.model.CreateExamSubmissionRequest
import org.ole.planet.myplanet.model.ExamAnswerData
import org.ole.planet.myplanet.model.ExamQuestion
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.model.StepExam
import org.ole.planet.myplanet.model.Submission
import org.ole.planet.myplanet.model.TeamReference
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.DeviceNameProvider
import org.ole.planet.myplanet.utils.NetworkUtils

@ExperimentalCoroutinesApi
class SubmissionsRepositoryImplTest {

    private lateinit var teamsRepositoryProvider: Provider<TeamsRepository>
    private lateinit var surveysRepositoryProvider: Provider<SurveysRepository>
    private lateinit var sharedPrefManager: SharedPrefManager
    private lateinit var exporter: SubmissionsRepositoryExporter
    private lateinit var deviceNameProvider: DeviceNameProvider

    private val submitPhotosDao: SubmitPhotosDao = mockk(relaxed = true)
    private val submissionDao: SubmissionDao = mockk(relaxed = true)
    private val answerDao: AnswerDao = mockk(relaxed = true)
    private val examDao: ExamDao = mockk(relaxed = true)
    private val questionDao: QuestionDao = mockk(relaxed = true)
    private val userRepository: UserRepository = mockk(relaxed = true)
    private lateinit var repository: SubmissionsRepositoryImpl

    @Before
    fun setUp() {
        val teamsRepo = mockk<TeamsRepository>(relaxed = true)
        teamsRepositoryProvider = mockk(relaxed = true)
        every { teamsRepositoryProvider.get() } returns teamsRepo
        surveysRepositoryProvider = mockk(relaxed = true)
        sharedPrefManager = mockk(relaxed = true)
        exporter = mockk(relaxed = true)
        deviceNameProvider = mockk(relaxed = true)

        repository = spyk(SubmissionsRepositoryImpl(
            teamsRepositoryProvider,
            userRepository,
            sharedPrefManager,
            exporter,
            submitPhotosDao,
            submissionDao,
            answerDao,
            examDao,
            questionDao,
            Gson(),
            deviceNameProvider
        ), recordPrivateCalls = true)
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `isStepCompleted keeps survey-only step incomplete until survey is submitted`() = runTest {
        coEvery { examDao.getFirstByStepId("step1") } returns null
        coEvery { examDao.getFirstByStepIdAndType("step1", "surveys") } returns StepExam(id = "survey1", type = "surveys")
        coEvery { submissionDao.countCompletedByUserAndExamId("user1", "survey1") } returns 0

        assertFalse(repository.isStepCompleted("step1", "user1"))

        coEvery { submissionDao.countCompletedByUserAndExamId("user1", "survey1") } returns 1

        assertTrue(repository.isStepCompleted("step1", "user1"))
    }

    @Test
    fun `isStepCompleted treats step without test or survey as completed`() = runTest {
        coEvery { examDao.getFirstByStepId("step1") } returns null
        coEvery { examDao.getFirstByStepIdAndType("step1", "surveys") } returns null

        assertTrue(repository.isStepCompleted("step1", "user1"))
    }

    @Test
    fun `getPendingSurveysFlow queries correctly`() = runTest {
        every { submissionDao.observePendingSurveys("user_123") } returns kotlinx.coroutines.flow.flowOf(listOf(Submission(id = "submission1")))

        val result = repository.getPendingSurveysFlow("user_123").first()
        assertEquals(1, result.size)
    }

    @Test
    fun `getPendingSurveysFlow handles null or empty userId`() = runTest {
        val nullResult = repository.getPendingSurveysFlow(null).first()
        assertTrue(nullResult.isEmpty())

        val emptyResult = repository.getPendingSurveysFlow("").first()
        assertTrue(emptyResult.isEmpty())

        verify(exactly = 0) { submissionDao.observePendingSurveys(any()) }
    }

    @Test
    fun `getSubmissionsFlow queries correctly`() = runTest {
        every { submissionDao.observeByUserId("user_123") } returns kotlinx.coroutines.flow.flowOf(listOf(Submission(id = "submission1")))

        val result = repository.getSubmissionsFlow("user_123").first()
        assertEquals(1, result.size)
    }

    private suspend fun TestScope.countEmissionsFor(
        first: List<Submission>,
        second: List<Submission>,
    ): Int {
        val flowEmitter = MutableSharedFlow<List<Submission>>(replay = 1)
        every { submissionDao.observeByUserId("user_123") } returns flowEmitter

        var emissions = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.getSubmissionsFlow("user_123").collect { emissions++ }
        }

        flowEmitter.emit(first)
        assertEquals("the first emission always reaches the collector", 1, emissions)
        flowEmitter.emit(second)
        return emissions
    }

    @Test
    fun `getSubmissionsFlow suppresses equivalent emissions`() = runTest {
        val emissions = countEmissionsFor(
            listOf(Submission(id = "1", lastUpdateTime = 100L)),
            listOf(Submission(id = "1", lastUpdateTime = 100L)),
        )
        // equivalent list is suppressed
        assertEquals(1, emissions)
    }

    @Test
    fun `getSubmissionsFlow does not suppress when size changes`() = runTest {
        val emissions = countEmissionsFor(
            listOf(Submission(id = "1", lastUpdateTime = 100L)),
            listOf(Submission(id = "1", lastUpdateTime = 100L), Submission(id = "2", lastUpdateTime = 100L)),
        )
        // different size is not suppressed
        assertEquals(2, emissions)
    }

    @Test
    fun `getSubmissionsFlow does not suppress when lastUpdateTime changes`() = runTest {
        val emissions = countEmissionsFor(
            listOf(Submission(id = "1", lastUpdateTime = 100L)),
            listOf(Submission(id = "1", lastUpdateTime = 101L)),
        )
        // same size, different lastUpdateTime is not suppressed
        assertEquals(2, emissions)
    }

    @Test
    fun `getPendingSurveys returns empty list when userId is null`() = runTest {
        val result = repository.getPendingSurveys(null)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `getUniquePendingSurveys returns empty list when userId is null`() = runTest {
        val result = repository.getUniquePendingSurveys(null)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `getUniquePendingSurveys returns list when exams exist`() = runTest {
        coEvery { submissionDao.getUniquePendingSurveyCandidates("user") } returns listOf(
            Submission(id = "sub1", parentId = "exam1@course1"),
            Submission(id = "sub2", parentId = "exam2@course1"),
        )
        coEvery { answerDao.getBySubmissionIds(listOf("sub1", "sub2")) } returns emptyList()
        coEvery { examDao.getByIds(listOf("exam1", "exam2")) } returns emptyList()

        val result = repository.getUniquePendingSurveys("user")
        assertEquals(0, result.size)
    }

    @Test
    fun `getUniquePendingSurveys deduplicates examIds preserving encounter order`() = runTest {
        coEvery { submissionDao.getUniquePendingSurveyCandidates("user") } returns listOf(
            Submission(id = "sub1", parentId = "exam1@course1"),
            Submission(id = "sub2", parentId = "exam2@course1"),
            Submission(id = "sub3", parentId = "exam1@course2"),
            Submission(id = "sub4", parentId = null),
        )
        coEvery { answerDao.getBySubmissionIds(any()) } returns emptyList()
        coEvery { examDao.getByIds(listOf("exam1", "exam2")) } returns listOf(
            StepExam(id = "exam1", name = "Exam 1"),
            StepExam(id = "exam2", name = "Exam 2")
        )

        val result = repository.getUniquePendingSurveys("user")

        coVerify { examDao.getByIds(listOf("exam1", "exam2")) }
        assertEquals(2, result.size)
        assertEquals("sub1", result[0].id)
        assertEquals("sub2", result[1].id)
    }

    @Test
    fun `getUniquePendingSurveys deduplicates candidates across exams returning one per exam in candidate order with answers`() = runTest {
        val candidate1 = Submission(id = "sub1", parentId = "exam1@course1")
        val candidate2 = Submission(id = "sub2", parentId = "exam1@course2")
        val candidate3 = Submission(id = "sub3", parentId = "exam2@course1")

        coEvery { submissionDao.getUniquePendingSurveyCandidates("user") } returns listOf(
            candidate1, candidate2, candidate3
        )
        coEvery { examDao.getByIds(listOf("exam1", "exam2")) } returns listOf(
            StepExam(id = "exam1", name = "Exam 1"),
            StepExam(id = "exam2", name = "Exam 2")
        )
        val answer1 = Answer(id = "ans1", submissionId = "sub1", value = "ans1_val")
        val answer3 = Answer(id = "ans3", submissionId = "sub3", value = "ans3_val")
        coEvery { answerDao.getBySubmissionIds(listOf("sub1", "sub3")) } returns listOf(answer1, answer3)

        val result = repository.getUniquePendingSurveys("user")

        assertEquals(2, result.size)
        assertEquals("sub1", result[0].id)
        assertEquals("sub3", result[1].id)
        assertEquals(1, result[0].answers?.size)
        assertEquals("ans1_val", result[0].answers?.get(0)?.value)
        assertEquals(1, result[1].answers?.size)
        assertEquals("ans3_val", result[1].answers?.get(0)?.value)
        coVerify(exactly = 1) { answerDao.getBySubmissionIds(listOf("sub1", "sub3")) }
    }

    @Test
    fun `getUniquePendingSurveys drops candidate whose exam id is not returned by examDao`() = runTest {
        val candidate1 = Submission(id = "sub1", parentId = "exam1@course1")
        val candidate2 = Submission(id = "sub2", parentId = "invalid_exam@course1")

        coEvery { submissionDao.getUniquePendingSurveyCandidates("user") } returns listOf(candidate1, candidate2)
        coEvery { examDao.getByIds(listOf("exam1", "invalid_exam")) } returns listOf(
            StepExam(id = "exam1", name = "Exam 1")
        )
        coEvery { answerDao.getBySubmissionIds(listOf("sub1")) } returns emptyList()

        val result = repository.getUniquePendingSurveys("user")

        assertEquals(1, result.size)
        assertEquals("sub1", result[0].id)
        coVerify(exactly = 1) { answerDao.getBySubmissionIds(listOf("sub1")) }
    }

    @Test
    fun `getUniquePendingSurveys narrows hydration to surviving submission ids only`() = runTest {
        val candidate1 = Submission(id = "sub1", parentId = "exam1@course1")
        val candidate2 = Submission(id = "sub2", parentId = "exam1@course2")
        val candidate3 = Submission(id = "sub3", parentId = "exam2@course1")

        coEvery { submissionDao.getUniquePendingSurveyCandidates("user") } returns listOf(
            candidate1, candidate2, candidate3
        )
        coEvery { examDao.getByIds(listOf("exam1", "exam2")) } returns listOf(
            StepExam(id = "exam1", name = "Exam 1"),
            StepExam(id = "exam2", name = "Exam 2")
        )
        coEvery { answerDao.getBySubmissionIds(any()) } returns emptyList()

        repository.getUniquePendingSurveys("user")

        coVerify(exactly = 1) { answerDao.getBySubmissionIds(listOf("sub1", "sub3")) }
        coVerify(exactly = 0) { answerDao.getBySubmissionIds(match { it.contains("sub2") }) }
    }

    @Test
    fun `getSurveyTitlesFromSubmissions returns empty list when examIds is empty`() = runTest {
        val result = repository.getSurveyTitlesFromSubmissions(emptyList())
        assertTrue(result.isEmpty())
    }

    @Test
    fun `getSubmissionsByIds returns empty list when ids is empty`() = runTest {
        val result = repository.getSubmissionsByIds(emptyList())
        assertTrue(result.isEmpty())
    }

    @Test
    fun `createBulkSurveySubmissions with empty list does not query or insert`() = runTest {
        val examId = "examId"
        coEvery { examDao.getById(examId) } returns StepExam(id = examId, courseId = "courseId")

        repository.createBulkSurveySubmissions(examId, emptyList())

        coVerify(exactly = 0) { submissionDao.getPendingByUsersAndParent(any(), any()) }
        coVerify(exactly = 0) { submissionDao.upsertAll(any()) }
    }

    @Test
    fun `createBulkSurveySubmissions with all new users bulk inserts all`() = runTest {
        val examId = "examId"
        val userIds = listOf("user1", "user2")
        val parentId = "examId@courseId"
        coEvery { examDao.getById(examId) } returns StepExam(id = examId, courseId = "courseId")
        coEvery { submissionDao.getPendingByUsersAndParent(userIds, parentId) } returns emptyList()

        repository.createBulkSurveySubmissions(examId, userIds)

        coVerify(exactly = 1) { submissionDao.getPendingByUsersAndParent(userIds, parentId) }
        coVerify(exactly = 1) {
            submissionDao.upsertAll(match {
                it.size == 2 &&
                it.map { sub -> sub.userId }.containsAll(userIds) &&
                it.all { sub -> sub.parentId == parentId && sub.status == "pending" && sub.type == "survey" }
            })
        }
    }

    @Test
    fun `createBulkSurveySubmissions with mixed users only inserts new users preserving input order`() = runTest {
        val examId = "examId"
        val userIds = listOf("user1", "user2", "user3")
        val parentId = "examId@courseId"
        coEvery { examDao.getById(examId) } returns StepExam(id = examId, courseId = "courseId")
        val existingSubmission = Submission().apply { userId = "user2"; this.parentId = parentId; status = "pending" }
        coEvery { submissionDao.getPendingByUsersAndParent(userIds, parentId) } returns listOf(existingSubmission)

        repository.createBulkSurveySubmissions(examId, userIds)

        coVerify(exactly = 1) { submissionDao.getPendingByUsersAndParent(userIds, parentId) }
        coVerify(exactly = 1) {
            submissionDao.upsertAll(match {
                it.size == 2 &&
                it[0].userId == "user1" &&
                it[1].userId == "user3"
            })
        }
    }

    @Test
    fun `createBulkSurveySubmissions with all existing users does not insert`() = runTest {
        val examId = "examId"
        val userIds = listOf("user1", "user2")
        val parentId = "examId@courseId"
        coEvery { examDao.getById(examId) } returns StepExam(id = examId, courseId = "courseId")
        val existing1 = Submission().apply { userId = "user1"; this.parentId = parentId; status = "pending" }
        val existing2 = Submission().apply { userId = "user2"; this.parentId = parentId; status = "pending" }
        coEvery { submissionDao.getPendingByUsersAndParent(userIds, parentId) } returns listOf(existing1, existing2)

        repository.createBulkSurveySubmissions(examId, userIds)

        coVerify(exactly = 1) { submissionDao.getPendingByUsersAndParent(userIds, parentId) }
        coVerify(exactly = 0) { submissionDao.upsertAll(any()) }
    }

    @Test
    fun `saveSubmission upserts submission through Room`() = runTest {
        val sub = Submission().apply { id = "submission1" }

        repository.saveSubmission(sub)

        coVerify { submissionDao.upsertAll(match { it.single().id == "submission1" }) }
    }

    @Test
    fun `bulkInsertFromSync processes array correctly`() = runTest {
        val jsonArray = JsonArray().apply {
            add(JsonObject().apply {
                add("doc", JsonObject().apply {
                    addProperty("_id", "test_id")
                })
            })
            add(JsonObject().apply {
                add("doc", JsonObject().apply {
                    addProperty("_id", "_design_test")
                })
            })
        }

        repository.bulkInsertFromSync(jsonArray)

        verify { submissionDao.upsertAllBlocking(match { it.single().id == "test_id" }) }
    }

    @Test
    fun `bulkInsertFromSync stores JsonObject answer value as its json string`() = runTest {
        val answers = JsonArray().apply {
            add(JsonObject().apply {
                add("value", JsonObject().apply { addProperty("text", "nested") })
                addProperty("questionId", "q1")
            })
        }
        val jsonArray = JsonArray().apply {
            add(JsonObject().apply {
                add("doc", JsonObject().apply {
                    addProperty("_id", "sub_object_answer")
                    add("answers", answers)
                })
            })
        }

        // Regression: previously getAsString() on a JsonObject value threw
        // UnsupportedOperationException and failed the entire submissions sync.
        repository.bulkInsertFromSync(jsonArray)

        verify {
            answerDao.upsertAllBlocking(
                match { list -> list.single().value == "{\"text\":\"nested\"}" }
            )
        }
    }

    @Test
    fun `bulkInsertFromSync stores array answer value as valueChoices not value`() = runTest {
        val answers = JsonArray().apply {
            add(JsonObject().apply {
                add("value", JsonArray().apply { add("a"); add("b") })
                addProperty("questionId", "q1")
            })
        }
        val jsonArray = JsonArray().apply {
            add(JsonObject().apply {
                add("doc", JsonObject().apply {
                    addProperty("_id", "sub_array_answer")
                    add("answers", answers)
                })
            })
        }

        repository.bulkInsertFromSync(jsonArray)

        verify {
            answerDao.upsertAllBlocking(
                match { list ->
                    val answer = list.single()
                    answer.value == null && answer.valueChoices?.size == 2
                }
            )
        }
    }

    @Test
    fun `insertSubmission skips if _attachments present`() = runTest {
        val submission = JsonObject().apply { addProperty("_attachments", "test") }
        repository.insertSubmission(submission)
        verify(exactly = 0) { submissionDao.upsertAllBlocking(any()) }
    }

    @Test
    fun `insertSubmission upserts synced submission through Room`() = runTest {
        val submission = JsonObject().apply {
            addProperty("_id", "test_id")
            addProperty("status", "pending")
        }

        repository.insertSubmission(submission)

        verify { submissionDao.upsertAllBlocking(match { it.single().id == "test_id" }) }
    }

    @Test
    fun `deleteExamSubmissions deletes only pending attempts and their answers`() = runTest {
        coEvery { submissionDao.getByParentUserAndStatus("exam@course", "user", "pending") } returns listOf(Submission(id = "submission1"))

        repository.deleteExamSubmissions("exam", "course", "user")

        coVerify { answerDao.deleteBySubmissionIds(listOf("submission1")) }
        coVerify { submissionDao.deleteByIds(listOf("submission1")) }
        coVerify(exactly = 0) { submissionDao.getByParentUserAndStatus(any(), any(), null) }
        coVerify(exactly = 0) { submissionDao.deleteByParentAndUser(any(), any()) }
    }

    @Test
    fun `hasSubmission returns true when match found`() = runTest {
        coEvery { questionDao.countByExamId("stepExamId") } returns 1

        coEvery { submissionDao.countByUserParentAndType("userId", "stepExamId@courseId", "type") } returns 1

        val result = repository.hasSubmission("stepExamId", "courseId", "userId", "type")
        assertTrue(result)
    }

    @Test
    fun `startExamSession with deleteStale true deletes and creates new submission`() = runTest {
        val exam = StepExam().apply {
            id = "exam_id"
            courseId = "course_id"
        }
        val request = CreateExamSubmissionRequest("user", "dob", "gender", exam, "exam", null)

        coEvery { submissionDao.getByParentUserAndStatus(any(), any(), any()) } returns emptyList()
        coEvery { answerDao.deleteBySubmissionIds(any()) } returns 1

        val result = repository.startExamSession("exam_id", "parentId", "user", request, recreate = true, deleteStale = true)

        assertEquals("exam_id@course_id", result.parentId)
        coVerify { submissionDao.getByParentUserAndStatus("exam_id@course_id", "user", "pending") }
        coVerify { submissionDao.upsertAll(match { it.single().parentId == "exam_id@course_id" }) }
    }

    @Test
    fun `startExamSession with recreate true throws IllegalStateException on max retries`() = runTest {
        val exam = StepExam().apply {
            id = "exam_id"
            courseId = "course_id"
        }
        val request = CreateExamSubmissionRequest("user", "dob", "gender", exam, "exam", null)

        coEvery { submissionDao.upsertAll(any<List<Submission>>()) } throws RuntimeException("SQLite constraint")

        val exception = org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking {
                repository.startExamSession("exam_id", "parentId", "user", request, recreate = true, deleteStale = true)
            }
        }
        assertTrue(exception.message?.contains("Failed to start exam session after 3 attempts") == true)

        coVerify(exactly = 3) { submissionDao.upsertAll(any<List<Submission>>()) }
    }

    @Test
    fun `startExamSession with recreate false returns pending if exists`() = runTest {
        val exam = StepExam().apply {
            id = "exam_id"
            courseId = "course_id"
        }
        val request = CreateExamSubmissionRequest("user", "dob", "gender", exam, "survey", null)
        val existingSubmission = Submission().apply { id = "existing_id" }

        coEvery { submissionDao.getPendingByUserAndParent("parentId", "user") } returns existingSubmission

        val result = repository.startExamSession("exam_id", "parentId", "user", request, recreate = false)

        assertEquals("existing_id", result.id)
        coVerify(exactly = 0) { submissionDao.upsertAll(any<List<Submission>>()) }
    }

    @Test
    fun `startExamSession with recreate false creates new if no pending exists`() = runTest {
        val exam = StepExam().apply {
            id = "exam_id"
            courseId = "course_id"
        }
        val request = CreateExamSubmissionRequest("user", "dob", "gender", exam, "survey", null)

        coEvery { submissionDao.getPendingByUserAndParent("parentId", "user") } returns null
        coEvery { answerDao.deleteBySubmissionIds(any()) } returns 1

        val result = repository.startExamSession("exam_id", "parentId", "user", request, recreate = false)

        assertEquals("exam_id@course_id", result.parentId)
        coVerify { submissionDao.upsertAll(match { it.single().parentId == "exam_id@course_id" }) }
    }

    @Test
    fun `startExamSession with recreate true and deleteStale false creates without deleting`() = runTest {
        val exam = StepExam().apply {
            id = "exam_id"
            courseId = "course_id"
        }
        val request = CreateExamSubmissionRequest("user", "dob", "gender", exam, "survey", "team_id")

        coEvery { submissionDao.getByParentUserAndStatus(any(), any(), any()) } returns emptyList()

        val result = repository.startExamSession("exam_id", "parentId", "user", request, recreate = true, deleteStale = false)

        assertEquals("exam_id@course_id", result.parentId)
        coVerify(exactly = 0) { submissionDao.getByParentUserAndStatus("exam_id@course_id", "user", null) }
        coVerify { submissionDao.upsertAll(match { it.single().parentId == "exam_id@course_id" }) }
    }

    @Test
    fun `createExamSubmission creates and returns new submission`() = runTest {
        val exam = StepExam().apply {
            id = "exam_id"
            courseId = "course_id"
        }

        val result = repository.createExamSubmission(
            CreateExamSubmissionRequest("user", "dob", "gender", exam, "type", null)
        )

        assertEquals("exam_id@course_id", result.parentId)
        coVerify { submissionDao.upsertAll(match { it.single().parentId == "exam_id@course_id" }) }
    }

    @Test
    fun `saveExamAnswer upserts answer through Room`() = runTest {
        val answerData = mockk<ExamAnswerData>(relaxed = true)
        val question = ExamQuestion().apply { id = "question1"; examId = "exam1"; type = "text" }
        val submission = Submission().apply { id = "submission1"; userId = "user1"; parentId = "exam1@course1" }

        every { answerData.component1() } returns submission
        every { answerData.component2() } returns question
        every { answerData.component3() } returns "answer text"
        every { answerData.component4() } returns null
        every { answerData.component5() } returns null
        every { answerData.component6() } returns false
        every { answerData.component7() } returns "survey"
        every { answerData.component8() } returns 0
        every { answerData.component9() } returns 1
        every { answerData.component10() } returns true
        coEvery { submissionDao.getByIdOrRemoteId("submission1") } returns Submission(id = "submission1", parentId = "exam1@course1", userId = "user1")

        val result = repository.saveExamAnswer(answerData)

        assertTrue(result)
        coVerify { answerDao.upsertAll(match { it.single().submissionId == "submission1" && it.single().value == "answer text" }) }
        coVerify { submissionDao.updateStatusAndLastUpdate("submission1", "complete", any()) }
    }

    @Test
    fun `saveExamAnswer counts only explicit attempts between draft saves`() = runTest {
        val question = ExamQuestion().apply {
            id = "question1"; examId = "exam1"; type = "select"
            choices = """[{"id":"a","text":"Right"},{"id":"b","text":"Wrong"}]"""
            correctChoiceList = listOf("Right")
        }
        val submission = Submission(id = "submission1", parentId = "exam1", userId = "user1")
        val draft = ExamAnswerData(submission, question, "b", null, null, false, "exam", 0, 2, false, "user1")
        val attempt = draft.copy(isExplicitSubmission = true)
        val saves = mutableListOf<List<Answer>>()
        coEvery { submissionDao.getByIdOrRemoteId(submission.id) } returns submission
        coEvery { answerDao.getBySubmissionAndQuestion(submission.id, question.id) } answers { saves.lastOrNull()?.single() }
        coEvery { answerDao.upsertAll(capture(saves)) } returns Unit

        repository.saveExamAnswer(draft)
        repository.saveExamAnswer(attempt)
        repository.saveExamAnswer(draft)
        repository.saveExamAnswer(attempt)

        assertEquals("Wrong", saves.first().single().value)
        assertEquals(listOf(0, 1, 1, 2), saves.map { it.single().mistakes })
    }

    @Test
    fun `saveExamAnswer keeps an exam pending when the final answer is wrong`() = runTest {
        val question = ExamQuestion().apply {
            id = "question1"; examId = "exam1"; type = "select"
            choices = """[{"id":"a","text":"Right"},{"id":"b","text":"Wrong"}]"""
            correctChoiceList = listOf("Right")
        }
        val submission = Submission().apply { id = "submission1"; userId = "user1"; parentId = "exam1" }
        coEvery { submissionDao.getByIdOrRemoteId("submission1") } returns Submission(id = "submission1", parentId = "exam1", userId = "user1")

        val result = repository.saveExamAnswer(
            ExamAnswerData(submission, question, "b", null, null, false, "exam", 0, 1, true, "user1")
        )

        assertFalse(result)
        coVerify { submissionDao.updateStatusAndLastUpdate("submission1", "pending", any()) }
        coVerify(exactly = 0) { submissionDao.updateStatusAndLastUpdate("submission1", "requires grading", any()) }
    }

    @Test
    fun `saveExamAnswer completes an exam without written questions and saves its grade`() = runTest {
        val question = ExamQuestion().apply {
            id = "question2"; examId = "exam1"; type = "select"; marks = "3"
            choices = """[{"id":"a","text":"Right"},{"id":"b","text":"Wrong"}]"""
            correctChoiceList = listOf("Right")
        }
        val submission = Submission().apply { id = "submission1"; userId = "user1"; parentId = "exam1@course1" }
        coEvery { submissionDao.getByIdOrRemoteId("submission1") } returns Submission(id = "submission1", parentId = "exam1@course1", userId = "user1")
        coEvery { questionDao.getByExamId("exam1") } returns listOf(
            ExamQuestion().apply { id = "question1"; examId = "exam1"; type = "selectMultiple"; marks = "2" },
            question
        )
        coEvery { answerDao.getBySubmissionId("submission1") } returns listOf(
            Answer(id = "answer1", questionId = "question1", submissionId = "submission1", grade = 1),
            Answer(id = "answer2", questionId = "question2", submissionId = "submission1", grade = 1)
        )

        repository.saveExamAnswer(ExamAnswerData(submission, question, "a", null, null, false, "exam", 1, 2, true, "user1"))

        coVerify { submissionDao.updateStatusGradeAndLastUpdate("submission1", "complete", 5L, any()) }
    }

    @Test
    fun `saveExamAnswer leaves an exam with a written question for grading`() = runTest {
        val question = ExamQuestion().apply {
            id = "question2"; examId = "exam1"; type = "select"
            choices = """[{"id":"a","text":"Right"},{"id":"b","text":"Wrong"}]"""
            correctChoiceList = listOf("Right")
        }
        val submission = Submission().apply { id = "submission1"; userId = "user1"; parentId = "exam1@course1" }
        coEvery { submissionDao.getByIdOrRemoteId("submission1") } returns Submission(id = "submission1", parentId = "exam1@course1", userId = "user1")
        coEvery { questionDao.getByExamId("exam1") } returns listOf(
            ExamQuestion().apply { id = "question1"; examId = "exam1"; type = "textarea" },
            question
        )

        repository.saveExamAnswer(ExamAnswerData(submission, question, "a", null, null, false, "exam", 1, 2, true, "user1"))

        coVerify { submissionDao.updateStatusAndLastUpdate("submission1", "requires grading", any()) }
        coVerify(exactly = 0) { submissionDao.updateStatusGradeAndLastUpdate(any(), any(), any(), any()) }
    }

    private fun writtenExamQuestion(correct: List<String>) = ExamQuestion().apply {
        id = "question1"; examId = "exam1"; type = "textarea"; correctChoiceList = correct
    }

    private suspend fun saveWrittenAnswer(question: ExamQuestion, typed: String): Boolean {
        val submission = Submission(id = "submission1", parentId = "exam1@course1", userId = "user1")
        coEvery { submissionDao.getByIdOrRemoteId("submission1") } returns submission
        coEvery { questionDao.getByExamId("exam1") } returns listOf(question)
        return repository.saveExamAnswer(
            ExamAnswerData(submission, question, "", null, typed, true, "exam", 0, 1, true, "user1")
        )
    }

    @Test
    fun `saveExamAnswer sends a written answer with no stored answer for grading`() = runTest {
        assertTrue(saveWrittenAnswer(writtenExamQuestion(emptyList()), "my own words"))

        coVerify { submissionDao.updateStatusAndLastUpdate("submission1", "requires grading", any()) }
        coVerify {
            answerDao.upsertAll(match {
                val saved = it.single()
                saved.value == "my own words" && saved.mistakes == 0 && !saved.isPassed && saved.grade == null
            })
        }
    }

    @Test
    fun `saveExamAnswer does not accept a blank written answer`() = runTest {
        assertFalse(saveWrittenAnswer(writtenExamQuestion(emptyList()), "   "))

        coVerify { submissionDao.updateStatusAndLastUpdate("submission1", "pending", any()) }
    }

    @Test
    fun `saveExamAnswer checks the typed text against a stored written answer`() = runTest {
        assertTrue(saveWrittenAnswer(writtenExamQuestion(listOf("photosynthesis")), "It is Photosynthesis"))
        assertFalse(saveWrittenAnswer(writtenExamQuestion(listOf("photosynthesis")), "no idea"))
    }

    @Test
    fun `saveExamAnswer grades a multiple-choice exam answer 1`() = runTest {
        val question = ExamQuestion().apply {
            id = "question1"; examId = "exam1"; type = "select"
            choices = """[{"id":"a","text":"Right"},{"id":"b","text":"Wrong"}]"""
            correctChoiceList = listOf("Right")
        }
        val submission = Submission().apply { id = "submission1"; userId = "user1"; parentId = "exam1@course1" }
        coEvery { submissionDao.getByIdOrRemoteId("submission1") } returns Submission(id = "submission1", parentId = "exam1@course1", userId = "user1")

        repository.saveExamAnswer(ExamAnswerData(submission, question, "a", null, null, false, "exam", 0, 2, false, "user1"))

        coVerify { answerDao.upsertAll(match { it.single().questionId == "question1" && it.single().grade == 1 }) }
    }

    @Test
    fun `saveExamAnswer leaves a written exam answer ungraded`() = runTest {
        val question = ExamQuestion().apply {
            id = "question1"; examId = "exam1"; type = "textarea"
            correctChoiceList = listOf("photosynthesis")
        }
        val submission = Submission().apply { id = "submission1"; userId = "user1"; parentId = "exam1@course1" }
        coEvery { submissionDao.getByIdOrRemoteId("submission1") } returns Submission(id = "submission1", parentId = "exam1@course1", userId = "user1")

        repository.saveExamAnswer(ExamAnswerData(submission, question, "Photosynthesis", null, null, false, "exam", 0, 2, false, "user1"))

        coVerify { answerDao.upsertAll(match { it.single().questionId == "question1" && it.single().grade == null }) }
    }

    @Test
    fun `saveExamAnswer keeps choice JSON valid when other text has quotes and backslashes`() = runTest {
        val question = ExamQuestion().apply { id = "question1"; examId = "exam1"; type = "selectMultiple" }
        val submission = Submission().apply { id = "submission1"; userId = "user1"; parentId = "exam1" }
        val otherText = """my "own" answer \ here"""
        val answerData = ExamAnswerData(
            submission = submission,
            question = question,
            ans = "",
            listAns = mapOf("Say \"hi\"" to "c1", "Other" to "other"),
            otherText = otherText,
            otherVisible = true,
            type = "survey",
            index = 0,
            total = 1,
            isExplicitSubmission = true,
            userId = "user1",
        )
        coEvery { submissionDao.getByIdOrRemoteId("submission1") } returns Submission(id = "submission1", parentId = "exam1", userId = "user1")
        val saved = slot<List<Answer>>()
        coEvery { answerDao.upsertAll(capture(saved)) } returns Unit

        repository.saveExamAnswer(answerData)

        val choices = saved.captured.single().valueChoicesArray
        assertEquals(2, choices.size())
        assertEquals("c1", choices[0].asJsonObject.get("id").asString)
        assertEquals("Say \"hi\"", choices[0].asJsonObject.get("text").asString)
        assertEquals("other", choices[1].asJsonObject.get("id").asString)
        assertEquals(otherText, choices[1].asJsonObject.get("text").asString)
    }

    @Test
    fun `serializeSubmission carries DeviceNameProvider device name`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "Test Custom Device Name"

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "survey"
        }

        val result = repository.serializeSubmission(submission, "planet", "parent", null)

        assertEquals("Test Custom Device Name", result.get("customDeviceName").asString)
    }

    @Test
    fun `getExamUploadPayload carries DeviceNameProvider device name`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "Test Custom Device Name"

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "exam"
        }

        val result = repository.getExamUploadPayload(submission, null)

        assertEquals("Test Custom Device Name", result.get("customDeviceName").asString)
    }

    @Test
    fun `serializeSubmission uploads fresh user data instead of the stored blob`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"

        // Fresh user record from Room (attachment-free, current) must win over the persisted
        // blob, whose _attachments were stripped for storage safety.
        val freshUser = mockk<UserEntity>()
        every { freshUser.serializeForEmbedding() } returns JsonObject().apply { addProperty("_id", "fresh_user") }

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "survey"
            user = "{\"_id\":\"stored_user\"}"
        }

        val result = repository.serializeSubmission(submission, "planet", "parent", freshUser)

        assertEquals("fresh_user", result.getAsJsonObject("user").get("_id").asString)
    }

    @Test
    fun `serializeSubmission falls back to stored user blob when no fresh user exists`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "survey"
            user = "{\"_id\":\"stored_user\"}"
        }

        val result = repository.serializeSubmission(submission, "planet", "parent", null)

        assertEquals("stored_user", result.getAsJsonObject("user").get("_id").asString)
    }

    @Test
    fun `getSubmissionDetail shows checkbox picks as their text`() = runTest {
        coEvery { examDao.getById("exam1") } returns null
        coEvery { questionDao.getByExamId("exam1") } returns listOf(
            ExamQuestion(id = "q1", type = "selectMultiple", choices = "[{\"id\":\"a\",\"text\":\"Apples\"},{\"id\":\"b\",\"text\":\"Bananas\"}]"),
            ExamQuestion(id = "q2", type = "selectMultiple", choices = "[{\"id\":\"a\",\"text\":\"Apples\"},{\"id\":\"b\",\"text\":\"Bananas\"}]")
        )
        val submission = Submission(id = "s1", parentId = "exam1@course1").apply {
            answers = mutableListOf(
                Answer(id = "a1", questionId = "q1", valueChoices = listOf("{\"id\":\"a\",\"text\":\"Apples\"}", "{\"id\":\"b\",\"text\":\"Bananas\"}")),
                Answer(id = "a2", questionId = "q2", valueChoices = listOf("b", "unknown"))
            )
        }

        val detail = repository.getSubmissionDetail(submission, null)

        assertEquals("Apples, Bananas", detail.questionAnswers[0].answer)
        assertEquals("Bananas, unknown", detail.questionAnswers[1].answer)
    }

    @Test
    fun `serializeSubmission strips credentials from a stored user blob`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "survey"
            user = "{\"_id\":\"stored_user\",\"gender\":\"female\",\"derived_key\":\"dk\",\"salt\":\"s\",\"password\":\"p\"}"
        }

        val user = repository.serializeSubmission(submission, "planet", "parent", null).getAsJsonObject("user")

        assertEquals("stored_user", user.get("_id").asString)
        assertEquals("female", user.get("gender").asString)
        assertFalse(user.has("derived_key"))
        assertFalse(user.has("salt"))
        assertFalse(user.has("password"))
    }

    @Test
    fun `createExamSubmission persists team id through Room when local team is missing`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"
        coEvery { teamsRepositoryProvider.get().getTeamById("team1") } returns null

        val persistedSubmissions = slot<List<Submission>>()
        coEvery { submissionDao.upsertAll(capture(persistedSubmissions)) } returns Unit
        val exam = StepExam().apply {
            id = "exam_id"
            courseId = "course_id"
        }

        repository.createExamSubmission(
            CreateExamSubmissionRequest("user", "dob", "gender", exam, "survey", "team1")
        )

        val persisted = persistedSubmissions.captured.single()
        assertEquals("team1", persisted.teamId)

        // Reconstruct the entity as Room would: @Ignore fields are absent, while teamId survives.
        val reconstructed = Submission().apply {
            id = persisted.id
            userId = persisted.userId
            parentId = persisted.parentId
            type = persisted.type
            teamId = persisted.teamId
        }

        val result = repository.serializeSubmission(reconstructed, "planet", "parent", null)

        val team = result.getAsJsonObject("team")
        assertEquals("team1", team.get("_id").asString)
        assertNull(team.get("name"))
        assertNull(team.get("type"))
    }

    @Test
    fun `serializeSubmission emits persisted team id when local team is missing`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"
        coEvery { teamsRepositoryProvider.get().getTeamById("team1") } returns null

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "survey"
            teamId = "team1"
        }

        val result = repository.serializeSubmission(submission, "planet", "parent", null)

        val team = result.getAsJsonObject("team")
        assertEquals("team1", team.get("_id").asString)
        assertNull(team.get("name"))
        assertNull(team.get("type"))
    }

    @Test
    fun `serializeSubmission emits persisted team id when local team lookup throws`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"
        coEvery { teamsRepositoryProvider.get().getTeamById("team1") } throws IllegalStateException("lookup failed")

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "survey"
            teamId = "team1"
        }

        val result = repository.serializeSubmission(submission, "planet", "parent", null)

        val team = result.getAsJsonObject("team")
        assertEquals("team1", team.get("_id").asString)
        assertNull(team.get("name"))
        assertNull(team.get("type"))
    }

    @Test
    fun `serializeSubmission enriches persisted team id with actual local metadata`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"

        coEvery { teamsRepositoryProvider.get().getTeamById("team1") } returns MyTeam().apply {
            _id = "team1"
            name = "Enterprise One"
            type = "enterprise"
        }

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "survey"
            teamId = "team1"
        }

        val result = repository.serializeSubmission(submission, "planet", "parent", null)

        val team = result.getAsJsonObject("team")
        assertEquals("team1", team.get("_id").asString)
        assertEquals("Enterprise One", team.get("name").asString)
        assertEquals("enterprise", team.get("type").asString)
    }

    @Test
    fun `serializeSubmission uses in-memory team object`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "survey"
            teamObject = TeamReference().apply {
                _id = "enterprise1"
                name = "Enterprise One"
                type = "enterprise"
            }
        }

        val result = repository.serializeSubmission(submission, "planet", "parent", null)

        val team = result.getAsJsonObject("team")
        assertEquals("enterprise1", team.get("_id").asString)
        assertEquals("Enterprise One", team.get("name").asString)
        assertEquals("enterprise", team.get("type").asString)
        coVerify(exactly = 0) { teamsRepositoryProvider.get().getTeamById(any()) }
    }

    @Test
    fun `serializeSubmission omits the team for a submission with no team`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "survey"
        }

        val result = repository.serializeSubmission(submission, "planet", "parent", null)

        assertNull(result.get("team"))
    }

    @Test
    fun `getExamUploadPayload emits persisted team id when local team is missing`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"
        coEvery { teamsRepositoryProvider.get().getTeamById("team1") } returns null

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "exam"
            teamId = "team1"
        }

        val result = repository.getExamUploadPayload(submission, null)

        val team = result.getAsJsonObject("team")
        assertEquals("team1", team.get("_id").asString)
        assertNull(team.get("name"))
        assertNull(team.get("type"))
    }

    @Test
    fun `getExamUploadPayload emits persisted team id when local team lookup throws`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"
        coEvery { teamsRepositoryProvider.get().getTeamById("team1") } throws IllegalStateException("lookup failed")

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "exam"
            teamId = "team1"
        }

        val result = repository.getExamUploadPayload(submission, null)

        val team = result.getAsJsonObject("team")
        assertEquals("team1", team.get("_id").asString)
        assertNull(team.get("name"))
        assertNull(team.get("type"))
    }

    @Test
    fun `getExamUploadPayload enriches persisted team id with actual local metadata`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"

        coEvery { teamsRepositoryProvider.get().getTeamById("team1") } returns MyTeam().apply {
            _id = "team1"
            name = "Enterprise One"
            type = "enterprise"
        }

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "exam"
            teamId = "team1"
        }

        val result = repository.getExamUploadPayload(submission, null)

        val team = result.getAsJsonObject("team")
        assertEquals("team1", team.get("_id").asString)
        assertEquals("Enterprise One", team.get("name").asString)
        assertEquals("enterprise", team.get("type").asString)
    }

    @Test
    fun `getExamUploadPayload uses in-memory team object`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { deviceNameProvider.getCustomDeviceName() } returns "custom"

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "exam"
            teamObject = TeamReference().apply {
                _id = "enterprise1"
                name = "Enterprise One"
                type = "enterprise"
            }
        }

        val result = repository.getExamUploadPayload(submission, null)

        val team = result.getAsJsonObject("team")
        assertEquals("enterprise1", team.get("_id").asString)
        assertEquals("Enterprise One", team.get("name").asString)
        assertEquals("enterprise", team.get("type").asString)
        coVerify(exactly = 0) { teamsRepositoryProvider.get().getTeamById(any()) }
    }

    @Test
    fun `getExamUploadPayload omits the team for a submission with no team`() = runTest {
        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "androidId"
        every { NetworkUtils.getDeviceName() } returns "device"
        every { NetworkUtils.getCustomDeviceName(any()) } returns "custom"

        val submission = Submission().apply {
            id = "s1"; userId = "u1"; parentId = "exam1@course1"; type = "exam"
        }

        val result = repository.getExamUploadPayload(submission, null)

        assertNull(result.get("team"))
    }

    @Test
    fun `markSubmissionComplete updates submission through Room`() = runTest {
        val payload = JsonObject().apply { addProperty("name", "Learner") }

        repository.markSubmissionComplete("test_id", payload)

        coVerify { submissionDao.markComplete("test_id", payload.toString()) }
    }

    @Test
    fun `getNormalizedSubmitterName returns name when valid json is provided`() {
        val submission = Submission().apply {
            user = "{\"name\": \"John Doe\", \"other\": \"value\"}"
        }
        val result = repository.getNormalizedSubmitterName(submission)
        assertEquals("John Doe", result)
    }

    @Test
    fun `getNormalizedSubmitterName returns null when name is blank`() {
        val submission = Submission().apply {
            user = "{\"name\": \"   \", \"other\": \"value\"}"
        }
        val result = repository.getNormalizedSubmitterName(submission)
        assertNull(result)
    }

    @Test
    fun `getNormalizedSubmitterName returns null when name key is missing`() {
        val submission = Submission().apply {
            user = "{\"other\": \"value\"}"
        }
        val result = repository.getNormalizedSubmitterName(submission)
        assertNull(result)
    }

    @Test
    fun `getNormalizedSubmitterName returns null when user is malformed json`() {
        val submission = Submission().apply {
            user = "invalid json"
        }
        val result = repository.getNormalizedSubmitterName(submission)
        assertNull(result)
    }

    @Test
    fun `getNormalizedSubmitterName returns null when user is null`() {
        val submission = Submission().apply {
            user = null
        }
        val result = repository.getNormalizedSubmitterName(submission)
        assertNull(result)
    }

    @Test
    fun `getSubmissionProjections filters by type, selects newest per group, resolves submitter name and count`() = runTest {
        val s1 = Submission().apply { id = "1"; parentId = "p1"; type = "survey"; status = "pending"; lastUpdateTime = 100L; userId = "user1" }
        val s2 = Submission().apply { id = "2"; parentId = "p1"; type = "survey"; status = "complete"; lastUpdateTime = 200L; userId = "user1" }
        val s3 = Submission().apply { id = "3"; parentId = "p2"; type = "exam"; status = "complete"; lastUpdateTime = 300L; userId = "user1" }
        val subs = listOf(s1, s2, s3)

        val fallbackUser = UserEntity().apply { id = "user1"; name = "Fallback Name" }
        coEvery { userRepository.getUsersByIds(listOf("user1")) } returns listOf(fallbackUser)

        // Type "survey" returns s1 and s2, grouped by parentId "p1", newest is s2 with count 2
        val projections = repository.getSubmissionProjections(subs, "user1", "survey", "", emptyMap())

        assertEquals(1, projections.size)
        assertEquals("2", projections[0].submission.id)
        assertEquals(2, projections[0].submissionCount)
        assertEquals("Fallback Name", projections[0].submitterName)
    }

    @Test
    fun `getSubmissionProjections filters by query matching exam name`() = runTest {
        val s1 = Submission().apply { id = "1"; parentId = "p1"; type = "exam"; status = "complete"; lastUpdateTime = 100L; userId = "user1" }
        val s2 = Submission().apply { id = "2"; parentId = "p2"; type = "exam"; status = "complete"; lastUpdateTime = 200L; userId = "user1" }
        val subs = listOf(s1, s2)

        val examMap = mapOf<String?, StepExam>(
            "p1" to StepExam().apply { name = "Math Quiz" },
            "p2" to StepExam().apply { name = "Science Test" }
        )

        coEvery { userRepository.getUsersByIds(any()) } returns emptyList()

        val projections = repository.getSubmissionProjections(subs, "user1", "exam", "Math", examMap)

        assertEquals(1, projections.size)
        assertEquals("1", projections[0].submission.id)
    }

    @Test
    fun `getSubmissionProjections ignores surrounding whitespace in query`() = runTest {
        val s1 = Submission().apply { id = "1"; parentId = "p1"; type = "exam"; status = "complete"; lastUpdateTime = 100L; userId = "user1" }
        val s2 = Submission().apply { id = "2"; parentId = "p2"; type = "exam"; status = "complete"; lastUpdateTime = 200L; userId = "user1" }

        val examMap = mapOf<String?, StepExam>(
            "p1" to StepExam().apply { name = "Math Quiz" },
            "p2" to StepExam().apply { name = "Science Test" }
        )

        coEvery { userRepository.getUsersByIds(any()) } returns emptyList()

        val projections = repository.getSubmissionProjections(listOf(s1, s2), "user1", "exam", " Math ", examMap)

        assertEquals(1, projections.size)
        assertEquals("1", projections[0].submission.id)
    }

    @Test
    fun `getNormalizedSubmitterName returns null when user is blank`() {
        val submission = Submission().apply {
            user = "   "
        }
        val result = repository.getNormalizedSubmitterName(submission)
        assertNull(result)
    }

    @Test
    fun `markPhotoUploaded delegates single photo to dao`() = runTest {
        repository.markPhotoUploaded("photo1", "rev1", "remote1")
        coVerify { submitPhotosDao.markUploaded("photo1", "rev1", "remote1") }
    }

    @Test
    fun `markPhotoUploaded ignores null photo id`() = runTest {
        repository.markPhotoUploaded(null, "rev1", "remote1")
        coVerify(exactly = 0) { submitPhotosDao.markUploaded(any(), any(), any()) }
    }

    @Test
    fun `markPhotosUploadedBatch maps PhotoUpload to SubmitPhotosDao UploadedPhoto and delegates to dao`() = runTest {
        val uploads = listOf(
            PhotoUpload(photoId = "photo1", rev = "rev1", remoteId = "remote1"),
            PhotoUpload(photoId = "photo2", rev = "rev2", remoteId = "remote2")
        )
        val expectedDaoUploads = listOf(
            UploadedPhoto(photoId = "photo1", rev = "rev1", remoteId = "remote1"),
            UploadedPhoto(photoId = "photo2", rev = "rev2", remoteId = "remote2")
        )

        repository.markPhotosUploadedBatch(uploads)

        coVerify(exactly = 1) { submitPhotosDao.markUploadedBatch(expectedDaoUploads) }
    }

    @Test
    fun `markPhotosUploadedBatch does not call dao for empty batch`() = runTest {
        repository.markPhotosUploadedBatch(emptyList())
        coVerify(exactly = 0) { submitPhotosDao.markUploadedBatch(any()) }
    }

    @Test
    fun `getPendingExamResults fetches answers in one batched query`() = runTest {
        val s1 = Submission().apply { id = "s1" }
        val s2 = Submission().apply { id = "s2" }
        val s3 = Submission().apply { id = "s3" }
        coEvery { submissionDao.getPendingExamResults() } returns listOf(s1, s2, s3)

        val a1 = Answer(id = "a1", submissionId = "s1")
        val a3 = Answer(id = "a3", submissionId = "s3")
        coEvery { answerDao.getBySubmissionIds(listOf("s1", "s2", "s3")) } returns listOf(a1, a3)

        val results = repository.getPendingExamResults()

        assertEquals(3, results.size)
        assertEquals(listOf(a1), results[0].answers)
        assertTrue(results[1].answers.isNullOrEmpty())
        assertEquals(listOf(a3), results[2].answers)

        coVerify(exactly = 1) { answerDao.getBySubmissionIds(any()) }
        coVerify(exactly = 0) { answerDao.getBySubmissionId(any()) }
    }

    @Test
    fun `getPendingSubmissionsForUpload fetches answers in one batched query`() = runTest {
        val s1 = Submission().apply { id = "s1" }
        val s2 = Submission().apply { id = "s2" }
        val s3 = Submission().apply { id = "s3" }
        coEvery { submissionDao.getPendingSubmissions() } returns listOf(s1, s2, s3)

        val a1 = Answer(id = "a1", submissionId = "s1")
        val a3 = Answer(id = "a3", submissionId = "s3")
        coEvery { answerDao.getBySubmissionIds(listOf("s1", "s2", "s3")) } returns listOf(a1, a3)

        val results = repository.getPendingSubmissionsForUpload()

        assertEquals(3, results.size)
        assertEquals(listOf(a1), results[0].answers)
        assertTrue(results[1].answers.isNullOrEmpty())
        assertEquals(listOf(a3), results[2].answers)

        coVerify(exactly = 1) { answerDao.getBySubmissionIds(any()) }
        coVerify(exactly = 0) { answerDao.getBySubmissionId(any()) }
    }

    @Test
    fun `getExamSubmissionsByUser delegates to submissionDao`() = runTest {
        val expected = listOf(Submission(id = "sub1"))
        coEvery { submissionDao.getExamSubmissionsByUser("user1") } returns expected

        val result = repository.getExamSubmissionsByUser("user1")

        assertEquals(expected, result)
        coVerify(exactly = 1) { submissionDao.getExamSubmissionsByUser("user1") }
    }

    @Test
    fun `getAnswersBySubmissionIds delegates to answerDao`() = runTest {
        val expected = listOf(Answer(id = "ans1"))
        coEvery { answerDao.getBySubmissionIds(listOf("sub1")) } returns expected

        val result = repository.getAnswersBySubmissionIds(listOf("sub1"))

        assertEquals(expected, result)
        coVerify(exactly = 1) { answerDao.getBySubmissionIds(listOf("sub1")) }
    }

    @Test
    fun `getUnuploadedNonSurveySubmissionsByParentIds delegates to submissionDao`() = runTest {
        val expected = listOf(Submission(id = "sub1"))
        coEvery { submissionDao.getUnuploadedNonSurveyByParentIds(listOf("p1")) } returns expected

        val result = repository.getUnuploadedNonSurveySubmissionsByParentIds(listOf("p1"))

        assertEquals(expected, result)
        coVerify(exactly = 1) { submissionDao.getUnuploadedNonSurveyByParentIds(listOf("p1")) }
    }

    @Test
    fun `deleteSubmissionsWithAnswers calls answerDao then submissionDao in order`() = runTest {
        val ids = listOf("sub1", "sub2")
        coEvery { answerDao.deleteBySubmissionIds(ids) } returns 2
        coEvery { submissionDao.deleteByIds(ids) } returns 2

        repository.deleteSubmissionsWithAnswers(ids)

        coVerifyOrder {
            answerDao.deleteBySubmissionIds(ids)
            submissionDao.deleteByIds(ids)
        }
    }

    @Test
    fun `getPendingExamResults preserves the DAO order and sets membershipDoc from teamId`() = runTest {
        val s1 = Submission().apply { id = "s1" }
        val s2 = Submission().apply { id = "s2"; teamId = "team123" }
        val s3 = Submission().apply { id = "s3" }
        coEvery { submissionDao.getPendingExamResults() } returns listOf(s1, s2, s3)
        coEvery { answerDao.getBySubmissionIds(listOf("s1", "s2", "s3")) } returns emptyList()

        val results = repository.getPendingExamResults()

        assertEquals(listOf("s1", "s2", "s3"), results.map { it.id })
        assertNull(results[0].membershipDoc)
        assertNotNull(results[1].membershipDoc)
        assertEquals("team123", results[1].membershipDoc?.teamId)
        assertNull(results[2].membershipDoc)
    }

    @Test
    fun `markSubmissionsUploaded delegates submission updates to dao`() = runTest {
        val expectedDaoUploads = listOf(SubmissionDao.UploadedSubmission("sub-1", "remote-1", "rev-1"))
        coEvery { submissionDao.markUploadedBatch(expectedDaoUploads) } returns emptyList()

        val failed = repository.markSubmissionsUploaded(
            listOf(UploadedItemResult("sub-1", "remote-1", "rev-1", JsonObject()))
        )

        assertEquals(emptyList<UploadedItemResult>(), failed)
        coVerify(exactly = 1) { submissionDao.markUploadedBatch(expectedDaoUploads) }
    }

    @Test
    fun `markSubmissionsUploaded returns failure if dao returns 0`() = runTest {
        val expectedDaoUploads = listOf(SubmissionDao.UploadedSubmission("sub-1", "remote-1", "rev-1"))
        coEvery { submissionDao.markUploadedBatch(expectedDaoUploads) } returns expectedDaoUploads

        val failed = repository.markSubmissionsUploaded(
            listOf(UploadedItemResult("sub-1", "remote-1", "rev-1", JsonObject()))
        )

        assertEquals(1, failed.size)
        assertEquals("sub-1", failed.first().localId)
        coVerify(exactly = 1) { submissionDao.markUploadedBatch(expectedDaoUploads) }
    }

    @Test
    fun `markSubmissionsUploaded empty list no-op does not call dao`() = runTest {
        val failed = repository.markSubmissionsUploaded(emptyList())

        assertTrue(failed.isEmpty())
        coVerify(exactly = 0) { submissionDao.markUploadedBatch(any()) }
    }

    @Test
    fun `markSubmissionsUploaded preserves input order and returns failed items when one missing`() = runTest {
        val r1 = UploadedItemResult("sub-1", "remote-1", "rev-1", JsonObject())
        val r2 = UploadedItemResult("sub-2", "remote-2", "rev-2", JsonObject())
        val r3 = UploadedItemResult("sub-3", "remote-3", "rev-3", JsonObject())
        val allResults = listOf(r1, r2, r3)

        val daoItems = listOf(
            SubmissionDao.UploadedSubmission("sub-1", "remote-1", "rev-1"),
            SubmissionDao.UploadedSubmission("sub-2", "remote-2", "rev-2"),
            SubmissionDao.UploadedSubmission("sub-3", "remote-3", "rev-3")
        )
        // Simulate dao returning only sub-2 as failed
        coEvery { submissionDao.markUploadedBatch(daoItems) } returns listOf(
            SubmissionDao.UploadedSubmission("sub-2", "remote-2", "rev-2")
        )

        val failed = repository.markSubmissionsUploaded(allResults)

        assertEquals(listOf(r2), failed)
        coVerify(exactly = 1) { submissionDao.markUploadedBatch(daoItems) }
    }

    private fun surveyDraft(remoteId: String? = null, status: String = "pending", type: String = "survey") = Submission().apply {
        id = "draft"
        _id = remoteId
        parentId = "exam1@course1"
        userId = "user1"
        this.status = status
        this.type = type
    }

    @Test
    fun `discardAbandonedSurveyRedo removes a local draft of a survey already completed`() = runTest {
        coEvery { submissionDao.getByIds(listOf("draft")) } returns listOf(surveyDraft())
        coEvery { submissionDao.getByParentUserAndStatus("exam1@course1", "user1", "complete") } returns listOf(Submission())

        assertTrue(repository.discardAbandonedSurveyRedo("draft"))

        coVerify { answerDao.deleteBySubmissionIds(listOf("draft")) }
        coVerify { submissionDao.deleteByIds(listOf("draft")) }
    }

    @Test
    fun `discardAbandonedSurveyRedo keeps a first attempt so it can be resumed`() = runTest {
        coEvery { submissionDao.getByIds(listOf("draft")) } returns listOf(surveyDraft())
        coEvery { submissionDao.getByParentUserAndStatus("exam1@course1", "user1", "complete") } returns emptyList()

        assertFalse(repository.discardAbandonedSurveyRedo("draft"))

        coVerify(exactly = 0) { submissionDao.deleteByIds(any()) }
    }

    @Test
    fun `discardAbandonedSurveyRedo keeps drafts that came from the server, exams and finished attempts`() = runTest {
        coEvery { submissionDao.getByParentUserAndStatus(any(), any(), "complete") } returns listOf(Submission())
        listOf(
            surveyDraft(remoteId = "remote-assigned"),
            surveyDraft(type = "exam"),
            surveyDraft(status = "complete"),
        ).forEach { submission ->
            coEvery { submissionDao.getByIds(listOf("draft")) } returns listOf(submission)
            assertFalse(repository.discardAbandonedSurveyRedo("draft"))
        }
        coEvery { submissionDao.getByIds(listOf("draft")) } returns emptyList()
        assertFalse(repository.discardAbandonedSurveyRedo("draft"))

        coVerify(exactly = 0) { submissionDao.deleteByIds(any()) }
    }
}

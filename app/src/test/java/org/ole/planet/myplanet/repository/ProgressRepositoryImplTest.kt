package org.ole.planet.myplanet.repository

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.unmockkAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.data.room.dao.CourseProgressDao
import org.ole.planet.myplanet.data.room.dao.CourseStepDao
import org.ole.planet.myplanet.data.room.dao.CourseStepTask
import org.ole.planet.myplanet.data.room.dao.ExamDao
import org.ole.planet.myplanet.data.room.dao.QuestionDao
import org.ole.planet.myplanet.model.Answer
import org.ole.planet.myplanet.model.CourseProgress
import org.ole.planet.myplanet.model.CourseStep
import org.ole.planet.myplanet.model.ExamQuestion
import org.ole.planet.myplanet.model.MyCourse
import org.ole.planet.myplanet.model.StepExam
import org.ole.planet.myplanet.model.Submission
import org.ole.planet.myplanet.utils.DispatcherProvider

@ExperimentalCoroutinesApi
class ProgressRepositoryImplTest {

    private lateinit var repository: ProgressRepositoryImpl
    private val testDispatcher = StandardTestDispatcher()
    private val dispatcherProvider: DispatcherProvider = org.ole.planet.myplanet.utils.TestDispatcherProvider(testDispatcher)
    private val testScope = TestScope(testDispatcher)
    private lateinit var mockCoursesRepository: CoursesRepository
    private val mockSubmissionsRepository: SubmissionsRepository = mockk(relaxed = true)
    private val courseProgressDao: CourseProgressDao = mockk(relaxed = true)
    private val courseStepDao: CourseStepDao = mockk(relaxed = true)
    private val examDao: ExamDao = mockk(relaxed = true)
    private val questionDao: QuestionDao = mockk(relaxed = true)

    @Before
    fun setUp() {
        mockCoursesRepository = mockk<CoursesRepository>()
        coEvery { mockCoursesRepository.getMyCourses(any()) } returns emptyList()
        repository = spyk(
            ProgressRepositoryImpl(
                dispatcherProvider,
                { mockCoursesRepository },
                { mockk(relaxed = true) },
                { mockSubmissionsRepository },
                courseProgressDao,
                courseStepDao,
                examDao,
                questionDao
            ),
            recordPrivateCalls = true
        )
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun fetchCourseData_executes_successfully() = runTest(testDispatcher) {
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user123") } returns emptyList()
        val result = repository.fetchCourseData("user123")
        assertEquals(JsonArray(), result)
    }

    @Test
    fun testGetCourseProgressRows_wellFormedDocument() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = "course1"
                courseTitle = "Test Course 1"
            }
        )
        val steps = listOf(CourseStep().apply { id = "step1"; courseId = "course1" })
        myCourses[0].courseSteps = steps.toMutableList()

        val exams = listOf(StepExam().apply { id = "exam1"; courseId = "course1"; stepId = "step1" })
        val submissions = listOf(Submission().apply { id = "sub1"; userId = "user1"; parentId = "course1"; type = "exam" })
        val answers = listOf(Answer().apply { submissionId = "sub1"; questionId = "q1"; mistakes = 3 })
        val question = ExamQuestion().apply { id = "q1"; examId = "exam1" }

        coEvery { mockCoursesRepository.getMyCourses("user1") } returns myCourses
        coEvery { courseStepDao.countByCourseIds(listOf("course1")) } returns mapOf("course1" to 1)
        coEvery { courseStepDao.getByCourseIds(listOf("course1")) } returns steps
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", listOf("course1")) } returns listOf(
            CourseProgress().apply { stepNum = 1; courseId = "course1" }
        )
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns submissions
        coEvery { examDao.getByCourseIds(listOf("course1")) } returns exams
        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("sub1")) } returns answers
        coEvery { questionDao.getByIds(listOf("q1")) } returns listOf(question)

        val rows = repository.getCourseProgressRows("user1")
        advanceUntilIdle()

        assertEquals(1, rows.size)
        val row = rows[0]
        assertEquals("course1", row.courseId)
        assertEquals("Test Course 1", row.courseName)
        assertEquals(1, row.progressCurrent)
        assertEquals(1, row.progressMax)
        assertEquals(3, row.mistakes)
        assertEquals(mapOf("0" to 3), row.stepMistake)
    }

    @Test
    fun testGetCourseProgressRows_missingCourseId_skipped() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = null
                courseTitle = "Course without ID"
            },
            MyCourse().apply {
                courseId = "course2"
                courseTitle = "Valid Course"
            }
        )

        coEvery { mockCoursesRepository.getMyCourses("user1") } returns myCourses
        coEvery { courseStepDao.countByCourseIds(any()) } returns emptyMap()
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", any()) } returns emptyList()
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns emptyList()
        coEvery { examDao.getByCourseIds(any()) } returns emptyList()

        val rows = repository.getCourseProgressRows("user1")
        advanceUntilIdle()

        assertEquals(1, rows.size)
        assertEquals("course2", rows[0].courseId)
        assertEquals("Valid Course", rows[0].courseName)
    }

    @Test
    fun testGetCourseProgressRows_noStepMistake_yieldsNull() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = "course1"
                courseTitle = "Course No Submissions"
            }
        )

        coEvery { mockCoursesRepository.getMyCourses("user1") } returns myCourses
        coEvery { courseStepDao.countByCourseIds(any()) } returns emptyMap()
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", any()) } returns emptyList()
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns emptyList()
        coEvery { examDao.getByCourseIds(any()) } returns emptyList()

        val rows = repository.getCourseProgressRows("user1")
        advanceUntilIdle()

        assertEquals(1, rows.size)
        assertEquals("course1", rows[0].courseId)
        assertEquals("Course No Submissions", rows[0].courseName)
        assertNull(rows[0].stepMistake)
        assertNull(rows[0].mistakes)
    }

    @Test
    fun testGetCourseProgressRows_malformedJsonPayloads() = testScope.runTest {
        val jsonArray = JsonArray().apply {
            // Element 0: Non-object primitive (should be skipped)
            add("plain string element")

            // Element 1: JsonNull element (should be skipped)
            add(com.google.gson.JsonNull.INSTANCE)

            // Element 2: Object missing courseId (should be skipped)
            add(JsonObject().apply {
                addProperty("courseName", "No ID")
            })

            // Element 3: Object with JsonNull courseId (should be skipped)
            add(JsonObject().apply {
                add("courseId", com.google.gson.JsonNull.INSTANCE)
                addProperty("courseName", "Null ID")
            })

            // Element 4: Object missing courseName (should be skipped)
            add(JsonObject().apply {
                addProperty("courseId", "c_no_name")
            })

            // Element 5: Object with JsonNull progress and stepMistake
            add(JsonObject().apply {
                addProperty("courseId", "c1")
                addProperty("courseName", "Course 1")
                add("progress", com.google.gson.JsonNull.INSTANCE)
                add("stepMistake", com.google.gson.JsonNull.INSTANCE)
                add("mistakes", com.google.gson.JsonNull.INSTANCE)
            })

            // Element 6: Object with malformed progress type (not JsonObject)
            add(JsonObject().apply {
                addProperty("courseId", "c2")
                addProperty("courseName", "Course 2")
                addProperty("progress", "not an object")
                add("stepMistake", JsonObject().apply {
                    addProperty("step1", 2)
                })
            })

            // Element 7: Valid object
            add(JsonObject().apply {
                addProperty("courseId", "c3")
                addProperty("courseName", "Course 3")
                add("progress", JsonObject().apply {
                    addProperty("current", 2)
                    addProperty("max", 5)
                })
                addProperty("mistakes", 1)
                add("stepMistake", JsonObject().apply {
                    addProperty("step1", 1)
                })
            })
        }

        coEvery { repository.fetchCourseData("user1") } returns jsonArray

        val rows = repository.getCourseProgressRows("user1")
        advanceUntilIdle()

        // Elements 0, 1, 2, 3, 4 skipped -> 3 valid rows (Elements 5, 6, 7)
        assertEquals(3, rows.size)

        // Element 5: null progress, null mistakes, null stepMistake
        assertEquals("c1", rows[0].courseId)
        assertEquals("Course 1", rows[0].courseName)
        assertNull(rows[0].progressCurrent)
        assertNull(rows[0].progressMax)
        assertNull(rows[0].mistakes)
        assertNull(rows[0].stepMistake)

        // Element 6: non-object progress -> progressCurrent & progressMax are null
        assertEquals("c2", rows[1].courseId)
        assertEquals("Course 2", rows[1].courseName)
        assertNull(rows[1].progressCurrent)
        assertNull(rows[1].progressMax)
        assertEquals(mapOf("step1" to 2), rows[1].stepMistake)

        // Element 7: fully valid
        assertEquals("c3", rows[2].courseId)
        assertEquals("Course 3", rows[2].courseName)
        assertEquals(2, rows[2].progressCurrent)
        assertEquals(5, rows[2].progressMax)
        assertEquals(1, rows[2].mistakes)
        assertEquals(mapOf("step1" to 1), rows[2].stepMistake)
    }

    @Test
    fun testGetCurrentProgress_EmptyProgress() = testScope.runTest {
        val steps = listOf(
            CourseStep().apply { id = "step1" },
            CourseStep().apply { id = "step2" }
        )

        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns emptyList()

        val progress = repository.getCurrentProgress(steps, "user1", "course1")
        advanceUntilIdle()
        assertEquals(0, progress)
    }

    @Test
    fun testGetCurrentProgress_GapsInSteps() = testScope.runTest {
        val steps = listOf(
            CourseStep().apply { id = "step1" },
            CourseStep().apply { id = "step2" },
            CourseStep().apply { id = "step3" },
            CourseStep().apply { id = "step4" }
        )

        val progresses = listOf(
            CourseProgress().apply { stepNum = 1 },
            CourseProgress().apply { stepNum = 3 }
        )

        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns progresses

        var progress = repository.getCurrentProgress(steps, "user1", "course1")
        advanceUntilIdle()
        assertEquals(1, progress)

        val progresses2 = listOf(
            CourseProgress().apply { stepNum = 1 },
            CourseProgress().apply { stepNum = 2 },
            CourseProgress().apply { stepNum = 3 }
        )

        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns progresses2

        progress = repository.getCurrentProgress(steps, "user1", "course1")
        advanceUntilIdle()
        assertEquals(3, progress)
    }

    @Test
    fun testGetCurrentProgress_FullyCompleted() = testScope.runTest {
        val steps = listOf(
            CourseStep().apply { id = "step1" },
            CourseStep().apply { id = "step2" }
        )

        val progresses = listOf(
            CourseProgress().apply { stepNum = 1 },
            CourseProgress().apply { stepNum = 2 }
        )

        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns progresses

        val progress = repository.getCurrentProgress(steps, "user1", "course1")
        advanceUntilIdle()
        assertEquals(2, progress)
    }

    @Test
    fun testFetchCourseData_PopulatesFieldsCorrectly() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = "course1"
                courseTitle = "Test Course"
            }
        )

        val steps = listOf(
            CourseStep().apply { id = "step1"; courseId = "course1" }
        )
        myCourses[0].courseSteps = steps.toMutableList()

        val exams = listOf(
            StepExam().apply {
                id = "exam1"
                courseId = "course1"
                stepId = "step1"
            }
        )

        val submissions = listOf(
            Submission().apply {
                id = "sub1"
                userId = "user1"
                parentId = "course1"
                type = "exam"
            }
        )

        val answers = listOf(
            Answer().apply {
                submissionId = "sub1"
                questionId = "q1"
                mistakes = 2
            }
        )

        val question = ExamQuestion().apply {
            id = "q1"
            examId = "exam1"
        }

        coEvery { mockCoursesRepository.getMyCourses(any()) } returns myCourses

        coEvery { courseStepDao.countByCourseIds(listOf("course1")) } returns mapOf("course1" to steps.size)
        coEvery { courseStepDao.getByCourseIds(listOf("course1")) } returns steps

        coEvery { courseProgressDao.getByUserAndCourseIds("user1", listOf("course1")) } returns listOf(CourseProgress().apply {
            stepNum = 1
            courseId = "course1"
        })

        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns submissions.map { submission ->
            Submission(id = submission.id ?: "submission", parentId = submission.parentId, userId = submission.userId, type = submission.type)
        }

        coEvery { examDao.getByCourseIds(listOf("course1")) } returns exams.map { exam ->
            StepExam(id = exam.id ?: "exam", courseId = exam.courseId, stepId = exam.stepId, type = exam.type)
        }

        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("sub1")) } returns answers.map { answer ->
            Answer(
                id = answer.id ?: "answer",
                questionId = answer.questionId,
                submissionId = answer.submissionId,
                mistakes = answer.mistakes,
            )
        }

        coEvery { questionDao.getByIds(listOf("q1")) } returns listOf(
            ExamQuestion(id = question.id ?: "q1", examId = question.examId)
        )

        val data = repository.fetchCourseData("user1")
        advanceUntilIdle()

        assertEquals(1, data.size())
        val obj = data[0].asJsonObject

        assertEquals("Test Course", obj.get("courseName").asString)
        assertEquals("course1", obj.get("courseId").asString)

        val progress = obj.get("progress").asJsonObject
        assertEquals(1, progress.get("max").asInt)
        assertEquals(1, progress.get("current").asInt)

        assertEquals(2, obj.get("mistakes").asInt)

        val stepMistake = obj.get("stepMistake").asJsonObject
        assertEquals(2, stepMistake.get("0").asInt)
    }

    @Test
    fun testFetchCourseData_stepMistakesCoverEverySubmission() = testScope.runTest {
        coEvery { mockCoursesRepository.getMyCourses(any()) } returns listOf(
            MyCourse().apply { courseId = "course1"; courseTitle = "Test Course" }
        )
        coEvery { courseStepDao.countByCourseIds(listOf("course1")) } returns mapOf("course1" to 2)
        coEvery { courseStepDao.getByCourseIds(listOf("course1")) } returns listOf(
            CourseStep(id = "step1", courseId = "course1"), CourseStep(id = "step2", courseId = "course1")
        )
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", listOf("course1")) } returns emptyList()
        coEvery { examDao.getByCourseIds(listOf("course1")) } returns listOf(
            StepExam(id = "exam1", courseId = "course1", stepId = "step1"),
            StepExam(id = "exam2", courseId = "course1", stepId = "step2")
        )
        // One submission per step's exam
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns listOf(
            Submission(id = "sub1", parentId = "course1", userId = "user1", type = "exam"),
            Submission(id = "sub2", parentId = "course1", userId = "user1", type = "exam")
        )
        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("sub1", "sub2")) } returns listOf(
            Answer(id = "a1", questionId = "q1", submissionId = "sub1", mistakes = 2),
            Answer(id = "a2", questionId = "q2", submissionId = "sub2", mistakes = 3)
        )
        coEvery { questionDao.getByIds(listOf("q1", "q2")) } returns listOf(
            ExamQuestion(id = "q1", examId = "exam1"),
            ExamQuestion(id = "q2", examId = "exam2")
        )

        val obj = repository.fetchCourseData("user1")[0].asJsonObject
        advanceUntilIdle()

        assertEquals(5, obj.get("mistakes").asInt)
        val stepMistake = obj.get("stepMistake").asJsonObject
        assertEquals(2, stepMistake.get("0").asInt)
        assertEquals(3, stepMistake.get("1").asInt)
    }

    @Test
    fun testFetchCourseData_stepMistakeKeyedByExamStepNotExamOrder() = testScope.runTest {
        // A course whose only exam sits on step 4 of 6 must report it under step index 3,
        // not under 0 because it is the course's first exam.
        val steps = (1..6).map { CourseStep(id = "step$it", courseId = "course1") }
        coEvery { mockCoursesRepository.getMyCourses(any()) } returns listOf(
            MyCourse().apply { courseId = "course1"; courseTitle = "Test Course" }
        )
        coEvery { courseStepDao.countByCourseIds(listOf("course1")) } returns mapOf("course1" to steps.size)
        coEvery { courseStepDao.getByCourseIds(listOf("course1")) } returns steps
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", listOf("course1")) } returns emptyList()
        coEvery { examDao.getByCourseIds(listOf("course1")) } returns listOf(
            StepExam(id = "exam1", courseId = "course1", stepId = "step4")
        )
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns listOf(
            Submission(id = "sub1", parentId = "exam1@course1", userId = "user1", type = "exam")
        )
        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("sub1")) } returns listOf(
            Answer(id = "a1", questionId = "q1", submissionId = "sub1", mistakes = 2)
        )
        coEvery { questionDao.getByIds(listOf("q1")) } returns listOf(ExamQuestion(id = "q1", examId = "exam1"))

        val obj = repository.fetchCourseData("user1")[0].asJsonObject
        advanceUntilIdle()

        val stepMistake = obj.get("stepMistake").asJsonObject
        assertEquals(setOf("3"), stepMistake.keySet())
        assertEquals(2, stepMistake.get("3").asInt)
    }

    @Test
    fun testFetchCourseData_examOnUnknownStep_countsInTotalOnly() = testScope.runTest {
        coEvery { mockCoursesRepository.getMyCourses(any()) } returns listOf(
            MyCourse().apply { courseId = "course1"; courseTitle = "Test Course" }
        )
        coEvery { courseStepDao.countByCourseIds(listOf("course1")) } returns mapOf("course1" to 1)
        coEvery { courseStepDao.getByCourseIds(listOf("course1")) } returns listOf(CourseStep(id = "step1", courseId = "course1"))
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", listOf("course1")) } returns emptyList()
        coEvery { examDao.getByCourseIds(listOf("course1")) } returns listOf(
            StepExam(id = "exam1", courseId = "course1", stepId = "deletedStep")
        )
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns listOf(
            Submission(id = "sub1", parentId = "exam1@course1", userId = "user1", type = "exam")
        )
        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("sub1")) } returns listOf(
            Answer(id = "a1", questionId = "q1", submissionId = "sub1", mistakes = 4)
        )
        coEvery { questionDao.getByIds(listOf("q1")) } returns listOf(ExamQuestion(id = "q1", examId = "exam1"))

        val obj = repository.fetchCourseData("user1")[0].asJsonObject
        advanceUntilIdle()

        assertEquals(4, obj.get("mistakes").asInt)
        assertEquals(0, obj.get("stepMistake").asJsonObject.size())
    }

    @Test
    fun testFetchCourseData_loadsAnswersOnceForAllCourses() = testScope.runTest {
        coEvery { mockCoursesRepository.getMyCourses(any()) } returns listOf(
            MyCourse().apply { courseId = "course1"; courseTitle = "Course 1" },
            MyCourse().apply { courseId = "course2"; courseTitle = "Course 2" }
        )
        coEvery { courseStepDao.countByCourseIds(any()) } returns mapOf("course1" to 1, "course2" to 1)
        coEvery { courseProgressDao.getByUserAndCourseIds(any(), any()) } returns emptyList()
        coEvery { examDao.getByCourseIds(any()) } returns listOf(
            StepExam(id = "exam1", courseId = "course1"), StepExam(id = "exam2", courseId = "course2")
        )
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns listOf(
            Submission(id = "sub1", parentId = "course1", userId = "user1", type = "exam"),
            Submission(id = "sub2", parentId = "course2", userId = "user1", type = "exam")
        )
        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(any()) } returns listOf(
            Answer(id = "a1", questionId = "q1", submissionId = "sub1", mistakes = 2),
            Answer(id = "a2", questionId = "q2", submissionId = "sub2", mistakes = 3)
        )
        coEvery { questionDao.getByIds(any()) } returns listOf(
            ExamQuestion(id = "q1", examId = "exam1"),
            ExamQuestion(id = "q2", examId = "exam2")
        )

        val result = repository.fetchCourseData("user1")
        advanceUntilIdle()

        // Each course still gets only its own mistakes...
        assertEquals(2, result[0].asJsonObject.get("mistakes").asInt)
        assertEquals(3, result[1].asJsonObject.get("mistakes").asInt)
        // ...but answers and questions are loaded once, not once per course.
        coVerify(exactly = 1) { mockSubmissionsRepository.getAnswersBySubmissionIds(any()) }
        coVerify(exactly = 1) { questionDao.getByIds(any()) }
    }

    @Test
    fun testGetCourseProgress() = testScope.runTest {
        val courseIds = listOf("course1", "course2")
        val steps1 = listOf(CourseStep().apply { courseId = "course1" })
        val steps2 = listOf(CourseStep().apply { courseId = "course2" }, CourseStep().apply { courseId = "course2" })

        val progresses1 = listOf(CourseProgress().apply { courseId = "course1"; stepNum = 1 })

        coEvery { courseStepDao.countByCourseIds(courseIds) } returns mapOf(
            "course1" to steps1.size, "course2" to steps2.size
        )

        coEvery { courseProgressDao.getByUserAndCourseIds("user1", courseIds) } returns progresses1

        val result = repository.getCourseProgress(courseIds, "user1")
        advanceUntilIdle()

        assertEquals(2, result.size)
        assertEquals(1, result["course1"]?.max)
        assertEquals(1, result["course1"]?.current)

        assertEquals(2, result["course2"]?.max)
        assertEquals(0, result["course2"]?.current)
    }

    @Test
    fun testGetCourseProgress_stepNumBeyondCount_isIgnored() = testScope.runTest {
        val courseIds = listOf("course1")
        coEvery { courseStepDao.countByCourseIds(courseIds) } returns mapOf("course1" to 2)
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", courseIds) } returns listOf(
            CourseProgress().apply { courseId = "course1"; stepNum = 1 },
            CourseProgress().apply { courseId = "course1"; stepNum = 3 }
        )

        val result = repository.getCourseProgress(courseIds, "user1")
        advanceUntilIdle()

        assertEquals(2, result["course1"]?.max)
        assertEquals(1, result["course1"]?.current)
    }

    @Test
    fun testGetCourseProgress_noSteps_yieldsZeros() = testScope.runTest {
        val courseIds = listOf("course1")
        coEvery { courseStepDao.countByCourseIds(courseIds) } returns emptyMap()
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", courseIds) } returns listOf(
            CourseProgress().apply { courseId = "course1"; stepNum = 1 }
        )

        val result = repository.getCourseProgress(courseIds, "user1")
        advanceUntilIdle()

        assertEquals(1, result.size)
        assertEquals(0, result["course1"]?.max)
        assertEquals(0, result["course1"]?.current)
    }

    @Test
    fun testGetCourseProgress_courseAbsentFromCountMap_getsZeros() = testScope.runTest {
        val courseIds = listOf("course1", "course2")
        coEvery { courseStepDao.countByCourseIds(courseIds) } returns mapOf("course1" to 1)
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", courseIds) } returns emptyList()

        val result = repository.getCourseProgress(courseIds, "user1")
        advanceUntilIdle()

        assertEquals(2, result.size)
        assertEquals(1, result["course1"]?.max)
        assertEquals(0, result["course2"]?.max)
        assertEquals(0, result["course2"]?.current)
    }

    @Test
    fun testGetCourseProgress_doesNotLoadFullStepRows() = testScope.runTest {
        val courseIds = listOf("course1")
        coEvery { courseStepDao.countByCourseIds(courseIds) } returns mapOf("course1" to 3)
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", courseIds) } returns emptyList()

        val result = repository.getCourseProgress(courseIds, "user1")
        advanceUntilIdle()

        assertEquals(3, result["course1"]?.max)
        coVerify(exactly = 0) { courseStepDao.getByCourseIds(any()) }
    }

    @Test
    fun testGetProgressRecords() = testScope.runTest {
        val progresses = listOf(
            CourseProgress().apply { userId = "user1"; courseId = "course1" },
            CourseProgress().apply { userId = "user1"; courseId = "course2" }
        )

        coEvery { courseProgressDao.getByUser("user1") } returns progresses

        val result = repository.getProgressRecords("user1")
        advanceUntilIdle()

        assertEquals(2, result.size)
        assertEquals("course1", result[0].courseId)
    }

    @Test
    fun testGetCompletedCourses() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = "course1"
                courseTitle = "Course 1"
                setNumberOfSteps(1)
            },
            MyCourse().apply {
                courseId = "course2"
                courseTitle = "Course 2"
                setNumberOfSteps(2)
            }
        )

        val progresses = listOf(
            CourseProgress().apply { courseId = "course1"; stepNum = 1; passed = true },
            CourseProgress().apply { courseId = "course2"; stepNum = 1; passed = true }
        )

        coEvery { mockCoursesRepository.getMyCourses("user1") } returns myCourses
        coEvery { courseProgressDao.getByUser("user1") } returns progresses

        val result = repository.getCompletedCourses("user1")
        advanceUntilIdle()

        assertEquals(1, result.size)
        assertEquals("course1", result[0].courseId)
        assertEquals("Course 1", result[0].courseTitle)
    }

    @Test
    fun testHasUserCompletedSync() = testScope.runTest {
        val activitiesRepo = mockk<ActivitiesRepository>()
        val localRepository = ProgressRepositoryImpl(
            dispatcherProvider,
            { mockCoursesRepository },
            { activitiesRepo },
            { mockSubmissionsRepository },
            courseProgressDao,
            courseStepDao,
            examDao,
            questionDao
        )

        coEvery { activitiesRepo.hasUserCompletedSync("user1") } returns true

        val result = localRepository.hasUserCompletedSync("user1")
        advanceUntilIdle()

        assertEquals(true, result)

        coEvery { activitiesRepo.hasUserCompletedSync("user1") } returns false

        val result2 = localRepository.hasUserCompletedSync("user1")
        advanceUntilIdle()

        assertEquals(false, result2)
    }

    @Test
    fun testSaveCourseProgress() = testScope.runTest {
        coEvery { courseProgressDao.findByCourseUserAndStep("course1", "user1", 1) } returns null

        repository.saveCourseProgress("user1", "planet1", "parent1", "course1", 1, true)
        advanceUntilIdle()

        coVerify {
            courseProgressDao.upsert(match { progress ->
                progress.courseId == "course1" &&
                    progress.userId == "user1" &&
                    progress.stepNum == 1 &&
                    progress.passed &&
                    progress.createdOn == "planet1" &&
                    progress.parentCode == "parent1"
            })
        }
    }

    @Test
    fun testInsertCourseProgressFromSync() = testScope.runTest {
        val doc1 = JsonObject().apply {
            addProperty("_id", "doc1")
            addProperty("courseId", "course1")
            addProperty("userId", "user1")
            addProperty("stepNum", 1)
            addProperty("passed", true)
        }
        coEvery { courseProgressDao.getByIds(listOf("doc1")) } returns emptyList()
        coEvery { courseProgressDao.getByCourseUsersAndSteps(listOf(Triple("course1", "user1", 1))) } returns emptyList()

        repository.insertCourseProgressFromSync(listOf(doc1))

        coVerify {
            courseProgressDao.upsertFromSync(match { progress ->
                progress.size == 1 &&
                    progress.first().id == "doc1" &&
                    progress.first()._id == "doc1" &&
                    progress.first().courseId == "course1" &&
                    progress.first().userId == "user1" &&
                    progress.first().stepNum == 1 &&
                    progress.first().passed
            }, eq(emptyList()))
        }
    }

    @Test
    fun testInsertCourseProgressFromSync_dedup() = testScope.runTest {
        val doc1 = JsonObject().apply {
            addProperty("_id", "doc1")
            addProperty("courseId", "course1")
            addProperty("userId", "user1")
            addProperty("stepNum", 1)
            addProperty("passed", false)
        }
        val existingProgress = CourseProgress().apply {
            id = "local1"
            _id = null
            passed = true
            courseId = "course1"
            userId = "user1"
            stepNum = 1
        }
        coEvery { courseProgressDao.getByIds(listOf("doc1")) } returns emptyList()
        coEvery { courseProgressDao.getByCourseUsersAndSteps(listOf(Triple("course1", "user1", 1))) } returns listOf(existingProgress)

        repository.insertCourseProgressFromSync(listOf(doc1))

        coVerify {
            courseProgressDao.upsertFromSync(match { progress ->
                progress.size == 1 &&
                    progress.first().id == "doc1" &&
                    progress.first()._id == "doc1" &&
                    progress.first().passed &&
                    progress.first().isUpdated
            }, eq(listOf("local1")))
        }
    }

    @Test
    fun saveCourseProgress_flagsAnUploadedRowWhenItsPassIsSaved() = testScope.runTest {
        coEvery { courseProgressDao.findByCourseUserAndStep("course1", "user1", 2) } returns CourseProgress().apply {
            id = "doc1"; _id = "doc1"; courseId = "course1"; userId = "user1"; stepNum = 2
        }

        repository.saveCourseProgress("user1", "planet", "parent", "course1", 2, true)

        coVerify { courseProgressDao.upsert(match { it.passed && it.isUpdated }) }
    }

    @Test
    fun testGetCompletedCourses_nullSteps() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = "course1"
                courseTitle = "Course 1"
                setNumberOfSteps(null)
            }
        )

        val progresses = listOf(
            CourseProgress().apply { courseId = "course1"; stepNum = 1; passed = true }
        )

        coEvery { mockCoursesRepository.getMyCourses("user1") } returns myCourses
        coEvery { courseProgressDao.getByUser("user1") } returns progresses

        val result = repository.getCompletedCourses("user1")
        advanceUntilIdle()

        assertEquals(0, result.size)
    }

    @Test
    fun testGetCompletedCourses_duplicatePassedRecordsCountOnce() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = "course1"
                courseTitle = "Course 1"
                setNumberOfSteps(2)
            }
        )

        val progresses = listOf(
            CourseProgress().apply { courseId = "course1"; stepNum = 1; passed = true },
            CourseProgress().apply { courseId = "course1"; stepNum = 1; passed = true },
            CourseProgress().apply { courseId = "course1"; stepNum = 2; passed = true }
        )

        coEvery { mockCoursesRepository.getMyCourses("user1") } returns myCourses
        coEvery { courseProgressDao.getByUser("user1") } returns progresses

        val result = repository.getCompletedCourses("user1")
        advanceUntilIdle()

        assertEquals(1, result.size)
        assertEquals("course1", result[0].courseId)
    }

    @Test
    fun testGetCompletedCourses_failedRecordsIgnored() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = "course1"
                courseTitle = "Course 1"
                setNumberOfSteps(2)
            }
        )

        val progresses = listOf(
            CourseProgress().apply { courseId = "course1"; stepNum = 1; passed = true },
            CourseProgress().apply { courseId = "course1"; stepNum = 2; passed = false }
        )

        coEvery { mockCoursesRepository.getMyCourses("user1") } returns myCourses
        coEvery { courseProgressDao.getByUser("user1") } returns progresses

        val result = repository.getCompletedCourses("user1")
        advanceUntilIdle()

        assertEquals(0, result.size)
    }

    @Test
    fun testGetCompletedCourses_zeroTotalStepsExcluded() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = "course1"
                courseTitle = "Course 1"
                setNumberOfSteps(0)
            }
        )

        val progresses = listOf(
            CourseProgress().apply { courseId = "course1"; stepNum = 1; passed = true }
        )

        coEvery { mockCoursesRepository.getMyCourses("user1") } returns myCourses
        coEvery { courseProgressDao.getByUser("user1") } returns progresses

        val result = repository.getCompletedCourses("user1")
        advanceUntilIdle()

        assertEquals(0, result.size)
    }

    @Test
    fun testFindProgressForCourse() {
        val jsonArray = JsonArray()
        val course1 = JsonObject().apply {
            addProperty("courseId", "course1")
            add("progress", JsonObject().apply { addProperty("max", 10) })
        }
        val course2 = JsonObject().apply {
            addProperty("courseId", "course2")
            add("progress", JsonObject().apply { addProperty("max", 20) })
        }
        jsonArray.add(course1)
        jsonArray.add(course2)

        val result1 = repository.findProgressForCourse(jsonArray, "course1")
        assertEquals(10, result1?.get("max")?.asInt)

        val result2 = repository.findProgressForCourse(jsonArray, "course3")
        assertNull(result2)
    }

    @Test
    fun testFindProgressForCourse_emptyArray() {
        val jsonArray = JsonArray()
        val result = repository.findProgressForCourse(jsonArray, "course1")
        assertNull(result)
    }

    @Test
    fun testFindProgressForCourse_missingProgress() {
        val jsonArray = JsonArray()
        val course1 = JsonObject().apply {
            addProperty("courseId", "course1")
        }
        jsonArray.add(course1)

        val result = repository.findProgressForCourse(jsonArray, "course1")
        assertNull(result)
    }


    @Test
    fun testFetchCourseData_SubmissionsGrouping() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = "course1"
                courseTitle = "Course 1"
            },
            MyCourse().apply {
                courseId = "course10"
                courseTitle = "Course 10"
            }
        )

        val exams = listOf(
            StepExam().apply { id = "exam1"; courseId = "course1" },
            StepExam().apply { id = "exam10"; courseId = "course10" }
        )

        val questions = listOf(
            ExamQuestion().apply { id = "q1"; examId = "exam1" },
            ExamQuestion().apply { id = "q10"; examId = "exam10" }
        )

        val submissions = listOf(
            // Normal parent (course1) -> sub1 (5 mistakes)
            Submission().apply {
                id = "sub1"
                userId = "user1"
                parentId = "exam1@course1"
                type = "exam"
            },
            // Missing parent -> sub3
            Submission().apply {
                id = "sub3"
                userId = "user1"
                parentId = null
                type = "exam"
            },
            // Substring collision (course10, which contains "course1") -> sub4 (20 mistakes)
            Submission().apply {
                id = "sub4"
                userId = "user1"
                parentId = "exam10@course10"
                type = "exam"
            }
        )

        val answers = listOf(
            Answer().apply { id = "a1"; submissionId = "sub1"; questionId = "q1"; mistakes = 5 },
            Answer().apply { id = "a4"; submissionId = "sub4"; questionId = "q10"; mistakes = 20 }
        )

        coEvery { mockCoursesRepository.getMyCourses(any()) } returns myCourses
        coEvery { courseProgressDao.getByUserAndCourseIds(any(), any()) } returns emptyList()
        coEvery { courseStepDao.countByCourseIds(any()) } returns emptyMap()
        coEvery { examDao.getByCourseIds(listOf("course1", "course10")) } returns exams
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns submissions
        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(any()) } returns answers
        coEvery { questionDao.getByIds(any()) } returns questions

        val data = repository.fetchCourseData("user1")
        advanceUntilIdle()

        assertEquals(2, data.size())

        // Under correct grouping, course1 gets sub1 (5) = 5 mistakes.
        val obj1 = data[0].asJsonObject
        assertEquals("course1", obj1.get("courseId").asString)
        assertEquals(5, obj1.get("mistakes")?.asInt ?: 0)

        // Under correct grouping, course10 gets sub4 = 20 mistakes.
        // If substring collision fails, course10 might lose sub4 -> 0 mistakes.
        val obj10 = data[1].asJsonObject
        assertEquals("course10", obj10.get("courseId").asString)
        assertEquals(20, obj10.get("mistakes")?.asInt ?: 0)
    }

    @Test
    fun testFetchCourseData_EmptyCourses() = testScope.runTest {
        coEvery { mockCoursesRepository.getMyCourses("user1") } returns emptyList()

        val data = repository.fetchCourseData("user1")
        advanceUntilIdle()

        assertEquals(0, data.size())
    }

    @Test
    fun testGetCurrentProgress_OutOfBoundsStepNum() = testScope.runTest {
        val steps = listOf(
            CourseStep().apply { id = "step1" },
            CourseStep().apply { id = "step2" }
        )

        // Step numbers are 1-indexed for calculateCurrentProgress,
        // 0 and 3 are out of bounds for size 2
        val progresses = listOf(
            CourseProgress().apply { stepNum = 0 },
            CourseProgress().apply { stepNum = 3 }
        )

        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns progresses

        val progress = repository.getCurrentProgress(steps, "user1", "course1")
        advanceUntilIdle()

        // Progress should be 0 because valid steps (1 and 2) are not completed
        assertEquals(0, progress)
    }

    @Test
    fun testGetCompletedCourses_InvalidIdOrTitle() = testScope.runTest {
        val myCourses = listOf(
            MyCourse().apply {
                courseId = "" // Invalid ID
                courseTitle = "Course 1"
                setNumberOfSteps(1)
            },
            MyCourse().apply {
                courseId = "course2"
                courseTitle = "" // Invalid title
                setNumberOfSteps(1)
            },
            MyCourse().apply {
                courseId = "course3"
                courseTitle = "Course 3"
                setNumberOfSteps(1)
            }
        )

        val progresses = listOf(
            CourseProgress().apply { courseId = ""; stepNum = 1; passed = true },
            CourseProgress().apply { courseId = "course2"; stepNum = 1; passed = true },
            CourseProgress().apply { courseId = "course3"; stepNum = 1; passed = true }
        )

        coEvery { mockCoursesRepository.getMyCourses("user1") } returns myCourses
        coEvery { courseProgressDao.getByUser("user1") } returns progresses

        val result = repository.getCompletedCourses("user1")
        advanceUntilIdle()

        assertEquals(1, result.size)
        assertEquals("course3", result[0].courseId)
        assertEquals("Course 3", result[0].courseTitle)
    }

    @Test
    fun testSaveCourseProgress_UpdatesExistingRecord() = testScope.runTest {
        val existingProgress = CourseProgress().apply {
            id = "existingId"
            courseId = "course1"
            userId = "user1"
            stepNum = 1
            passed = true
        }

        coEvery { courseProgressDao.findByCourseUserAndStep("course1", "user1", 1) } returns existingProgress

        // Save progress with passed = null, existing passed should remain true
        repository.saveCourseProgress("user1", "planet1", "parent1", "course1", 1, null)
        advanceUntilIdle()

        coVerify {
            courseProgressDao.upsert(match { progress ->
                progress.id == "existingId" &&
                    progress.courseId == "course1" &&
                    progress.userId == "user1" &&
                    progress.stepNum == 1 &&
                    progress.passed == true && // passed should remain true
                    progress.createdOn == "planet1" &&
                    progress.parentCode == "parent1"
            })
        }
    }

    @Test
    fun testInsertCourseProgressFromSync_EmptyDocs() = testScope.runTest {
        repository.insertCourseProgressFromSync(emptyList())
        advanceUntilIdle()

        // DAO methods should not be called with an empty list
        coVerify(exactly = 0) { courseProgressDao.upsertFromSync(any(), any()) }
    }

    @Test
    fun testInsertCourseProgressFromSync_BlankIdsAndDuplicates() = testScope.runTest {
        val doc1 = JsonObject().apply {
            addProperty("_id", "doc1")
            addProperty("courseId", "course1")
            addProperty("userId", "user1")
            addProperty("stepNum", 1)
            addProperty("passed", true)
        }
        val doc2 = JsonObject().apply {
            addProperty("_id", "")
            addProperty("courseId", "course1")
            addProperty("userId", "")
            addProperty("stepNum", 1)
            addProperty("passed", false)
        }
        val doc3 = JsonObject().apply {
            addProperty("_id", "doc2")
            addProperty("courseId", "course2")
            addProperty("userId", "user1")
            addProperty("stepNum", 2)
            addProperty("passed", true)
        }

        coEvery { courseProgressDao.getByIds(listOf("doc1", "doc2")) } returns emptyList()
        coEvery { courseProgressDao.getByCourseUsersAndSteps(listOf(Triple("course1", "user1", 1), Triple("course2", "user1", 2))) } returns emptyList()

        repository.insertCourseProgressFromSync(listOf(doc1, doc2, doc3))

        coVerify {
            courseProgressDao.getByIds(listOf("doc1", "doc2"))
            courseProgressDao.getByCourseUsersAndSteps(listOf(Triple("course1", "user1", 1), Triple("course2", "user1", 2)))
            courseProgressDao.upsertFromSync(match { progresses ->
                progresses.size == 3 &&
                    progresses[0].id == "doc1" &&
                    progresses[1].id == "" &&
                    progresses[2].id == "doc2"
            }, eq(emptyList()))
        }
    }

    private fun gatedSteps() = listOf(
        CourseStep(id = "step1", courseId = "course1"),
        CourseStep(id = "step2", courseId = "course1", passingRequired = true),
        CourseStep(id = "step3", courseId = "course1"),
        CourseStep(id = "step4", courseId = "course1", passingRequired = true)
    )

    private fun gatedExams() = listOf(
        StepExam(id = "exam2", stepId = "step2", courseId = "course1", type = "courses",
            totalMarks = 50, passingPercentage = "58", noOfQuestions = 5),
        StepExam(id = "exam4", stepId = "step4", courseId = "course1", type = "courses",
            totalMarks = 0, noOfQuestions = 2)
    )

    private fun attempt(id: String, grade: Long, vararg answerGrades: Int) = Submission(
        id = id, grade = grade, status = "complete",
        answers = answerGrades.map { Answer(grade = it) }.toMutableList()
    )

    @Test
    fun getBlockingStepIndex_isTheFirstRequiredStepWithoutAStoredPass() = testScope.runTest {
        coEvery { examDao.getByCourseIdAndType("course1", "courses") } returns gatedExams()
        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns listOf(
            CourseProgress().apply { stepNum = 1; passed = true },
            CourseProgress().apply { stepNum = 2; passed = false }
        )

        assertEquals(1, repository.getBlockingStepIndex(gatedSteps(), "user1", "course1"))
    }

    @Test
    fun getBlockingStepIndex_storedPassUnlocksAndMovesTheLockOn() = testScope.runTest {
        coEvery { examDao.getByCourseIdAndType("course1", "courses") } returns gatedExams()
        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns listOf(
            CourseProgress().apply { stepNum = 2; passed = false },
            CourseProgress().apply { stepNum = 2; passed = true }
        )

        assertEquals(3, repository.getBlockingStepIndex(gatedSteps(), "user1", "course1"))
    }

    @Test
    fun getBlockingStepIndex_ignoresStepsWithoutTheFlagOrWithoutQuestions() = testScope.runTest {
        val steps = listOf(
            CourseStep(id = "step1", courseId = "course1"),
            CourseStep(id = "step2", courseId = "course1", passingRequired = true)
        )
        coEvery { examDao.getByCourseIdAndType("course1", "courses") } returns listOf(
            StepExam(id = "exam1", stepId = "step1", type = "courses", totalMarks = 10, noOfQuestions = 2),
            StepExam(id = "exam2", stepId = "step2", type = "courses", totalMarks = 10, noOfQuestions = 0)
        )
        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns emptyList()

        assertEquals(-1, repository.getBlockingStepIndex(steps, "user1", "course1"))
    }

    @Test
    fun saveEarnedExamPasses_savesAPassForAnExactPassMark() = testScope.runTest {
        coEvery { courseProgressDao.findByCourseUserAndStep(any(), any(), any()) } returns null
        coEvery { examDao.getByCourseIdAndType("course1", "courses") } returns gatedExams()
        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns emptyList()
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns listOf(
            attempt("a1", 28).apply { parentId = "exam2@course1" },
            attempt("a2", 29).apply { parentId = "exam2@course1" }
        )
        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("a1", "a2")) } returns emptyList()

        repository.saveEarnedExamPasses(gatedSteps(), "user1", "planet1", "parent1", "course1")

        coVerify(exactly = 1) {
            courseProgressDao.upsert(match { it.stepNum == 2 && it.passed && it.courseId == "course1" && it.userId == "user1" })
        }
        coVerify(exactly = 0) { courseProgressDao.upsert(match { it.stepNum == 4 }) }
    }

    @Test
    fun saveEarnedExamPasses_neverSavesAFailingScore() = testScope.runTest {
        coEvery { examDao.getByCourseIdAndType("course1", "courses") } returns gatedExams()
        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns emptyList()
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns listOf(
            attempt("a1", 28).apply { parentId = "exam2@course1" },
            attempt("a2", 0).apply { parentId = "exam4@course1" }
        )
        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("a1", "a2")) } returns listOf(
            Answer(submissionId = "a2", grade = 1),
            Answer(submissionId = "a2", grade = 0)
        )

        repository.saveEarnedExamPasses(gatedSteps(), "user1", "planet1", "parent1", "course1")

        coVerify(exactly = 0) { courseProgressDao.upsert(any()) }
    }

    @Test
    fun saveEarnedExamPasses_onlyCountsCompletedAttempts() = testScope.runTest {
        coEvery { examDao.getByCourseIdAndType("course1", "courses") } returns gatedExams()
        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns emptyList()
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns listOf(
            attempt("a1", 50).apply { parentId = "exam2@course1"; status = "pending" }
        )

        repository.saveEarnedExamPasses(gatedSteps(), "user1", "planet1", "parent1", "course1")

        coVerify(exactly = 1) { mockSubmissionsRepository.getExamSubmissionsByUser("user1") }
        coVerify(exactly = 0) { mockSubmissionsRepository.getAnswersBySubmissionIds(any()) }
        coVerify(exactly = 0) { courseProgressDao.upsert(any()) }
    }

    @Test
    fun saveEarnedExamPasses_singleSubmissionsAndAnswersCallForTwoUnpassedRequiredSteps() = testScope.runTest {
        coEvery { courseProgressDao.findByCourseUserAndStep(any(), any(), any()) } returns null
        coEvery { examDao.getByCourseIdAndType("course1", "courses") } returns gatedExams()
        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns emptyList()
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns listOf(
            attempt("a1", 30).apply { parentId = "exam2@course1" },
            attempt("a2", 0).apply { parentId = "exam4@course1" }
        )
        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("a1", "a2")) } returns listOf(
            Answer(submissionId = "a2", grade = 1),
            Answer(submissionId = "a2", grade = 1)
        )

        repository.saveEarnedExamPasses(gatedSteps(), "user1", "planet1", "parent1", "course1")

        coVerify(exactly = 1) { mockSubmissionsRepository.getExamSubmissionsByUser("user1") }
        coVerify(exactly = 1) { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("a1", "a2")) }
        coVerify(exactly = 1) { courseProgressDao.upsert(match { it.stepNum == 2 && it.passed }) }
        coVerify(exactly = 1) { courseProgressDao.upsert(match { it.stepNum == 4 && it.passed }) }
    }

    @Test
    fun saveEarnedExamPasses_alreadyPassedStepTriggersNoLookup() = testScope.runTest {
        coEvery { examDao.getByCourseIdAndType("course1", "courses") } returns gatedExams()
        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns listOf(
            CourseProgress().apply { stepNum = 2; passed = true },
            CourseProgress().apply { stepNum = 4; passed = true }
        )

        repository.saveEarnedExamPasses(gatedSteps(), "user1", "planet1", "parent1", "course1")

        coVerify(exactly = 0) { mockSubmissionsRepository.getExamSubmissionsByUser(any()) }
        coVerify(exactly = 0) { mockSubmissionsRepository.getAnswersBySubmissionIds(any()) }
        coVerify(exactly = 0) { courseProgressDao.upsert(any()) }
    }

    @Test
    fun saveEarnedExamPasses_duplicateExamsForOneStepKeepsFirst() = testScope.runTest {
        coEvery { courseProgressDao.findByCourseUserAndStep(any(), any(), any()) } returns null
        val steps = listOf(
            CourseStep(id = "step1", courseId = "course1", passingRequired = true)
        )
        val duplicateExams = listOf(
            StepExam(id = "exam_first", stepId = "step1", courseId = "course1", type = "courses",
                totalMarks = 50, passingPercentage = "50", noOfQuestions = 5),
            StepExam(id = "exam_second", stepId = "step1", courseId = "course1", type = "courses",
                totalMarks = 100, passingPercentage = "90", noOfQuestions = 10)
        )
        coEvery { examDao.getByCourseIdAndType("course1", "courses") } returns duplicateExams
        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns emptyList()
        coEvery { mockSubmissionsRepository.getExamSubmissionsByUser("user1") } returns listOf(
            attempt("sub1", 25).apply { parentId = "exam_first@course1" },
            attempt("sub2", 25).apply { parentId = "exam_second@course1" }
        )
        coEvery { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("sub1")) } returns emptyList()

        repository.saveEarnedExamPasses(steps, "user1", "planet1", "parent1", "course1")

        coVerify(exactly = 1) { mockSubmissionsRepository.getAnswersBySubmissionIds(listOf("sub1")) }
        coVerify(exactly = 1) {
            courseProgressDao.upsert(match { it.stepNum == 1 && it.passed && it.courseId == "course1" && it.userId == "user1" })
        }
    }

    private fun opened(vararg stepNums: Int, passedStep: Int? = null) = stepNums.map { num ->
        CourseProgress().apply { courseId = "course1"; stepNum = num; passed = num == passedStep }
    }

    private fun courseProgressWith(
        progresses: List<CourseProgress>,
        tasks: List<CourseStepTask>,
        finished: List<String>
    ) {
        coEvery { courseStepDao.countByCourseIds(listOf("course1")) } returns mapOf("course1" to 2)
        coEvery { courseProgressDao.getByUserAndCourseIds("user1", listOf("course1")) } returns progresses
        coEvery { courseStepDao.getTasksByCourseIds(listOf("course1")) } returns tasks
        coEvery { mockSubmissionsRepository.getFinishedSubmissionParentIds("user1") } returns finished
    }

    @Test
    fun testGetCourseProgress_surveyStepOpenedButNotSubmitted_isNotDone() = testScope.runTest {
        courseProgressWith(opened(1, 2), listOf(CourseStepTask("course1", 1, "survey1")), emptyList())

        assertEquals(0, repository.getCourseProgress(listOf("course1"), "user1")["course1"]?.current)
    }

    @Test
    fun testGetCourseProgress_surveyStepSubmitted_isDone() = testScope.runTest {
        courseProgressWith(opened(1, 2), listOf(CourseStepTask("course1", 1, "survey1")), listOf("survey1@course1"))

        assertEquals(2, repository.getCourseProgress(listOf("course1"), "user1")["course1"]?.current)
    }

    @Test
    fun testGetCourseProgress_examSubmittedAwaitingGrade_isDone() = testScope.runTest {
        courseProgressWith(opened(1, 2), listOf(CourseStepTask("course1", 2, "exam1")), listOf("exam1@course1"))

        assertEquals(2, repository.getCourseProgress(listOf("course1"), "user1")["course1"]?.current)
    }

    @Test
    fun testGetCourseProgress_examStepOpenedButNotSubmitted_isNotDone() = testScope.runTest {
        courseProgressWith(opened(1, 2), listOf(CourseStepTask("course1", 2, "exam1")), emptyList())

        assertEquals(1, repository.getCourseProgress(listOf("course1"), "user1")["course1"]?.current)
    }

    @Test
    fun testGetCourseProgress_surveyStepPassedFlagWithoutSubmission_isNotDone() = testScope.runTest {
        courseProgressWith(opened(1, 2, passedStep = 1), listOf(CourseStepTask("course1", 1, "survey1")), emptyList())

        assertEquals(0, repository.getCourseProgress(listOf("course1"), "user1")["course1"]?.current)
    }

    @Test
    fun testGetCurrentProgress_surveyStepNotSubmitted_stopsProgress() = testScope.runTest {
        val steps = listOf(CourseStep().apply { id = "step1" }, CourseStep().apply { id = "step2" })
        coEvery { courseProgressDao.getByUserAndCourse("user1", "course1") } returns opened(1, 2)
        coEvery { courseStepDao.getTasksByCourseIds(listOf("course1")) } returns listOf(CourseStepTask("course1", 1, "survey1"))
        coEvery { mockSubmissionsRepository.getFinishedSubmissionParentIds("user1") } returns emptyList()

        assertEquals(0, repository.getCurrentProgress(steps, "user1", "course1"))
    }
}

package org.ole.planet.myplanet.repository

import androidx.room.withTransaction
import com.google.gson.JsonParser
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.data.room.dao.CertificationDao
import org.ole.planet.myplanet.data.room.dao.CourseDao
import org.ole.planet.myplanet.data.room.dao.CourseProgressDao
import org.ole.planet.myplanet.data.room.dao.CourseStepDao
import org.ole.planet.myplanet.data.room.dao.ExamDao
import org.ole.planet.myplanet.data.room.dao.MyLibraryDao
import org.ole.planet.myplanet.data.room.dao.QuestionDao
import org.ole.planet.myplanet.data.room.dao.RemovedLogDao
import org.ole.planet.myplanet.model.Answer
import org.ole.planet.myplanet.model.CourseStep
import org.ole.planet.myplanet.model.ExamQuestion
import org.ole.planet.myplanet.model.MyCourse
import org.ole.planet.myplanet.model.SearchActivity
import org.ole.planet.myplanet.model.StepExam
import org.ole.planet.myplanet.model.Submission
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.StringUtils

@OptIn(ExperimentalCoroutinesApi::class)
class CoursesRepositoryImplTest {
    private val progressRepository: ProgressRepository = mockk(relaxed = true)
    private val submissionsRepository: SubmissionsRepository = mockk(relaxed = true)
    private val tagsRepository: TagsRepository = mockk(relaxed = true)
    private val ratingsRepository: RatingsRepository = mockk(relaxed = true)
    private val resourcesRepository: ResourcesRepository = mockk(relaxed = true)
    private val sharedPrefManager: SharedPrefManager = mockk(relaxed = true)
    private val certificationDao: CertificationDao = mockk(relaxed = true)
    private val courseDao: CourseDao = mockk(relaxed = true)
    private val courseStepDao: CourseStepDao = mockk(relaxed = true)
    private val examDao: ExamDao = mockk(relaxed = true)
    private val questionDao: QuestionDao = mockk(relaxed = true)
    private val activitiesRepository: ActivitiesRepository = mockk(relaxed = true)
    private val courseProgressDao: CourseProgressDao = mockk(relaxed = true)
    private val removedLogDao: RemovedLogDao = mockk(relaxed = true)
    private val myLibraryDao: MyLibraryDao = mockk(relaxed = true)
    private val userRepository: dagger.Lazy<UserRepository> = mockk(relaxed = true)
    private val dispatcherProvider: org.ole.planet.myplanet.utils.DispatcherProvider = object : org.ole.planet.myplanet.utils.DispatcherProvider { override val main = kotlinx.coroutines.Dispatchers.Unconfined; override val io = kotlinx.coroutines.Dispatchers.Unconfined; override val default = kotlinx.coroutines.Dispatchers.Unconfined; override val unconfined = kotlinx.coroutines.Dispatchers.Unconfined }
    private val realtimeSyncManager: org.ole.planet.myplanet.services.sync.RealtimeSyncManager = mockk(relaxed = true)
    private val appDatabase: org.ole.planet.myplanet.data.room.AppDatabase = mockk(relaxed = true)

    private lateinit var repository: CoursesRepositoryImpl

    @Before
    fun setup() {
        every { sharedPrefManager.getConcatenatedLinks() } returns "[]"
        org.ole.planet.myplanet.utils.UrlUtils.init(sharedPrefManager)
        repository = CoursesRepositoryImpl(
            mockk(relaxed = true),
            progressRepository,
            submissionsRepository,
            tagsRepository,
            ratingsRepository,
            resourcesRepository,
            sharedPrefManager,
            certificationDao,
            courseDao,
            courseStepDao,
            examDao,
            questionDao,
            activitiesRepository,
            courseProgressDao,
            removedLogDao,
            myLibraryDao,
            userRepository,
            dispatcherProvider,
            realtimeSyncManager,
            appDatabase
        )
    }

    @Test
    fun testUpdateCourseProgressScopesUpdateToTheGivenUser() = runTest {
        coEvery { courseProgressDao.updatePassedByCourseAndStep(any(), any(), any(), any()) } returns 1

        repository.updateCourseProgress("course1", 2, true, "user-a")

        coVerify { courseProgressDao.updatePassedByCourseAndStep("course1", 2, true, "user-a") }
    }

    @Test
    fun testUpdateCourseProgressNeverClearsAStoredPass() = runTest {
        repository.updateCourseProgress("course1", 2, false, "user-a")

        coVerify(exactly = 0) { courseProgressDao.updatePassedByCourseAndStep(any(), any(), any(), any()) }
    }

    @Test
    fun testNormalizeText() {
        assertEquals("hello world", StringUtils.normalizeText("HELLO World"))
        assertEquals("cafe", StringUtils.normalizeText("Café"))
        assertEquals("nino", StringUtils.normalizeText("Niño"))
        assertEquals("a e i o u", StringUtils.normalizeText("á é í ó ú"))
        assertEquals("c", StringUtils.normalizeText("ç"))
        assertEquals("aeiou", StringUtils.normalizeText("äëïöü"))
    }

    @Test
    fun `search empty query returns all courses`() = runTest {
        coEvery { courseDao.getAll() } returns listOf(
            MyCourse(id = "id1", courseId = "id1", courseTitle = "Math", courseTitleNormal = "math")
        )
        coEvery { courseStepDao.getByCourseIds(any()) } returns emptyList()

        val result = repository.search("")

        assertEquals(1, result.size)
        assertEquals("Math", result.first().courseTitle)
    }

    @Test
    fun `search filters query parts before fetching and sorts startsWith before contains`() = runTest {
        val querySlot = slot<androidx.sqlite.db.SupportSQLiteQuery>()
        coEvery { courseDao.filterByTitleNormal(capture(querySlot)) } returns listOf(
            MyCourse(id = "1", courseId = "1", courseTitle = "Basic Math", courseTitleNormal = "basic math"),
            MyCourse(id = "3", courseId = "3", courseTitle = "Math 101", courseTitleNormal = "math 101")
        )
        coEvery { courseStepDao.getByCourseIds(any()) } returns emptyList()

        val result = repository.search("Math")

        assertEquals(2, result.size)
        assertEquals("Math 101", result[0].courseTitle)
        assertEquals("Basic Math", result[1].courseTitle)
        assertTrue(querySlot.captured.sql.contains("courseTitleNormal LIKE ? ESCAPE '\\'"))
        coVerify(exactly = 0) { courseDao.getAll() }
    }

    @Test
    fun `search multi word matches all parts`() = runTest {
        coEvery { courseDao.filterByTitleNormal(any()) } returns listOf(
            MyCourse(id = "1", courseId = "1", courseTitle = "Basic Math 101", courseTitleNormal = "basic math 101")
        )
        coEvery { courseStepDao.getByCourseIds(any()) } returns emptyList()

        val result = repository.search("Basic Math")

        assertEquals(1, result.size)
        assertEquals("Basic Math 101", result[0].courseTitle)
    }

    @Test
    fun `search escapes LIKE wildcards present in the query`() = runTest {
        val querySlot = slot<androidx.sqlite.db.SupportSQLiteQuery>()
        coEvery { courseDao.filterByTitleNormal(capture(querySlot)) } returns emptyList()

        repository.search("100%_test")

        val bindArgs = mutableMapOf<Int, Any?>()
        querySlot.captured.bindTo(object : androidx.sqlite.db.SupportSQLiteProgram {
            override fun bindNull(index: Int) { bindArgs[index] = null }
            override fun bindLong(index: Int, value: Long) { bindArgs[index] = value }
            override fun bindDouble(index: Int, value: Double) { bindArgs[index] = value }
            override fun bindString(index: Int, value: String) { bindArgs[index] = value }
            override fun bindBlob(index: Int, value: ByteArray) { bindArgs[index] = value }
            override fun clearBindings() {}
            override fun close() {}
        })

        assertEquals("%100\\%\\_test%", bindArgs[1])
    }

    @Test
    fun `filterCourses sorts titles case-insensitively`() = runTest {
        coEvery { courseDao.getAll() } returns listOf(
            MyCourse(id = "1", courseId = "1", courseTitle = "banana", courseTitleNormal = "banana"),
            MyCourse(id = "2", courseId = "2", courseTitle = "Apple", courseTitleNormal = "apple"),
            MyCourse(id = "3", courseId = "3", courseTitle = "cherry", courseTitleNormal = "cherry")
        )
        coEvery { courseStepDao.getByCourseIds(any()) } returns emptyList()
        coEvery { tagsRepository.getCourseLinkIds(any()) } returns emptySet()

        val result = repository.filterCourses("", "", "", emptyList())

        assertEquals(3, result.size)
        assertEquals("Apple", result[0].courseTitle)
        assertEquals("banana", result[1].courseTitle)
        assertEquals("cherry", result[2].courseTitle)
    }

    @Test
    fun `getCoursesByIds returns correct courses`() = runTest {
        coEvery { courseDao.getByCourseIds(listOf("id1", "id2")) } returns listOf(
            MyCourse(id = "id1", courseId = "id1", courseTitle = "Course 1"),
            MyCourse(id = "id2", courseId = "id2", courseTitle = "Course 2")
        )
        coEvery { courseStepDao.countByCourseIds(listOf("id1", "id2")) } returns mapOf("id1" to 3, "id2" to 1)

        val result = repository.getCoursesByIds(listOf("id1", "id2"))

        assertEquals(2, result.size)
        assertEquals("Course 1", result[0].courseTitle)
        assertEquals(3, result[0].getNumberOfSteps())
        assertEquals("Course 2", result[1].courseTitle)
        assertEquals(1, result[1].getNumberOfSteps())
        coVerify(exactly = 0) { courseStepDao.getByCourseIds(any()) }
    }

    @Test
    fun `saveSearchActivity writes course search activity to Room`() = runTest {
        val savedActivity = slot<SearchActivity>()

        repository.saveSearchActivity(
            searchText = "algebra",
            userName = "learner",
            planetCode = "planet",
            parentCode = "parent",
            tags = emptyList(),
            grade = "6",
            subject = "math"
        )

        coVerify(exactly = 1) { activitiesRepository.recordSearchActivity(capture(savedActivity)) }
        assertTrue(savedActivity.captured.id.isNotBlank())
        assertEquals("learner", savedActivity.captured.user)
        assertEquals("planet", savedActivity.captured.createdOn)
        assertEquals("parent", savedActivity.captured.parentCode)
        assertEquals("algebra", savedActivity.captured.text)
        assertEquals("courses", savedActivity.captured.type)

        val filter = JsonParser.parseString(savedActivity.captured.filter).asJsonObject
        assertEquals("6", filter["doc.gradeLevel"].asString)
        assertEquals("math", filter["doc.subjectLevel"].asString)
        assertTrue(filter.getAsJsonArray("tags").isEmpty)
    }

    @Test
    fun `getMyCourses with list filters correctly by userId`() {
        val course1 = MyCourse(id = "1", userId = listOf("user1", "user2"))
        val course2 = MyCourse(id = "2", userId = listOf("user2"))
        val course3 = MyCourse(id = "3", userId = null)
        val courses = listOf(course1, course2, course3)

        val resultNull = repository.getMyCourses(null, courses)
        assertTrue(resultNull.isEmpty())

        val resultUser1 = repository.getMyCourses("user1", courses)
        assertEquals(1, resultUser1.size)
        assertEquals("1", resultUser1[0].id)

        val resultUser2 = repository.getMyCourses("user2", courses)
        assertEquals(2, resultUser2.size)

        val resultUser3 = repository.getMyCourses("user3", courses)
        assertTrue(resultUser3.isEmpty())
    }

    @Test
    fun `getMyCourses by userId fetches all and filters`() = runTest {
        coEvery { courseDao.getForUserPattern(any()) } answers {
            val userPattern = arg<String>(0)
            val userId = userPattern.removeSurrounding("%\"", "\"%")
            listOf(
                MyCourse(id = "1", userId = listOf("user1", "user2")),
                MyCourse(id = "2", userId = listOf("user2")),
                MyCourse(id = "3", userId = null)
            ).filter { it.userId?.contains(userId) == true }
        }
        coEvery { courseStepDao.getByCourseIds(any()) } returns emptyList()

        val resultUser1 = repository.getMyCourses("user1")
        assertEquals(1, resultUser1.size)
        assertEquals("1", resultUser1[0].id)

        val resultUser2 = repository.getMyCourses("user2")
        assertEquals(2, resultUser2.size)

        val resultUser3 = repository.getMyCourses("user3")
        assertTrue(resultUser3.isEmpty())
    }

    @Test
    fun `getMyCoursesFlow suppresses redundant emissions`() = runTest {
        val course = MyCourse(id = "1", userId = listOf("user1"))
        // Create an identical copy simulating Room's recreation on query
        val identicalCourse = MyCourse(id = "1", userId = listOf("user1"))

        coEvery { courseDao.observeForUserPattern(any()) } returns flowOf(listOf(course), listOf(identicalCourse))
        coEvery { courseStepDao.getByCourseIds(any()) } returns emptyList()

        val emissions = repository.getMyCoursesFlow("user1").toList()

        // DAO emitted twice, but lists are logically identical, so downstream should receive only 1 emission
        assertEquals(1, emissions.size)
        assertEquals(1, emissions[0].size)
        assertEquals("1", emissions[0][0].id)
    }

    @Test
    fun `getMyCoursesFlow does not evaluate map until flow is collected`() = runTest {
        val course = MyCourse(id = "1", courseId = "1", userId = listOf("user1"))
        coEvery { courseDao.observeForUserPattern(any()) } returns flowOf(listOf(course))
        coEvery { courseStepDao.getByCourseIds(any()) } returns emptyList()

        val flow = repository.getMyCoursesFlow("user1")

        coVerify(exactly = 0) { courseStepDao.countByCourseIds(any()) }

        val emissions = flow.toList()

        assertEquals(1, emissions.size)
        coVerify(atLeast = 1) { courseStepDao.countByCourseIds(any()) }
    }

    @Test
    fun `getCourseByCourseIdFlow returns mapped course with steps`() = runTest {
        val courseId = "course-123"
        val myCourse = MyCourse(id = courseId, courseId = courseId, courseTitle = "Test Course")
        val steps = listOf(
            CourseStep(id = "step-1", courseId = courseId, stepTitle = "Step 1"),
            CourseStep(id = "step-2", courseId = courseId, stepTitle = "Step 2")
        )

        every { courseDao.observeByCourseId(courseId) } returns flowOf(myCourse)
        coEvery { courseStepDao.getByCourseId(courseId) } returns steps

        val resultFlow = repository.getCourseByCourseIdFlow(courseId)
        val mappedCourse = resultFlow.first()

        assertNotNull(mappedCourse)
        assertEquals(courseId, mappedCourse?.courseId)
        assertEquals("Test Course", mappedCourse?.courseTitle)
        assertEquals(2, mappedCourse?.courseSteps?.size)
        assertEquals(2, mappedCourse?.getNumberOfSteps())
        assertEquals("Step 1", mappedCourse?.courseSteps?.get(0)?.stepTitle)
    }

    @Test
    fun `getCourseByCourseIdFlow returns null when course not found`() = runTest {
        val courseId = "non-existent-course"

        every { courseDao.observeByCourseId(courseId) } returns flowOf(null)

        val resultFlow = repository.getCourseByCourseIdFlow(courseId)
        val mappedCourse = resultFlow.first()

        assertNull(mappedCourse)
    }

    @Test
    fun getCourseDetailModel_whenCourseNull_returnsNull() = runTest {
        coEvery { courseDao.observeByCourseId(any()) } returns kotlinx.coroutines.flow.flowOf(null)

        val result = repository.getCourseDetailModel("course_id").firstOrNull()
        assertNull(result)
    }

    @Test
    fun `flushPendingCourseResources batches existing DAO queries`() = runTest {
        val jsonArray = com.google.gson.JsonArray().apply {
            add(com.google.gson.JsonObject().apply { addProperty("_id", "resource1") })
            add(com.google.gson.JsonObject().apply { addProperty("_id", "resource2") })
        }

        // Use reflection to enqueue items into the private pendingCourseResources list
        // This isolates the test without expanding the public API of the repository.
        val queueMethod = CoursesRepositoryImpl::class.java.getDeclaredMethod(
            "queueCourseResources",
            String::class.java,
            String::class.java,
            com.google.gson.JsonArray::class.java
        )
        queueMethod.isAccessible = true
        queueMethod.invoke(repository, "courseId", "stepId", jsonArray)

        val existingResource = org.ole.planet.myplanet.model.MyLibrary().apply { id = "resource1" }
        coEvery { myLibraryDao.getByIds(listOf("resource1", "resource2")) } returns listOf(existingResource)
        coEvery { myLibraryDao.upsertAll(any()) } returns Unit

        repository.flushPendingCourseResources()

        coVerify(exactly = 1) { myLibraryDao.getByIds(listOf("resource1", "resource2")) }
        coVerify(exactly = 1) { myLibraryDao.upsertAll(any()) }
    }

    @Test
    fun getCourseDetailModel_whenCourseExists_returnsAggregatedData() = runTest {
        val course = MyCourse().apply { courseId = "course_id" }
        val user = org.ole.planet.myplanet.model.UserEntity().apply { id = "user_1" }

        coEvery { courseDao.observeByCourseId("course_id") } returns kotlinx.coroutines.flow.flowOf(course)
        coEvery { userRepository.get().getUserModel() } returns user
        coEvery { examDao.countByCourseIdAndType("course_id", "courses") } returns 5
        coEvery { myLibraryDao.getCourseResources("course_id", false) } returns emptyList()
        coEvery { myLibraryDao.getCourseResources("course_id", true) } returns emptyList()
        coEvery { courseStepDao.getByCourseId("course_id") } returns listOf(CourseStep().apply { id = "step_1"; stepTitle = "Title" })
        coEvery { examDao.getByStepIds(listOf("step_1")) } returns listOf(org.ole.planet.myplanet.model.StepExam().apply { stepId = "step_1"; noOfQuestions = 3 })

        coEvery { ratingsRepository.getRatingSummary("course", "course_id", "user_1") } returns RatingSummary(
            existingRating = null,
            averageRating = 4.0f,
            totalRatings = 2,
            userRating = 5
        )

        val result = repository.getCourseDetailModel("course_id").firstOrNull()

        assertNotNull(result)
        assertEquals(course, result?.course)
        assertEquals(user, result?.user)
        assertEquals(5, result?.examCount)
        assertEquals(1, result?.steps?.size)
        assertEquals("step_1", result?.steps?.first()?.id)
        assertEquals(3, result?.steps?.first()?.questionCount)
        assertEquals(4.0f, result?.ratingSummary?.averageRating)
    }

    @Test
    fun `joinCourse merges user ids deduplicating pre-existing entries and preserving order`() = runTest {
        val existingCourse = MyCourse(
            id = "course-123",
            courseId = "course-123",
            userId = listOf("user1", "", "user2", "user1")
        )
        coEvery { courseDao.getByCourseId("course-123") } returns existingCourse
        val capturedCourse = slot<MyCourse>()
        coEvery { courseDao.upsert(capture(capturedCourse)) } returns Unit

        val result = repository.joinCourse("course-123", "user3")

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { courseDao.upsert(any()) }
        assertEquals(listOf("user1", "user2", "user3"), capturedCourse.captured.userId)
    }

    @Test
    fun `joining a course counts one shelf change until it uploads, rejoining counts none`() = runTest {
        coEvery { courseDao.getByCourseId("course-123") } returns MyCourse(id = "course-123", courseId = "course-123", userId = listOf("user1"))
        coEvery { courseDao.upsert(any()) } returns Unit

        repository.joinCourse("course-123", "user3")
        repository.joinCourse("course-123", "user1")

        verify(exactly = 1) { sharedPrefManager.addPendingShelfChanges("user3", 1) }
        verify(exactly = 0) { sharedPrefManager.addPendingShelfChanges("user1", any()) }
    }

    @Test
    fun `leaving courses counts only the ones the learner was in`() = runTest {
        coEvery { courseDao.getByCourseIds(listOf("c1", "c2")) } returns listOf(
            MyCourse(id = "c1", courseId = "c1", userId = listOf("user1")),
            MyCourse(id = "c2", courseId = "c2", userId = listOf("user2"))
        )

        repository.leaveCourses(listOf("c1", "c2"), "user1")

        verify(exactly = 1) { sharedPrefManager.addPendingShelfChanges("user1", 1) }
    }

    @Test
    fun `markCoursesAdded merges user ids deduplicating pre-existing entries and preserving order`() = runTest {
        val existingCourse = MyCourse(
            id = "course-1",
            courseId = "course-1",
            userId = listOf("userA", "userB", "userA")
        )
        coEvery { courseDao.getByCourseIds(listOf("course-1")) } returns listOf(existingCourse)
        val capturedCourses = slot<List<MyCourse>>()
        coEvery { courseDao.upsertAll(capture(capturedCourses)) } returns Unit

        val result = repository.markCoursesAdded(listOf("course-1"), "userC")

        assertTrue(result.getOrDefault(false))
        coVerify(exactly = 1) { courseDao.upsertAll(any()) }
        assertEquals(listOf("userA", "userB", "userC"), capturedCourses.captured.first().userId)
    }

    @Test
    fun `deleteCoursesProgress with 1000 submissions calls deleteSubmissionsWithAnswers twice`() = runTest {
        io.mockk.mockkStatic("androidx.room.RoomDatabaseKt")
        val transactionBlock = io.mockk.slot<suspend () -> Any?>()
        coEvery { appDatabase.withTransaction(capture(transactionBlock)) } coAnswers {
            transactionBlock.captured.invoke()
        }

        val courseIds = listOf("course1")
        coEvery { examDao.getByCourseIds(listOf("course1")) } returns listOf(org.ole.planet.myplanet.model.StepExam().apply { id = "exam1" })

        val thousandSubmissions = (1..1000).map { org.ole.planet.myplanet.model.Submission().apply { id = "sub_$it" } }
        coEvery { submissionsRepository.getUnuploadedNonSurveySubmissionsByParentIds(listOf("exam1")) } returns thousandSubmissions

        repository.deleteCoursesProgress(courseIds)

        coVerify(exactly = 2) { submissionsRepository.deleteSubmissionsWithAnswers(any()) }
        coVerify(exactly = 1) { submissionsRepository.deleteSubmissionsWithAnswers(match { it.size == 900 }) }
        coVerify(exactly = 1) { submissionsRepository.deleteSubmissionsWithAnswers(match { it.size == 100 }) }

        io.mockk.unmockkStatic("androidx.room.RoomDatabaseKt")
    }

    @Test
    fun `bulkInsertFromSync derives correct stepId matching expected base64 encoding`() = runTest {
        io.mockk.mockkStatic("androidx.room.RoomDatabaseKt")
        val transactionBlock = io.mockk.slot<suspend () -> Any?>()
        coEvery { appDatabase.withTransaction(capture(transactionBlock)) } coAnswers {
            transactionBlock.captured.invoke()
        }

        val docWrapper = com.google.gson.JsonObject().apply {
            addProperty("id", "course_101")
            add("doc", com.google.gson.JsonObject().apply {
                addProperty("_id", "course_101")
                addProperty("courseTitle", "Test Course")
                val steps = com.google.gson.JsonArray().apply {
                    add(com.google.gson.JsonObject().apply {
                        addProperty("stepTitle", "Step 1")
                        addProperty("description", "Desc 1")
                    })
                }
                add("steps", steps)
            })
        }
        val syncData = com.google.gson.JsonArray().apply { add(docWrapper) }

        val capturedSteps = slot<List<CourseStep>>()
        coEvery { courseStepDao.upsertAll(capture(capturedSteps)) } returns Unit

        repository.bulkInsertFromSync(syncData)

        coVerify(exactly = 1) { courseStepDao.upsertAll(any()) }
        assertEquals(1, capturedSteps.captured.size)

        val stepElement = docWrapper.getAsJsonObject("doc").getAsJsonArray("steps")[0]
        val expectedStepId = java.util.Base64.getEncoder().encodeToString(stepElement.toString().toByteArray())
        assertEquals("eyJzdGVwVGl0bGUiOiJTdGVwIDEiLCJkZXNjcmlwdGlvbiI6IkRlc2MgMSJ9", expectedStepId)
        assertEquals(expectedStepId, capturedSteps.captured.first().id)
        coVerify(exactly = 1) { courseStepDao.deleteStaleSteps("course_101", listOf(expectedStepId)) }

        io.mockk.unmockkStatic("androidx.room.RoomDatabaseKt")
    }

    @Test
    fun `bulkInsertFromSync reads passingRequired from each step`() = runTest {
        io.mockk.mockkStatic("androidx.room.RoomDatabaseKt")
        val transactionBlock = io.mockk.slot<suspend () -> Any?>()
        coEvery { appDatabase.withTransaction(capture(transactionBlock)) } coAnswers {
            transactionBlock.captured.invoke()
        }

        val syncData = JsonParser.parseString(
            """
            [{"id": "course_102", "doc": {"_id": "course_102", "courseTitle": "Gated", "steps": [
                {"stepTitle": "Step 1"},
                {"stepTitle": "Step 2", "passingRequired": true},
                {"stepTitle": "Step 3", "passingRequired": false}
            ]}}]
            """.trimIndent()
        ).asJsonArray

        val capturedSteps = slot<List<CourseStep>>()
        coEvery { courseStepDao.upsertAll(capture(capturedSteps)) } returns Unit

        repository.bulkInsertFromSync(syncData)

        assertEquals(listOf(false, true, false), capturedSteps.captured.map { it.passingRequired })

        io.mockk.unmockkStatic("androidx.room.RoomDatabaseKt")
    }

    @Test
    fun `bulkInsertFromSync keeps stored survey dates when the embedded step copy has none`() = runTest {
        io.mockk.mockkStatic("androidx.room.RoomDatabaseKt")
        val transactionBlock = io.mockk.slot<suspend () -> Any?>()
        coEvery { appDatabase.withTransaction(capture(transactionBlock)) } coAnswers {
            transactionBlock.captured.invoke()
        }

        val syncData = JsonParser.parseString(
            """
            [{"id": "course_103", "doc": {"_id": "course_103", "courseTitle": "Dated", "steps": [
                {"stepTitle": "Step 1", "survey": {"_id": "survey_1", "name": "Step survey", "type": "surveys"}},
                {"stepTitle": "Step 2", "survey": {"_id": "survey_2", "name": "Fresh survey", "type": "surveys", "createdDate": 2000}}
            ]}}]
            """.trimIndent()
        ).asJsonArray

        coEvery { examDao.getByIds(any()) } returns listOf(
            StepExam(id = "survey_1", createdDate = 1000L, updatedDate = 1500L),
            StepExam(id = "survey_2", createdDate = 900L)
        )
        val capturedExams = slot<List<StepExam>>()
        coEvery { examDao.upsertAll(capture(capturedExams)) } returns Unit

        repository.bulkInsertFromSync(syncData)

        val byId = capturedExams.captured.associateBy { it.id }
        assertEquals(1000L, byId.getValue("survey_1").createdDate)
        assertEquals(1500L, byId.getValue("survey_1").updatedDate)
        assertEquals(2000L, byId.getValue("survey_2").createdDate)

        io.mockk.unmockkStatic("androidx.room.RoomDatabaseKt")
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun `flushPendingCourseResources rethrows CancellationException and abandons loop`() = runTest {
        val jsonArray = com.google.gson.JsonArray().apply {
            add(com.google.gson.JsonObject().apply {
                addProperty("_id", "res1")
                addProperty("mediaType", "HTML")
            })
            add(com.google.gson.JsonObject().apply {
                addProperty("_id", "res2")
                addProperty("mediaType", "HTML")
            })
            add(com.google.gson.JsonObject().apply {
                addProperty("_id", "res3")
                addProperty("mediaType", "HTML")
            })
        }

        val queueMethod = CoursesRepositoryImpl::class.java.getDeclaredMethod(
            "queueCourseResources",
            String::class.java,
            String::class.java,
            com.google.gson.JsonArray::class.java
        )
        queueMethod.isAccessible = true
        queueMethod.invoke(repository, "courseId", "stepId", jsonArray)

        coEvery { myLibraryDao.getByIds(any()) } returns emptyList()
        coEvery { myLibraryDao.upsertAll(any()) } returns Unit
        coEvery { resourcesRepository.reconcileHtmlResourceOffline("res1") } returns Unit
        coEvery { resourcesRepository.reconcileHtmlResourceOffline("res2") } throws kotlinx.coroutines.CancellationException()

        try {
            repository.flushPendingCourseResources()
        } finally {
            coVerify(exactly = 1) { resourcesRepository.reconcileHtmlResourceOffline("res1") }
            coVerify(exactly = 1) { resourcesRepository.reconcileHtmlResourceOffline("res2") }
            coVerify(exactly = 0) { resourcesRepository.reconcileHtmlResourceOffline("res3") }
        }
    }

    @Test
    fun `flushPendingCourseResources catches ordinary exceptions and continues loop`() = runTest {
        val jsonArray = com.google.gson.JsonArray().apply {
            add(com.google.gson.JsonObject().apply {
                addProperty("_id", "res1")
                addProperty("mediaType", "HTML")
            })
            add(com.google.gson.JsonObject().apply {
                addProperty("_id", "res2")
                addProperty("mediaType", "HTML")
            })
        }

        val queueMethod = CoursesRepositoryImpl::class.java.getDeclaredMethod(
            "queueCourseResources",
            String::class.java,
            String::class.java,
            com.google.gson.JsonArray::class.java
        )
        queueMethod.isAccessible = true
        queueMethod.invoke(repository, "courseId", "stepId", jsonArray)

        coEvery { myLibraryDao.getByIds(any()) } returns emptyList()
        coEvery { myLibraryDao.upsertAll(any()) } returns Unit
        coEvery { resourcesRepository.reconcileHtmlResourceOffline("res1") } throws RuntimeException("Ordinary failure")
        coEvery { resourcesRepository.reconcileHtmlResourceOffline("res2") } returns Unit

        repository.flushPendingCourseResources()

        coVerify(exactly = 1) { resourcesRepository.reconcileHtmlResourceOffline("res1") }
        coVerify(exactly = 1) { resourcesRepository.reconcileHtmlResourceOffline("res2") }
    }

    @Test
    fun getCourseProgress_reportsWholeNumberPercentage() = runTest {
        coEvery { courseStepDao.getByCourseId("course1") } returns listOf(CourseStep(id = "s1"))
        coEvery { examDao.getByStepIds(listOf("s1")) } returns listOf(StepExam(id = "e1").apply { stepId = "s1" })
        coEvery { questionDao.getByExamIds(listOf("e1")) } returns
            (1..3).map { ExamQuestion(id = "q$it", examId = "e1") }
        coEvery { submissionsRepository.getExamSubmissionsByUser("user1") } returns
            listOf(Submission(id = "sub1", parentId = "e1@course1"))
        coEvery { submissionsRepository.getAnswersBySubmissionIds(listOf("sub1")) } returns
            (1..2).map { Answer(id = "a$it", submissionId = "sub1") }

        val step = repository.getCourseProgress("course1", "user1").steps[0].asJsonObject

        assertEquals("66", step["percentage"].asString)
        assertFalse(step["completed"].asBoolean)
    }

    @Test
    fun getCourseTitleById_blankCourseId_returnsNullWithoutQueryingCourseDaoOrCourseStepDao() = runTest {
        assertNull(repository.getCourseTitleById(""))
        assertNull(repository.getCourseTitleById("   "))

        coVerify(exactly = 0) { courseDao.getByCourseId(any()) }
        coVerify(exactly = 0) { courseStepDao.getByCourseId(any()) }
        coVerify(exactly = 0) { courseStepDao.getByCourseIds(any()) }
    }

    @Test
    fun getCourseTitleById_validCourseId_returnsTitleWithoutHydratingSteps() = runTest {
        coEvery { courseDao.getByCourseId("course1") } returns MyCourse().apply {
            courseId = "course1"
            courseTitle = "Kotlin 101"
        }

        val title = repository.getCourseTitleById("course1")

        assertEquals("Kotlin 101", title)
        coVerify(exactly = 1) { courseDao.getByCourseId("course1") }
        coVerify(exactly = 0) { courseStepDao.getByCourseId(any()) }
        coVerify(exactly = 0) { courseStepDao.getByCourseIds(any()) }
    }

    @Test
    fun getCourseTitleById_notFound_returnsNullWithoutHydratingSteps() = runTest {
        coEvery { courseDao.getByCourseId("missing_course") } returns null

        val title = repository.getCourseTitleById("missing_course")

        assertNull(title)
        coVerify(exactly = 1) { courseDao.getByCourseId("missing_course") }
        coVerify(exactly = 0) { courseStepDao.getByCourseId(any()) }
        coVerify(exactly = 0) { courseStepDao.getByCourseIds(any()) }
    }

    @Test
    fun getCourseProgress_loadsTitleFromCourseDaoWithoutHydratingStepsThroughGetCourseById() = runTest {
        coEvery { courseStepDao.getByCourseId("c1") } returns listOf(CourseStep(id = "s1"))
        coEvery { courseDao.getByCourseId("c1") } returns MyCourse().apply {
            courseId = "c1"
            courseTitle = "Biology"
        }
        coEvery { examDao.getByStepIds(listOf("s1")) } returns emptyList()
        coEvery { submissionsRepository.getExamSubmissionsByUser("user1") } returns emptyList()

        val progress = repository.getCourseProgress("c1", "user1")

        assertEquals("Biology", progress.title)
        // Steps should only be queried once by getCourseSteps("c1"), never via mapCourse or getByCourseIds
        coVerify(exactly = 1) { courseStepDao.getByCourseId("c1") }
        coVerify(exactly = 0) { courseStepDao.getByCourseIds(any()) }
    }

    @Test
    fun getMyCourseIds_queriesCourseDaoDirectlyWithoutHydratingSteps() = runTest {
        coEvery { courseDao.getForUserPattern("%\"u1\"%") } returns listOf(
            MyCourse().apply { courseId = "c1" },
            MyCourse().apply { courseId = null },
            MyCourse().apply { courseId = "c2" },
            MyCourse().apply { courseId = "c1" } // preserves duplicate and ordering
        )

        val result = repository.getMyCourseIds("u1")

        assertEquals(3, result.size())
        assertEquals("c1", result[0].asString)
        assertEquals("c2", result[1].asString)
        assertEquals("c1", result[2].asString)

        coVerify(exactly = 1) { courseDao.getForUserPattern("%\"u1\"%") }
        coVerify(exactly = 0) { courseStepDao.getByCourseId(any()) }
        coVerify(exactly = 0) { courseStepDao.getByCourseIds(any()) }
    }
}

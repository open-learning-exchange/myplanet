package org.ole.planet.myplanet.ui.courses

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.ole.planet.myplanet.model.CourseStep
import org.ole.planet.myplanet.model.CourseStepData
import org.ole.planet.myplanet.model.MyCourse
import org.ole.planet.myplanet.model.StepExam
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.ActivitiesRepository
import org.ole.planet.myplanet.repository.CoursesRepository
import org.ole.planet.myplanet.repository.ProgressRepository
import org.ole.planet.myplanet.repository.RatingEntry
import org.ole.planet.myplanet.repository.RatingSummary
import org.ole.planet.myplanet.repository.RatingsRepository
import org.ole.planet.myplanet.repository.UserRepository
import org.ole.planet.myplanet.utils.MainDispatcherRule

@OptIn(ExperimentalCoroutinesApi::class)
class TakeCourseViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val coursesRepository: CoursesRepository = mockk()
    private val activitiesRepository: ActivitiesRepository = mockk(relaxed = true)
    private val progressRepository: ProgressRepository = mockk()
    private val userRepository: UserRepository = mockk()
    private val ratingsRepository: RatingsRepository = mockk()

    private lateinit var viewModel: TakeCourseViewModel

    private val courseId = "course_1"

    private fun stubCourseLoad(
        course: MyCourse? = MyCourse().apply { courseId = this@TakeCourseViewModelTest.courseId },
        steps: List<CourseStep> = emptyList(),
        currentProgress: Int = 0,
        user: UserEntity? = UserEntity().apply { id = "user_1" },
        blockingStepIndex: Int = -1
    ) {
        coEvery { userRepository.getUserModel() } returns user
        coEvery { coursesRepository.getCourseById(courseId) } returns course
        coEvery { coursesRepository.getCourseSteps(courseId) } returns steps
        coEvery { progressRepository.getCourseProgress(listOf(courseId), user?.id) } returns
            hashMapOf(courseId to org.ole.planet.myplanet.model.CourseProgressState(current = currentProgress, max = steps.size))
        coEvery { progressRepository.saveEarnedExamPasses(any(), any(), any(), any(), any()) } returns Unit
        coEvery { progressRepository.getBlockingStepIndex(any(), any(), any()) } returns blockingStepIndex
    }

    @Before
    fun setUp() {
        viewModel = TakeCourseViewModel(coursesRepository, activitiesRepository, progressRepository, userRepository, ratingsRepository)
    }

    @Test
    fun loadCourse_whenCourseExists_emitsSuccessWithAggregatedData() = runTest {
        stubCourseLoad(currentProgress = 3)

        viewModel.loadCourse(courseId)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is TakeCourseUiState.Success)
        state as TakeCourseUiState.Success
        assertEquals(courseId, state.course.courseId)
        assertEquals(3, state.courseProgress)
    }

    @Test
    fun loadCourse_carriesTheBlockingStepIntoTheState() = runTest {
        val steps = listOf(CourseStep(id = "s1"), CourseStep(id = "s2", passingRequired = true), CourseStep(id = "s3"))
        stubCourseLoad(steps = steps, currentProgress = 3, blockingStepIndex = 1)

        viewModel.loadCourse(courseId)
        advanceUntilIdle()

        val state = viewModel.uiState.value as TakeCourseUiState.Success
        assertEquals(1, state.blockingStepIndex)
        // The saved resume point is still reported; the fragment clamps it to the blocking step
        assertEquals(3, state.courseProgress)
    }

    @Test
    fun getBlockingStepIndex_savesEarnedPassesBeforeReadingTheLock() = runTest {
        val steps = listOf(CourseStep(id = "s1", passingRequired = true))
        val user = UserEntity().apply { id = "user_1"; planetCode = "planet"; parentCode = "parent" }
        coEvery { progressRepository.saveEarnedExamPasses(any(), any(), any(), any(), any()) } returns Unit
        coEvery { progressRepository.getBlockingStepIndex(steps, "user_1", courseId) } returns -1

        assertEquals(-1, viewModel.getBlockingStepIndex(steps, user, courseId))

        coVerifyOrder {
            progressRepository.saveEarnedExamPasses(steps, "user_1", "planet", "parent", courseId)
            progressRepository.getBlockingStepIndex(steps, "user_1", courseId)
        }
    }

    @Test
    fun loadCourse_readsIndependentRepositoriesConcurrently() = runTest {
        val userGate = CompletableDeferred<Unit>()
        val courseGate = CompletableDeferred<Unit>()
        val stepsGate = CompletableDeferred<Unit>()
        val progressGate = CompletableDeferred<Unit>()
        val user = UserEntity().apply { id = "user_1" }
        val course = MyCourse().apply { courseId = this@TakeCourseViewModelTest.courseId }

        var userStarted = false
        var courseStarted = false
        var stepsStarted = false
        var progressStarted = false

        coEvery { userRepository.getUserModel() } coAnswers {
            userStarted = true
            userGate.await()
            user
        }
        coEvery { coursesRepository.getCourseById(this@TakeCourseViewModelTest.courseId) } coAnswers {
            courseStarted = true
            courseGate.await()
            course
        }
        coEvery { coursesRepository.getCourseSteps(this@TakeCourseViewModelTest.courseId) } coAnswers {
            stepsStarted = true
            stepsGate.await()
            emptyList()
        }
        coEvery { progressRepository.getCourseProgress(listOf(this@TakeCourseViewModelTest.courseId), "user_1") } coAnswers {
            progressStarted = true
            progressGate.await()
            hashMapOf<String, org.ole.planet.myplanet.model.CourseProgressState>()
        }
        coEvery { progressRepository.saveEarnedExamPasses(any(), any(), any(), any(), any()) } returns Unit
        coEvery { progressRepository.getBlockingStepIndex(any(), any(), any()) } returns -1

        viewModel.loadCourse(courseId)
        advanceUntilIdle()

        // Both reads of the first pair have started before either has finished.
        assertTrue(userStarted)
        assertTrue(courseStarted)
        assertFalse(stepsStarted)
        assertFalse(progressStarted)

        userGate.complete(Unit)
        courseGate.complete(Unit)
        advanceUntilIdle()

        // The course was found, so both reads of the second pair now start before either finishes.
        assertTrue(stepsStarted)
        assertTrue(progressStarted)

        stepsGate.complete(Unit)
        progressGate.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is TakeCourseUiState.Success)
    }

    @Test
    fun loadCourse_whenCourseMissing_emitsNotFound() = runTest {
        stubCourseLoad(course = null)

        viewModel.loadCourse(courseId)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is TakeCourseUiState.NotFound)
    }

    @Test
    fun loadCourse_whenRepositoryThrows_emitsNotFound() = runTest {
        coEvery { userRepository.getUserModel() } returns UserEntity().apply { id = "user_1" }
        coEvery { coursesRepository.getCourseById(courseId) } throws IOException("Network error")

        viewModel.loadCourse(courseId)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is TakeCourseUiState.NotFound)
    }

    @Test
    fun loadCourse_whenCancelled_doesNotEmitNotFound() = runTest {
        coEvery { userRepository.getUserModel() } returns UserEntity().apply { id = "user_1" }
        coEvery { coursesRepository.getCourseById(courseId) } throws CancellationException("cancelled")

        viewModel.loadCourse(courseId)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is TakeCourseUiState.Loading)
    }

    @Test
    fun loadCourse_calledAgainWithSameCourseId_doesNotReQueryRepository() = runTest {
        stubCourseLoad()

        viewModel.loadCourse(courseId)
        advanceUntilIdle()

        // Simulates a configuration change (rotation) re-invoking loadCourse for the
        // same course: this must be served from cache, not hit the repository again.
        viewModel.loadCourse(courseId)
        advanceUntilIdle()

        coVerify(exactly = 1) { coursesRepository.getCourseById(courseId) }
        coVerify(exactly = 1) { coursesRepository.getCourseSteps(courseId) }
        coVerify(exactly = 1) { progressRepository.getCourseProgress(any<List<String>>(), any()) }
    }

    @Test
    fun loadCourse_withForceRefresh_reQueriesRepositoryEvenForSameCourseId() = runTest {
        stubCourseLoad()

        viewModel.loadCourse(courseId)
        advanceUntilIdle()

        viewModel.loadCourse(courseId, forceRefresh = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { coursesRepository.getCourseById(courseId) }
    }

    @Test
    fun loadCourse_withDifferentCourseId_reQueriesRepository() = runTest {
        val otherCourseId = "course_2"
        stubCourseLoad()
        coEvery { coursesRepository.getCourseById(otherCourseId) } returns
            MyCourse().apply { courseId = otherCourseId }
        coEvery { coursesRepository.getCourseSteps(otherCourseId) } returns emptyList()
        coEvery { progressRepository.getCourseProgress(listOf(otherCourseId), any()) } returns
            hashMapOf()

        viewModel.loadCourse(courseId)
        advanceUntilIdle()
        viewModel.loadCourse(otherCourseId)
        advanceUntilIdle()

        coVerify(exactly = 1) { coursesRepository.getCourseById(courseId) }
        coVerify(exactly = 1) { coursesRepository.getCourseById(otherCourseId) }
    }

    @Test
    fun getRatingPromptDecision_whenParamsNullOrEmpty_returnsSkip() = runTest {
        assertEquals(RatingPromptDecision.Skip, viewModel.getRatingPromptDecision(null, "user_1"))
        assertEquals(RatingPromptDecision.Skip, viewModel.getRatingPromptDecision("", "user_1"))
        assertEquals(RatingPromptDecision.Skip, viewModel.getRatingPromptDecision("course_1", null))
        assertEquals(RatingPromptDecision.Skip, viewModel.getRatingPromptDecision("course_1", ""))
    }

    @Test
    fun getRatingPromptDecision_whenRepositoryThrows_returnsShow() = runTest {
        coEvery { ratingsRepository.getRatingSummary("course", "course_1", "user_1") } throws Exception("Network error")
        assertEquals(RatingPromptDecision.Show, viewModel.getRatingPromptDecision("course_1", "user_1"))
    }

    @Test
    fun getRatingPromptDecision_whenNoExistingRating_returnsShow() = runTest {
        val summary = RatingSummary(existingRating = null, averageRating = 0f, totalRatings = 0, userRating = null)
        coEvery { ratingsRepository.getRatingSummary("course", "course_1", "user_1") } returns summary
        assertEquals(RatingPromptDecision.Show, viewModel.getRatingPromptDecision("course_1", "user_1"))
    }

    @Test
    fun getRatingPromptDecision_whenExistingRating_returnsSkip() = runTest {
        val summary = RatingSummary(existingRating = RatingEntry("id", "comment", 5), averageRating = 5f, totalRatings = 1, userRating = 5)
        coEvery { ratingsRepository.getRatingSummary("course", "course_1", "user_1") } returns summary
        assertEquals(RatingPromptDecision.Skip, viewModel.getRatingPromptDecision("course_1", "user_1"))
    }

    @Test
    fun getRatingPromptDecision_whenUserRatingNotNull_returnsSkip() = runTest {
        val summary = RatingSummary(existingRating = null, averageRating = 4f, totalRatings = 1, userRating = 4)
        coEvery { ratingsRepository.getRatingSummary("course", "course_1", "user_1") } returns summary
        assertEquals(RatingPromptDecision.Skip, viewModel.getRatingPromptDecision("course_1", "user_1"))
    }

    @Test
    fun logCourseVisit_delegatesToActivitiesRepositoryWithUserName() = runTest {
        viewModel.logCourseVisit("c1", "Title", "alice")

        coVerify(exactly = 1) { activitiesRepository.logCourseVisit("c1", "Title", "alice") }
    }

    private val twoSteps = listOf(CourseStep(id = "step_1"), CourseStep(id = "step_2"))

    private fun stepData(stepId: String, surveys: List<StepExam> = emptyList(), exams: List<StepExam> = emptyList(), done: Boolean = false) =
        CourseStepData(
            step = CourseStep(id = stepId),
            resources = emptyList(),
            stepExams = exams,
            stepSurvey = surveys,
            userHasCourse = true,
            hasExam = done,
            hasSurvey = done
        )

    @Test
    fun findUnfinishedStep_pointsAtTheStepWhoseSurveyIsStillOpen() = runTest {
        coEvery { coursesRepository.getCurrentProgress(twoSteps, "user_1", courseId) } returns 1
        coEvery { coursesRepository.getCourseStepData("step_2", "user_1") } returns
            stepData("step_2", surveys = listOf(StepExam(id = "survey_1")))

        val unfinished = viewModel.findUnfinishedStep(twoSteps, "user_1", courseId)

        assertEquals(UnfinishedStep(2, StepRequirement.SURVEY), unfinished)
    }

    @Test
    fun findUnfinishedStep_namesAnUntakenTest() = runTest {
        coEvery { coursesRepository.getCurrentProgress(twoSteps, "user_1", courseId) } returns 0
        coEvery { coursesRepository.getCourseStepData("step_1", "user_1") } returns
            stepData("step_1", exams = listOf(StepExam(id = "exam_1")))

        assertEquals(UnfinishedStep(1, StepRequirement.TEST), viewModel.findUnfinishedStep(twoSteps, "user_1", courseId))
    }

    @Test
    fun findUnfinishedStep_isNullWhenEveryStepIsComplete() = runTest {
        coEvery { coursesRepository.getCurrentProgress(twoSteps, "user_1", courseId) } returns 2

        assertEquals(null, viewModel.findUnfinishedStep(twoSteps, "user_1", courseId))
        coVerify(exactly = 0) { coursesRepository.getCourseStepData(any(), any()) }
    }

    @Test
    fun findUnfinishedStep_fallsBackToTheStepItselfWhenItsDataCannotBeRead() = runTest {
        coEvery { coursesRepository.getCurrentProgress(twoSteps, "user_1", courseId) } returns 1
        coEvery { coursesRepository.getCourseStepData("step_2", "user_1") } throws IllegalStateException("Step not found")

        assertEquals(UnfinishedStep(2, StepRequirement.VISIT), viewModel.findUnfinishedStep(twoSteps, "user_1", courseId))
    }

    @Test
    fun findUnfinishedStep_skipsTheCheckWithoutACourseOrSteps() = runTest {
        assertEquals(null, viewModel.findUnfinishedStep(emptyList(), "user_1", courseId))
        assertEquals(null, viewModel.findUnfinishedStep(twoSteps, "user_1", null))
    }
}

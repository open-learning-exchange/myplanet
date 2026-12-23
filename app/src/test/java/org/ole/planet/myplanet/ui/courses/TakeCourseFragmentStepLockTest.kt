package org.ole.planet.myplanet.ui.courses

import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.viewpager2.widget.ViewPager2
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.data.room.dao.CourseStepDao
import org.ole.planet.myplanet.data.room.dao.ExamDao
import org.ole.planet.myplanet.model.CourseStep
import org.ole.planet.myplanet.model.CourseStepData
import org.ole.planet.myplanet.model.MyCourse
import org.ole.planet.myplanet.model.StepExam
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.ui.dashboard.TestDashboardElementActivity
import org.ole.planet.myplanet.utils.UrlUtils
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class TakeCourseFragmentStepLockTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var sharedPrefManager: SharedPrefManager

    @Inject
    lateinit var courseStepDao: CourseStepDao

    @Inject
    lateinit var examDao: ExamDao

    private val viewModel: TakeCourseViewModel = mockk(relaxed = true)

    // Step 1 (index 0) requires a pass the learner hasn't earned, so steps 2 and 3 are locked
    private val steps = listOf(
        CourseStep(id = "step_1", courseId = COURSE_ID, stepTitle = "One", passingRequired = true),
        CourseStep(id = "step_2", courseId = COURSE_ID, stepTitle = "Two"),
        CourseStep(id = "step_3", courseId = COURSE_ID, stepTitle = "Three")
    )

    @Before
    fun setUp() {
        hiltRule.inject()
        UrlUtils.init(sharedPrefManager)
        // The step pages load their own step from the database
        runBlocking { courseStepDao.upsertAll(steps) }
    }

    @Test
    fun resume_stopsAtTheStepThatMustBePassed() {
        val fragment = launchFragment(blockingStepIndex = 0, savedProgress = 3)

        assertEquals(1, viewPager(fragment).currentItem)
    }

    @Test
    fun next_staysOnTheStepThatMustBePassed() {
        val fragment = launchFragment(blockingStepIndex = 0, savedProgress = 1)

        clickNext(fragment)

        assertEquals(1, viewPager(fragment).currentItem)
    }

    @Test
    fun next_movesOnOnceTheStepIsPassed() {
        val fragment = launchFragment(blockingStepIndex = -1, savedProgress = 1)

        clickNext(fragment)

        assertEquals(2, viewPager(fragment).currentItem)
    }

    @Test
    fun seekBar_cannotJumpPastTheStepThatMustBePassed() {
        val fragment = launchFragment(blockingStepIndex = 0, savedProgress = 1)

        dragSeekBarTo(fragment, 2)

        assertEquals(1, viewPager(fragment).currentItem)
    }

    @Test
    fun stepListTap_onALockedStepIsIgnored() {
        val fragment = launchFragment(blockingStepIndex = 0, savedProgress = 1)

        fragment.navigateToStep("step_3")
        idle()

        assertEquals(1, viewPager(fragment).currentItem)
    }

    @Test
    fun rotation_staysOnTheStepTheLearnerWasViewing_andReloadsTheCourse() {
        val fragment = launchFragment(blockingStepIndex = -1, savedProgress = 1)
        clickNext(fragment)
        assertEquals(2, viewPager(fragment).currentItem)
        val savedState = fragment.parentFragmentManager.saveFragmentInstanceState(fragment)

        val restored = launchFragment(blockingStepIndex = -1, savedProgress = 1, savedState = savedState)

        assertEquals(2, viewPager(restored).currentItem)
        verify { viewModel.loadCourse(COURSE_ID, true) }
    }

    @Test
    fun rotation_whileInExam_returnsToTheStepThatOpenedIt() {
        val fragment = launchFragment(blockingStepIndex = -1, savedProgress = 1)
        clickNext(fragment)
        assertEquals(2, viewPager(fragment).currentItem)

        val activity = fragment.requireActivity() as TestDashboardElementActivity
        activity.openCallFragment(Fragment(), "exam")
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        assertNull(fragment.view)
        val savedState = activity.supportFragmentManager.saveFragmentInstanceState(fragment)

        val restored = launchFragment(blockingStepIndex = -1, savedProgress = 1, savedState = savedState)

        assertEquals(2, viewPager(restored).currentItem)
    }

    @Test
    fun rotation_stillStopsAtTheStepThatMustBePassed() {
        val fragment = launchFragment(blockingStepIndex = -1, savedProgress = 3)
        assertEquals(3, viewPager(fragment).currentItem)
        val savedState = fragment.parentFragmentManager.saveFragmentInstanceState(fragment)

        val restored = launchFragment(blockingStepIndex = 0, savedProgress = 3, savedState = savedState)

        assertEquals(1, viewPager(restored).currentItem)
    }

    @Test
    fun next_onAStepWithAnUnfinishedSurvey_offersTheStepsSurveyButton() {
        val fragment = launchSurveyLockedStep()
        val surveyButton = stepSurveyButton(fragment)
        surveyButton.visibility = View.VISIBLE

        clickNext(fragment)

        val activity = fragment.requireActivity()
        assertEquals(
            activity.getString(R.string.please_complete_survey),
            activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text).text.toString()
        )
        val action = activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_action)
        assertEquals(activity.getString(R.string.record_survey), action.text.toString())
        assertEquals(View.VISIBLE, action.visibility)
        assertEquals(1, viewPager(fragment).currentItem)
    }

    @Test
    fun next_onASurveyStepWithoutItsButton_showsTheMessageAlone() {
        val fragment = launchSurveyLockedStep()
        stepSurveyButton(fragment).visibility = View.GONE

        clickNext(fragment)

        val action = fragment.requireActivity().findViewById<TextView>(com.google.android.material.R.id.snackbar_action)
        assertEquals(View.GONE, action.visibility)
    }

    private fun launchSurveyLockedStep(): TakeCourseFragment {
        val surveySteps = listOf(
            CourseStep(id = "survey_step_1", courseId = SURVEY_COURSE_ID, stepTitle = "Survey step"),
            CourseStep(id = "survey_step_2", courseId = SURVEY_COURSE_ID, stepTitle = "After")
        )
        val survey = StepExam(id = "survey_1", courseId = SURVEY_COURSE_ID, stepId = "survey_step_1", type = "surveys")
        runBlocking {
            courseStepDao.upsertAll(surveySteps)
            examDao.upsert(survey)
        }
        coEvery { viewModel.getCourseStepData("survey_step_1", any()) } returns
            CourseStepData(surveySteps[0], emptyList(), emptyList(), listOf(survey), true, false, false)
        coEvery { viewModel.isStepCompleted(any(), any()) } returns false
        val fragment = launchFragment(
            blockingStepIndex = -1, savedProgress = 1, courseId = SURVEY_COURSE_ID, courseSteps = surveySteps
        )
        val surveyButton = stepSurveyButton(fragment)
        val recordSurvey = fragment.getString(R.string.record_survey)
        val deadline = System.currentTimeMillis() + 5_000
        while (surveyButton.text.toString() != recordSurvey && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            idle()
        }
        return fragment
    }

    private fun stepSurveyButton(fragment: TakeCourseFragment): TextView =
        fragment.childFragmentManager.fragments
            .filterIsInstance<CourseStepFragment>().single { it.isResumed }
            .requireView().findViewById(R.id.btnTakeSurvey)

    private fun launchFragment(
        blockingStepIndex: Int,
        savedProgress: Int,
        savedState: Fragment.SavedState? = null,
        courseId: String = COURSE_ID,
        courseSteps: List<CourseStep> = steps
    ): TakeCourseFragment {
        val user = UserEntity().apply { id = USER_ID }
        val course = MyCourse(id = courseId, courseId = courseId, courseTitle = "Course", userId = listOf(USER_ID))
        every { viewModel.uiState } returns MutableStateFlow(
            TakeCourseUiState.Success(course, courseSteps, user, savedProgress, blockingStepIndex)
        )
        // The fragment re-reads both on every page change
        coEvery { viewModel.getBlockingStepIndex(any(), any(), any()) } returns blockingStepIndex
        coEvery { viewModel.getCurrentProgress(any(), any(), any()) } returns savedProgress

        val activity = Robolectric.buildActivity(TestDashboardElementActivity::class.java).setup().get()
        val fragment = TakeCourseFragment()
        fragment.arguments = Bundle().apply { putString("id", courseId) }
        savedState?.let { fragment.setInitialSavedState(it) }
        TakeCourseFragment::class.java.getDeclaredField("viewModel\$delegate").apply {
            isAccessible = true
            set(fragment, lazyOf(viewModel))
        }
        activity.openCallFragment(fragment, "takeCourse")
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        return fragment
    }

    private fun viewPager(fragment: TakeCourseFragment): ViewPager2 =
        fragment.requireView().findViewById(R.id.viewPager2)

    private fun clickNext(fragment: TakeCourseFragment) {
        fragment.requireView().findViewById<View>(R.id.next_step).performClick()
        idle()
    }

    private fun dragSeekBarTo(fragment: TakeCourseFragment, page: Int) {
        val seekBar = fragment.requireView().findViewById<SeekBar>(R.id.course_progress)
        shadowOf(seekBar).onSeekBarChangeListener.onProgressChanged(seekBar, page, true)
        idle()
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    companion object {
        private const val COURSE_ID = "course_lock"
        private const val USER_ID = "user_1"
        private const val SURVEY_COURSE_ID = "4e6b78800b6ad18b4e8b0e1e38a98cac"
    }
}

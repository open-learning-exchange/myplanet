package org.ole.planet.myplanet.ui.courses

import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import androidx.viewpager.widget.ViewPager
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseBindingFragment
import org.ole.planet.myplanet.databinding.FragmentTakeCourseBinding
import org.ole.planet.myplanet.model.CourseStep
import org.ole.planet.myplanet.model.MyCourse
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.ui.components.FragmentNavigator
import org.ole.planet.myplanet.ui.ratings.RatingsFragment
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectLatestWhenStarted

@AndroidEntryPoint
class TakeCourseFragment : BaseBindingFragment<FragmentTakeCourseBinding>(FragmentTakeCourseBinding::inflate), ViewPager.OnPageChangeListener, View.OnClickListener {
    private var isNextStepLocked = false
    private var lockedStepMessage = ""
    private var lockedStepIsExam = false
    private var blockingStepIndex = -1
    @Inject
    lateinit var userSessionManager: UserSessionManager
    private val viewModel: TakeCourseViewModel by viewModels()
    private var courseId: String? = null
    private var userModel: UserEntity? = null
    private var currentCourse: MyCourse? = null
    lateinit var steps: List<CourseStep?>
    var position = 0
    private var currentStep = 0
    private var currentCourseProgress = 0
    private var lastPositionBeforeExam = -1
    private var restoredPosition = -1
    private var coursesPagerAdapter: CoursesPagerAdapter? = null
    private var pageChangeCallback: ViewPager2.OnPageChangeCallback? = null
    private var progressJob: Job? = null
    private var stepLockJob: Job? = null
    private val stepFormatPattern by lazy { "${getString(R.string.step)} %d/%d" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (arguments != null) {
            courseId = requireArguments().getString("id")
            if (requireArguments().containsKey("position")) {
                position = requireArguments().getInt("position")
            }
        }
        restoredPosition = savedInstanceState?.getInt(KEY_POSITION, -1) ?: -1
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val current = when {
            restoredPosition >= 0 -> restoredPosition
            _binding != null && this::steps.isInitialized -> binding.viewPager2.currentItem
            else -> -1
        }
        if (current >= 0) outState.putInt(KEY_POSITION, current)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setListeners()
        parentFragmentManager.setFragmentResultListener(
            RatingsFragment.REQUEST_KEY_DISMISSED,
            viewLifecycleOwner
        ) { _, _ ->
            FragmentNavigator.popBackStack(requireActivity().supportFragmentManager)
        }
        binding.backButton.setOnClickListener {
            FragmentNavigator.popBackStack(requireActivity().supportFragmentManager)
        }

        collectLatestWhenStarted(viewModel.uiState) { state ->
            when (state) {
                is TakeCourseUiState.Loading -> {
                    binding.loadingIndicator.visibility = View.VISIBLE
                    binding.contentLayout.visibility = View.GONE
                }
                is TakeCourseUiState.NotFound -> {
                    binding.loadingIndicator.visibility = View.GONE
                    Toast.makeText(requireContext(), getString(R.string.failed_to_load_course), Toast.LENGTH_LONG).show()
                    requireActivity().supportFragmentManager.popBackStack()
                }
                is TakeCourseUiState.Success -> bindCourse(state)
            }
        }

        courseId?.let { viewModel.loadCourse(it, forceRefresh = savedInstanceState != null) }
    }

    private fun bindCourse(state: TakeCourseUiState.Success) {
        if (_binding == null) return

        userModel = state.userModel
        currentCourse = state.course
        steps = state.steps
        currentStep = state.courseProgress
        currentCourseProgress = currentStep
        blockingStepIndex = state.blockingStepIndex

        binding.loadingIndicator.visibility = View.GONE
        binding.contentLayout.visibility = View.VISIBLE
        binding.tvCourseTitle.text = currentCourse?.courseTitle

        if (steps.isEmpty()) {
            binding.nextStep.visibility = View.GONE
            binding.previousStep.visibility = View.GONE
        }

        val joined = currentCourse?.userId?.contains(userModel?.id) == true
        position = when {
            !joined -> 0
            lastPositionBeforeExam > 0 -> lastPositionBeforeExam
            restoredPosition >= 0 -> restoredPosition
            currentStep > 0 -> currentStep
            else -> 0
        }
        position = position.coerceAtMost(CoursesStepsGate.lastOpenPage(blockingStepIndex, steps.size))
        lastPositionBeforeExam = -1
        restoredPosition = -1
        setNavigationButtons()

        if (coursesPagerAdapter == null) {
            coursesPagerAdapter = CoursesPagerAdapter(
                this@TakeCourseFragment,
                courseId
            )
            binding.viewPager2.adapter = coursesPagerAdapter

            pageChangeCallback = object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    super.onPageSelected(position)
                    this@TakeCourseFragment.onPageSelected(position)
                }
            }
            pageChangeCallback?.let { binding.viewPager2.registerOnPageChangeCallback(it) }
        }
        coursesPagerAdapter?.submitList(steps.mapNotNull { it?.id })

        binding.viewPager2.isUserInputEnabled = false
        binding.viewPager2.setCurrentItem(position, false)
        updateStepDisplay(position)
        if (position == 0) {
            binding.previousStep.visibility = View.GONE
        }
        setCourseData()
    }

    override fun onResume() {
        super.onResume()
        if (this::steps.isInitialized) {
            val currentPosition = if (lastPositionBeforeExam > 0) lastPositionBeforeExam else binding.viewPager2.currentItem
            updateStepDisplay(currentPosition)
            if (lastPositionBeforeExam > 0) {
                binding.viewPager2.setCurrentItem(lastPositionBeforeExam, false)
            }
            if (currentPosition >= steps.size) {
                binding.nextStep.visibility = View.GONE
                binding.finishStep.visibility = View.VISIBLE
            } else {
                binding.nextStep.visibility = View.VISIBLE
                binding.finishStep.visibility = View.GONE
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (this::steps.isInitialized && _binding != null) {
            lastPositionBeforeExam = binding.viewPager2.currentItem
        }
    }

    private fun setListeners() {
        binding.nextStep.setOnClickListener(this)
        binding.previousStep.setOnClickListener(this)
        binding.btnRemove.setOnClickListener(this)
        binding.finishStep.setOnClickListener(this)
        binding.courseProgress.setOnSeekBarChangeListener(object : OnSeekBarChangeListener {
            private var requestedStep: Int? = null

            override fun onProgressChanged(seekBar: SeekBar, i: Int, b: Boolean) {
                if (!b) return
                requestedStep = i
                seekBar.progress = currentCourseProgress
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                requestedStep = null
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                val step = requestedStep ?: return
                requestedStep = null
                if (step <= currentCourseProgress + 1 && !CoursesStepsGate.isPageLocked(step, blockingStepIndex)) {
                    binding.viewPager2.currentItem = step
                }
            }
        })
    }

    private fun setStepText(currentStep: Int, totalSteps: Int) {
        binding.tvStep.text = String.format(Locale.getDefault(), stepFormatPattern, currentStep, totalSteps)
    }

    private fun updateJoinLeaveButton() {
        val isGuest = userModel?.isGuest() == true
        val joined = currentCourse?.userId?.contains(userModel?.id) == true
        binding.btnRemove.isVisible = !isGuest && (!joined || position == 0)
        binding.btnRemove.text = getString(if (joined) R.string.leave else R.string.join)
    }

    private fun updateStepDisplay(position: Int) {
        updateJoinLeaveButton()
        if (position == 0) {
            binding.tvStep.text = getString(R.string.course_details)
        } else {
            setStepText(position, steps.size)
        }
        binding.nextStep.text = if (position == 0) getString(R.string.start) else getString(R.string.next)
        binding.courseStepProgressBar.max = steps.size
        binding.courseStepProgressBar.progress = position
        progressJob?.cancel()
        progressJob = viewLifecycleOwner.lifecycleScope.launch {
            val currentProgress = viewModel.getCurrentProgress(steps, userModel?.id, courseId)
            currentCourseProgress = currentProgress
            if (currentProgress < steps.size) {
                binding.courseProgress.secondaryProgress = currentProgress + 1
            }
            binding.courseProgress.progress = currentProgress
        }
    }

    private fun setCourseData() {
        val containsUserId = currentCourse?.userId?.contains(userModel?.id) == true
        val stepsSize = steps.size

        updateJoinLeaveButton()

        binding.courseProgress.max = stepsSize
        binding.courseProgress.visibility = if (containsUserId) View.VISIBLE else View.GONE

        updateNavigationVisibility()

        val detachedUserModel = userModel
        val detachedCurrentCourse = currentCourse
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                detachedCurrentCourse?.courseId?.let { cId ->
                    detachedCurrentCourse.courseTitle?.let { courseTitle ->
                        detachedUserModel?.name?.let { userName ->
                            viewModel.logCourseVisit(cId, courseTitle, userName)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "setCourseData failed", e)
            }
        }
    }

    private fun updateNavigationVisibility() {
        val containsUserId = currentCourse?.userId?.contains(userModel?.id) == true
        if (containsUserId) {
            if (position >= steps.size) {
                binding.nextStep.visibility = View.GONE
                binding.finishStep.visibility = View.VISIBLE
            } else {
                binding.nextStep.visibility = View.VISIBLE
                binding.finishStep.visibility = View.GONE
            }
            binding.previousStep.visibility = if (position == 0) View.GONE else View.VISIBLE
        } else {
            binding.nextStep.visibility = View.GONE
            binding.previousStep.visibility = View.GONE
        }

        binding.root.post {
            if (_binding != null) {
                binding.contentLayout.requestLayout()
                binding.nextStep.requestLayout()
                binding.previousStep.requestLayout()
                binding.finishStep.requestLayout()
            }
        }
    }

    fun navigateToStep(stepId: String) {
        if (_binding == null || !this::steps.isInitialized) return
        val containsUserId = currentCourse?.userId?.contains(userModel?.id) == true
        if (!containsUserId) return
        val index = steps.indexOfFirst { it?.id == stepId }
        if (index < 0) return
        if (CoursesStepsGate.isPageLocked(index + 1, blockingStepIndex)) {
            showPassTestMessage()
            return
        }
        binding.viewPager2.setCurrentItem(index + 1, true)
    }

    override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {}

    override fun onPageSelected(position: Int) {
        if (!this::steps.isInitialized) return
        isNextStepLocked = false
        this.position = position
        if (position > 0 && position - 1 < steps.size) {
            changeNextButtonState(position)
        }
        refreshStepLock()
        updateNavigationVisibility()
        updateStepDisplay(position)
    }

    private fun changeNextButtonState(position: Int) {
        if (courseId == "4e6b78800b6ad18b4e8b0e1e38a98cac") {
            val stepId = steps.getOrNull(position - 1)?.id
            viewLifecycleOwner.lifecycleScope.launch {
                val stepData = stepId?.let { viewModel.getCourseStepData(it, userModel?.id) }
                val hasExam = stepData?.stepExams?.isNotEmpty() == true
                val hasSurvey = stepData?.stepSurvey?.isNotEmpty() == true

                if (viewModel.isStepCompleted(stepId, userModel?.id)) {
                    isNextStepLocked = false
                } else if (hasExam || hasSurvey) {
                    isNextStepLocked = true
                    lockedStepIsExam = hasExam
                    lockedStepMessage = when {
                        hasExam -> getString(R.string.please_complete_test)
                        else -> getString(R.string.please_complete_survey)
                    }
                } else {
                    isNextStepLocked = false
                }
            }
        } else {
            isNextStepLocked = false
        }
    }

    private fun refreshStepLock() {
        stepLockJob?.cancel()
        stepLockJob = viewLifecycleOwner.lifecycleScope.launch {
            blockingStepIndex = viewModel.getBlockingStepIndex(steps, userModel, courseId)
        }
    }

    private fun showPassTestMessage() {
        Snackbar.make(binding.root, getString(R.string.please_pass_test, blockingStepIndex + 1), Snackbar.LENGTH_SHORT).show()
    }

    override fun onPageScrollStateChanged(state: Int) {}

    private fun onClickNext() {
        setStepText(binding.viewPager2.currentItem, steps.size)
        if (binding.viewPager2.currentItem >= steps.size) {
            binding.nextStep.visibility = View.GONE
            binding.finishStep.visibility = View.VISIBLE
        } else {
            binding.nextStep.visibility = View.VISIBLE
            binding.finishStep.visibility = View.GONE
        }
    }

    private fun onClickPrevious() {
        setStepText(binding.viewPager2.currentItem - 1, steps.size)
        if (binding.viewPager2.currentItem - 1 == 0) {
            binding.previousStep.visibility = View.GONE
            binding.nextStep.visibility = View.VISIBLE
            binding.finishStep.visibility = View.GONE
        }else{
            binding.nextStep.visibility = View.VISIBLE
            binding.finishStep.visibility = View.GONE
        }
    }

    override fun onClick(view: View) {
        val isStepNavigation = view.id == R.id.next_step || view.id == R.id.previous_step
        if (isStepNavigation && binding.viewPager2.scrollState != ViewPager2.SCROLL_STATE_IDLE) {
            return
        }
        when (view.id) {
            R.id.next_step -> {
                if (isNextStepLocked) {
                    showLockedStepMessage()
                    return
                }
                if (CoursesStepsGate.isPageLocked(binding.viewPager2.currentItem + 1, blockingStepIndex)) {
                    showPassTestMessage()
                    return
                }
                if (isValidClickRight) {
                    binding.viewPager2.currentItem += 1
                    binding.previousStep.visibility = View.VISIBLE
                }
                onClickNext()
            }

            R.id.previous_step -> {
                onClickPrevious()
                if (isValidClickLeft) {
                    binding.viewPager2.currentItem -= 1
                }
            }

            R.id.finish_step -> onFinishStep()
            R.id.btn_remove -> onJoinLeaveClick()
        }
    }

    private suspend fun showCourseRatingDialogAndFinish(completed: Boolean) {
        val cId = courseId ?: currentCourse?.courseId
        val title = currentCourse?.courseTitle ?: ""
        val userId = userModel?.id
        val decision = viewModel.getRatingPromptDecision(cId, userId)

        viewLifecycleOwner.lifecycle.withStarted {
            if (completed) {
                Toast.makeText(context, getString(R.string.course_completed, title.trim()), Toast.LENGTH_LONG).show()
            }
            finishWithRatingPrompt(cId, title, decision)
        }
    }

    private fun finishWithRatingPrompt(cId: String?, title: String, decision: RatingPromptDecision) {
        if (cId != null && decision == RatingPromptDecision.Show && isAdded) {
            val ratingDialog = RatingsFragment.newInstance("course", cId, title)
            ratingDialog.show(parentFragmentManager, RatingsFragment.TAG)
        } else if (isAdded) {
            FragmentNavigator.popBackStack(requireActivity().supportFragmentManager)
        }
    }

    private fun showLockedStepMessage() {
        val snackbar = Snackbar.make(binding.root, lockedStepMessage, Snackbar.LENGTH_LONG)
        snackbar.setTextMaxLines(4)
        currentStepFragment()?.stepActivityButton(lockedStepIsExam)?.let { button ->
            snackbar.setAction(button.text) { button.performClick() }
        }
        snackbar.show()
    }

    private fun currentStepFragment(): CourseStepFragment? {
        val itemId = coursesPagerAdapter?.getItemId(binding.viewPager2.currentItem) ?: return null
        return childFragmentManager.findFragmentByTag("f$itemId") as? CourseStepFragment
    }

    private fun onFinishStep() {
        viewLifecycleOwner.lifecycleScope.launch {
            val hasUnfinishedSurvey = courseId?.let {
                viewModel.hasUnfinishedSurveys(it, userModel?.id)
            } ?: false

            if (hasUnfinishedSurvey && courseId == MANDATORY_SURVEY_COURSE_ID) {
                Toast.makeText(context, getString(R.string.please_complete_survey), Toast.LENGTH_SHORT).show()
                return@launch
            }
            val isJoined = currentCourse?.userId?.contains(userModel?.id) == true
            val unfinished = if (isJoined && this@TakeCourseFragment::steps.isInitialized) {
                viewModel.findUnfinishedStep(steps, userModel?.id, courseId)
            } else {
                null
            }
            when {
                unfinished == null -> showCourseRatingDialogAndFinish(completed = isJoined)
                unfinished.requirement == StepRequirement.VISIT || courseId == MANDATORY_SURVEY_COURSE_ID ->
                    showUnfinishedStepMessage(unfinished)
                else -> confirmFinishWithUnanswered(unfinished)
            }
        }
    }

    private fun confirmFinishWithUnanswered(unfinished: UnfinishedStep) {
        if (_binding == null || !isAdded) return
        val messageRes = if (unfinished.requirement == StepRequirement.TEST) {
            R.string.course_unanswered_test_confirm
        } else {
            R.string.course_unanswered_survey_confirm
        }
        AlertDialog.Builder(requireContext(), R.style.CustomAlertDialog)
            .setMessage(getString(messageRes, unfinished.stepNumber))
            .setPositiveButton(R.string.finish_anyway) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch { showCourseRatingDialogAndFinish(completed = false) }
            }
            .setNegativeButton(R.string.go_to_step) { _, _ -> openUnfinishedStep(unfinished) }
            .show()
    }

    private fun openUnfinishedStep(unfinished: UnfinishedStep) {
        if (_binding == null) return
        if (binding.viewPager2.currentItem == unfinished.stepNumber) {
            currentStepFragment()?.stepActivityButton(unfinished.requirement == StepRequirement.TEST)?.performClick()
        } else {
            binding.viewPager2.currentItem = unfinished.stepNumber
        }
    }

    private fun onJoinLeaveClick() {
        val joined = currentCourse?.userId?.contains(userModel?.id) == true
        if (!joined) {
            addRemoveCourse()
            return
        }
        AlertDialog.Builder(requireContext(), R.style.CustomAlertDialog)
            .setMessage(R.string.confirm_leave_course)
            .setPositiveButton(R.string.leave) { _, _ -> addRemoveCourse() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showUnfinishedStepMessage(unfinished: UnfinishedStep) {
        if (_binding == null) return
        val messageRes = when (unfinished.requirement) {
            StepRequirement.TEST -> R.string.course_not_finished_test
            StepRequirement.SURVEY -> R.string.course_not_finished_survey
            StepRequirement.VISIT -> R.string.course_not_finished_step
        }
        val snackbar = Snackbar.make(binding.root, getString(messageRes, unfinished.stepNumber), Snackbar.LENGTH_LONG)
        snackbar.setTextMaxLines(4)
        val activityButton = if (binding.viewPager2.currentItem == unfinished.stepNumber) {
            currentStepFragment()?.stepActivityButton(unfinished.requirement == StepRequirement.TEST)
        } else {
            null
        }
        if (activityButton != null) {
            snackbar.setAction(activityButton.text) { activityButton.performClick() }
        } else {
            snackbar.setAction(R.string.go_to_step) {
                if (_binding != null) binding.viewPager2.currentItem = unfinished.stepNumber
            }
        }
        snackbar.show()
    }

    private fun addRemoveCourse() {
        viewLifecycleOwner.lifecycleScope.launch {
            val course = courseId?.let { viewModel.getCourseById(it) }
            val isJoined = course?.userId?.contains(userModel?.id) == true

            val userId = userModel?.id ?: return@launch
            val cId = courseId ?: return@launch

            val result = if (isJoined) {
                viewModel.leaveCourse(cId, userId)
            } else {
                viewModel.joinCourse(cId, userId)
            }

            result.onSuccess {
                val updatedUserIds = if (isJoined) {
                    currentCourse?.userId.orEmpty().filter { it != userId }
                } else {
                    (currentCourse?.userId.orEmpty() + userId).distinct()
                }
                currentCourse = currentCourse?.copy(userId = updatedUserIds)
                if (_binding != null) {
                    setCourseData()
                }

                viewModel.loadCourse(cId, forceRefresh = true)

                Utilities.toast(
                    activity,
                    getString(if (isJoined) R.string.removed_from_my_courses else R.string.added_to_my_courses)
                )
            }.onFailure { e ->
                if (e is CancellationException) throw e
                Log.w(TAG, "addRemoveCourse failed", e)
                Utilities.toast(activity, getString(R.string.failed_to_update_course, e.message))
            }
        }
    }

    private fun setNavigationButtons(){
        if(position >= steps.size){
            binding.nextStep.visibility = View.GONE
            binding.finishStep.visibility = View.VISIBLE
        } else {
            binding.nextStep.visibility = View.VISIBLE
            binding.finishStep.visibility = View.GONE
        }

    }

    override fun onDestroyView() {
        binding.courseProgress.setOnSeekBarChangeListener(null)
        pageChangeCallback?.let { binding.viewPager2.unregisterOnPageChangeCallback(it) }
        pageChangeCallback = null
        lifecycleScope.coroutineContext.cancelChildren()
        progressJob = null
        stepLockJob = null
        coursesPagerAdapter = null
        super.onDestroyView()
    }

    private val isValidClickRight: Boolean get() = binding.viewPager2.adapter != null && binding.viewPager2.currentItem < (binding.viewPager2.adapter?.itemCount ?: 0)
    private val isValidClickLeft: Boolean get() = binding.viewPager2.adapter != null && binding.viewPager2.currentItem > 0

    companion object {
        private const val TAG = "TakeCourseFragment"
        private const val KEY_POSITION = "current_step_position"
        // Special course with mandatory completion survey (e.g. MyPlanet Onboarding course)
        private const val MANDATORY_SURVEY_COURSE_ID = "4e6b78800b6ad18b4e8b0e1e38a98cac"

        fun newInstance(b: Bundle?): TakeCourseFragment {
            val takeCourseFragment = TakeCourseFragment()
            takeCourseFragment.arguments = b
            return takeCourseFragment
        }
    }
}

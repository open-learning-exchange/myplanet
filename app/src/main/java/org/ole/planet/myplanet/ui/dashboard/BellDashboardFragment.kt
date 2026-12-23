package org.ole.planet.myplanet.ui.dashboard

import android.os.Bundle
import android.text.TextUtils
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.NumberPicker
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseDashboardFragment
import org.ole.planet.myplanet.databinding.FragmentHomeBellBinding
import org.ole.planet.myplanet.model.CourseCompletion
import org.ole.planet.myplanet.model.Submission
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.ui.courses.CoursesFragment
import org.ole.planet.myplanet.ui.courses.TakeCourseFragment
import org.ole.planet.myplanet.ui.life.LifeFragment
import org.ole.planet.myplanet.ui.resources.ResourcesFragment
import org.ole.planet.myplanet.ui.submissions.SubmissionsAdapter
import org.ole.planet.myplanet.ui.submissions.SubmissionsFragment
import org.ole.planet.myplanet.ui.teams.TeamDetailFragment
import org.ole.planet.myplanet.ui.teams.TeamFragment
import org.ole.planet.myplanet.utils.DialogUtils.guestDialog
import org.ole.planet.myplanet.utils.TimeUtils
import org.ole.planet.myplanet.utils.collectLatestWhenStarted
import org.ole.planet.myplanet.utils.collectWhenStarted

@AndroidEntryPoint
class BellDashboardFragment : BaseDashboardFragment() {
    private var _binding: FragmentHomeBellBinding? = null
    private val binding get() = _binding!!
    private var networkStatusJob: Job? = null
    private var lastSyncStatusJob: Job? = null
    private val viewModel: BellDashboardViewModel by viewModels()
    var user: UserEntity? = null
    private var surveyListDialog: AlertDialog? = null
    private var remindLaterDialog: AlertDialog? = null


    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBellBinding.inflate(inflater, container, false)
        val view = binding.root
        declareElements()
        onLoaded(view)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initView(view)
        setupNetworkStatusMonitoring()
        startLastSyncStatusTicker()
        (activity as DashboardActivity?)?.supportActionBar?.hide()
        observeCompletedCourses()
        observeSurveyReminders()
        restoreSurveyDialogs()
        viewLifecycleOwner.lifecycleScope.launch {
            val wasUserNull = user == null
            user = viewModel.getUserModel()
            binding.cardProfileBell.txtCommunityName.text = user?.planetCode
            user?.id?.let {
                viewModel.loadCompletedCourses(it)
            }
            if (wasUserNull && (user?.id?.startsWith("guest") != true) && !DashboardActivity.isFromNotificationAction) {
                viewModel.checkPendingSurveys(user?.id)
            }
            if (user?.id?.startsWith("guest") == false && TextUtils.isEmpty(user?.key)) {
                syncKeyId()
            }
        }
    }

    private fun setupNetworkStatusMonitoring() {
        networkStatusJob?.cancel()
        networkStatusJob = collectWhenStarted(viewModel.networkStatus) { status ->
            updateNetworkIndicator(status)
        }
    }

    private fun setNetworkIndicatorColor(colorRes: Int) {
        if (isAdded && view?.isAttachedToWindow == true) {
            val color = ContextCompat.getColor(requireContext(), colorRes)
            binding.cardProfileBell.imageView.borderColor = color
        }
    }

    private suspend fun handleConnectingState() {
        setNetworkIndicatorColor(R.color.md_yellow_600)
        val updateUrl = prefData.getServerUrl().ifEmpty { return }
        try {
            val reachable = viewModel.checkServerConnection(updateUrl)
            setNetworkIndicatorColor(if (reachable) R.color.green else R.color.md_yellow_600)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "handleConnectingState failed", e)
            setNetworkIndicatorColor(R.color.md_yellow_600)
        }
    }

    private suspend fun updateNetworkIndicator(status: NetworkStatus) {
        if (!isAdded) return
        context ?: return

        when (status) {
            is NetworkStatus.Disconnected -> setNetworkIndicatorColor(R.color.md_red_700)
            is NetworkStatus.Connecting -> handleConnectingState()
            is NetworkStatus.Connected -> setNetworkIndicatorColor(R.color.green)
        }
    }


    private fun showRemindLaterDialog(request: RemindLaterRequest) {
        val dialogView = LayoutInflater.from(requireActivity()).inflate(R.layout.dialog_remind_later, null)
        val radioGroup: RadioGroup = dialogView.findViewById(R.id.radioGroupRemindOptions)
        val numberPicker: NumberPicker = dialogView.findViewById(R.id.numberPickerTime)
        val unitTextView: TextView = dialogView.findViewById(R.id.textViewTimeUnit)

        numberPicker.minValue = 1
        numberPicker.wrapSelectorWheel = false
        applyTimeUnit(request.timeUnit, numberPicker, unitTextView)
        radioGroup.check(
            when (request.timeUnit) {
                TimeUnit.HOURS -> R.id.radioButtonHours
                TimeUnit.DAYS -> R.id.radioButtonDays
                else -> R.id.radioButtonMinutes
            }
        )
        numberPicker.value = request.value.coerceIn(numberPicker.minValue, numberPicker.maxValue)
        updateUnitLabel(request.timeUnit, numberPicker.value, unitTextView)

        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            request.timeUnit = when (checkedId) {
                R.id.radioButtonHours -> TimeUnit.HOURS
                R.id.radioButtonDays -> TimeUnit.DAYS
                else -> TimeUnit.MINUTES
            }
            applyTimeUnit(request.timeUnit, numberPicker, unitTextView)
            request.value = numberPicker.value
        }
        numberPicker.setOnValueChangedListener { _, _, newValue ->
            request.value = newValue
            updateUnitLabel(request.timeUnit, newValue, unitTextView)
        }

        val host = requireActivity()
        val dialogState = viewModel
        remindLaterDialog?.dismiss()
        dialogState.remindLaterRequest = request
        remindLaterDialog = AlertDialog.Builder(host, R.style.AlertDialogTheme)
            .setTitle(getString(R.string.remind_me_later))
            .setView(dialogView)
            .setPositiveButton(getString(R.string.set_reminder)) { dialog, _ ->
                scheduleReminder(request.pendingSurveys, numberPicker.value, request.timeUnit)
                surveyListDialog?.dismiss()
                dialog.dismiss()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .setOnDismissListener {
                if (!host.isChangingConfigurations && dialogState.remindLaterRequest === request) {
                    dialogState.remindLaterRequest = null
                }
            }
            .show()
        remindLaterDialog?.window?.setBackgroundDrawableResource(R.color.card_bg)
    }

    private fun applyTimeUnit(timeUnit: TimeUnit, numberPicker: NumberPicker, unitTextView: TextView) {
        numberPicker.maxValue = when (timeUnit) {
            TimeUnit.HOURS -> 24
            TimeUnit.DAYS -> 30
            else -> 60
        }
        updateUnitLabel(timeUnit, numberPicker.value, unitTextView)
    }

    private fun updateUnitLabel(timeUnit: TimeUnit, value: Int, unitTextView: TextView) {
        val unitPlural = when (timeUnit) {
            TimeUnit.HOURS -> R.plurals.hours
            TimeUnit.DAYS -> R.plurals.days
            else -> R.plurals.minutes
        }
        unitTextView.text = resources.getQuantityString(unitPlural, value)
    }

    private fun scheduleReminder(pendingSurveys: List<Submission>, value: Int, timeUnit: TimeUnit) {
        val surveyIds = pendingSurveys.joinToString(",") { it.id.toString() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.scheduleSurveyReminder(surveyIds, timeUnit, value)
        }
    }

    private fun observeSurveyReminders() {
        collectWhenStarted(viewModel.surveyPrompt) { prompt ->
            showSurveyListDialog(prompt)
        }
    }

    private fun restoreSurveyDialogs() {
        viewModel.openSurveyPrompt?.let { showSurveyListDialog(it) }
        viewModel.remindLaterRequest?.let { showRemindLaterDialog(it) }
    }

    private fun showSurveyListDialog(prompt: SurveyPrompt) {
        val pendingSurveys = prompt.pendingSurveys
        val surveyWord = if (pendingSurveys.size > 1) "surveys" else "survey"
        val title = getString(
            if (prompt.isReminder) R.string.reminder_surveys_to_complete else R.string.surveys_to_complete,
            pendingSurveys.size,
            surveyWord
        )
        val dialogView = LayoutInflater.from(requireActivity()).inflate(R.layout.dialog_survey_list, null)
        val recyclerView: RecyclerView = dialogView.findViewById(R.id.recyclerViewSurveys)
        recyclerView.layoutManager = LinearLayoutManager(requireActivity())
        recyclerView.setHasFixedSize(true)

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.markSurveyDialogShown()
        }

        val host = requireActivity()
        val dialogState = viewModel
        surveyListDialog?.dismiss()
        dialogState.openSurveyPrompt = prompt
        surveyListDialog = AlertDialog.Builder(host, R.style.AlertDialogTheme)
            .setTitle(title)
            .setView(dialogView)
            .setPositiveButton(getString(R.string.ok)) { dialog, _ ->
                homeItemClickListener?.openCallFragment(SubmissionsFragment.newInstance("survey"))
                dialog.dismiss()
            }
            .setNeutralButton(getString(R.string.remind_later)) { _, _ -> }
            .setNegativeButton(getString(R.string.cancel)) { dialog, _ -> dialog.dismiss() }
            .setOnDismissListener {
                if (!host.isChangingConfigurations && dialogState.openSurveyPrompt === prompt) {
                    dialogState.openSurveyPrompt = null
                }
            }
            .create()

        val dialog = surveyListDialog ?: return
        val adapter = DashboardSurveysAdapter({ position ->
            val selectedSurvey = pendingSurveys[position]
            SubmissionsAdapter.openSurvey(homeItemClickListener, selectedSurvey.id, true, false, "")
        }, dialog)
        recyclerView.adapter = adapter
        adapter.submitList(prompt.surveyTitles)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(R.color.card_bg)

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            showRemindLaterDialog(RemindLaterRequest(pendingSurveys))
            if (prompt.isReminder) dialog.dismiss()
        }
    }

    private fun observeCompletedCourses() {
        binding.cardProfileBell.progressBarBadges?.visibility = View.VISIBLE

        collectLatestWhenStarted(viewModel.completedCourses) { courses ->
            if (courses.isNotEmpty()) {
                showBadges(courses)
                binding.cardProfileBell.progressBarBadges?.visibility = View.GONE
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            delay(2000.milliseconds)
            if (binding.cardProfileBell.progressBarBadges?.visibility == View.VISIBLE) {
                binding.cardProfileBell.progressBarBadges?.visibility = View.GONE
            }
        }
    }


    private fun showBadges(completedCourses: List<CourseCompletion>) {
        binding.cardProfileBell.llBadges.removeAllViews()
        completedCourses.forEachIndexed { index, course ->
            val rootView = requireActivity().findViewById<ViewGroup>(android.R.id.content)
            val star = LayoutInflater.from(activity).inflate(R.layout.image_start, rootView, false) as ImageView
            setColor(course.courseId, star)
            binding.cardProfileBell.llBadges.addView(star)
            star.contentDescription = "${getString(R.string.completed_course)} ${course.courseTitle}"
            star.setOnClickListener {
                openCourse(course, index)
            }
        }
    }

    private fun openCourse(course: CourseCompletion, position: Int) {
        if (homeItemClickListener != null) {
            val f: Fragment = TakeCourseFragment()
            val b = Bundle()
            b.putString("id", course.courseId)
            b.putInt("position", position)
            f.arguments = b
            homeItemClickListener?.openCallFragment(f)
        }
    }

    private fun setColor(courseId: String?, star: ImageView) {
        viewLifecycleOwner.lifecycleScope.launch {
            if (courseId != null && viewModel.isCourseCertified(courseId)) {
                star.setColorFilter(ContextCompat.getColor(requireContext(), R.color.dashboard_star_filled))
            } else {
                star.setColorFilter(ContextCompat.getColor(requireContext(), R.color.dashboard_star_empty))
            }
        }
    }

    private fun declareElements() {
        val openTeamsAction = {
            if (userTeams.isNotEmpty()) {
                val fragment = TeamFragment().apply {
                    arguments = Bundle().apply {
                        putBoolean("fromDashboard", true)
                    }
                }
                homeItemClickListener?.openMyFragment(fragment)
            } else {
                homeItemClickListener?.openCallFragment(TeamFragment())
            }
        }
        binding.homeCardTeams.llHomeTeam.setOnClickListener { openTeamsAction() }
        binding.homeCardTeams.myTeamsImageButton.setOnClickListener { openTeamsAction() }
        val openLibraryAction = {
            if (user?.id?.startsWith("guest") == true) {
                guestDialog(requireContext())
            } else {
                if (userLibrary.isNotEmpty()) {
                    homeItemClickListener?.openMyFragment(ResourcesFragment())
                } else {
                    homeItemClickListener?.openCallFragment(ResourcesFragment())
                }
            }
        }
        val openCoursesAction = {
            if (user?.id?.startsWith("guest") == true) {
                guestDialog(requireContext())
            } else {
                if (userCourses.isNotEmpty()) {
                    homeItemClickListener?.openMyFragment(CoursesFragment())
                } else {
                    homeItemClickListener?.openCallFragment(CoursesFragment())
                }
            }
        }
        binding.homeCardLibrary.llHomeLibrary.setOnClickListener { openLibraryAction() }
        binding.homeCardLibrary.myLibraryImageButton.setOnClickListener { openLibraryAction() }
        binding.homeCardCourses.myCoursesImageButton.setOnClickListener { openCoursesAction() }
        binding.fabMyActivity.setOnClickListener { openHelperFragment(ActivitiesFragment()) }
        binding.cardProfileBell.railSyncNow?.setOnClickListener {
            (activity as? DashboardElementActivity)?.logSyncInSharedPrefs()
        }
        binding.homeCardMyLife.myLifeImageButton.setOnClickListener { homeItemClickListener?.openCallFragment(LifeFragment()) }
    }

    private fun updateRailSyncStatus() {
        val railSyncStatus = binding.cardProfileBell.railSyncStatus ?: return
        val lastSyncMillis = prefData.getLastSync()
        val timeText = if (lastSyncMillis <= 0L) {
            getString(R.string.last_synced_never)
        } else {
            TimeUtils.getRelativeTime(requireContext(), lastSyncMillis, timeProvider)
        }
        railSyncStatus.text = getString(R.string.dashboard_sync_status, timeText)
    }

    private fun startLastSyncStatusTicker() {
        lastSyncStatusJob?.cancel()
        lastSyncStatusJob = viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { prefData.lastSyncFlow().collect { updateRailSyncStatus() } }
                while (true) {
                    delay(LAST_SYNC_STATUS_REFRESH_INTERVAL_MS.milliseconds)
                    updateRailSyncStatus()
                }
            }
        }
    }

    private fun openHelperFragment(f: Fragment) {
        val b = Bundle()
        b.putBoolean("isMyCourseLib", true)
        f.arguments = b
        homeItemClickListener?.openCallFragment(f)
    }

    override fun onResume() {
        super.onResume()
        updateRailSyncStatus()
        user?.let { u ->
            if (u.id?.startsWith("guest") != true && !DashboardActivity.isFromNotificationAction) {
                viewModel.checkPendingSurveys(user?.id)
            }
        }
    }

    override fun onPause() {
        surveyListDialog?.dismiss()
        surveyListDialog = null
        remindLaterDialog?.dismiss()
        remindLaterDialog = null
        super.onPause()
    }

    override fun onDestroyView() {
        surveyListDialog?.dismiss()
        surveyListDialog = null
        remindLaterDialog?.dismiss()
        remindLaterDialog = null
        networkStatusJob?.cancel()
        lastSyncStatusJob?.cancel()
        super.onDestroyView()
        _binding = null
    }

    override fun handleClick(id: String?, title: String?, f: Fragment, v: TextView) {
        if (f is TeamDetailFragment) {
            v.text = title
            v.setOnClickListener {
                viewLifecycleOwner.lifecycleScope.launch {
                    val teamObject = id?.let { viewModel.getTeamById(it) }
                    val optimizedFragment = TeamDetailFragment.newInstance(
                        teamId = id ?: "",
                        teamName = title ?: "",
                        teamType = teamObject?.type ?: "",
                        isMyTeam = true
                    )
                    prefData.setTeamName(title)
                    homeItemClickListener?.openCallFragment(optimizedFragment)
                }
            }
        } else {
            super.handleClick(id, title, f, v)
        }
    }

    companion object {
        private const val TAG = "BellDashboardFragment"
        private const val LAST_SYNC_STATUS_REFRESH_INTERVAL_MS = 60_000L
    }
}

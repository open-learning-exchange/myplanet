package org.ole.planet.myplanet.ui.teams

import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.os.BundleCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.OptIn
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseBindingFragment
import org.ole.planet.myplanet.databinding.AlertCreateTeamBinding
import org.ole.planet.myplanet.databinding.FragmentTeamBinding
import org.ole.planet.myplanet.model.TeamDetails
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.ui.components.FragmentNavigator
import org.ole.planet.myplanet.ui.feedback.FeedbackFragment
import org.ole.planet.myplanet.utils.AttachmentReader
import org.ole.planet.myplanet.utils.DialogUtils.fitAboveKeyboard
import org.ole.planet.myplanet.utils.UriAttachment
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectLatestWhenStarted
import org.ole.planet.myplanet.utils.textChanges

@AndroidEntryPoint
class TeamFragment : BaseBindingFragment<FragmentTeamBinding>(FragmentTeamBinding::inflate) {
    private lateinit var alertCreateTeamBinding: AlertCreateTeamBinding
    @Inject
    lateinit var userSessionManager: UserSessionManager
    @Inject
    lateinit var sharedPrefManager: SharedPrefManager
    @Inject
    lateinit var attachmentReader: AttachmentReader
    private val coverPicker = TeamCoverPicker(this)
    private val viewModel: TeamViewModel by viewModels()
    var type: String? = null
    private var fromDashboard: Boolean = false
    var user: UserEntity? = null
    private lateinit var teamListAdapter: TeamsAdapter
    private var conditionApplied: Boolean = false
    private var teamToReveal: String? = null
    private var teamDialog: AlertDialog? = null
    private var editingTeam: TeamDetails? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (arguments != null) {
            fromDashboard = requireArguments().getBoolean("fromDashboard")
            type = requireArguments().getString("type")
            if (TextUtils.isEmpty(type)) {
                type = "team"
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val view = super.onCreateView(inflater, container, savedInstanceState)
        binding.addTeam.setOnClickListener { createTeamAlert(null) }
        binding.tvFragmentInfo.text = if (TextUtils.equals(type, "enterprise")) {
            getString(R.string.enterprises)
        } else if (fromDashboard) {
            getString(R.string.txt_myTeams)
        } else {
            getString(R.string.team)
        }
        return view
    }

    fun createTeamAlert(team: TeamDetails?, savedInput: Bundle? = null) {
        alertCreateTeamBinding = AlertCreateTeamBinding.inflate(LayoutInflater.from(context))
        setupTeamAlertUI(team)
        savedInput?.let { restoreTeamAlertInput(it) }
        editingTeam = team

        val builder = AlertDialog.Builder(requireActivity(), R.style.AlertDialogTheme)
            .setTitle(String.format(getString(R.string.enter) + "%s " + getString(R.string.detail), if (type == null) getString(R.string.team) else type))
            .setView(alertCreateTeamBinding.root).setPositiveButton(getString(R.string.save), null).setNegativeButton(getString(R.string.cancel), null)
        val dialog = builder.create()
        dialog.setOnDismissListener {
            coverPicker.unbind()
            if (teamDialog === dialog) {
                teamDialog = null
                editingTeam = null
            }
        }

        dialog.setOnShowListener {
            val okButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            okButton.setOnClickListener {
                handleTeamSave(team, dialog)
            }
        }
        teamDialog = dialog
        dialog.fitAboveKeyboard()
        dialog.show()
    }
    
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (teamDialog?.isShowing != true || !::alertCreateTeamBinding.isInitialized) return
        val input = alertCreateTeamBinding
        outState.putBundle(KEY_TEAM_DIALOG, Bundle().apply {
            editingTeam?.let { team ->
                putBoolean(KEY_EDITING, true)
                putString(KEY_TEAM_ID, team._id)
                putString(KEY_TEAM_TEAM_ID, team.teamId)
                putString(KEY_IMAGE_NAME, team.imageName)
                putString(KEY_REV, team.rev)
            }
            putString(KEY_NAME, input.etName.text.toString())
            putString(KEY_DESCRIPTION, input.etDescription.text.toString())
            putString(KEY_SERVICES, input.etServices.text.toString())
            putString(KEY_RULES, input.etRules.text.toString())
            putInt(KEY_TEAM_TYPE, input.spnTeamType.selectedItemPosition)
            putBoolean(KEY_PUBLIC, input.switchPublic.isChecked)
            putParcelable(KEY_COVER, coverPicker.selectedUri)
        })
    }

    private fun restoreTeamAlert(saved: Bundle) {
        val team = if (saved.getBoolean(KEY_EDITING)) {
            TeamDetails(
                _id = saved.getString(KEY_TEAM_ID), name = null, teamType = null, createdDate = null,
                type = null, status = null, visitCount = 0, teamStatus = null, description = null,
                services = null, rules = null, teamId = saved.getString(KEY_TEAM_TEAM_ID),
                imageName = saved.getString(KEY_IMAGE_NAME), rev = saved.getString(KEY_REV)
            )
        } else {
            null
        }
        createTeamAlert(team, saved)
    }

    private fun restoreTeamAlertInput(saved: Bundle) {
        alertCreateTeamBinding.etName.setText(saved.getString(KEY_NAME))
        alertCreateTeamBinding.etDescription.setText(saved.getString(KEY_DESCRIPTION))
        alertCreateTeamBinding.etServices.setText(saved.getString(KEY_SERVICES))
        alertCreateTeamBinding.etRules.setText(saved.getString(KEY_RULES))
        alertCreateTeamBinding.spnTeamType.setSelection(saved.getInt(KEY_TEAM_TYPE))
        alertCreateTeamBinding.switchPublic.isChecked = saved.getBoolean(KEY_PUBLIC)
        BundleCompat.getParcelable(saved, KEY_COVER, Uri::class.java)?.let { coverPicker.restore(it) }
    }

    private fun setupTeamAlertUI(team: TeamDetails?) {
        coverPicker.bind(alertCreateTeamBinding, team?._id, team?.imageName, team?.rev)
        val nameField = alertCreateTeamBinding.tilName
        alertCreateTeamBinding.etName.doAfterTextChanged {
            nameField.error = null
            nameField.isErrorEnabled = false
        }
        if (TextUtils.equals(type, "enterprise")) {
            alertCreateTeamBinding.spnTeamType.visibility = View.GONE
            alertCreateTeamBinding.etDescription.hint = getString(R.string.entMission)
            alertCreateTeamBinding.etName.hint = getString(R.string.enter_enterprise_s_name)
        } else {
            alertCreateTeamBinding.etServices.visibility = View.GONE
            alertCreateTeamBinding.etRules.visibility = View.GONE
            alertCreateTeamBinding.etDescription.hint = getString(R.string.what_is_your_team_s_plan)
            alertCreateTeamBinding.etName.hint = getString(R.string.enter_team_s_name)
        }
        if (team != null) {
            alertCreateTeamBinding.etServices.setText(team.services)
            alertCreateTeamBinding.etRules.setText(team.rules)
            alertCreateTeamBinding.etDescription.setText(team.description)
            alertCreateTeamBinding.etName.setText(team.name)
        }
    }

    private fun showNameError(message: String) {
        alertCreateTeamBinding.tilName.error = message
        alertCreateTeamBinding.etName.requestFocus()
    }

    private fun handleTeamSave(team: TeamDetails?, dialog: AlertDialog) {
        val name = alertCreateTeamBinding.etName.text.toString().trim()
        val description = alertCreateTeamBinding.etDescription.text.toString()
        val services = alertCreateTeamBinding.etServices.text.toString()
        val rules = alertCreateTeamBinding.etRules.text.toString()
        val selectedTeamType =
            if (alertCreateTeamBinding.spnTeamType.selectedItemPosition == 0) {
                "local"
            } else {
                "sync"
            }
        val currentUser = user
        when {
            name.isEmpty() -> {
                showNameError(getString(R.string.please_enter_a_name))
            } else -> {
            val failureMessage = getString(R.string.request_failed_please_retry)
            val userModel = currentUser ?: run {
                Utilities.toast(activity, failureMessage)
                return
            }
            val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            saveButton?.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val cover = coverPicker.read(attachmentReader)
                    if (team == null) {
                        createNewTeam(name, description, services, rules, selectedTeamType, userModel, cover, dialog, failureMessage)
                    } else {
                        updateExistingTeam(team, name, description, services, rules, cover, dialog, failureMessage)
                    }
                } finally {
                    saveButton?.isEnabled = true
                }
            }
        }
        }
    }

    private suspend fun createNewTeam(
        name: String, description: String, services: String, rules: String,
        selectedTeamType: String, userModel: UserEntity, cover: UriAttachment?, dialog: AlertDialog, failureMessage: String
    ) {
        val result = viewModel.createTeam(
            name = name,
            description = description,
            services = services,
            rules = rules,
            teamType = selectedTeamType,
            isPublic = alertCreateTeamBinding.switchPublic.isChecked,
            category = type,
            userModel = userModel,
            cover = cover
        )
        when (result) {
            is TeamActionResult.NameExists -> {
                val duplicateMessage = if (type == "enterprise") {
                    getString(R.string.enterprise_name_already_exists)
                } else {
                    getString(R.string.team_name_already_exists)
                }
                showNameError(duplicateMessage)
            }
            is TeamActionResult.Success -> {
                binding.etSearch.visibility = View.VISIBLE
                binding.tableTitle.visibility = View.VISIBLE
                val successMessage = if (type == "enterprise") {
                    getString(R.string.enterprise_created)
                } else {
                    getString(R.string.team_created)
                }
                Utilities.toast(activity, successMessage)
                teamToReveal = name
                viewModel.loadTeams(fromDashboard, type, user?.id)
                dialog.dismiss()
            }
            is TeamActionResult.Failure -> {
                Utilities.toast(activity, failureMessage)
            }
        }
    }

    private suspend fun updateExistingTeam(
        team: TeamDetails, name: String, description: String, services: String, rules: String,
        cover: UriAttachment?, dialog: AlertDialog, failureMessage: String
    ) {
        val targetTeamId = team._id ?: team.teamId
        if (targetTeamId.isNullOrBlank()) {
            Utilities.toast(activity, failureMessage)
            return
        }
        val result = viewModel.updateExistingTeam(
            teamId = targetTeamId,
            name = name,
            description = description,
            services = services,
            rules = rules,
            category = type,
            cover = cover
        )
        when (result) {
            is TeamActionResult.NameExists -> {
                val duplicateMessage = if (type == "enterprise") {
                    getString(R.string.enterprise_name_already_exists)
                } else {
                    getString(R.string.team_name_already_exists)
                }
                showNameError(duplicateMessage)
            }
            is TeamActionResult.Success -> {
                binding.etSearch.visibility = View.VISIBLE
                binding.tableTitle.visibility = View.VISIBLE
                Utilities.toast(activity, getString(R.string.team_created))
                viewModel.loadTeams(fromDashboard, type, user?.id)
                dialog.dismiss()
            }
            is TeamActionResult.Failure -> {
                Utilities.toast(activity, failureMessage)
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            user = userSessionManager.getUserModel()
            if (user?.isGuest() == true) {
                binding.addTeam.visibility = View.GONE
            } else {
                binding.addTeam.visibility = View.VISIBLE
            }
            conditionApplied = type == "enterprise"
            setupRecyclerView()
            observeTeamData()
            viewModel.loadTeams(fromDashboard, type, user?.id)
            setupTextWatcher()
        }
        savedInstanceState?.getBundle(KEY_TEAM_DIALOG)?.let { restoreTeamAlert(it) }
    }

    private fun setupRecyclerView() {
        binding.rvTeamList.layoutManager = LinearLayoutManager(activity)
        (binding.rvTeamList.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        if (!::teamListAdapter.isInitialized) {
            teamListAdapter = TeamsAdapter(
                isGuestUser = user?.isGuest() == true,
                onItemClick = { team ->
                    val activity = getActivity() as? AppCompatActivity ?: return@TeamsAdapter
                    val fragment = TeamDetailFragment.newInstance(
                        teamId = team._id.orEmpty(),
                        teamName = "${team.name}",
                        teamType = "${team.type}",
                        isMyTeam = team.teamStatus?.isMember == true
                    )
                    FragmentNavigator.replaceFragment(
                        activity.supportFragmentManager,
                        R.id.fragment_container,
                        fragment,
                        addToBackStack = true,
                        tag = "TeamDetailFragment"
                    )
                    sharedPrefManager.setTeamName(team.name)
                },
                onFeedbackClick = { team ->
                    val feedbackFragment = FeedbackFragment()
                    feedbackFragment.show(childFragmentManager, "")
                    feedbackFragment.arguments = getBundle(team)
                },
                onEditTeamClick = { team ->
                    createTeamAlert(team)
                },
                onLeaveTeamClick = { team ->
                    AlertDialog.Builder(requireContext(), R.style.CustomAlertDialog)
                        .setMessage(R.string.confirm_exit)
                        .setPositiveButton(R.string.yes) { _, _ ->
                            val teamId = team._id ?: return@setPositiveButton
                            viewModel.leaveTeam(teamId, user?.id)
                        }
                        .setNegativeButton(R.string.no, null)
                        .show()
                },
                onRequestToJoinClick = { team ->
                    team._id?.let { teamId ->
                        viewModel.requestToJoin(teamId, user?.id, user?.planetCode, team.teamType)
                    }
                },
                onWithdrawRequestClick = { team ->
                    AlertDialog.Builder(requireContext(), R.style.CustomAlertDialog)
                        .setMessage(R.string.confirm_withdraw_join_request)
                        .setPositiveButton(R.string.yes) { _, _ ->
                            val teamId = team._id ?: return@setPositiveButton
                            viewModel.cancelJoinRequest(teamId, user?.id)
                        }
                        .setNegativeButton(R.string.no, null)
                        .show()
                }
            ).apply {
                setType(type)
            }
        }
        binding.rvTeamList.adapter = teamListAdapter
    }

    private fun getBundle(team: TeamDetails): Bundle {
        return Bundle().apply {
            putString("state", if (team.type?.isEmpty() == true) "teams" else "${team.type}s")
            putString("item", team._id)
            putString("parentCode", "dev")
        }
    }

    private fun observeTeamData() {
        collectLatestWhenStarted(viewModel.visitCountsSyncing) { syncing ->
            teamListAdapter.setVisitCountsSyncing(syncing)
        }
        collectLatestWhenStarted(viewModel.teamData) { teamDataList ->
            teamListAdapter.submitList(teamDataList) { revealCreatedTeam(teamDataList) }
            showNoResultsMessage(teamDataList.isEmpty(), binding.etSearch.text?.toString().orEmpty().trim())
            listContentDescription(conditionApplied)
        }
    }
    
    private fun revealCreatedTeam(teams: List<TeamDetails>) {
        val name = teamToReveal ?: return
        if (view == null) return
        val index = teams.indexOfFirst { it.name == name }
        if (index < 0) return
        teamToReveal = null
        binding.rvTeamList.scrollToPosition(index)
    }

    @OptIn(FlowPreview::class)
    private fun setupTextWatcher() {
        binding.etSearch.textChanges()
            .drop(1)
            .debounce(300.milliseconds)
            .distinctUntilChanged()
            .onEach { text -> viewModel.searchTeams(text?.toString() ?: "") }
            .launchIn(viewLifecycleOwner.lifecycleScope)
    }



    private fun listContentDescription(conditionApplied: Boolean) {
        if (conditionApplied) {
            binding.rvTeamList.contentDescription = getString(R.string.enterprise_list)
        } else {
            binding.rvTeamList.contentDescription = getString(R.string.list_of_teams)
        }
    }

    private fun showNoResultsMessage(show: Boolean, searchQuery: String = "") {
        if (show) {
            binding.tvMessage.text = if (searchQuery.isNotEmpty()) {
                if (TextUtils.equals(type, "enterprise")){
                    getString(R.string.no_enterprises_found_for_search, searchQuery)
                } else {
                    getString(R.string.no_teams_found_for_search, searchQuery)
                }
            } else {
                if (TextUtils.equals(type, "enterprise")) {
                    getString(R.string.no_enterprises_found)
                } else {
                    getString(R.string.no_teams_found)
                }
            }
            binding.tvMessage.visibility = View.VISIBLE
            binding.etSearch.visibility = View.VISIBLE
            binding.tableTitle.visibility = View.GONE
        } else {
            binding.tvMessage.visibility = View.GONE
            binding.etSearch.visibility = View.VISIBLE
            binding.tableTitle.visibility = View.VISIBLE
        }
    }

    override fun onDestroyView() {
        teamDialog?.dismiss()
        binding.rvTeamList.adapter = null
        super.onDestroyView()
    }

    private companion object {
        const val KEY_TEAM_DIALOG = "team_dialog"
        const val KEY_EDITING = "editing"
        const val KEY_TEAM_ID = "team_id"
        const val KEY_TEAM_TEAM_ID = "team_team_id"
        const val KEY_IMAGE_NAME = "image_name"
        const val KEY_REV = "rev"
        const val KEY_NAME = "name"
        const val KEY_DESCRIPTION = "description"
        const val KEY_SERVICES = "services"
        const val KEY_RULES = "rules"
        const val KEY_TEAM_TYPE = "team_type"
        const val KEY_PUBLIC = "public"
        const val KEY_COVER = "cover"
    }
}

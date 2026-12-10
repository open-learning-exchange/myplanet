package org.ole.planet.myplanet.ui.health

import android.app.DatePickerDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.AdapterView.OnItemSelectedListener
import android.widget.Button
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatSpinner
import androidx.core.content.ContextCompat
import androidx.fragment.app.viewModels
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import java.util.Calendar
import java.util.Locale
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseBindingFragment
import org.ole.planet.myplanet.databinding.AlertHealthListBinding
import org.ole.planet.myplanet.databinding.FragmentVitalSignBinding
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.model.effectiveId
import org.ole.planet.myplanet.ui.user.LearnerRegistrationActivity
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.ImageUtils
import org.ole.planet.myplanet.utils.StringUtils
import org.ole.planet.myplanet.utils.TimeUtils
import org.ole.planet.myplanet.utils.collectWhenStarted
import org.ole.planet.myplanet.utils.textChanges

@AndroidEntryPoint
@OptIn(FlowPreview::class)
class MyHealthFragment : BaseBindingFragment<FragmentVitalSignBinding>(FragmentVitalSignBinding::inflate) {

    private val viewModel: HealthViewModel by viewModels()

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 300L
    }

    private val editHealthLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.refreshSelectedPatient()
    }

    @Inject
    lateinit var dispatcherProvider: DispatcherProvider
    private var alertHealthListBinding: AlertHealthListBinding? = null
    var userId: String? = null
    var userModel: UserEntity? = null
    var loggedInUser: UserEntity? = null
    lateinit var adapter: HealthUsersAdapter
    private lateinit var healthAdapter: HealthExaminationAdapter
    var dialog: AlertDialog? = null

    private var searchJob: Job? = null
    private var memberQuery = ""
    private var memberSortField = "joinDate"
    private var memberSortDescending = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.secondary_bg))

        val allowDateEdit = false
        if(allowDateEdit) {
            binding.txtDob.setOnClickListener {
                val now = Calendar.getInstance()
                val dpd = DatePickerDialog(requireContext(), { _, year, month, dayOfMonth ->
                    val selectedDate =
                        String.format(Locale.US, "%02d-%02d-%04d", dayOfMonth, month + 1, year)
                    binding.txtDob.text = selectedDate
                }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH))
                dpd.show()
            }
        } else {
            disableDobField()
        }

        binding.rvRecords.addItemDecoration(DividerItemDecoration(activity, DividerItemDecoration.VERTICAL))

        adapter = HealthUsersAdapter()

        observeData()

        setupInitialData()
    }

    private fun observeData() {

        viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                viewModel.setSyncActive(true)
            }

            override fun onStop(owner: LifecycleOwner) {
                viewModel.setSyncActive(false)
            }
        })

        collectWhenStarted(viewModel.loggedInUser) { user ->
            loggedInUser = user
            setupButtons()
        }


        collectWhenStarted(viewModel.patientList) { users ->
            if (::adapter.isInitialized) {
                adapter.submitList(users)
                alertHealthListBinding?.btnAddMember?.visibility = if (users.isEmpty()) View.VISIBLE else View.GONE
            }
        }

        collectWhenStarted(viewModel.patientDetailState) { state ->
            val currentUser = state.user
            val healthRecord = state.healthRecord

            if (currentUser != null) {
                userModel = currentUser
                binding.lblHealthName.text = getDisplayName(currentUser)
                userId = currentUser.effectiveId
                setupButtons()
            } else {
                userModel = null
                binding.lblHealthName.text = ""
                userId = null
            }
            val uid = userId
            if (currentUser == null || uid.isNullOrEmpty()) {
                binding.layoutUserDetail.visibility = View.GONE
                binding.tvMessage.visibility = View.VISIBLE
                binding.tvMessage.text = getString(R.string.health_record_not_available)
                binding.txtOtherNeed.text = getString(R.string.empty_text)
                binding.txtSpecialNeeds.text = getString(R.string.empty_text)
                binding.txtBirthPlace.text = getString(R.string.empty_text)
                binding.txtEmergencyContact.text = getString(R.string.empty_text)
                binding.txtPhone.text = getString(R.string.empty_text)
                binding.rvRecords.adapter = null
                binding.rvRecords.visibility = View.GONE
                binding.tvNoRecords.visibility = View.VISIBLE
                binding.tvDataPlaceholder.visibility = View.GONE
                return@collectWhenStarted
            }

            binding.layoutUserDetail.visibility = View.VISIBLE
            binding.tvMessage.visibility = View.GONE
            binding.txtFullName.text = getDisplayName(currentUser)
            val userImageSize = binding.userImage.context.resources.getDimensionPixelSize(R.dimen.user_image_size)
            ImageUtils.loadPlaceholderImage(currentUser.userImage, binding.userImage, userImageSize)
            binding.txtEmail.text = StringUtils.checkNA(currentUser.email)
            binding.txtLanguage.text = StringUtils.checkNA(currentUser.language)
            binding.txtDob.text = StringUtils.checkNA(TimeUtils.formatBirthDate(currentUser.dob))
            binding.txtPhone.text = StringUtils.checkNA(currentUser.phoneNumber)

            if (healthRecord != null) {
                val (mh, mm, list, userMap) = healthRecord
                val myHealths = mm.profile
                binding.txtOtherNeed.text = StringUtils.checkNA(myHealths?.notes)
                binding.txtSpecialNeeds.text = StringUtils.checkNA(myHealths?.specialNeeds)
                binding.txtBirthPlace.text = StringUtils.checkNA(currentUser.birthPlace)
                val contact = myHealths?.emergencyContact?.takeIf { it.isNotBlank() }
                binding.txtEmergencyContact.text = getString(
                    R.string.emergency_contact_details,
                    StringUtils.checkNA(myHealths?.emergencyContactName),
                    StringUtils.checkNA(AddHealthActivity.contactTypeLabel(requireContext(), myHealths?.emergencyContactType)),
                    StringUtils.checkNA(contact)
                )

                if (list.isNotEmpty()) {
                    binding.rvRecords.visibility = View.VISIBLE
                    binding.tvNoRecords.visibility = View.GONE
                    binding.tvDataPlaceholder.visibility = View.VISIBLE

                    if (!::healthAdapter.isInitialized) {
                        healthAdapter = HealthExaminationAdapter(requireActivity(), mh, currentUser, userMap, dispatcherProvider) { intent ->
                            editHealthLauncher.launch(intent)
                        }
                    }
                    healthAdapter.updateData(mh, currentUser, userMap, list)
                    if (binding.rvRecords.adapter !== healthAdapter) {
                        binding.rvRecords.apply {
                            layoutManager = LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
                            isNestedScrollingEnabled = false
                            adapter = healthAdapter
                        }
                    }

                    binding.rvRecords.post {
                        val lastPosition = list.size - 1
                        if (lastPosition >= 0) {
                            binding.rvRecords.scrollToPosition(lastPosition)
                        }
                    }
                } else {
                    binding.rvRecords.visibility = View.GONE
                    binding.tvNoRecords.visibility = View.GONE
                    binding.tvDataPlaceholder.visibility = View.VISIBLE
                }
            } else {
                binding.txtOtherNeed.text = getString(R.string.empty_text)
                binding.txtSpecialNeeds.text = getString(R.string.empty_text)
                binding.txtBirthPlace.text = getString(R.string.empty_text)
                binding.txtEmergencyContact.text = getString(R.string.empty_text)
                binding.rvRecords.adapter = null
                binding.rvRecords.visibility = View.GONE
                binding.tvNoRecords.visibility = View.VISIBLE
                binding.tvDataPlaceholder.visibility = View.GONE
            }
        }

        collectWhenStarted(viewModel.isListLoading) { isLoading ->
            if (isLoading) {
                alertHealthListBinding?.searchProgress?.visibility = View.VISIBLE
                alertHealthListBinding?.list?.visibility = View.GONE
            } else {
                alertHealthListBinding?.searchProgress?.visibility = View.GONE
                alertHealthListBinding?.list?.visibility = View.VISIBLE
            }
        }
    }


    private fun setupInitialData() {
        viewModel.loadInitialPatient()
    }

    private fun setupButtons() {
        val isHealthProvider = loggedInUser?.rolesList?.contains("health") ?: false
        binding.btnnewPatient.visibility = if (isHealthProvider) View.VISIBLE else View.GONE

        binding.btnnewPatient.setOnClickListener {
            if (isHealthProvider) {
                selectPatient()
            }
        }
        binding.updateHealth.visibility = View.VISIBLE

        binding.addNewRecord.setOnClickListener {
            editHealthLauncher.launch(Intent(activity, HealthExaminationActivity::class.java).putExtra("userId", userId))
        }

        binding.updateHealth.setOnClickListener {
            editHealthLauncher.launch(Intent(activity, AddHealthActivity::class.java).putExtra("userId", userId))
        }

        binding.txtDob.text = if (userModel?.dob.isNullOrEmpty()) getString(R.string.birth_date) else TimeUtils.formatBirthDate(userModel?.dob)
    }

    private fun selectPatient() {
        adapter = HealthUsersAdapter { selected ->
            userId = selected.effectiveId
            val normalizedId = userId?.trim()
            if (!normalizedId.isNullOrEmpty()) {
                viewModel.selectPatient(normalizedId)
            }
            dialog?.dismiss()
        }

        alertHealthListBinding = AlertHealthListBinding.inflate(LayoutInflater.from(context))
        alertHealthListBinding?.btnAddMember?.setOnClickListener {
            startActivity(Intent(requireContext(), LearnerRegistrationActivity::class.java))
        }

        alertHealthListBinding?.let { binding ->
            binding.list.layoutManager = LinearLayoutManager(requireContext())
            binding.list.adapter = adapter
            setTextWatcher(binding.etSearch, binding.btnAddMember, binding.list)
            sortList(binding.spnSort, binding.list)
            dialog = AlertDialog.Builder(requireActivity(), R.style.AlertDialogTheme)
                .setTitle(getString(R.string.select_health_member)).setView(binding.root)
                .setCancelable(false).setNegativeButton(R.string.dismiss, null).create()
            dialog?.show()
        }
    }

    private fun sortList(spnSort: AppCompatSpinner, rv: RecyclerView) {
        spnSort.onItemSelectedListener = object : OnItemSelectedListener {
            override fun onNothingSelected(p0: AdapterView<*>?) {}

            override fun onItemSelected(p0: AdapterView<*>?, p1: View?, p2: Int, p3: Long) {
                val (sortBy, descending) = when (p2) {
                    0 -> "joinDate" to false
                    1 -> "joinDate" to true
                    2 -> "name" to false
                    else -> "name" to true
                }
                memberSortField = sortBy
                memberSortDescending = descending
                viewModel.searchPatients(memberQuery, memberSortField, memberSortDescending)
            }
        }
    }

    private fun setTextWatcher(etSearch: EditText, btnAddMember: Button, rv: RecyclerView) {
        searchJob?.cancel()
        memberQuery = ""
        searchJob = etSearch.textChanges()
            .drop(1)
            .debounce(SEARCH_DEBOUNCE_MS.milliseconds)
            .distinctUntilChanged()
            .onEach { query ->
                memberQuery = query?.toString().orEmpty()
                viewModel.searchPatients(memberQuery, memberSortField, memberSortDescending)
            }
            .launchIn(viewLifecycleOwner.lifecycleScope)
    }

    override fun onResume() {
        super.onResume()
        val uid = userId
        if (!uid.isNullOrEmpty()) {
            val normalizedId = uid.trim()
            viewModel.selectPatient(normalizedId)
        }
    }

    private fun getDisplayName(user: UserEntity?): String {
        if (user == null) return getString(R.string.n_a)

        val fullName = listOfNotNull(user.firstName, user.middleName, user.lastName)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")

        return fullName.ifEmpty { user.name.orEmpty() }
    }

    private fun disableDobField() {
        binding.txtDob.isClickable = false
        binding.txtDob.isFocusable = false
        binding.txtDob.setOnClickListener(null)
    }

    override fun onDestroyView() {
        searchJob?.cancel()
        searchJob = null

        super.onDestroyView()
    }

}

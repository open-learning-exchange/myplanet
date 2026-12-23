package org.ole.planet.myplanet.ui.enterprises

import android.app.Activity
import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseRecyclerFragment
import org.ole.planet.myplanet.base.BaseTeamFragment
import org.ole.planet.myplanet.databinding.DialogAddReportBinding
import org.ole.planet.myplanet.databinding.FragmentReportsBinding
import org.ole.planet.myplanet.model.FinanceReport
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.utils.AmountUtils
import org.ole.planet.myplanet.utils.DialogUtils.confirmDialog
import org.ole.planet.myplanet.utils.TimeUtils
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectLatestWhenStarted

@AndroidEntryPoint
class EnterprisesReportsFragment : BaseTeamFragment() {
    private var _binding: FragmentReportsBinding? = null
    private val binding get() = _binding!!
    private var reports: List<FinanceReport> = emptyList()
    private lateinit var reportsAdapter: EnterprisesReportsAdapter
    private var scrollToLatestReport = false
    private var startTimeStamp: String? = null
    private var endTimeStamp: String? = null
    lateinit var teamType: String
    private lateinit var createFileLauncher: ActivityResultLauncher<Intent>
    private lateinit var pickImageLauncher: ActivityResultLauncher<String>
    private val viewModel: EnterprisesViewModel by viewModels()
    private var activeDialog: AlertDialog? = null
    private var selectedImageUri: Uri? = null
    private var dialogImagePreview: ImageView? = null
    private var isReportSaving = false
    private val fromCommunity: Boolean
        get() = arguments?.getBoolean("fromCommunity", false) == true

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentReportsBinding.inflate(inflater, container, false)
        binding.addReports.isVisible = false
        binding.addReports.setOnClickListener{
            showAddReportDialog()
        }

        binding.exportCSV.setOnClickListener {
            val formattedDate = LocalDate.now().format(dateFormatter)
            val teamName = getEffectiveTeamName().replace(" ", "_")

            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/csv"
                putExtra(Intent.EXTRA_TITLE, "Report_of_${teamName}_Financial_Report_Summary_on_${formattedDate}")
            }
            createFileLauncher.launch(intent)
        }

        createFileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.data?.let { uri ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        try {
                            val csvContent = viewModel.exportReportsAsCsv(teamId, getEffectiveTeamName())
                            requireContext().contentResolver.openOutputStream(uri)?.use { outputStream ->
                                outputStream.write(csvContent.toByteArray())
                            }
                            Utilities.toast(requireContext(), getString(R.string.csv_file_saved_successfully))
                        } catch (e: IOException) {
                            Log.w(TAG, "CSV export write failed", e)
                            Utilities.toast(requireContext(), getString(R.string.failed_to_save_csv_file))
                        }
                    }
                } ?: Utilities.toast(requireContext(), getString(R.string.export_cancelled))
            }
        }

        pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                selectedImageUri = uri
                dialogImagePreview?.let { preview ->
                    preview.visibility = View.VISIBLE
                    Glide.with(this).load(uri).into(preview)
                }
            }
        }
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        reportsAdapter = EnterprisesReportsAdapter(
            requireContext(),
            getEffectiveTeamName(),
            onEdit = { report -> showEditReportDialog(report) },
            onDelete = { report -> showDeleteReportDialog(report) },
            currencyFormat = sharedPrefManager.getCurrencyFormat()
        )
        binding.rvReports.adapter = reportsAdapter
        binding.rvReports.layoutManager = LinearLayoutManager(activity)

        collectLatestWhenStarted(isMemberFlow) { isMember ->
            val canManage = if (fromCommunity) user?.isManager() == true else isMember
            binding.addReports.isVisible = canManage
            reportsAdapter.setNonTeamMember(!canManage)
        }
        collectLatestWhenStarted(viewModel.getReportsFlow(teamId)) { reportList ->
            updatedReportsList(reportList)
        }
        collectLatestWhenStarted(viewModel.reportEvent) { event ->
            when (event) {
                is ReportEvent.ReportAdded,
                is ReportEvent.ReportUpdated -> {
                    if (event is ReportEvent.ReportAdded) {
                        scrollToLatestReport = true
                    }
                    activeDialog?.dismiss()
                    activeDialog = null
                    isReportSaving = false
                }
                is ReportEvent.ReportArchived -> {
                    // archived successfully
                }
                is ReportEvent.Error -> {
                    isReportSaving = false
                    Snackbar.make(view, event.message, Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showAddReportDialog() {
        val dialogAddReportBinding = DialogAddReportBinding.inflate(LayoutInflater.from(requireContext()))
        val v: View = dialogAddReportBinding.root
        selectedImageUri = null
        dialogImagePreview = dialogAddReportBinding.reportImagePreview
        dialogAddReportBinding.btnAddReportImage.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }
        val builder = AlertDialog.Builder(requireContext(), R.style.AlertDialogTheme)
        builder.setTitle(R.string.add_report)
            .setView(v)
            .setPositiveButton(R.string.submit, null)
            .setNegativeButton(R.string.cancel, null)
        activeDialog = builder.create()
        activeDialog?.show()
        val submit = activeDialog?.getButton(AlertDialog.BUTTON_POSITIVE)
        val cancel = activeDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)

        val calendar = Calendar.getInstance()
        calendar.set(Calendar.DAY_OF_MONTH, 1)
        val firstDayOfMonth = "${calendar.get(Calendar.DAY_OF_MONTH)}/${calendar.get(Calendar.MONTH) + 1}/${calendar.get(Calendar.YEAR)}"
        startTimeStamp = "${calendar.timeInMillis}"

        calendar.set(Calendar.DAY_OF_MONTH, calendar.getActualMaximum(Calendar.DAY_OF_MONTH))
        val lastDayOfMonth = "${calendar.get(Calendar.DAY_OF_MONTH)}/${calendar.get(Calendar.MONTH) + 1}/${calendar.get(Calendar.YEAR)}"
        endTimeStamp = "${calendar.timeInMillis}"

        dialogAddReportBinding.startDate.text = firstDayOfMonth
        dialogAddReportBinding.endDate.text = lastDayOfMonth

        setupDatePickers(dialogAddReportBinding, calendar)

        submit?.setOnClickListener {
            if (isReportSaving) return@setOnClickListener
            if (isValidReportForm(dialogAddReportBinding)) {
                isReportSaving = true
                val description = dialogAddReportBinding.summary.text.toString()
                val beginningBalance = AmountUtils.parse(dialogAddReportBinding.beginningBalance.text) ?: 0.0
                val sales = AmountUtils.parse(dialogAddReportBinding.sales.text) ?: 0.0
                val otherIncome = AmountUtils.parse(dialogAddReportBinding.otherIncome.text) ?: 0.0
                val wages = AmountUtils.parse(dialogAddReportBinding.personnel.text) ?: 0.0
                val otherExpenses = AmountUtils.parse(dialogAddReportBinding.nonPersonnel.text) ?: 0.0
                val startDate = startTimeStamp?.toLongOrNull() ?: 0L
                val endDate = endTimeStamp?.toLongOrNull() ?: 0L
                val capturedTeamId = teamId
                val teamType = team?.teamType
                val teamPlanetCode = team?.teamPlanetCode
                val imageUri = selectedImageUri

                viewModel.addReport(
                    description = description,
                    beginningBalance = beginningBalance,
                    sales = sales,
                    otherIncome = otherIncome,
                    wages = wages,
                    otherExpenses = otherExpenses,
                    startDate = startDate,
                    endDate = endDate,
                    teamId = capturedTeamId,
                    teamType = teamType,
                    teamPlanetCode = teamPlanetCode,
                    imageUri = imageUri
                )
            }
        }

        cancel?.setOnClickListener { activeDialog?.dismiss() }

        activeDialog?.setOnDismissListener {
            activeDialog = null
            dialogImagePreview = null
            selectedImageUri = null
            isReportSaving = false
        }
    }

    private fun showEditReportDialog(currentReport: FinanceReport) {
        val dialogAddReportBinding = DialogAddReportBinding.inflate(LayoutInflater.from(requireContext()))
        val v: View = dialogAddReportBinding.root
        selectedImageUri = null
        dialogImagePreview = dialogAddReportBinding.reportImagePreview
        val existingImage = MyTeam.getAttachmentFile(requireContext(), currentReport._id, currentReport.imageName)
        if (existingImage != null && existingImage.exists()) {
            dialogAddReportBinding.reportImagePreview.visibility = View.VISIBLE
            Glide.with(this).load(existingImage).into(dialogAddReportBinding.reportImagePreview)
            dialogAddReportBinding.btnAddReportImage.text = getString(R.string.change_image)
        }
        dialogAddReportBinding.btnAddReportImage.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }
        val builder = AlertDialog.Builder(requireContext(), R.style.AlertDialogTheme)
        builder.setTitle(R.string.edit_report)
            .setView(v)
            .setPositiveButton(R.string.submit, null)
            .setNegativeButton(R.string.cancel, null)
        activeDialog = builder.create()
        activeDialog?.show()
        val submit = activeDialog?.getButton(AlertDialog.BUTTON_POSITIVE)
        val cancel = activeDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)

        val calendar = Calendar.getInstance()
        calendar.set(Calendar.DAY_OF_MONTH, 1)

        startTimeStamp = currentReport.startDate.toString()
        endTimeStamp = currentReport.endDate.toString()

        dialogAddReportBinding.startDate.text = getString(R.string.message_placeholder, TimeUtils.formatDate(currentReport.startDate))
        dialogAddReportBinding.endDate.text = getString(R.string.message_placeholder, TimeUtils.formatDate(currentReport.endDate))
        dialogAddReportBinding.summary.setText(getString(R.string.message_placeholder, currentReport.description))
        dialogAddReportBinding.beginningBalance.setText(AmountUtils.toPlainString(currentReport.beginningBalance))
        dialogAddReportBinding.sales.setText(AmountUtils.toPlainString(currentReport.sales))
        dialogAddReportBinding.otherIncome.setText(AmountUtils.toPlainString(currentReport.otherIncome))
        dialogAddReportBinding.personnel.setText(AmountUtils.toPlainString(currentReport.wages))
        dialogAddReportBinding.nonPersonnel.setText(AmountUtils.toPlainString(currentReport.otherExpenses))

        setupDatePickers(dialogAddReportBinding, calendar)

        submit?.setOnClickListener {
            if (isReportSaving) return@setOnClickListener
            if (isValidReportForm(dialogAddReportBinding)) {
                val reportId = currentReport._id
                if (reportId.isBlank()) {
                    Snackbar.make(
                        binding.root,
                        "Failed to update report. Please try again.",
                        Snackbar.LENGTH_LONG,
                    ).show()
                    return@setOnClickListener
                }

                isReportSaving = true
                val description = dialogAddReportBinding.summary.text.toString()
                val beginningBalance = AmountUtils.parse(dialogAddReportBinding.beginningBalance.text) ?: currentReport.beginningBalance
                val sales = AmountUtils.parse(dialogAddReportBinding.sales.text) ?: currentReport.sales
                val otherIncome = AmountUtils.parse(dialogAddReportBinding.otherIncome.text) ?: currentReport.otherIncome
                val wages = AmountUtils.parse(dialogAddReportBinding.personnel.text) ?: currentReport.wages
                val otherExpenses = AmountUtils.parse(dialogAddReportBinding.nonPersonnel.text) ?: currentReport.otherExpenses
                val startDate = startTimeStamp?.toLongOrNull() ?: currentReport.startDate
                val endDate = endTimeStamp?.toLongOrNull() ?: currentReport.endDate
                val imageUri = selectedImageUri

                viewModel.updateReport(
                    reportId = reportId,
                    description = description,
                    beginningBalance = beginningBalance,
                    sales = sales,
                    otherIncome = otherIncome,
                    wages = wages,
                    otherExpenses = otherExpenses,
                    startDate = startDate,
                    endDate = endDate,
                    imageUri = imageUri
                )
            }
        }

        cancel?.setOnClickListener { activeDialog?.dismiss() }

        activeDialog?.setOnDismissListener {
            activeDialog = null
            dialogImagePreview = null
            selectedImageUri = null
        }
    }

    private fun showDeleteReportDialog(report: FinanceReport) {
        report._id.let { reportId ->
            requireContext().confirmDialog(
                title = getString(R.string.delete_report),
                message = getString(R.string.delete_record),
                positiveText = getString(R.string.ok),
                onPositive = { viewModel.archiveReport(reportId = reportId) },
                negativeText = "Cancel"
            )
        }
    }

    private fun setupDatePickers(dialogAddReportBinding: DialogAddReportBinding, calendar: Calendar) {
        dialogAddReportBinding.ltStartDate.setOnClickListener {
            showDatePickerDialog(calendar) { timeInMillis, formattedDate ->
                dialogAddReportBinding.startDate.text = formattedDate
                startTimeStamp = "$timeInMillis"
            }
        }

        dialogAddReportBinding.ltEndDate.setOnClickListener {
            showDatePickerDialog(calendar) { timeInMillis, formattedDate ->
                dialogAddReportBinding.endDate.text = formattedDate
                endTimeStamp = "$timeInMillis"
            }
        }
    }

    private fun showDatePickerDialog(calendar: Calendar, onDateSelected: (Long, String) -> Unit) {
        val year = calendar.get(Calendar.YEAR)
        val month = calendar.get(Calendar.MONTH)
        val day = calendar.get(Calendar.DAY_OF_MONTH)

        DatePickerDialog(requireContext(), { _, selectedYear, selectedMonth, selectedDay ->
            calendar.set(Calendar.YEAR, selectedYear)
            calendar.set(Calendar.MONTH, selectedMonth)
            calendar.set(Calendar.DAY_OF_MONTH, selectedDay)
            val formattedDate = getString(R.string.formatted_date, selectedDay, selectedMonth + 1, selectedYear)
            onDateSelected(calendar.timeInMillis, formattedDate)
        }, year, month, day).show()
    }

    private fun isValidReportForm(binding: DialogAddReportBinding): Boolean {
        return when {
            binding.startDate.text == "Start Date" -> {
                binding.startDate.error = getString(R.string.start_date_required)
                false
            }
            binding.endDate.text == "End Date" -> {
                binding.endDate.error = getString(R.string.end_date_required)
                false
            }
            "${binding.summary.text}".isNullOrEmpty() -> {
                binding.summary.error = getString(R.string.summary_required)
                false
            }
            "${binding.beginningBalance.text}".isNullOrEmpty() -> {
                binding.beginningBalance.error = getString(R.string.beginning_balance_required)
                false
            }
            "${binding.sales.text}".isNullOrEmpty() -> {
                binding.sales.error = getString(R.string.sales_required)
                false
            }
            "${binding.otherIncome.text}".isNullOrEmpty() -> {
                binding.otherIncome.error = getString(R.string.other_income_required)
                false
            }
            "${binding.personnel.text}".isNullOrEmpty() -> {
                binding.personnel.error = getString(R.string.personnel_required)
                false
            }
            "${binding.nonPersonnel.text}".isNullOrEmpty() -> {
                binding.nonPersonnel.error = getString(R.string.non_personnel_required)
                false
            }
            else -> true
        }
    }

    override fun onNewsItemClick(news: News?) {}

    override fun clearImages() {
        imageList.clear()
        llImage?.removeAllViews()
    }

    private fun updatedReportsList(results: List<FinanceReport>) {
        if (_binding == null) return
        reports = results
        if (scrollToLatestReport && reports.isNotEmpty()) {
            reportsAdapter.submitList(reports) {
                binding.rvReports.scrollToPosition(0)
                scrollToLatestReport = false
            }
        } else {
            reportsAdapter.submitList(reports)
        }
        BaseRecyclerFragment.showNoData(binding.tvMessage, reports.size, "reports")
        binding.exportCSV.visibility = if (reports.isEmpty()) View.GONE else View.VISIBLE
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "EnterprisesReportsFragment"
        private val dateFormatter = DateTimeFormatter.ofPattern("EEE_MMM_dd_yyyy", Locale.US)
    }
}

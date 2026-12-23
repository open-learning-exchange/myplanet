package org.ole.planet.myplanet.ui.enterprises

import android.app.DatePickerDialog
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.DatePicker
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Calendar
import java.util.Locale
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseTeamFragment
import org.ole.planet.myplanet.databinding.DialogAddTransactionBinding
import org.ole.planet.myplanet.databinding.FragmentFinanceBinding
import org.ole.planet.myplanet.databinding.HeaderFinanceBinding
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.model.Transaction
import org.ole.planet.myplanet.utils.AmountUtils
import org.ole.planet.myplanet.utils.ImageViewerUtils
import org.ole.planet.myplanet.utils.TimeUtils.formatDate
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectLatestWhenStarted
import org.ole.planet.myplanet.utils.collectWhenStarted

@AndroidEntryPoint
class EnterprisesFinancesFragment : BaseTeamFragment() {
    private val viewModel: EnterprisesFinancesViewModel by viewModels()
    private var _binding: FragmentFinanceBinding? = null
    private val binding get() = _binding!!
    // Shown in the filter fields and parsed back from them, so it matches the app-wide date style
    private val dateFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault()).withZone(ZoneId.systemDefault())
    private lateinit var addTransactionBinding: DialogAddTransactionBinding
    private lateinit var financeAdapter: EnterprisesFinancesAdapter
    private lateinit var headerAdapter: FinanceHeaderAdapter
    private val headerState = HeaderState()
    private val PAYLOAD_HEADER = "PAYLOAD_HEADER"
    var date: Calendar? = null
    private var transactions: List<Transaction> = emptyList()
    private var currentStartDate: Long? = null
    private var currentEndDate: Long? = null
    private lateinit var pickReceiptsLauncher: ActivityResultLauncher<Array<String>>
    private val receipts = mutableListOf<Receipt>()
    private var receiptDialogBinding: DialogAddTransactionBinding? = null
    private val fromCommunity: Boolean
        get() = arguments?.getBoolean("fromCommunity", false) == true

    var listener =
        DatePickerDialog.OnDateSetListener { _: DatePicker?, year: Int, monthOfYear: Int, dayOfMonth: Int ->
            date = Calendar.getInstance()
            date?.set(Calendar.YEAR, year)
            date?.set(Calendar.MONTH, monthOfYear)
            date?.set(Calendar.DAY_OF_MONTH, dayOfMonth)
            if (date != null) {
                addTransactionBinding.tvSelectDate.text = date?.timeInMillis?.let { formatDate(it) }
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentFinanceBinding.inflate(inflater, container, false)
        pickReceiptsLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { addReceipts(it) }
        return binding.root
    }

    private fun setupHeaderListeners(hBinding: HeaderFinanceBinding) {
        hBinding.tvFromDateCalendar.setOnClickListener {
            showDatePickerDialog(isFromDate = true)
        }
        hBinding.tvFromDateCalendarIcon.setOnClickListener {
            showDatePickerDialog(isFromDate = true)
        }
        hBinding.etToDate.setOnClickListener {
            if (headerState.fromDate.isNotEmpty()) {
                showDatePickerDialog(isFromDate = false)
            }
        }
        hBinding.tvToDateCalendarIcon.setOnClickListener {
            if (headerState.fromDate.isNotEmpty()) {
                showDatePickerDialog(isFromDate = false)
            }
        }
        hBinding.llDate.setOnClickListener {
            headerState.isAsc = !headerState.isAsc
            headerAdapter.notifyItemChanged(0, PAYLOAD_HEADER)
            observeTransactions(sortAscending = headerState.isAsc)
        }
        hBinding.btnReset.setOnClickListener {
            resetFilterAndSort()
            observeTransactions()
        }
    }

    private fun bindHeader(hBinding: HeaderFinanceBinding) {
        hBinding.tvFromDateCalendar.setText(headerState.fromDate)
        hBinding.etToDate.setText(headerState.toDate)
        hBinding.etToDate.isEnabled = headerState.isToDateEnabled
        hBinding.tvToDateCalendarIcon.isEnabled = headerState.isToDateEnabled
        hBinding.etToDate.alpha = if (headerState.isToDateEnabled) 1.0f else 0.5f
        hBinding.tvToDateCalendarIcon.alpha = if (headerState.isToDateEnabled) 1.0f else 0.5f

        hBinding.imgDate.rotation = if (headerState.isAsc) 180f else 0f

        val summary = viewModel.financeSummary.value
        val currencyFormat = sharedPrefManager.getCurrencyFormat()
        hBinding.tvDebit.text = AmountUtils.format(summary.debit, currencyFormat)
        hBinding.tvCredit.text = AmountUtils.format(summary.credit, currencyFormat)
        hBinding.tvBalance.text = AmountUtils.format(summary.total, currencyFormat)
        hBinding.balanceCaution.visibility = if (summary.isCautionVisible) View.VISIBLE else View.GONE
    }

    private fun showDatePickerDialog(isFromDate: Boolean) {
        val now = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        val maxDay = Calendar.getInstance()

        val initialDate = if (isFromDate) {
            val fromDateText = headerState.fromDate
            if (fromDateText.isNotEmpty()) parseDate(fromDateText) ?: now else now
        } else {
            val toDateText = headerState.toDate
            if (toDateText.isNotEmpty()) {
                parseDate(toDateText) ?: now
            } else {
                val fromDateText = headerState.fromDate
                if (fromDateText.isNotEmpty()) parseDate(fromDateText) ?: now else now
            }
        }

        val datePickerDialog = DatePickerDialog(
            requireContext(),
            { _, year, monthOfYear, dayOfMonth ->
                val selectedDate = Calendar.getInstance().apply {
                    set(year, monthOfYear, dayOfMonth)
                }
                val formattedDate = selectedDate.formatToString()

                if (isFromDate) {
                    headerState.fromDate = formattedDate
                    val toDateText = headerState.toDate
                    if (toDateText.isNotEmpty()) {
                        val fromDateMillis = selectedDate.timeInMillis
                        val toDateMillis = parseDate(toDateText)?.timeInMillis
                        if (toDateMillis != null && toDateMillis < fromDateMillis) {
                            headerState.toDate = ""
                        }
                    }
                    headerState.isToDateEnabled = true
                } else {
                    headerState.toDate = formattedDate
                }

                headerAdapter.notifyItemChanged(0, PAYLOAD_HEADER)
                filterIfBothDatesSelected()
            },
            initialDate[Calendar.YEAR],
            initialDate[Calendar.MONTH],
            initialDate[Calendar.DAY_OF_MONTH]
        )

        datePickerDialog.datePicker.maxDate = maxDay.timeInMillis

        if (!isFromDate) {
            val fromDateText = headerState.fromDate
            if (fromDateText.isNotEmpty()) {
                val fromDate = parseDate(fromDateText)
                if (fromDate != null) {
                    datePickerDialog.datePicker.minDate = fromDate.timeInMillis
                }
            }
        }
        datePickerDialog.show()
    }

    private fun Calendar.formatToString(): String {
        return dateFormatter.format(this.toInstant())
    }

    private fun parseDate(dateString: String): Calendar? {
        return try {
            val localDate = LocalDate.parse(dateString, dateFormatter)
            Calendar.getInstance().apply {
                timeInMillis = localDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun filterIfBothDatesSelected() {
        val fromDate = headerState.fromDate
        val toDate = headerState.toDate
        if (fromDate.isNotEmpty() && toDate.isNotEmpty()) {
            filterDataByDateRange(fromDate, toDate)
        }
    }

    private fun filterDataByDateRange(fromDate: String, toDate: String) {
        try {
            val (start, end) = inclusiveDayRange(
                LocalDate.parse(fromDate, dateFormatter),
                LocalDate.parse(toDate, dateFormatter),
                ZoneId.systemDefault()
            )
            currentStartDate = start
            currentEndDate = end
            observeTransactions()

        } catch (e: DateTimeParseException) {
            Log.w(TAG, "Date range parsing failed", e)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Date range filtering failed", e)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.addTransaction.setOnClickListener { showTransactionDialog() }
        financeAdapter = EnterprisesFinancesAdapter(requireActivity(), currencyFormat = sharedPrefManager.getCurrencyFormat(), onEdit = { showTransactionDialog(it) })
        headerAdapter = FinanceHeaderAdapter(
            onCreateHeader = { hBinding -> setupHeaderListeners(hBinding) },
            onBindHeader = { hBinding -> bindHeader(hBinding) }
        )
        binding.rvFinance.layoutManager = LinearLayoutManager(activity)
        (binding.rvFinance.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.rvFinance.adapter = ConcatAdapter(headerAdapter, financeAdapter)

        collectLatestWhenStarted(isMemberFlow) { isMember ->
            val canManage = if (fromCommunity) user?.isManager() == true else isMember
            binding.addTransaction.visibility = if (canManage) View.VISIBLE else View.GONE
            financeAdapter.setCanEdit(canManage)
        }
        collectLatestWhenStarted(viewModel.transactions) { results ->
            transactions = results
            updatedFinanceList(results)
        }
        collectLatestWhenStarted(viewModel.financeSummary) {
            headerAdapter.notifyItemChanged(0, PAYLOAD_HEADER)
        }
        collectWhenStarted(viewModel.transactionCreated) { showSaveResult(it, R.string.transaction_added) }
        collectWhenStarted(viewModel.transactionUpdated) { showSaveResult(it, R.string.transaction_updated) }

        observeTransactions()
    }

    private fun showSaveResult(result: Result<Unit>, @StringRes successMessage: Int) {
        val message = if (result.isSuccess) {
            getString(successMessage)
        } else {
            result.exceptionOrNull()?.localizedMessage ?: getString(R.string.no_data_available_please_check_and_try_again)
        }
        Utilities.toast(activity, message)
    }

    override fun onNewsItemClick(news: News?) {}
    override fun clearImages() {
        imageList.clear()
        llImage?.removeAllViews()
    }

    private fun showTransactionDialog(existing: Transaction? = null) {
        val dialog = AlertDialog.Builder(requireActivity(), R.style.AlertDialogTheme).setView(setUpAlertUi(existing))
            .setTitle(if (existing == null) R.string.add_transaction else R.string.edit_transaction)
            .setPositiveButton(R.string.submit, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val selectedType = if (addTransactionBinding.spnType.selectedItemPosition == 1) "Debit" else "Credit"
            val type = existing?.type?.takeIf { it.equals(selectedType, ignoreCase = true) } ?: selectedType
            val note = "${addTransactionBinding.tlNote.editText?.text}".trim { it <= ' ' }
            val amountValue = AmountUtils.parse(addTransactionBinding.tlAmount.editText?.text)
            if (note.isEmpty()) {
                Utilities.toast(activity, getString(R.string.note_is_required))
            } else if (amountValue == null || amountValue <= 0.0) {
                Utilities.toast(activity, getString(R.string.amount_is_required))
            } else if (date == null) {
                Utilities.toast(activity, getString(R.string.date_is_required))
            } else {
                val capturedDate = date ?: return@setOnClickListener
                val dateInMillis = capturedDate.timeInMillis
                val capturedTeamId = teamId
                val parentCode = user?.parentCode
                val planetCode = user?.planetCode
                val imageUris = receipts.mapNotNull { it.uri }

                if (existing == null) {
                    viewModel.createTransaction(
                        teamId = capturedTeamId,
                        type = type,
                        note = note,
                        amount = amountValue,
                        date = dateInMillis,
                        parentCode = parentCode,
                        planetCode = planetCode,
                        imageUris = imageUris,
                    )
                } else {
                    viewModel.updateTransaction(
                        transactionId = existing.id,
                        type = type,
                        note = note,
                        amount = amountValue,
                        date = dateInMillis,
                        keptImageNames = receipts.mapNotNull { it.savedName },
                        imageUris = imageUris,
                    )
                }
                dialog.dismiss()
            }
        }
    }

    private fun setUpAlertUi(existing: Transaction?): View {
        addTransactionBinding = DialogAddTransactionBinding.inflate(LayoutInflater.from(activity))
        addTransactionBinding.spnType.adapter = ArrayAdapter.createFromResource(
            requireContext(), R.array.transaction_type, R.layout.spinner_text
        ).also { it.setDropDownViewResource(R.layout.spinner_text) }
        receipts.clear()
        date = Calendar.getInstance().also { initial ->
            existing?.date?.let { initial.timeInMillis = it }
            addTransactionBinding.tvSelectDate.text = formatDate(initial.timeInMillis)
        }
        receiptDialogBinding = addTransactionBinding
        existing?.let { prefillTransaction(it) }
        showReceipts()
        addTransactionBinding.btnAddImage.setOnClickListener {
            pickReceiptsLauncher.launch(RECEIPT_MIME_TYPES)
        }
        addTransactionBinding.tvSelectDate.setOnClickListener {
            val d = date ?: Calendar.getInstance()
            DatePickerDialog(requireActivity(), listener, d[Calendar.YEAR], d[Calendar.MONTH], d[Calendar.DAY_OF_MONTH]).show()
        }
        return addTransactionBinding.root
    }

    private fun prefillTransaction(transaction: Transaction) {
        addTransactionBinding.spnType.setSelection(if (transaction.type.equals("debit", ignoreCase = true)) 1 else 0)
        addTransactionBinding.tlNote.editText?.setText(transaction.description.orEmpty())
        addTransactionBinding.tlAmount.editText?.setText(AmountUtils.toPlainString(transaction.amount))
        transaction.imageNames.forEach { name ->
            val path = MyTeam.getAttachmentFile(requireContext(), transaction.id, name)?.absolutePath.orEmpty()
            receipts.add(Receipt(path, savedName = name))
        }
    }

    private fun addReceipts(picked: List<Uri>) {
        if (receiptDialogBinding == null || picked.isEmpty()) return
        val supported = supportedReceipts(picked) { requireContext().contentResolver.getType(it) }
        val accepted = supported.take((MyTeam.MAX_RECEIPTS - receipts.size).coerceAtLeast(0))
        if (supported.size < picked.size) {
            Utilities.toast(activity, getString(R.string.receipt_type_unsupported))
        } else if (accepted.size < supported.size) {
            Utilities.toast(activity, getString(R.string.receipt_limit, MyTeam.MAX_RECEIPTS))
        }
        accepted.forEach { receipts.add(Receipt("$it", uri = it)) }
        showReceipts()
    }

    private fun showReceipts() {
        val dialogBinding = receiptDialogBinding ?: return
        val size = (96 * resources.displayMetrics.density).toInt()
        dialogBinding.receipts.removeAllViews()
        receipts.forEach { receipt ->
            dialogBinding.receipts.addView(ImageViewerUtils.createThumbnail(requireActivity(), receipt.path, size) { showReceiptOptions(receipt) })
        }
        dialogBinding.btnAddImage.visibility = if (receipts.size < MyTeam.MAX_RECEIPTS) View.VISIBLE else View.GONE
    }

    private fun showReceiptOptions(receipt: Receipt) {
        AlertDialog.Builder(requireActivity(), R.style.AlertDialogTheme)
            .setTitle(R.string.finance_image)
            .setPositiveButton(R.string.view) { _, _ -> ImageViewerUtils.showZoomableImage(requireActivity(), receipt.path) }
            .setNegativeButton(R.string.remove) { _, _ ->
                receipts.remove(receipt)
                showReceipts()
            }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    private fun updatedFinanceList(results: List<Transaction>) {
        if (view == null) return

        financeAdapter.submitList(results)

        binding.rvFinance.visibility = View.VISIBLE
        binding.tvNodata.visibility = if (results.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun resetFilterAndSort() {
        headerState.fromDate = ""
        headerState.toDate = ""
        headerState.isToDateEnabled = false
        headerState.isAsc = false
        currentStartDate = null
        currentEndDate = null
        if (::headerAdapter.isInitialized) {
            headerAdapter.notifyItemChanged(0, PAYLOAD_HEADER)
        }
    }

    override fun onResume() {
        super.onResume()
        observeTransactions()
    }

    override fun onPause() {
        super.onPause()
        resetFilterAndSort()
    }

    override fun onDestroyView() {
        resetFilterAndSort()
        transactions = emptyList()
        receiptDialogBinding = null
        _binding = null
        super.onDestroyView()
    }

    private fun observeTransactions(
        sortAscending: Boolean = headerState.isAsc,
        startDate: Long? = currentStartDate,
        endDate: Long? = currentEndDate,
    ) {
        viewModel.getTeamTransactions(
            teamId = teamId,
            sortAscending = sortAscending,
            startDate = startDate,
            endDate = endDate
        )
    }

    private data class Receipt(val path: String, val savedName: String? = null, val uri: Uri? = null)

    private data class HeaderState(
        var fromDate: String = "",
        var toDate: String = "",
        var isToDateEnabled: Boolean = false,
        var isAsc: Boolean = false,
    )

    private class FinanceHeaderAdapter(
        private val onCreateHeader: (HeaderFinanceBinding) -> Unit,
        private val onBindHeader: (HeaderFinanceBinding) -> Unit
    ) : RecyclerView.Adapter<FinanceHeaderAdapter.HeaderViewHolder>() {
        class HeaderViewHolder(val binding: HeaderFinanceBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HeaderViewHolder {
            val binding = HeaderFinanceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            onCreateHeader(binding)
            return HeaderViewHolder(binding)
        }

        override fun onBindViewHolder(holder: HeaderViewHolder, position: Int) {
            onBindHeader(holder.binding)
        }

        override fun onBindViewHolder(holder: HeaderViewHolder, position: Int, payloads: MutableList<Any>) {
            onBindHeader(holder.binding)
        }

        override fun getItemCount(): Int = 1
    }

    companion object {
        internal val RECEIPT_MIME_TYPES = arrayOf("image/jpeg", "image/png", "image/webp")

        @VisibleForTesting
        internal fun supportedReceipts(picked: List<Uri>, typeOf: (Uri) -> String?): List<Uri> = picked.filter { typeOf(it) in RECEIPT_MIME_TYPES }

        private const val TAG = "EnterprisesFinancesFragment"

        @VisibleForTesting
        internal fun inclusiveDayRange(from: LocalDate, to: LocalDate, zone: ZoneId): Pair<Long, Long> {
            val start = from.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
            return start to end
        }
    }
}

package org.ole.planet.myplanet.ui.user

import android.app.DatePickerDialog
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.TextUtils
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.DatePicker
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Calendar
import java.util.Locale
import kotlin.Array
import kotlin.Int
import kotlin.String
import kotlin.arrayOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseContainerFragment
import org.ole.planet.myplanet.databinding.AlertAddAttachmentBinding
import org.ole.planet.myplanet.databinding.AlertReferenceBinding
import org.ole.planet.myplanet.databinding.EditAttachementBinding
import org.ole.planet.myplanet.databinding.EditOtherInfoBinding
import org.ole.planet.myplanet.databinding.FragmentEditAchievementBinding
import org.ole.planet.myplanet.databinding.MyLibraryAlertdialogBinding
import org.ole.planet.myplanet.model.Achievement
import org.ole.planet.myplanet.model.Achievement.Companion.createReference
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.LibraryTitle
import org.ole.planet.myplanet.repository.ProfileFieldsUpdate
import org.ole.planet.myplanet.ui.components.BirthDatePicker
import org.ole.planet.myplanet.ui.components.CheckboxAdapter
import org.ole.planet.myplanet.ui.components.FragmentNavigator
import org.ole.planet.myplanet.ui.viewer.ResourceViewerActivity
import org.ole.planet.myplanet.ui.viewer.ResourceViewerFragment
import org.ole.planet.myplanet.utils.DialogUtils.confirmDialog
import org.ole.planet.myplanet.utils.DialogUtils.getDialog
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.TimeUtils.getFormattedDate
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.isValidWebLink

@AndroidEntryPoint
class EditAchievementFragment : BaseContainerFragment() {
    private var _binding: FragmentEditAchievementBinding? = null
    private val binding get() = _binding!!
    private lateinit var editAttachmentBinding: EditAttachementBinding
    private lateinit var editOtherInfoBinding: EditOtherInfoBinding
    private lateinit var alertReferenceBinding: AlertReferenceBinding
    private lateinit var alertAddAttachmentBinding: AlertAddAttachmentBinding
    private lateinit var myLibraryAlertdialogBinding: MyLibraryAlertdialogBinding

    var user: UserEntity? = null
    private var achievement: Achievement? = null
    private var referenceArray: JsonArray? = null
    private var achievementArray: JsonArray? = null
    private var resourceArray: JsonArray? = null
    private var referenceDialog: AlertDialog? = null
    private var fetchResourcesJob: Job? = null

    private val viewModel: AchievementViewModel by viewModels()

    private var selectedCvUri: Uri? = null
    private var pendingCvFilename: String? = null
    private var deleteCv = false
    private var selectedDobIso: String? = null
    private var loadedFormState: FormState? = null
    private lateinit var pickCvLauncher: ActivityResultLauncher<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pickCvLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                val filename = getFilenameFromUri(uri)
                if (filename?.endsWith(".pdf", ignoreCase = true) == true) {
                    selectedCvUri = uri
                    pendingCvFilename = filename
                    deleteCv = false
                    _binding?.let {
                        it.tvCvFilename.text = filename
                        it.llCurrentCv.visibility = View.GONE
                    }
                } else {
                    Utilities.toast(activity, getString(R.string.select_pdf_only))
                }
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentEditAchievementBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setListeners()
        achievementArray = JsonArray()
        viewModel.loadUserAndAchievement()
        viewLifecycleOwner.lifecycleScope.launch {
            val userModel = viewModel.user.filterNotNull().first()
            user = userModel
            val loaded = viewModel.achievement.filterNotNull().first()
            achievement = loaded
            populateAchievementData()
            loadedFormState = currentFormState()
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leaveScreen()
        })
    }

    private data class FormState(
        val fields: List<String>,
        val achievements: String,
        val references: String,
        val sendToNation: Boolean,
        val cv: String,
    )

    private fun currentFormState() = FormState(
        fields = listOf(
            binding.etFname, binding.etMname, binding.etLname, binding.etBirthplace,
            binding.etPurpose, binding.etGoals, binding.etAchievement,
        ).map { it.text.toString().trim() } + binding.txtDob.text.toString(),
        achievements = achievementArray?.toString().orEmpty(),
        references = referenceArray?.toString().orEmpty(),
        sendToNation = binding.cbSendToNation.isChecked,
        cv = "$selectedCvUri|$deleteCv",
    )

    private fun hasUnsavedChanges(): Boolean {
        val loaded = loadedFormState ?: return false
        return loaded != currentFormState()
    }

    private fun leaveScreen() {
        if (!hasUnsavedChanges()) {
            FragmentNavigator.popBackStack(parentFragmentManager)
            return
        }
        requireContext().confirmDialog(
            title = getString(R.string.discard_changes_title),
            message = getString(R.string.discard_changes_message),
            positiveText = getString(R.string.discard),
            negativeText = getString(R.string.keep_editing),
            onPositive = { FragmentNavigator.popBackStack(parentFragmentManager) },
        )
    }

    private fun setListeners() {
        binding.toolbar.setNavigationOnClickListener { leaveScreen() }
        binding.btnUpdate.setOnClickListener {
            val firstName = binding.etFname.text.toString().trim()
            val lastName = binding.etLname.text.toString().trim()

            val missingFields = mutableListOf<String>()

            // Validation FIRST
            if (firstName.isEmpty()) {
                binding.etFname.error = getString(R.string.first_name_is_required)
                missingFields.add(getString(R.string.first_name))
            } else {
                binding.etFname.error = null
            }

            if (lastName.isEmpty()) {
                binding.etLname.error = getString(R.string.last_name_is_required)
                missingFields.add(getString(R.string.last_name))
            } else {
                binding.etLname.error = null
            }

            if ((selectedDobIso ?: user?.dob).isNullOrBlank()) {
                binding.txtDob.error = getString(R.string.birth_date_is_required)
                missingFields.add(getString(R.string.birth_date))
            } else {
                binding.txtDob.error = null
            }

            // STOP here if there are missing fields
            if (missingFields.isNotEmpty()) {
                val message = getString(R.string.please_fill_required_fields, missingFields.joinToString(", "))
                Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
                return@setOnClickListener  // DON'T SAVE
            }

            // ONLY continue saving if no missing fields
            val achievementId = viewModel.achievementId.value.takeUnless { it.isNullOrEmpty() } ?: return@setOnClickListener
            val header = binding.etAchievement.text.toString().trim()
            val goals = binding.etGoals.text.toString().trim()
            val purpose = binding.etPurpose.text.toString().trim()
            val sendToNation = binding.cbSendToNation.isChecked.toString()
            val middleName = binding.etMname.text.toString().trim()
            val birthPlace = binding.etBirthplace.text.toString().trim()

            binding.btnUpdate.isEnabled = false
            Utilities.toast(activity, getString(R.string.saving))

            lifecycleScope.launch {
                val cvFilename = computeCvFilename()
                if (cvFilename == null) {
                    _binding?.btnUpdate?.isEnabled = true
                    return@launch
                }
                val userPayload = ProfileFieldsUpdate(
                    firstName = firstName.takeIf { it.isNotEmpty() },
                    lastName = lastName.takeIf { it.isNotEmpty() },
                    middleName = middleName.takeIf { it.isNotEmpty() },
                    birthPlace = birthPlace.takeIf { it.isNotEmpty() },
                    birthDate = selectedDobIso?.takeIf { it.isNotEmpty() }
                )
                try {
                    viewModel.saveAchievement(
                        AchievementSaveRequest(
                            achievementId = achievementId,
                            header = header,
                            goals = goals,
                            purpose = purpose,
                            sendToNation = sendToNation,
                            achievements = achievementArray ?: JsonArray(),
                            references = referenceArray ?: JsonArray(),
                            createdOn = user?.planetCode ?: "",
                            username = user?.name ?: "",
                            parentCode = user?.parentCode ?: "",
                            resumeFileName = cvFilename,
                            profileFields = userPayload,
                        )
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to save achievement", e)
                    Utilities.toast(activity, getString(R.string.failed_to_save_achievement, e.message))
                    _binding?.btnUpdate?.isEnabled = true
                    return@launch
                }

                lifecycle.withStarted {
                    Utilities.toast(activity, getString(R.string.achievement_saved))
                    _binding?.btnUpdate?.isEnabled = true
                    if (isAdded) {
                        FragmentNavigator.popBackStack(parentFragmentManager)
                    }
                }
            }
        }
        binding.btnCancel.setOnClickListener { leaveScreen() }
        binding.btnAchievement.setOnClickListener {
            showAddAchievementAlert(null)
        }
        binding.btnOther.setOnClickListener {
            showReferenceDialog(null)
        }
        binding.txtDob.setOnClickListener {
            BirthDatePicker.show(requireActivity(), selectedDobIso ?: user?.dob) { year, month, dayOfMonth ->
                onBirthDatePicked(year, month, dayOfMonth)
            }
        }
        binding.btnChooseCv.setOnClickListener {
            pickCvLauncher.launch("application/pdf")
        }
        binding.btnDeleteCv.setOnClickListener {
            deleteCv = true
            pendingCvFilename = null
            selectedCvUri = null
            binding.llCurrentCv.visibility = View.GONE
            binding.tvCvFilename.text = getString(R.string.no_file_chosen)
        }
        binding.btnViewCvEdit.setOnClickListener {
            val filename = pendingCvFilename ?: achievement?.resumeFileName ?: return@setOnClickListener
            val olePath = FileUtils.getOlePath(requireContext())
            val cvPath = Achievement.resolveCvRelativePath(olePath, achievement?._id, filename)
            val cvFile = File(olePath + cvPath)
            if (cvFile.exists()) {
                val intent = Intent(requireContext(), ResourceViewerActivity::class.java)
                intent.putExtra("TOUCHED_FILE", cvPath)
                intent.putExtra("resourceType", ResourceViewerFragment.ResourceType.PDF.name)
                startActivity(intent)
            } else {
                Utilities.toast(activity, getString(R.string.file_not_found, filename))
            }
        }
    }

    private fun getFilenameFromUri(uri: Uri): String? {
        var name: String? = null
        requireContext().contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) name = cursor.getString(idx)
            }
        }
        return name ?: uri.lastPathSegment
    }

    private fun showAchievementAndInfo() {
        val context = context ?: return
        binding.llAttachment.removeAllViews()
        val inflater = LayoutInflater.from(activity)
        for (e in achievementArray ?: return) {
            val achievement = e as? JsonObject ?: continue
            editAttachmentBinding = EditAttachementBinding.inflate(inflater, binding.llAttachment, false)
            editAttachmentBinding.tvTitle.text = GsonUtils.getString("title", achievement)
            val flexboxLayout = editAttachmentBinding.flexbox
            val chipContext = ContextThemeWrapper(context, R.style.Theme_App_Chip)
            val resources = achievement.getAsJsonArray("resources") ?: JsonArray()
            editAttachmentBinding.tvAttachedResources.isVisible = resources.size() > 0
            for (element in resources) {
                val chip = Chip(chipContext).apply {
                    text = GsonUtils.getString("title", element as? JsonObject)
                }
                flexboxLayout.addView(chip)
            }
            editAttachmentBinding.ivDelete.setOnClickListener {
                achievementArray?.remove(e)
                showAchievementAndInfo()
            }
            editAttachmentBinding.edit.setOnClickListener { showAddAchievementAlert(achievement) }
            val editAttachmentView: View = editAttachmentBinding.root
            binding.llAttachment.addView(editAttachmentView)
        }
    }

    private fun showReference() {
        binding.llOtherInfo.removeAllViews()
        val inflater = LayoutInflater.from(activity)
        for (e in referenceArray ?: return) {
            val reference = e as? JsonObject ?: continue
            editOtherInfoBinding = EditOtherInfoBinding.inflate(inflater, binding.llOtherInfo, false)
            editOtherInfoBinding.tvTitle.text = GsonUtils.getString("name", reference)
            editOtherInfoBinding.ivDelete.setOnClickListener {
                referenceArray?.remove(e)
                showReference()
            }
            editOtherInfoBinding.edit.setOnClickListener { showReferenceDialog(reference) }
            val editOtherInfoView: View = editOtherInfoBinding.root
            binding.llOtherInfo.addView(editOtherInfoView)
        }
    }

    private fun showReferenceDialog(`object`: JsonObject?) {
        alertReferenceBinding = AlertReferenceBinding.inflate(LayoutInflater.from(activity))
        val ar = arrayOf(
            alertReferenceBinding.etName,
            alertReferenceBinding.etPhone,
            alertReferenceBinding.etEmail,
            alertReferenceBinding.etRelationship
        )
        setPrevReference(ar, `object`)
        val alertReferenceView: View = alertReferenceBinding.root
        referenceDialog = getDialog(requireActivity(), getString(R.string.add_reference), alertReferenceView)
        referenceDialog?.show()
        referenceDialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val name = alertReferenceBinding.etName.text.toString().trim { it <= ' ' }
            if (name.isEmpty()) {
                alertReferenceBinding.tlName.error = getString(R.string.name_is_required)
                return@setOnClickListener
            }
            if (`object` != null) referenceArray?.remove(`object`)
            if (referenceArray == null) referenceArray = JsonArray()
            referenceArray?.add(createReference(name, alertReferenceBinding.etRelationship.text.toString(), alertReferenceBinding.etPhone.text.toString(), alertReferenceBinding.etEmail.text.toString()))
            showReference()
            referenceDialog?.dismiss()
        }
    }

    private fun setPrevReference(ar: Array<EditText>, `object`: JsonObject?) {
        if (`object` != null) {
            ar[0].setText(GsonUtils.getString("name", `object`))
            ar[1].setText(GsonUtils.getString("phone", `object`))
            ar[2].setText(GsonUtils.getString("email", `object`))
            ar[3].setText(GsonUtils.getString("relationship", `object`))
        }
    }

    var date = ""
    private fun showAddAchievementAlert(`object`: JsonObject?) {
        date = ""
        alertAddAttachmentBinding = AlertAddAttachmentBinding.inflate(LayoutInflater.from(activity))
        alertAddAttachmentBinding.tvDate.setOnClickListener {
            val now = Calendar.getInstance()
            val dpd = DatePickerDialog(requireActivity(), { _: DatePicker?, i: Int, i1: Int, i2: Int ->
                date = String.format(Locale.US, "%04d-%02d-%02d", i, i1 + 1, i2)
                alertAddAttachmentBinding.tvDate.text = date },
                now[Calendar.YEAR], now[Calendar.MONTH], now[Calendar.DAY_OF_MONTH])
            dpd.datePicker.maxDate = now.timeInMillis
            dpd.show()
        }
        resourceArray = JsonArray()
        val prevList = setUpOldAchievement(
            `object`,
            alertAddAttachmentBinding.etDesc,
            alertAddAttachmentBinding.etTitle,
            alertAddAttachmentBinding.tvDate as AppCompatTextView
        )
        alertAddAttachmentBinding.btnAddResources.setOnClickListener {
            showResourceListDialog(prevList)
        }
        val tintColor = ContextCompat.getColorStateList(requireContext(), R.color.daynight_textColor)
        alertAddAttachmentBinding.etDesc.backgroundTintList = tintColor
        alertAddAttachmentBinding.etTitle.backgroundTintList = tintColor
        val alertAddAttachmentView: View = alertAddAttachmentBinding.root
        alertAddAttachmentBinding.etLink.doAfterTextChanged { alertAddAttachmentBinding.etLink.error = null }
        val dialog = AlertDialog.Builder(requireActivity(), R.style.AlertDialogTheme)
            .setTitle(R.string.add_achievement)
            .setIcon(R.drawable.ic_edit)
            .setView(alertAddAttachmentView)
            .setCancelable(false)
            .setPositiveButton(R.string.submit, null)
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val desc = alertAddAttachmentBinding.etDesc.text.toString().trim { it <= ' ' }
            val title = alertAddAttachmentBinding.etTitle.text.toString().trim { it <= ' ' }
            val link = alertAddAttachmentBinding.etLink.text.toString().trim()
            if (title.isEmpty()) {
                Toast.makeText(activity, getString(R.string.title_is_required), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (link.isNotEmpty() && !link.isValidWebLink()) {
                alertAddAttachmentBinding.etLink.error = getString(R.string.invalid_url)
                alertAddAttachmentBinding.etLink.requestFocus()
                return@setOnClickListener
            }
            dialog.dismiss()
            viewLifecycleOwner.lifecycleScope.launch {
                fetchResourcesJob?.join()
                if (`object` != null) achievementArray?.remove(`object`)
                saveAchievement(desc, title)
            }
        }
    }

    private fun setUpOldAchievement(`object`: JsonObject?, etDescription: EditText, etTitle: EditText, tvDate: AppCompatTextView): Set<String?> {
        val prevSet: MutableSet<String?> = HashSet()
        if (`object` != null) {
            etTitle.setText(GsonUtils.getString("title", `object`))
            etDescription.setText(GsonUtils.getString("description", `object`))
            tvDate.text = GsonUtils.getString("date", `object`)
            alertAddAttachmentBinding.etLink.setText(GsonUtils.getString("link", `object`))
            val array = `object`.getAsJsonArray("resources") ?: JsonArray()
            date = GsonUtils.getString("date", `object`)
            for (o in array) {
                prevSet.add(GsonUtils.getString("title", o as? JsonObject))
            }
            resourceArray = array
        }
        return prevSet
    }

    private fun saveAchievement(desc: String, title: String) {
        val link = alertAddAttachmentBinding.etLink.text.toString().trim()
        val `object` = JsonObject()
        `object`.addProperty("description", desc)
        `object`.addProperty("title", title)
        `object`.addProperty("date", date)
        `object`.addProperty("link", link)
        `object`.add("resources", resourceArray)
        achievementArray?.add(`object`)
        showAchievementAndInfo()
    }

    private fun showResourceListDialog(prevList: Set<String?>) {
        viewLifecycleOwner.lifecycleScope.launch {
            val list = viewModel.getLibraryTitles()

            if (isAdded) {
                val builder = AlertDialog.Builder(requireActivity(), R.style.AlertDialogTheme)
                builder.setTitle(R.string.select_resources)
                myLibraryAlertdialogBinding =
                    MyLibraryAlertdialogBinding.inflate(LayoutInflater.from(activity))
                val myLibraryAlertdialogView: View = myLibraryAlertdialogBinding.root
                val lv = createResourceList(myLibraryAlertdialogBinding, list, prevList)
                builder.setView(myLibraryAlertdialogView)
                builder.setPositiveButton(R.string.ok) { _: DialogInterface?, _: Int ->
                    val items = (lv.adapter as CheckboxAdapter).selectedItemsList
                    val selectedIds = items.map { list[it].id }
                    fetchResourcesJob = viewLifecycleOwner.lifecycleScope.launch {
                        val fullLibraries = viewModel.getLibraryItemsByIds(selectedIds)
                        val libMap = fullLibraries.associateBy { it.id }
                        resourceArray = JsonArray()
                        for (id in selectedIds) {
                            libMap[id]?.let { lib ->
                                resourceArray?.add(lib.serializeResource())
                            }
                        }
                    }
                }.setNegativeButton(R.string.cancel, null).show()
            }
        }
    }

    private fun onBirthDatePicked(i: Int, i1: Int, i2: Int) {
        val iso = String.format(Locale.US, "%04d-%02d-%02d", i, i1 + 1, i2)
        binding.txtDob.text = iso
        binding.txtDob.error = null
        binding.tvDobLabel.isVisible = true
        selectedDobIso = iso
    }

    private fun populateAchievementData() {
        achievementArray = achievement?.achievementsArray ?: achievementArray
        referenceArray = achievement?.getReferencesArray() ?: referenceArray
        binding.etAchievement.setText(achievement?.achievementsHeader)
        binding.etPurpose.setText(achievement?.purpose)
        binding.etGoals.setText(achievement?.goals)
        binding.cbSendToNation.isChecked = achievement?.sendToNation.toBoolean()
        binding.txtDob.text = if (TextUtils.isEmpty(user?.dob)) getString(R.string.birth_date_asterisk) else getFormattedDate(user?.dob, "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
        binding.tvDobLabel.isVisible = !TextUtils.isEmpty(user?.dob)
        resourceArray = JsonArray()
        binding.etFname.setText(user?.firstName)
        binding.etMname.setText(user?.middleName)
        binding.etLname.setText(user?.lastName)
        binding.etBirthplace.setText(user?.birthPlace)
        val existingCv = achievement?.resumeFileName ?: ""
        if (existingCv.isNotEmpty()) {
            binding.llCurrentCv.visibility = View.VISIBLE
            binding.tvCurrentCv.text = getString(R.string.current_cv, existingCv)
        }
        if (achievementArray != null) {
            showAchievementAndInfo()
        }
        if (referenceArray != null) {
            showReference()
        }
    }

    private suspend fun computeCvFilename(): String? {
        if (deleteCv) return ""
        val uri = selectedCvUri
        val filename = pendingCvFilename
        if (uri != null && filename != null) {
            val context = requireContext()
            val copied = withContext(dispatcherProvider.io) {
                val destFile = File(FileUtils.getOlePath(context) + Achievement.cvRelativePath(achievement?._id, filename))
                try {
                    copyCvFile({ context.contentResolver.openInputStream(uri) }, destFile)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to save CV", e)
                    Utilities.toast(activity, getString(R.string.failed_to_save_cv, e.message))
                    false
                }
            }
            return if (copied) filename else null
        }
        return achievement?.resumeFileName ?: ""
    }

    private fun createResourceList(myLibraryAlertdialogBinding: MyLibraryAlertdialogBinding, list: List<LibraryTitle>, prevList: Set<String?>): RecyclerView {
        val names = ArrayList<String>()
        val selected: ArrayList<Int> = ArrayList()
        for (i in list.indices) {
            names.add(list[i].title ?: "")
            if (prevList.contains(list[i].title)) selected.add(i)
        }
        val adapter = CheckboxAdapter(selected)
        adapter.submitList(names)
        myLibraryAlertdialogBinding.alertDialogListView.layoutManager = LinearLayoutManager(requireActivity())
        myLibraryAlertdialogBinding.alertDialogListView.adapter = adapter
        return myLibraryAlertdialogBinding.alertDialogListView
    }

    override fun onDestroyView() {
        referenceDialog?.dismiss()
        referenceDialog = null
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "EditAchievementFragment"

        internal fun copyCvFile(openInput: () -> InputStream?, destFile: File) {
            val tempFile = File(destFile.path + ".part")
            try {
                destFile.parentFile?.mkdirs()
                val input = openInput() ?: throw IOException("Couldn't open the selected file")
                input.use { stream -> tempFile.outputStream().use { output -> stream.copyTo(output) } }
                if (!tempFile.renameTo(destFile)) {
                    tempFile.copyTo(destFile, overwrite = true)
                }
            } finally {
                tempFile.delete()
            }
        }
    }
}

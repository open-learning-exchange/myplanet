package org.ole.planet.myplanet.ui.health

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.MenuItem
import android.view.View
import android.widget.CheckBox
import android.widget.CompoundButton
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doOnTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import dagger.hilt.android.AndroidEntryPoint
import java.text.Normalizer
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.ActivityHealthExaminationBinding
import org.ole.planet.myplanet.model.Examination
import org.ole.planet.myplanet.model.HealthExamination
import org.ole.planet.myplanet.model.MyHealth
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.utils.AndroidDecrypter.Companion.encrypt
import org.ole.planet.myplanet.utils.AndroidDecrypter.Companion.generateIv
import org.ole.planet.myplanet.utils.DialogUtils.confirmDialog
import org.ole.planet.myplanet.utils.DimenUtils.dpToPx
import org.ole.planet.myplanet.utils.EdgeToEdgeUtils
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.HEIGHT_RANGE
import org.ole.planet.myplanet.utils.PULSE_RANGE
import org.ole.planet.myplanet.utils.TEMPERATURE_RANGE
import org.ole.planet.myplanet.utils.TimeUtils.getAge
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.WEIGHT_RANGE
import org.ole.planet.myplanet.utils.collectWhenStarted
import org.ole.planet.myplanet.utils.formatVitalReading
import org.ole.planet.myplanet.utils.isValidVitalReading
import org.ole.planet.myplanet.utils.parseVitalReading

@AndroidEntryPoint
class HealthExaminationActivity : AppCompatActivity(), CompoundButton.OnCheckedChangeListener {
    private val viewModel: HealthExaminationViewModel by viewModels()
    private lateinit var binding: ActivityHealthExaminationBinding
    var userId: String? = null
    var user: UserEntity? = null
    private var currentUser: UserEntity? = null
    private var pojo: HealthExamination? = null
    var health: MyHealth? = null
    private var customDiag: MutableSet<String?>? = null
    private var mapConditions: HashMap<String?, Boolean>? = null
    var allowSubmission = true
    private var examination: HealthExamination? = null
    private var conditionsMap: Map<String, Boolean> = emptyMap()
    private var savedCreatedBy: String? = null
    private var restoredForm = false
    private var loadedForm: List<String>? = null
    private fun initViews() {
        binding.btnAddDiag.setOnClickListener {
            val text = binding.etOtherDiag.text.toString().trim()
            if (text.isNotEmpty()) {
                customDiag?.add(text)
                binding.etOtherDiag.setText(R.string.empty_text)
                showOtherDiagnosis()
            }
        }
        binding.etSearchDiagnosis.doOnTextChanged { _, _, _, _ -> filterDiagnoses() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHealthExaminationBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setupEdgeToEdgeWithKeyboard(this, binding.root)
        supportActionBar?.setHomeButtonEnabled(true)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        customDiag = HashSet()
        initViews()
        mapConditions = HashMap()
        if (savedInstanceState != null) restoreForm(savedInstanceState)
        userId = intent.getStringExtra("userId")
        val btnSave = findViewById<View>(R.id.btn_save)
        btnSave.isEnabled = false
        btnSave.setOnClickListener {
            if(!allowSubmission){
                scrollToView(binding.etBloodpressure)
            }
            if (!isValidInput || !allowSubmission) {
                return@setOnClickListener
            }
            if (isFormEmpty(formSnapshot())) {
                Utilities.toast(this, getString(R.string.examination_is_empty))
                return@setOnClickListener
            }
            saveData()
        }

        viewModel.loadData(userId, intent.getStringExtra("id"))

        lifecycleScope.launch {
            val state = viewModel.state.first { !it.isLoading }
            user = state.user
            currentUser = state.currentUser
            pojo = state.pojo
            health = state.health
            examination = state.examination
            conditionsMap = state.conditionsMap
            if (!restoredForm) seedSavedConditions()

            initExamination()
            if (loadedForm == null) loadedForm = formSnapshot()
            validateFields()
            btnSave.isEnabled = true
        }

        collectWhenStarted(viewModel.isSaving) { isSaving ->
            btnSave.isEnabled = !isSaving
        }

        collectWhenStarted(viewModel.saveResult) { success ->
            if (success) {
                Utilities.toast(this@HealthExaminationActivity, getString(R.string.added_successfully))
                closeActivity()
            } else {
                Utilities.toast(this@HealthExaminationActivity, getString(R.string.unable_to_add_health_record))
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val conditions = mapConditions.orEmpty().filterKeys { it != null }
        outState.putStringArray(STATE_CONDITION_KEYS, conditions.keys.map { it.orEmpty() }.toTypedArray())
        outState.putBooleanArray(STATE_CONDITION_VALUES, conditions.values.toBooleanArray())
        outState.putStringArrayList(STATE_CUSTOM_DIAGNOSES, ArrayList(customDiag.orEmpty().filterNotNull()))
        loadedForm?.let { outState.putStringArrayList(STATE_LOADED_FORM, ArrayList(it)) }
    }

    private fun restoreForm(state: Bundle) {
        val keys = state.getStringArray(STATE_CONDITION_KEYS) ?: return
        val values = state.getBooleanArray(STATE_CONDITION_VALUES) ?: return
        keys.forEachIndexed { i, key -> values.getOrNull(i)?.let { mapConditions?.set(key, it) } }
        state.getStringArrayList(STATE_CUSTOM_DIAGNOSES)?.let { customDiag?.addAll(it) }
        loadedForm = state.getStringArrayList(STATE_LOADED_FORM)
        restoredForm = true
    }

    private fun initExamination() {
        if (examination != null && restoredForm) {
            val encrypted = user?.let { examination?.getEncryptedDataAsJson(it) }
            savedCreatedBy = encrypted?.let { runCatching { GsonUtils.gson.fromJson(it, Examination::class.java) }.getOrNull() }?.createdBy
        } else if (examination != null) {
            binding.etTemperature.setText(formatVitalReading(examination?.temperature))
            binding.etPulseRate.setText(examination?.pulse?.takeIf { it > 0 }?.let { getString(R.string.number_placeholder, it) }.orEmpty())
            binding.etBloodpressure.setText(examination?.bp?.takeUnless { it == "null" }.orEmpty())
            binding.etHeight.setText(formatVitalReading(examination?.height))
            binding.etWeight.setText(formatVitalReading(examination?.weight))
            binding.etVision.setText(examination?.vision)
            binding.etHearing.setText(examination?.hearing)
            val encrypted = user?.let { examination?.getEncryptedDataAsJson(it) }
            val saved = encrypted?.let { runCatching { GsonUtils.gson.fromJson(it, Examination::class.java) }.getOrNull() }
            savedCreatedBy = saved?.createdBy
            binding.etObservation.setText(saved?.notes.orEmpty())
            binding.etDiag.setText(saved?.diagnosis.orEmpty())
            binding.etTreatments.setText(saved?.treatments.orEmpty())
            binding.etMedications.setText(saved?.medications.orEmpty())
            binding.etImmunization.setText(saved?.immunizations.orEmpty())
            binding.etAllergies.setText(saved?.allergies.orEmpty())
            binding.etXray.setText(saved?.xrays.orEmpty())
            binding.etLabtest.setText(saved?.tests.orEmpty())
            binding.etReferrals.setText(saved?.referrals.orEmpty())
        }
        showCheckbox()
        if (!restoredForm) preloadCustomDiagnosis()
        showOtherDiagnosis()
    }

    private fun validateFields() {
        allowSubmission = true
        binding.etBloodpressure.doOnTextChanged { _, _, _, _ ->
            if ("${binding.etBloodpressure.text}".isBlank()) {
                binding.etBloodpressure.error = null
                allowSubmission = true
            } else if (!"${binding.etBloodpressure.text}".contains("/")) {
                binding.etBloodpressure.error = getString(R.string.blood_pressure_should_be_numeric_systolic_diastolic)
                allowSubmission = false
            } else {
                val sysDia = "${binding.etBloodpressure.text}"
                    .trim { it <= ' ' }
                    .split("/").dropLastWhile { it.isEmpty() }.toTypedArray()
                if (sysDia.size > 2 || sysDia.isEmpty()) {
                    binding.etBloodpressure.error = getString(R.string.blood_pressure_should_be_systolic_diastolic)
                    allowSubmission = false
                } else {
                    try {
                        val sys = sysDia[0].toInt()
                        val dis = sysDia[1].toInt()
                        if (sys < 60 || dis < 40 || sys > 300 || dis > 200) {
                            binding.etBloodpressure.error = getString(R.string.bp_must_be_between_60_40_and_300_200)
                            allowSubmission = false
                        } else {
                            allowSubmission = true
                        }
                    } catch (e: Exception) {
                        binding.etBloodpressure.error = getString(R.string.systolic_and_diastolic_must_be_numbers)
                        allowSubmission = false
                    }
                }
            }
        }
    }

    private fun showOtherDiagnosis() {
        binding.containerOtherDiagnosis.removeAllViews()
        val chipContext = ContextThemeWrapper(this, R.style.Theme_App_Chip)
        for (s in customDiag ?: emptySet()) {
            if (s.isNullOrBlank()) {
                continue
            }
            val chip = Chip(chipContext).apply {
                text = s
                isCloseIconVisible = true
                setOnCloseIconClickListener {
                    customDiag?.remove(s)
                    showOtherDiagnosis()
                }
            }
            binding.containerOtherDiagnosis.addView(chip)
        }
    }
    
    private fun seedSavedConditions() {
        val keys = diagnosisKeys(this)
        val labels = resources.getStringArray(R.array.diagnosis_list)
        keys.forEachIndexed { i, key ->
            savedCondition(key, labels[i])?.let { mapConditions?.set(key, it) }
        }
    }

    private fun savedCondition(key: String, label: String): Boolean? = conditionsMap[key] ?: conditionsMap[label]

    private fun preloadCustomDiagnosis() {
        val mainList = diagnosisKeys(this).toHashSet() +
            resources.getStringArray(R.array.diagnosis_list)
        if (customDiag?.isEmpty() == true && examination != null) {
            for ((s, value) in conditionsMap) {
                if (!mainList.contains(s) && value) {
                    customDiag?.add(s)
                }
            }
        }
    }

    private fun showCheckbox() {
        val keys = diagnosisKeys(this)
        val labels = resources.getStringArray(R.array.diagnosis_list)
        binding.containerCheckbox.removeAllViews()
        val textColorStateList = ContextCompat.getColorStateList(this, R.color.daynight_textColor)
        val textColor = ContextCompat.getColor(this, R.color.daynight_textColor)
        val padding = dpToPx(8)
        keys.forEachIndexed { i, key ->
            val c = CheckBox(this)
            c.buttonTintList = textColorStateList
            c.setTextColor(textColor)

            c.isChecked = mapConditions?.get(key) ?: false
            c.setPadding(padding, padding, padding, padding)
            c.text = labels[i]
            c.tag = key
            c.setOnCheckedChangeListener(this)
            binding.containerCheckbox.addView(c)
        }
        filterDiagnoses()
    }
    
    private fun filterDiagnoses() {
        val query = binding.etSearchDiagnosis.text?.toString().orEmpty()
        var matches = 0
        for (i in 0 until binding.containerCheckbox.childCount) {
            val checkBox = binding.containerCheckbox.getChildAt(i) as? CheckBox ?: continue
            val matched = diagnosisMatches(checkBox.text?.toString(), query) ||
                diagnosisMatches(checkBox.tag as? String, query)
            checkBox.visibility = if (matched || checkBox.isChecked) View.VISIBLE else View.GONE
            if (matched) matches++
        }
        binding.tvNoDiagnosisMatch.visibility =
            if (matches == 0 && query.isNotBlank()) View.VISIBLE else View.GONE
    }

    private val otherConditions: Unit
        get() {
            for (s in customDiag?: emptySet()) {
                mapConditions?.set(s, true)
            }
        }

    private fun saveData() {
        try {
            createPojo()
            if (examination == null) {
                val odUserId = generateIv()
                examination = HealthExamination()
                examination?._id = odUserId
                examination?.userId = odUserId
                examination?.isSelfExamination = currentUser?._id == pojo?._id
                examination?.date = Date().time
                examination?.age = user?.dob?.let { getAge(it) } ?: 0
            }
            examination?.profileId = health?.userKey
            examination?.creatorId = health?.userKey
            examination?.gender = user?.gender
            examination?.planetCode = user?.planetCode
            val sign = Examination()
            sign.allergies = "${binding.etAllergies.text}".trim { it <= ' ' }
            sign.createdBy = savedCreatedBy?.takeIf { it.isNotBlank() } ?: currentUser?._id
            examination?.bp = "${binding.etBloodpressure.text}".trim { it <= ' ' }
            examination?.setTemperature(parseVitalReading("${binding.etTemperature.text}".trim { it <= ' ' }))
            examination?.pulse = getInt("${binding.etPulseRate.text}".trim { it <= ' ' })
            examination?.setWeight(parseVitalReading("${binding.etWeight.text}".trim { it <= ' ' }))
            examination?.height = parseVitalReading("${binding.etHeight.text}".trim { it <= ' ' })
            otherConditions
            examination?.conditions = GsonUtils.gson.toJson(mapConditions)
            examination?.hearing = "${binding.etHearing.text}".trim { it <= ' ' }
            sign.immunizations = "${binding.etImmunization.text}".trim { it <= ' ' }
            sign.tests = "${binding.etLabtest.text}".trim { it <= ' ' }
            sign.xrays = "${binding.etXray.text}".trim { it <= ' ' }
            examination?.vision = "${binding.etVision.text}".trim { it <= ' ' }
            sign.treatments = "${binding.etTreatments.text}".trim { it <= ' ' }
            sign.referrals = "${binding.etReferrals.text}".trim { it <= ' ' }
            sign.notes = "${binding.etObservation.text}".trim { it <= ' ' }
            sign.diagnosis = "${binding.etDiag.text}".trim { it <= ' ' }
            sign.medications = "${binding.etMedications.text}".trim { it <= ' ' }
            examination?.isUpdated = true
            examination?.isHasInfo = hasInfo
            pojo?.isUpdated = true

            viewModel.saveExamination(examination, pojo, user, sign)

        } catch (e: Exception) {
            Log.w(TAG, "Saving examination data failed", e)
            Utilities.toast(this@HealthExaminationActivity, getString(R.string.unable_to_add_health_record))
        }
    }

    private fun closeActivity() {
        super.finish()
    }

    private fun scrollToView(view: View) {
        binding.rootScrollView.post {
            binding.rootScrollView.smoothScrollTo(0, view.top)
            view.requestFocus()
        }
    }

    private val hasInfo: Boolean
        get() = "${binding.etAllergies.text}".isNotBlank() ||
                "${binding.etDiag.text}".isNotBlank() ||
                "${binding.etImmunization.text}".isNotBlank() ||
                "${binding.etMedications.text}".isNotBlank() ||
                "${binding.etObservation.text}".isNotBlank() ||
                "${binding.etReferrals.text}".isNotBlank() ||
                "${binding.etLabtest.text}".isNotBlank() ||
                "${binding.etTreatments.text}".isNotBlank() ||
                "${binding.etXray.text}".isNotBlank()
    private val isValidInput: Boolean
        get() {

            val isValidTemp = isValidVitalReading("${binding.etTemperature.text}", TEMPERATURE_RANGE)
            val isValidPulse = isValidVitalReading("${binding.etPulseRate.text}", PULSE_RANGE)
            val isValidHeight = isValidVitalReading("${binding.etHeight.text}", HEIGHT_RANGE)
            val isValidWeight = isValidVitalReading("${binding.etWeight.text}", WEIGHT_RANGE)
            if (!isValidTemp) {
                binding.etTemperature.error = getString(R.string.invalid_temperature_range)
                scrollToView(binding.etTemperature)
                Utilities.toast(this, getString(R.string.invalid_temperature_range))
            }
            if (!isValidPulse) {
                binding.etPulseRate.error = getString(R.string.invalid_pulse_range)
                Utilities.toast(this, getString(R.string.invalid_pulse_range))
                scrollToView(binding.etPulseRate)
            }
            if (!isValidHeight) {
                binding.etHeight.error = getString(R.string.invalid_input_must_be_between_1_and_250)
                Utilities.toast(this, getString(R.string.invalid_input_must_be_between_1_and_250))
                scrollToView(binding.etHeight)
            }
            if (!isValidWeight) {
                binding.etWeight.error = getString(R.string.invalid_weight_range)
                Utilities.toast(this, getString(R.string.invalid_weight_range))
                scrollToView(binding.etWeight)
            }
            return isValidTemp && isValidHeight && isValidPulse && isValidWeight
        }

    private fun getInt(trim: String): Int {
        return try {
            trim.toInt()
        } catch (e: Exception) {
            0
        }
    }

    private fun createPojo() {
        try {
            if (pojo == null) {
                pojo = HealthExamination()
                pojo?._id = userId.orEmpty()
                pojo?.userId = user?._id
            }
            health?.lastExamination = Date().time
            val userKey = user?.key
            val userIv = user?.iv
            if (userKey != null && userIv != null) {
                pojo?.data = encrypt(GsonUtils.gson.toJson(health), userKey, userIv)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Creating health examination pojo failed", e)
            Utilities.toast(this, getString(R.string.unable_to_add_health_record))
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
        }
        return super.onOptionsItemSelected(item)
    }
    
    private fun formSnapshot(): List<String> {
        val texts = listOf(
            binding.etTemperature, binding.etPulseRate, binding.etBloodpressure, binding.etHeight, binding.etWeight,
            binding.etVision, binding.etHearing, binding.etObservation, binding.etOtherDiag, binding.etDiag,
            binding.etTreatments, binding.etMedications, binding.etImmunization, binding.etAllergies, binding.etXray,
            binding.etLabtest, binding.etReferrals
        ).map { "${it.text}".trim() }
        val conditions = mapConditions.orEmpty().filterValues { it }.keys.filterNotNull().sorted().map { "condition:$it" }
        val diagnoses = customDiag.orEmpty().filterNotNull().sorted().map { "diagnosis:$it" }
        return texts + conditions + diagnoses
    }

    private fun hasUnsavedInput(): Boolean {
        val current = formSnapshot()
        return loadedForm?.let { it != current } ?: current.any { it.isNotEmpty() }
    }

    override fun finish() {
        if (!hasUnsavedInput()) {
            super.finish()
            return
        }
        confirmDialog(
            message = getString(R.string.cancel_adding_examination),
            positiveText = getString(R.string.yes_i_want_to_exit),
            onPositive = { super.finish() },
            negativeText = getString(R.string.cancel)
        )
    }

    override fun onCheckedChanged(compoundButton: CompoundButton, b: Boolean) {
        val key = compoundButton.tag as? String ?: "${compoundButton.text}".trim { it <= ' ' }
        mapConditions?.set(key, b)
    }

    override fun onDestroy() {
        user = null
        currentUser = null
        pojo = null
        health = null
        examination = null
        customDiag = null
        mapConditions = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "HealthExaminationActivity"
        private const val STATE_CONDITION_KEYS = "conditionKeys"
        private const val STATE_CONDITION_VALUES = "conditionValues"
        private const val STATE_CUSTOM_DIAGNOSES = "customDiagnoses"
        private const val STATE_LOADED_FORM = "loadedForm"
        private val DIACRITICS = "\\p{Mn}+".toRegex()

        /** Case- and accent-insensitive "contains", so "diarrea" finds "Diarrea" and "fievre" finds "Fièvre". */
        internal fun isFormEmpty(snapshot: List<String>): Boolean = snapshot.all { it.isBlank() }

        internal fun diagnosisMatches(label: String?, query: String): Boolean {
            val needle = normalizeForSearch(query)
            if (needle.isEmpty()) return true
            return label != null && normalizeForSearch(label).contains(needle)
        }

        private fun normalizeForSearch(text: String): String =
            Normalizer.normalize(text.trim(), Normalizer.Form.NFD).replace(DIACRITICS, "").lowercase(Locale.ROOT)

        fun diagnosisKeys(context: Context): Array<String> {
            val english = Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
            return context.createConfigurationContext(english).resources.getStringArray(R.array.diagnosis_list)
        }
    }
}

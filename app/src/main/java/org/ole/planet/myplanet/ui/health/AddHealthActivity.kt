package org.ole.planet.myplanet.ui.health

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.ActivityAddHealthBinding
import org.ole.planet.myplanet.model.MyHealth
import org.ole.planet.myplanet.ui.components.BirthDatePicker
import org.ole.planet.myplanet.utils.EdgeToEdgeUtils
import org.ole.planet.myplanet.utils.TimeUtils
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectLatestWhenStarted
import org.ole.planet.myplanet.utils.collectWhenStarted

@AndroidEntryPoint
class AddHealthActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAddHealthBinding
    private val viewModel: HealthViewModel by viewModels()
    var userId: String? = null
    private var myHealth: MyHealth? = null
    private var isPrefilled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAddHealthBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setupEdgeToEdgeWithKeyboard(this, binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setHomeButtonEnabled(true)
        userId = intent.getStringExtra("userId")
        isPrefilled = savedInstanceState?.getBoolean(KEY_PREFILLED) ?: false
        binding.btnSubmit.setOnClickListener {
            it.isEnabled = false
            createMyHealth()
        }

        val contactTypes = resources.getStringArray(R.array.contact_type)
        val contactAdapter = ArrayAdapter(this, R.layout.become_a_member_spinner_layout, contactTypes)
        binding.spnContactType.adapter = contactAdapter

        initViews()
        val datePickerClickListener = View.OnClickListener {
            BirthDatePicker.show(this, binding.etBirthdateLayout.editText?.text?.toString()) { year, month, dayOfMonth ->
                val selectedDate = String.format(Locale.US, "%02d-%02d-%04d", dayOfMonth, month + 1, year)
                binding.etBirthdateLayout.editText?.setText(selectedDate)
            }
        }
        binding.etBirthdateLayout.editText?.setOnClickListener(datePickerClickListener)
        binding.ivDatePicker.setOnClickListener(datePickerClickListener)
        binding.etEmail.editText?.doAfterTextChanged { binding.etEmail.error = null }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PREFILLED, isPrefilled)
    }

    private fun createMyHealth() {
        val fname = "${binding.etFname.editText?.text}".trim { ch -> ch <= ' ' }
        val mname = "${binding.etMname.editText?.text}".trim { ch -> ch <= ' ' }
        val lname = "${binding.etLname.editText?.text}".trim { ch -> ch <= ' ' }
        val email = "${binding.etEmail.editText?.text}".trim { ch -> ch <= ' ' }
        val dob = "${binding.etBirthdateLayout.editText?.text}".trim { ch -> ch <= ' ' }
        val birthPlace = "${binding.etBirthplace.editText?.text}".trim { ch -> ch <= ' ' }
        val phone = "${binding.etPhone.editText?.text}".trim { ch -> ch <= ' ' }
        val emergencyName = "${binding.etEmergency.editText?.text}".trim { ch -> ch <= ' ' }
        val emergencyContact = "${binding.etContact.editText?.text}".trim { ch -> ch <= ' ' }
        val emergencyType = contactTypeKeys(this).getOrElse(binding.spnContactType.selectedItemPosition) { "" }
        val specialNeeds = "${binding.etSpecialNeed.editText?.text}".trim { ch -> ch <= ' ' }
        val otherNeed = "${binding.etOtherNeed.editText?.text}".trim { ch -> ch <= ' ' }

        if (!isAcceptableEmail(email)) {
            binding.etEmail.error = getString(R.string.invalid_email)
            binding.etEmail.editText?.requestFocus()
            binding.btnSubmit.isEnabled = true
            return
        }

        val userData = mapOf(
            "firstName" to fname,
            "middleName" to mname,
            "lastName" to lname,
            "email" to email,
            "dob" to dob,
            "birthPlace" to birthPlace,
            "phoneNumber" to phone,
            "emergencyContactName" to emergencyName,
            "emergencyContact" to emergencyContact,
            "emergencyContactType" to emergencyType,
            "specialNeeds" to specialNeeds,
            "notes" to otherNeed
        )

        val id = userId
        if (id == null) {
            binding.btnSubmit.isEnabled = true
            Utilities.toast(this, getString(R.string.unable_to_add_health_record))
            return
        }
        viewModel.saveHealthData(id, userData)
    }

    private fun initViews() {
        populate()
    }

    private fun populate() {
        if (!isPrefilled) {
            userId?.let { viewModel.loadHealthData(it) }
        }

        collectWhenStarted(viewModel.isLoading) { isLoading ->
            binding.progressBar.visibility = if (isLoading) View.VISIBLE else View.GONE
        }

        collectWhenStarted(viewModel.healthData) { healthData ->
            if (isPrefilled) return@collectWhenStarted
            healthData?.let {
                isPrefilled = true
                myHealth = it.myHealth
                val health = myHealth?.profile

                binding.etEmergency.editText?.setText(health?.emergencyContactName)
                binding.etContact.editText?.setText(health?.emergencyContact)
                val contactType = health?.emergencyContactType
                if (!contactType.isNullOrEmpty()) {
                    val index = contactTypeKeys(this@AddHealthActivity).indexOf(contactType)
                        .takeIf { it >= 0 } ?: resources.getStringArray(R.array.contact_type).indexOf(contactType)
                    if (index >= 0) {
                        binding.spnContactType.setSelection(index)
                    }
                }
                binding.etSpecialNeed.editText?.setText(health?.specialNeeds)
                binding.etOtherNeed.editText?.setText(health?.notes)

                binding.etFname.editText?.setText(it.firstName)
                binding.etMname.editText?.setText(it.middleName)
                binding.etLname.editText?.setText(it.lastName)
                binding.etEmail.editText?.setText(it.email)
                binding.etPhone.editText?.setText(it.phoneNumber)
                binding.etBirthdateLayout.editText?.setText(TimeUtils.formatDateToDDMMYYYY(it.dob))
                binding.etBirthplace.editText?.setText(it.birthPlace)
            }
        }

        collectLatestWhenStarted(viewModel.isSaved) { isSaved ->
            if (isSaved) {
                Utilities.toast(this@AddHealthActivity, getString(R.string.my_health_saved_successfully))
                finish()
            }
        }

        collectWhenStarted(viewModel.saveFailed) {
            binding.btnSubmit.isEnabled = true
            Utilities.toast(this@AddHealthActivity, getString(R.string.unable_to_add_health_record))
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) finish()
        return super.onOptionsItemSelected(item)
    }

    companion object {
        private const val KEY_PREFILLED = "is_prefilled"

        fun isAcceptableEmail(email: String): Boolean = email.isEmpty() || Utilities.isValidEmail(email)

        fun contactTypeKeys(context: Context): Array<String> {
            val english = Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
            return context.createConfigurationContext(english).resources.getStringArray(R.array.contact_type)
        }
        
        fun contactTypeLabel(context: Context, value: String?): String? {
            val index = contactTypeKeys(context).indexOf(value)
            return if (index >= 0) context.resources.getStringArray(R.array.contact_type).getOrNull(index) ?: value else value
        }
    }
}

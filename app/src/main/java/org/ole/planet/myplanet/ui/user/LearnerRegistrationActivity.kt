package org.ole.planet.myplanet.ui.user

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.MenuItem
import android.widget.ArrayAdapter
import android.widget.EditText
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseActivity
import org.ole.planet.myplanet.callback.OnChangedListener
import org.ole.planet.myplanet.databinding.ActivityLearnerRegistrationBinding
import org.ole.planet.myplanet.model.LearnerRegistrationInfo
import org.ole.planet.myplanet.ui.components.BirthDatePicker
import org.ole.planet.myplanet.ui.courses.CoursesFilterFragment
import org.ole.planet.myplanet.ui.sync.LoginActivity
import org.ole.planet.myplanet.utils.DialogUtils.CustomProgressDialog
import org.ole.planet.myplanet.utils.DialogUtils.confirmDialog
import org.ole.planet.myplanet.utils.EdgeToEdgeUtils
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectWhenStarted

@AndroidEntryPoint
class LearnerRegistrationActivity : BaseActivity() {
    private val viewModel: LearnerRegistrationViewModel by viewModels()

    private lateinit var binding: ActivityLearnerRegistrationBinding
    var dob: String = ""
    var guest: Boolean = false
    private var usernameWatcher: TextWatcher? = null
    private var passwordWatcher: TextWatcher? = null
    private var rePasswordWatcher: TextWatcher? = null
    private var emailWatcher: TextWatcher? = null
    private var progressDialog: CustomProgressDialog? = null
    private var memberSetupStarted = false

    private fun selectedGender(): String? = when {
        binding.male.isChecked -> "male"
        binding.female.isChecked -> "female"
        binding.other.isChecked -> "other"
        else -> null
    }

    private fun showDatePickerDialog() {
        BirthDatePicker.show(this, dob) { i, i1, i2 ->
            dob = String.format(Locale.US, "%04d-%02d-%02d", i, i1 + 1, i2)
            binding.txtDob.text = dob
        }
    }

    private fun collectRegistrationInfo(): LearnerRegistrationInfo {
        val info = LearnerRegistrationInfo(
            binding.etUsername.text.toString().lowercase(),
            binding.etPassword.text.toString(),
            binding.etRePassword.text.toString(),
            binding.etFname.text.toString(),
            binding.etLname.text.toString(),
            binding.etMname.text.toString(),
            binding.etEmail.text.toString(),
            binding.spnLang.selectedItem.toString(),
            CoursesFilterFragment.englishValues(this, R.array.level).getOrElse(binding.spnLevel.selectedItemPosition) { "" },
            binding.etPhone.text.toString(),
            dob,
            selectedGender()
        )
        return info
    }

    @VisibleForTesting
    internal fun validateRegistrationInfo(info: LearnerRegistrationInfo): Boolean {
        return when {
            info.password.isEmpty() -> {
                binding.tilPassword.error = getString(R.string.please_enter_a_password)
                binding.etPassword.requestFocus()
                false
            }
            info.password != info.rePassword -> {
                binding.tilRePassword.error = getString(R.string.password_doesn_t_match)
                binding.etRePassword.requestFocus()
                false
            }
            info.email.isNotEmpty() && !Utilities.isValidEmail(info.email) -> {
                showFieldError(binding.etEmail, getString(R.string.invalid_email))
                false
            }
            info.gender == null -> {
                Utilities.toast(this, getString(R.string.please_select_gender))
                false
            }
            else -> true
        }
    }

    private fun handleSubmitValidation(info: LearnerRegistrationInfo, usernameError: String?) {
        when {
            usernameError != null -> {
                showFieldError(binding.etUsername, usernameError)
                binding.btnSubmit.isEnabled = true
            }
            validateRegistrationInfo(info) -> viewModel.register(info)
            else -> binding.btnSubmit.isEnabled = true
        }
    }

    private fun showFieldError(field: EditText, message: String) {
        field.error = message
        field.requestFocus()
    }

    private fun hasUnsavedInput(): Boolean {
        val typedUsername = !guest && binding.etUsername.text.isNotBlank()
        val typedFields = listOf(
            binding.etPassword, binding.etRePassword, binding.etFname, binding.etMname,
            binding.etLname, binding.etEmail, binding.etPhone
        ).any { it.text.isNotBlank() }
        return typedUsername || typedFields || dob.isNotEmpty() || selectedGender() != null
    }

    private fun leaveScreen() {
        if (memberSetupStarted || !hasUnsavedInput()) {
            finish()
            return
        }
        confirmDialog(
            title = getString(R.string.discard_changes_title),
            message = getString(R.string.discard_changes_message),
            positiveText = getString(R.string.discard),
            negativeText = getString(R.string.keep_editing),
            onPositive = { finish() },
        )
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            leaveScreen()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun showProgress() {
        val dialog = progressDialog ?: CustomProgressDialog(this).apply {
            setText(getString(R.string.creating_member_account))
        }.also { progressDialog = it }
        dialog.show()
    }

    private fun renderRegistration(state: RegistrationState) {
        when (state) {
            RegistrationState.Idle -> {
                progressDialog?.dismiss()
                binding.btnSubmit.isEnabled = true
            }
            RegistrationState.Creating -> {
                binding.btnSubmit.isEnabled = false
                showProgress()
            }
            is RegistrationState.Created -> {
                binding.btnSubmit.isEnabled = false
                showProgress()
                if (!memberSetupStarted) {
                    memberSetupStarted = true
                    finishMemberSetup(state.info, state.message)
                }
            }
            is RegistrationState.Failed -> {
                Utilities.toast(this, state.message)
                viewModel.failureShown()
            }
        }
    }

    private fun finishMemberSetup(info: LearnerRegistrationInfo, message: String) {
        val securityCallback = OnChangedListener {
            progressDialog?.dismiss()
            autoLoginNewMember(info.username, info.password)
        }
        startUpload("becomeMember", info.username, securityCallback)

        if (message == getString(R.string.not_connect_to_planet_created_user_offline)) {
            securityCallback.onChanged()
        }
        Utilities.toast(this, message)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLearnerRegistrationBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setupEdgeToEdgeWithKeyboard(this, binding.root)
        supportActionBar?.setHomeButtonEnabled(true)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.become_a_member)
        onBackPressedDispatcher.addCallback(this) { leaveScreen() }
        val languages = resources.getStringArray(R.array.language)
        val lnAadapter = ArrayAdapter(this, R.layout.become_a_member_spinner_layout, languages)
        binding.spnLang.adapter = lnAadapter
        binding.txtDob.setOnClickListener {
            showDatePickerDialog()
        }
        savedInstanceState?.getString(STATE_DOB)?.takeIf { it.isNotEmpty() }?.let {
            dob = it
            binding.txtDob.text = it
        }
        val levels = resources.getStringArray(R.array.level)
        val lvAdapter  = ArrayAdapter(this, R.layout.become_a_member_spinner_layout, levels)
        binding.spnLevel.adapter = lvAdapter

        var username = intent.getStringExtra("username") ?: ""
        guest = intent.getBooleanExtra("guest", false)
        if (guest && username.isEmpty()) {
            username = sharedPrefManager.getUserName()
        }

        setupTextWatchers()

        lifecycleScope.launch {
            viewModel.usernameChecks.collect { check ->
                if (binding.etUsername.text.toString() != check.input) {
                    return@collect
                }

                if (check.error != null) {
                    binding.etUsername.error = check.error
                } else {
                    val lowercase = check.input.lowercase()
                    if (check.input != lowercase) {
                        binding.etUsername.setText(lowercase)
                        binding.etUsername.setSelection(lowercase.length)
                    }
                    binding.etUsername.error = null
                }
            }
        }

        if (guest) {
            binding.etUsername.setText(username)
            binding.etUsername.isFocusable = false
        }

        binding.btnCancel.setOnClickListener {
            leaveScreen()
        }

        binding.btnSubmit.setOnClickListener {
            binding.btnSubmit.isEnabled = false
            val info = collectRegistrationInfo()
            lifecycleScope.launch {
                val error = viewModel.validateUsername(info.username)
                withContext(dispatcherProvider.main) {
                    handleSubmitValidation(info, error)
                }
            }
        }

        collectWhenStarted(viewModel.registration) { renderRegistration(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_DOB, dob)
    }

    override fun onDestroy() {
        progressDialog?.dismiss()
        progressDialog = null
        binding.etUsername.removeTextChangedListener(usernameWatcher)
        binding.etPassword.removeTextChangedListener(passwordWatcher)
        binding.etRePassword.removeTextChangedListener(rePasswordWatcher)
        binding.etEmail.removeTextChangedListener(emailWatcher)
        usernameWatcher = null
        passwordWatcher = null
        rePasswordWatcher = null
        emailWatcher = null
        super.onDestroy()
    }

    private fun autoLoginNewMember(username: String, password: String) {
        lifecycleScope.launch {
            viewModel.cleanupDuplicateUsers()

            sharedPrefManager.setNewLoginUsername(username)
            sharedPrefManager.setNewLoginPassword(password)

            val intent = Intent(this@LearnerRegistrationActivity, LoginActivity::class.java)

            if (guest) {
                intent.putExtra("guest", guest)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            finish()
        }
    }

    private fun setupTextWatchers() {
        usernameWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                val input = s?.toString() ?: ""

                if (input.isEmpty()) {
                    binding.etUsername.error = null
                    return
                }

                viewModel.onUsernameChanged(input)
            }
        }
        binding.etUsername.addTextChangedListener(usernameWatcher)

        passwordWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable) {
                if (s.toString().isEmpty()) {
                    binding.etRePassword.setText("")
                } else {
                    binding.tilPassword.error = null
                }
                validatePasswordMatch()
            }
        }
        binding.etPassword.addTextChangedListener(passwordWatcher)

        rePasswordWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                validatePasswordMatch()
            }
        }
        binding.etRePassword.addTextChangedListener(rePasswordWatcher)

        emailWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                val email = s?.toString() ?: ""
                if (email.isNotEmpty() && !Utilities.isValidEmail(email)) {
                    binding.etEmail.error = getString(R.string.email_invalid_format)
                } else {
                    binding.etEmail.error = null
                }
            }
        }
        binding.etEmail.addTextChangedListener(emailWatcher)
    }

    companion object {
        private const val STATE_DOB = "dob"
    }

    private fun validatePasswordMatch() {
        val password = binding.etPassword.text.toString()
        val rePassword = binding.etRePassword.text.toString()
        val message = if (rePassword.isNotEmpty() && password != rePassword) {
            getString(R.string.passwords_do_not_match)
        } else {
            null
        }
        // Re-setting the same text on every keystroke would re-announce it.
        if (binding.tilRePassword.error?.toString() != message) {
            binding.tilRePassword.error = message
        }
    }
}

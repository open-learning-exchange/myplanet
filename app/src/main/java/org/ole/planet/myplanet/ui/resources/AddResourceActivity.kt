package org.ole.planet.myplanet.ui.resources

import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.ActivityAddResourceBinding
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.DuplicateResourceTitleException
import org.ole.planet.myplanet.repository.LocalResourceRequest
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.ui.components.CheckboxAdapter
import org.ole.planet.myplanet.ui.components.MarkdownToolbar
import org.ole.planet.myplanet.ui.courses.CoursesFilterFragment
import org.ole.planet.myplanet.utils.DialogUtils.confirmDialog
import org.ole.planet.myplanet.utils.EdgeToEdgeUtils
import org.ole.planet.myplanet.utils.LocaleUtils
import org.ole.planet.myplanet.utils.Utilities.toast
import org.ole.planet.myplanet.utils.setupHintSpinner

@AndroidEntryPoint
class AddResourceActivity : AppCompatActivity() {
    @Inject
    lateinit var userSessionManager: UserSessionManager
    private val viewModel: ResourcesEditorViewModel by viewModels()
    private lateinit var binding: ActivityAddResourceBinding
    var userModel: UserEntity? = null
    var subjects: MutableList<String>? = null
    var levels: MutableList<String>? = null
    private var resourceFor: MutableList<String>? = null
    private var resourceUrl: String? = null
    private var teamId: String? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleUtils.onAttach(base))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding = ActivityAddResourceBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setupEdgeToEdgeWithKeyboard(this, binding.root)
        MarkdownToolbar.attach(binding.markdownToolbar, binding.etDescription)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setHomeButtonEnabled(true)
        resourceUrl = intent.getStringExtra("resource_local_url")
        teamId = intent.getStringExtra("teamId")
        levels = savedInstanceState?.getStringArrayList(KEY_LEVELS) ?: mutableListOf()
        subjects = savedInstanceState?.getStringArrayList(KEY_SUBJECTS) ?: mutableListOf()
        resourceFor = savedInstanceState?.getStringArrayList(KEY_RESOURCE_FOR) ?: mutableListOf()
        val resourceId = intent.getStringExtra("resource_id")
        val isEditMode = intent.getBooleanExtra("is_edit_mode", false)
        initializeViews(isRestoring = savedInstanceState != null)
        if (isEditMode && resourceId != null) {
            supportActionBar?.title = getString(R.string.edit_resource)
            binding.btnSubmit.text = getString(R.string.save_changes)
            
            if (savedInstanceState == null) {
                lifecycleScope.launch {
                    prefillFields(resourceId)
                }
            }
        }
        if (savedInstanceState != null) {
            showSelection(binding.tvLevels, R.array.array_levels, levels, getString(R.string.levels))
            showSelection(binding.tvSubject, R.array.array_subjects, subjects, getString(R.string.subject))
            showSelection(binding.tvResourceFor, R.array.array_resource_for, resourceFor, getString(R.string.resource_for))
        }
        setupPrivateResourceCheckbox(isRestoring = savedInstanceState != null)
        lifecycleScope.launch {
            userModel = userSessionManager.getUserModel()
            binding.tvAddedBy.text = userModel?.name
        }
        lifecycleScope.launch {
            viewModel.isTitleDuplicate.collect { isDuplicate ->
                if (isDuplicate) {
                    binding.tlTitle.error = getString(R.string.resource_title_already_exists)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(KEY_LEVELS, ArrayList(levels.orEmpty()))
        outState.putStringArrayList(KEY_SUBJECTS, ArrayList(subjects.orEmpty()))
        outState.putStringArrayList(KEY_RESOURCE_FOR, ArrayList(resourceFor.orEmpty()))
    }

    private fun showSelection(view: TextView, arrayRes: Int, items: List<String>?, title: String) {
        view.text = items?.joinToString(", ") { labelFor(arrayRes, it) }?.takeIf { it.isNotEmpty() } ?: title
    }

    private fun setupPrivateResourceCheckbox(isRestoring: Boolean) {
        binding.cbPrivateResource.isVisible = teamId != null
        if (!isRestoring) {
            binding.cbPrivateResource.isChecked = teamId != null
        }
    }

    private fun initializeViews(isRestoring: Boolean) {
        if (!isRestoring) {
            val etYear = findViewById<EditText>(R.id.et_year)
            val currentYear = Calendar.getInstance().get(Calendar.YEAR)
            etYear.setText(currentYear.toString())
            intent.getStringExtra(EXTRA_TITLE)?.let { binding.etTitle.setText(it) }
            intent.getStringExtra(EXTRA_DESCRIPTION)?.let { binding.etDescription.setText(it) }
        }

        binding.fileUrl.text = getString(R.string.file, resourceUrl?.let { File(it).name })
        binding.tvLevels.setOnClickListener { view: View ->
            showMultiSelectList(R.array.array_levels, levels, view,getString(R.string.levels))
        }
        binding.tvSubject.setOnClickListener { view: View ->
            showMultiSelectList(R.array.array_subjects, subjects, view,getString(R.string.subject))
        }
        binding.tvResourceFor.setOnClickListener { view: View ->
            showMultiSelectList(R.array.array_resource_for, resourceFor, view,getString(R.string.resource_for))
        }
        binding.spnLang.setupHintSpinner(getString(R.string.language), resources.getStringArray(R.array.language))
        binding.spnOpenWith.setupHintSpinner(getString(R.string.select_open_with), resources.getStringArray(R.array.open_With))
        binding.spnMedia.setupHintSpinner(getString(R.string.select_media), resources.getStringArray(R.array.media))
        binding.spnResourceType.setupHintSpinner(getString(R.string.select_resource_type), resources.getStringArray(R.array.resource_type))
        if (!isRestoring) {
            defaultMediaFor(resourceUrl)?.let { media ->
                val index = englishValues(R.array.media).indexOf(media)
                if (index >= 0) binding.spnMedia.setSelection(index + 1)
            }
        }
        binding.etTitle.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                binding.tlTitle.error = null
                viewModel.resetTitleCheck()
            } else {
                val title = binding.etTitle.text.toString().trim()
                val isEditMode = intent.getBooleanExtra("is_edit_mode", false)
                if (title.isNotEmpty() && !isEditMode) {
                    viewModel.checkTitle(title)
                }
            }
        }
        binding.btnSubmit.setOnClickListener { saveResource() }
        binding.btnCancel.setOnClickListener { finish() }
    }

    private suspend fun prefillFields(resourceId: String) {
        val resource = viewModel.getResourceById(resourceId) ?: return
        binding.etTitle.setText(resource.title)
        binding.etAuthor.setText(resource.author)
        binding.etYear.setText(resource.year)
        binding.etDescription.setText(resource.description)
        binding.etPublisher.setText(resource.publisher)
        binding.etLinkToLicense.setText(resource.linkToLicense)

        resource.subject?.forEach { subjects?.add(it) }
        resource.level?.forEach { levels?.add(it) }

        showSelection(binding.tvSubject, R.array.array_subjects, resource.subject, getString(R.string.subject))
        showSelection(binding.tvLevels, R.array.array_levels, resource.level, getString(R.string.levels))
    }

    private fun saveResource() {
        val title = binding.etTitle.text.toString().trim { it <= ' ' }
        if (!validate(title)) return
        val isEditMode = intent.getBooleanExtra("is_edit_mode", false)
        val resourceId = intent.getStringExtra("resource_id")
        binding.btnSubmit.isEnabled = false

        if (isEditMode && resourceId != null) {
            lifecycleScope.launch {
                val request = LocalResourceRequest(
                    title = title,
                    addedBy = null,
                    author = binding.etAuthor.text.toString().trim(),
                    year = binding.etYear.text.toString().trim(),
                    description = binding.etDescription.text.toString().trim(),
                    publisher = binding.etPublisher.text.toString().trim(),
                    linkToLicense = binding.etLinkToLicense.text.toString().trim(),
                    openWith = null,
                    language = null,
                    mediaType = null,
                    resourceType = null,
                    subjects = subjects,
                    levels = levels,
                    resourceFor = null,
                    resourceUrl = null,
                    userId = null,
                    isPrivateTeamResource = false,
                    teamId = null
                )
                val result = viewModel.updateResource(resourceId, request)
                if (result.isSuccess) {
                    toast(this@AddResourceActivity, getString(R.string.resource_updated))
                    setResult(RESULT_OK)
                    finish()
                } else {
                    toast(this@AddResourceActivity, getString(R.string.failed_to_update_resource))
                    binding.btnSubmit.isEnabled = true
                }
            }
            return
        }

        val isPrivateTeamResource = binding.cbPrivateResource.isChecked && teamId != null
        val request = LocalResourceRequest(
            title = title,
            addedBy = binding.tvAddedBy.text.toString().trim { it <= ' ' },
            author = binding.etAuthor.text.toString().trim { it <= ' ' },
            year = binding.etYear.text.toString().trim { it <= ' ' },
            description = binding.etDescription.text.toString().trim { it <= ' ' },
            publisher = binding.etPublisher.text.toString().trim { it <= ' ' },
            linkToLicense = binding.etLinkToLicense.text.toString().trim { it <= ' ' },
            openWith = spinnerValue(binding.spnOpenWith, R.array.open_With),
            language = spinnerValue(binding.spnLang, R.array.language),
            mediaType = spinnerValue(binding.spnMedia, R.array.media),
            resourceType = spinnerValue(binding.spnResourceType, R.array.resource_type),
            subjects = subjects,
            levels = levels,
            resourceFor = resourceFor,
            resourceUrl = resourceUrl,
            userId = userModel?.id,
            isPrivateTeamResource = isPrivateTeamResource,
            teamId = teamId
        )
        lifecycleScope.launch {
            val result = viewModel.saveResource(request)
            if (result.isSuccess) {
                val message = if (isPrivateTeamResource) {
                    getString(R.string.resource_added_to_team)
                } else {
                    getString(R.string.added_to_my_library)
                }
                toast(this@AddResourceActivity, message)
                setResult(RESULT_OK)
                finish()
            } else {
                if (result.exceptionOrNull() is DuplicateResourceTitleException) {
                    binding.tlTitle.error = getString(R.string.resource_title_already_exists)
                } else {
                    toast(this@AddResourceActivity, getString(R.string.failed_to_add_please_retry))
                }
                binding.btnSubmit.isEnabled = true
            }
        }
    }

    private fun validate(title: String): Boolean {
        if (title.isEmpty()) {
            binding.tlTitle.error = getString(R.string.title_is_required)
            return false
        }
        val description = binding.etDescription.text.toString().trim()
        if (description.isEmpty()) {
            binding.etDescription.error = getString(R.string.description_is_required)
            return false
        }
        if (levels?.isEmpty() == true) {
            toast(this, getString(R.string.level_is_required))
            return false
        }
        if (subjects?.isEmpty() == true) {
            toast(this, getString(R.string.subject_is_required))
            return false
        }
        return true
    }

    private fun englishValues(arrayRes: Int): Array<String> = CoursesFilterFragment.englishValues(this, arrayRes)

    private fun spinnerValue(spinner: Spinner, arrayRes: Int): String {
        val position = spinner.selectedItemPosition
        return if (position > 0) englishValues(arrayRes).getOrElse(position - 1) { "" } else ""
    }
    
    private fun labelFor(arrayRes: Int, value: String): String {
        val index = englishValues(arrayRes).indexOf(value)
        return if (index >= 0) resources.getStringArray(arrayRes).getOrElse(index) { value } else value
    }

    private fun showMultiSelectList(arrayRes: Int, items: MutableList<String>?, view: View, title: String) {
        val list = resources.getStringArray(arrayRes)
        val keys = englishValues(arrayRes)
        val listView = RecyclerView(this)
        listView.layoutManager = LinearLayoutManager(this)

        val initialSelectedIndices = mutableListOf<Int>()
        items?.forEach { selectedItem ->
            val index = keys.indexOf(selectedItem).takeIf { it >= 0 } ?: list.indexOf(selectedItem)
            if (index >= 0) {
                initialSelectedIndices.add(index)
            }
        }

        val adapter = CheckboxAdapter(initialSelectedIndices)
        adapter.submitList(list.toList())
        listView.adapter = adapter

        AlertDialog.Builder(this, R.style.AlertDialogTheme).setView(listView).setPositiveButton(R.string.ok) { _: DialogInterface?, _: Int ->
            val selected = adapter.selectedItemsList
            items?.clear()
            val selectionList = mutableListOf<String>()
            for (i in selected) {
                selectionList.add(list[i])
                items?.add(keys.getOrElse(i) { list[i] })
            }
            val selection = selectionList.joinToString(", ")
            if (selection.isEmpty()) {
                (view as TextView).text = title
            } else {
                (view as TextView).text = selection
            }
        }.setNegativeButton(R.string.dismiss, null).show()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                val currentFragment = supportFragmentManager.findFragmentById(R.id.fragment_container)
                if (currentFragment is ResourceDetailFragment) {
                    finish()
                }else {
                    showExitConfirmationDialog()
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && !intent.getBooleanExtra(EXTRA_KEEP_FILE, false)) {
            stagedRootOf(this, resourceUrl)?.deleteRecursively()
        }
    }

    companion object {
        const val EXTRA_TITLE = "add_resource_title"
        const val EXTRA_DESCRIPTION = "add_resource_description"
        const val EXTRA_KEEP_FILE = "add_resource_keep_file"
        private const val KEY_LEVELS = "add_resource_levels"
        private const val KEY_SUBJECTS = "add_resource_subjects"
        private const val KEY_RESOURCE_FOR = "add_resource_for"
        private const val STAGING_DIR = "add_resource"
        private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp", "heic")
        private val videoExtensions = setOf("mp4", "mov", "mkv", "webm", "avi", "3gp")
        private val audioExtensions = setOf("mp3", "aac", "wav", "ogg", "m4a", "amr")

        fun newStagingDir(context: Context): File =
            File(File(context.filesDir, STAGING_DIR), UUID.randomUUID().toString()).apply { mkdirs() }

        internal fun stagedRootOf(context: Context, path: String?): File? {
            val file = path?.let { File(it) } ?: return null
            val root = File(context.filesDir, STAGING_DIR).canonicalFile
            val folder = file.canonicalFile.parentFile ?: return null
            return folder.takeIf { it.parentFile == root }
        }
        
        internal fun defaultMediaFor(path: String?): String? = when (path?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)) {
            in imageExtensions -> "Graphic/Pictures"
            in videoExtensions -> "Video"
            in audioExtensions -> "Audio/Music/Book"
            else -> null
        }

        internal fun isAudioOrVideo(path: String): Boolean =
            path.substringAfterLast('.', "").lowercase(Locale.ROOT).let { it in videoExtensions || it in audioExtensions }
    }

    private fun showExitConfirmationDialog() {
        confirmDialog(
            message = getString(R.string.are_you_sure_you_want_to_exit_your_data_will_be_lost),
            positiveText = getString(R.string.yes_i_want_to_exit),
            onPositive = ::finish
        )
    }
}

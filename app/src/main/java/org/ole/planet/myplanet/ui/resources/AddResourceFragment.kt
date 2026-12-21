package org.ole.planet.myplanet.ui.resources

import android.Manifest
import android.app.Dialog
import android.content.ContentValues
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.text.format.DateUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.fragment.app.viewModels
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.floatingactionbutton.FloatingActionButton
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseBindingBottomSheetFragment
import org.ole.planet.myplanet.callback.OnAudioRecordListener
import org.ole.planet.myplanet.databinding.AlertSoundRecorderBinding
import org.ole.planet.myplanet.databinding.FragmentAddResourceBinding
import org.ole.planet.myplanet.databinding.LayoutMarkdownToolbarBinding
import org.ole.planet.myplanet.services.AudioRecorder
import org.ole.planet.myplanet.ui.components.MarkdownToolbar
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectWhenStarted
import org.ole.planet.myplanet.utils.hasPermission
import org.ole.planet.myplanet.utils.showPermissionDeniedFeedback

@AndroidEntryPoint
class AddResourceFragment : BaseBindingBottomSheetFragment<FragmentAddResourceBinding>(FragmentAddResourceBinding::inflate) {
    var tvTime: TextView? = null
    var floatingActionButton: FloatingActionButton? = null
    private var audioRecorder: AudioRecorder? = null
    private var recordingTimerJob: Job? = null
    private var photoURI: Uri? = null
    private var videoUri: Uri? = null
    private lateinit var captureImageLauncher: ActivityResultLauncher<Uri>
    private lateinit var captureVideoLauncher: ActivityResultLauncher<Uri>
    private lateinit var openFolderLauncher: ActivityResultLauncher<String>
    private lateinit var requestCameraForPhotoLauncher: ActivityResultLauncher<String>
    private lateinit var requestCameraForVideoLauncher: ActivityResultLauncher<String>
    private var type: Int = 0
    private var teamId: String? = null
    @Inject
    lateinit var dispatcherProvider: DispatcherProvider

    private val viewModel: AddResourceViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        photoURI = savedInstanceState?.getString(KEY_PHOTO_URI)?.let(Uri::parse)
        videoUri = savedInstanceState?.getString(KEY_VIDEO_URI)?.let(Uri::parse)
        if (arguments != null) {
            type = requireArguments().getInt("type", 0)
            teamId = requireArguments().getString("teamId")
        }

        captureImageLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { isSuccess ->
            if (isSuccess) {
                handleUri(photoURI, REQUEST_CAPTURE_PICTURE)
            }
        }

        captureVideoLauncher = registerForActivityResult(ActivityResultContracts.CaptureVideo()) { isSuccess ->
            if (isSuccess) {
                handleUri(videoUri, REQUEST_VIDEO_CAPTURE)
            }
        }

        openFolderLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) {
                handleUri(uri, REQUEST_FILE_SELECTION)
            } else {
                Utilities.toast(activity, getString(R.string.no_file_selected))
            }
        }
        requestCameraForPhotoLauncher = registerCameraPermissionLauncher { capturePhoto() }
        requestCameraForVideoLauncher = registerCameraPermissionLauncher { captureVideo() }
        audioRecorder = AudioRecorder()
        audioRecorder?.setCaller(this, requireContext())
    }

    private fun registerCameraPermissionLauncher(
        onGranted: () -> Unit,
    ): ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                onGranted()
            } else {
                requireActivity().showPermissionDeniedFeedback(
                    Manifest.permission.CAMERA,
                    R.string.camera_permission_required,
                )
            }
        }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val bottomSheetDialog = super.onCreateDialog(savedInstanceState) as BottomSheetDialog
        bottomSheetDialog.behavior.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
            isHideable = true
        }
        return bottomSheetDialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        photoURI?.let { outState.putString(KEY_PHOTO_URI, it.toString()) }
        videoUri?.let { outState.putString(KEY_VIDEO_URI, it.toString()) }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val view = super.onCreateView(inflater, container, savedInstanceState)
        binding.llRecordVideo.setOnClickListener { dispatchTakeVideoIntent() }
        binding.llRecordAudio.setOnClickListener { showAudioRecordAlert() }
        binding.llCaptureImage.setOnClickListener { takePhoto() }
        binding.llDraft.setOnClickListener { openFolderLauncher.launch("*/*") }
        return view
    }

    private fun showAudioRecordAlert() {
        val alertSoundRecorderBinding = AlertSoundRecorderBinding.inflate(LayoutInflater.from(activity))
        tvTime = alertSoundRecorderBinding.tvTime
        floatingActionButton = alertSoundRecorderBinding.fabRecord
        val titleTextView = TextView(requireContext()).apply {
            text = resources.getString(R.string.record_audio)
            setTextColor(ContextCompat.getColor(requireContext(), R.color.daynight_textColor))
            textSize = 20f
            setPadding(20, 20, 20, 20)
            gravity = Gravity.CENTER
        }
        val dialog = AlertDialog.Builder(requireActivity())
            .setCustomTitle(titleTextView)
            .setView(alertSoundRecorderBinding.root)
            .setCancelable(false)
            .create()
        dialog.window?.setBackgroundDrawable(
            ContextCompat.getColor(
                requireContext(),
                R.color.card_bg
            ).toDrawable())

        createAudioRecorder(dialog)
        alertSoundRecorderBinding.fabRecord.setOnClickListener { audioRecorder?.onRecordClicked() }
        dialog.setButton(AlertDialog.BUTTON_POSITIVE, getString(R.string.dismiss)) { _: DialogInterface?, _: Int ->
            if (audioRecorder != null && audioRecorder?.isRecording() == true) {
                audioRecorder?.forceStop()
            }
            stopRecordingTimer()
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun createAudioRecorder(dialog: AlertDialog) {
        audioRecorder?.setAudioRecordListener(object : OnAudioRecordListener {
            override fun onRecordStarted() {
                startRecordingTimer()
                floatingActionButton?.setImageResource(R.drawable.ic_stop)
            }

            override fun onRecordStopped(outputFile: String?) {
                stopRecordingTimer()
                tvTime?.text = getString(R.string.empty_text)
                dialog.dismiss()
                processResource(outputFile)
                floatingActionButton?.setImageResource(R.drawable.ic_mic)
            }

            override fun onError(error: String?) {
                stopRecordingTimer()
                tvTime?.text = getString(R.string.empty_text)
                Utilities.toast(activity, error)
                floatingActionButton?.setImageResource(R.drawable.ic_mic)
            }
        })
    }

    private fun startRecordingTimer() {
        recordingTimerJob?.cancel()
        val startedAt = SystemClock.elapsedRealtime()
        recordingTimerJob = lifecycleScope.launch {
            while (isActive) {
                val elapsedSeconds = (SystemClock.elapsedRealtime() - startedAt) / 1000
                tvTime?.text = getString(R.string.recording_audio_elapsed, DateUtils.formatElapsedTime(elapsedSeconds))
                delay(1.seconds)
            }
        }
    }

    private fun stopRecordingTimer() {
        recordingTimerJob?.cancel()
        recordingTimerJob = null
    }

    private fun dispatchTakeVideoIntent() {
        if (requireContext().hasPermission(Manifest.permission.CAMERA)) {
            captureVideo()
        } else {
            requestCameraForVideoLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun captureVideo() {
        val takeVideoIntent = Intent(MediaStore.ACTION_VIDEO_CAPTURE)
        videoUri = createVideoFileUri()
        takeVideoIntent.putExtra(MediaStore.EXTRA_OUTPUT, videoUri)
        captureVideoLauncher.launch(videoUri)
    }

    private fun createVideoFileUri(): Uri? {
        val values = ContentValues()
        values.put(MediaStore.Video.Media.TITLE, "Video_" + UUID.randomUUID().toString())
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ole/video")
        }
        videoUri = requireActivity().contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        return videoUri
    }

    private fun takePhoto() {
        if (requireContext().hasPermission(Manifest.permission.CAMERA)) {
            capturePhoto()
        } else {
            requestCameraForPhotoLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun capturePhoto() {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.TITLE, "Photo_" + UUID.randomUUID().toString())
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ole/photo")
            }
        }
        photoURI = requireActivity().contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        photoURI?.let { captureImageLauncher.launch(it) }
    }

    private fun handleUri(uri: Uri?, requestCode: Int) {
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val path = when (requestCode) {
                REQUEST_CAPTURE_PICTURE, REQUEST_VIDEO_CAPTURE, REQUEST_FILE_SELECTION ->
                    withContext(dispatcherProvider.io) {
                        val destinationDir = if (type == 0) {
                            AddResourceActivity.newStagingDir(context)
                        } else {
                            File(FileUtils.getOlePath(context), "personals/${UUID.randomUUID()}").apply { mkdirs() }
                        }
                        FileUtils.resolveUriToPath(context, uri, destinationDir)
                    }
                else -> null
            }
            processResource(path)
        }
    }

    private fun processResource(path: String?) {
        if (!path.isNullOrEmpty()) {
            addResource(path)
        } else {
            Utilities.toast(activity, getString(R.string.invalid_resource_url))
        }
    }

    private fun addResource(path: String?) {
        if (type == 0) {
            val intent = Intent(activity, AddResourceActivity::class.java)
                .putExtra("resource_local_url", path)
                .putExtra("teamId", teamId)
            (parentFragment as? ResourcesFragment)?.addResourceLauncher?.launch(intent)
                ?: startActivity(intent)
        } else {
            viewLifecycleOwner.lifecycleScope.launch {
                val userModel = viewModel.currentUser() ?: return@launch
                showAlert(
                    requireContext(),
                    path,
                    userModel.id,
                    userModel.name,
                    viewModel,
                    viewLifecycleOwner
                ) {
                    parentFragmentManager.setFragmentResult("resource_added", Bundle())
                    dismiss()
                }
            }
        }
    }

    companion object {
        private const val KEY_PHOTO_URI = "photo_uri"
        private const val KEY_VIDEO_URI = "video_uri"
        const val REQUEST_VIDEO_CAPTURE = 1
        const val REQUEST_CAPTURE_PICTURE = 2
        const val REQUEST_FILE_SELECTION = 3
        private fun isAudioFile(path: String?): Boolean =
            path?.substringAfterLast('.', "")?.lowercase() in setOf("aac", "mp3", "m4a", "wav", "ogg")

        fun showAlert(
            context: Context,
            path: String?,
            userId: String?,
            userName: String?,
            viewModel: AddResourceViewModel,
            lifecycleOwner: LifecycleOwner,
            onDismiss: () -> Unit
        ) {
            val v = LayoutInflater.from(context).inflate(R.layout.alert_my_personal, null)
            val etTitle = v.findViewById<EditText>(R.id.et_title)
            val etDesc = v.findViewById<EditText>(R.id.et_description)
            MarkdownToolbar.attach(LayoutMarkdownToolbarBinding.bind(v.findViewById(R.id.markdown_toolbar)), etDesc)
            etTitle.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    etTitle.error = null
                } else {
                    val title = etTitle.text.toString().trim()
                    if (title.isNotEmpty()) {
                        viewModel.checkTitleExists(title, userId)
                    }
                }
            }
            val dialog = AlertDialog.Builder(context, R.style.AlertDialogTheme)
                .setTitle(R.string.enter_resource_detail)
                .setView(v)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(R.string.dismiss, null)
                .apply { if (isAudioFile(path)) setNeutralButton(R.string.play_recording, null) }
                .create()
            var player: MediaPlayer? = null

            dialog.setOnShowListener {
                val positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                positiveButton.setOnClickListener {
                    val title = etTitle.text.toString().trim { it <= ' ' }
                    if (title.isEmpty()) {
                        Utilities.toast(context, context.getString(R.string.title_is_required))
                        return@setOnClickListener
                    }
                    val desc = etDesc.text.toString().trim { it <= ' ' }
                    positiveButton.isEnabled = false
                    viewModel.saveResource(title, userId, userName, path, desc)
                }

                val job = lifecycleOwner.collectWhenStarted(viewModel.state) { state ->
                    when (state) {
                        is AddResourceState.TitleExists -> {
                            etTitle.error = context.getString(R.string.resource_title_already_exists)
                            positiveButton.isEnabled = true
                            viewModel.resetState()
                        }
                        is AddResourceState.Success -> {
                            Utilities.toast(context, context.getString(R.string.resource_saved_to_my_personal))
                            positiveButton.isEnabled = true
                            dialog.dismiss()
                            onDismiss.invoke()
                            viewModel.resetState()
                        }
                        is AddResourceState.Idle -> {
                            // Do nothing
                        }
                    }
                }

                dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.let { playButton ->
                    fun stopPlayback() {
                        player?.release()
                        player = null
                        playButton.setText(R.string.play_recording)
                    }
                    playButton.setOnClickListener {
                        if (player != null) {
                            stopPlayback()
                            return@setOnClickListener
                        }
                        val mediaPlayer = MediaPlayer()
                        player = mediaPlayer
                        try {
                            mediaPlayer.setDataSource(path)
                            mediaPlayer.setOnCompletionListener { stopPlayback() }
                            mediaPlayer.prepare()
                            mediaPlayer.start()
                            playButton.setText(R.string.stop_playback)
                        } catch (e: Exception) {
                            stopPlayback()
                            Utilities.toast(context, context.getString(R.string.unable_to_play_audio))
                        }
                    }
                }

                dialog.setOnDismissListener {
                    job.cancel()
                    player?.release()
                    player = null
                }
            }
            dialog.show()
        }
    }
}

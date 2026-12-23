package org.ole.planet.myplanet.ui.resources

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.view.MenuItem
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.google.android.material.slider.RangeSlider
import dagger.hilt.android.AndroidEntryPoint
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.ActivityMediaEditorBinding
import org.ole.planet.myplanet.services.media.MediaEditPlanner
import org.ole.planet.myplanet.services.media.MediaExporter
import org.ole.planet.myplanet.utils.EdgeToEdgeUtils
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.LocaleUtils
import org.ole.planet.myplanet.utils.Utilities.toast
import org.ole.planet.myplanet.utils.collectWhenStarted

@AndroidEntryPoint
@OptIn(UnstableApi::class)
class MediaEditorActivity : AppCompatActivity() {
    private val viewModel: MediaEditorViewModel by viewModels()
    private lateinit var binding: ActivityMediaEditorBinding
    private var player: ExoPlayer? = null
    private var playheadJob: Job? = null
    private var positionMs = 0L
    private var isClipShown = false
    private var isFormOnlyStep = false
    private val isPersonal get() = intent.getBooleanExtra(EXTRA_PERSONAL, false)

    private val formLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) setResult(RESULT_OK)
        if (result.resultCode == RESULT_OK || isFormOnlyStep) finish()
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleUtils.onAttach(base))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMediaEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setupEdgeToEdgeWithKeyboard(this, binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        positionMs = savedInstanceState?.getLong(KEY_POSITION) ?: 0L
        isFormOnlyStep = savedInstanceState?.getBoolean(KEY_FORM_ONLY) ?: false
        if (savedInstanceState == null) binding.etTitle.setText(intent.getStringExtra(EXTRA_TITLE))

        binding.btnPlay.setOnClickListener { togglePlayback() }
        binding.btnNext.setOnClickListener {
            player?.pause()
            if (isPersonal) saveToPersonals() else viewModel.export()
        }
        if (isPersonal) binding.btnNext.setText(R.string.save)
        binding.etTitle.doAfterTextChanged { binding.tlTitle.error = null }
        binding.btnCancel.setOnClickListener { finish() }
        binding.btnCancelExport.setOnClickListener { viewModel.cancelExport() }
        onBackPressedDispatcher.addCallback(this) {
            if (viewModel.uiState.value.exportProgress != null) viewModel.cancelExport() else finish()
        }
        collectWhenStarted(viewModel.uiState) { render(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_POSITION, positionMs)
        outState.putBoolean(KEY_FORM_ONLY, isFormOnlyStep)
    }

    private fun render(state: MediaEditorUiState) {
        state.outcome?.let {
            viewModel.outcomeHandled()
            handle(it)
        }
        val clip = state.clip
        binding.progressLoading.isVisible = clip == null
        binding.scrollEditor.isVisible = clip != null
        binding.layoutExport.isVisible = state.exportProgress != null
        binding.root.keepScreenOn = state.exportProgress != null
        state.exportProgress?.let {
            binding.progressExport.progress = it
            binding.tvExport.text = getString(R.string.media_editor_preparing, it)
        }
        clip ?: return
        if (!isClipShown) {
            isClipShown = true
            showClip(clip)
        }
        if (player == null) startPlayer(clip)
        binding.timeline.setBars(state.waveform)
        showPlan(clip)
    }

    private fun showClip(clip: MediaClip) {
        supportActionBar?.setTitle(if (clip.info.isVideo) R.string.media_editor_edit_video else R.string.media_editor_edit_audio)
        binding.playerView.isVisible = clip.info.isVideo
        binding.timeline.layoutParams.height = resources.getDimensionPixelSize(
            if (clip.info.isVideo) R.dimen.media_timeline_video_height else R.dimen.media_timeline_audio_height
        )

        binding.sliderTrim.isVisible = clip.canTrim
        val sidePadding = binding.sliderTrim.trackSidePadding
        binding.timeline.updatePadding(left = sidePadding, right = sidePadding)
        if (clip.canTrim) {
            binding.sliderTrim.apply {
                valueFrom = 0f
                valueTo = clip.timelineMs / 1000f
                stepSize = MediaEditPlanner.TRIM_STEP_MS / 1000f
                setValues(clip.plan.startMs / 1000f, MediaEditPlanner.timelineMs(clip.plan.endMs) / 1000f)
                setMinSeparationValue(MediaEditPlanner.TRIM_STEP_MS / 1000f)
                setLabelFormatter { formatTime((it * 1000).toLong().coerceAtMost(clip.info.durationMs)) }
                addOnChangeListener { slider, _, fromUser -> if (fromUser) onTrimChanged(slider) }
            }
        }

        binding.sliderQuality.isVisible = clip.qualities.size > 1
        if (clip.qualities.size > 1) {
            binding.sliderQuality.apply {
                valueFrom = 0f
                valueTo = clip.qualities.lastIndex.toFloat()
                stepSize = 1f
                value = clip.qualities.indexOf(clip.quality).toFloat()
                setLabelFormatter { qualityLabel(clip.info.isVideo, clip.qualities[it.toInt()]) }
                addOnChangeListener { _, value, fromUser -> if (fromUser) viewModel.setQuality(clip.qualities[value.toInt()]) }
            }
        }
    }

    private fun onTrimChanged(slider: RangeSlider) {
        val previousStart = viewModel.uiState.value.clip?.plan?.startMs ?: return
        val (start, end) = slider.values.map { (it * 1000).toLong() }
        viewModel.setTrim(start, end)
        if (start != previousStart || positionMs !in start..end) seekTo(start)
    }

    private fun showPlan(clip: MediaClip) {
        val plan = clip.plan
        binding.timeline.setKeptRange(plan.startMs.toFloat() / clip.timelineMs, plan.endMs.toFloat() / clip.timelineMs)
        binding.tvStart.text = formatTime(plan.startMs)
        binding.tvEnd.text = formatTime(plan.endMs)
        binding.tvKept.text = getString(R.string.media_editor_kept, formatTime(plan.endMs - plan.startMs))
        binding.tvQuality.text = getString(R.string.media_editor_quality, qualityLabel(clip.info.isVideo, clip.quality))
        binding.tvSize.text = getString(
            R.string.media_editor_estimated_size,
            FileUtils.formatSize(this, plan.estimatedBytes),
            FileUtils.formatSize(this, clip.info.sizeBytes)
        )
        showPosition()
    }

    private fun qualityLabel(isVideo: Boolean, quality: Int): String =
        getString(if (isVideo) R.string.media_editor_video_quality else R.string.media_editor_audio_quality, quality)

    private fun formatTime(ms: Long): String = DateUtils.formatElapsedTime(ms / 1000)

    private fun handle(outcome: MediaEditorOutcome) {
        when (outcome) {
            is MediaEditorOutcome.Ready -> openForm(outcome.path)
            is MediaEditorOutcome.NotEditable -> if (isPersonal) {
                setResult(RESULT_NOT_EDITABLE, Intent().putExtra(EXTRA_PATH, outcome.path))
                finish()
            } else if (!isFormOnlyStep) {
                isFormOnlyStep = true
                openForm(outcome.path)
            }
            MediaEditorOutcome.SavedToPersonals -> {
                toast(this, getString(R.string.resource_saved_to_my_personal))
                setResult(RESULT_OK)
                finish()
            }
            MediaEditorOutcome.TitleExists -> binding.tlTitle.error = getString(R.string.resource_title_already_exists)
            MediaEditorOutcome.NoSpace -> toast(this, getString(R.string.media_editor_no_space))
            MediaEditorOutcome.Failed -> toast(this, getString(R.string.media_editor_failed))
        }
    }

    private fun saveToPersonals() {
        val title = binding.etTitle.text.toString().trim()
        if (title.isEmpty()) {
            binding.tlTitle.error = getString(R.string.title_is_required)
            return
        }
        viewModel.saveToPersonals(title, binding.etDescription.text.toString().trim())
    }

    private fun openForm(path: String) {
        formLauncher.launch(
            Intent(this, AddResourceActivity::class.java)
                .putExtra("resource_local_url", path)
                .putExtra("teamId", intent.getStringExtra(EXTRA_TEAM_ID))
                .putExtra(AddResourceActivity.EXTRA_TITLE, binding.etTitle.text.toString().trim())
                .putExtra(AddResourceActivity.EXTRA_DESCRIPTION, binding.etDescription.text.toString().trim())
                .putExtra(AddResourceActivity.EXTRA_KEEP_FILE, true)
        )
    }

    private fun startPlayer(clip: MediaClip) {
        val attributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(if (clip.info.isVideo) C.AUDIO_CONTENT_TYPE_MOVIE else C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(MediaExporter.seekableSourceFactory(this))
            .setAudioAttributes(attributes, true)
            .build()
            .also {
                binding.playerView.player = it
                it.setMediaItem(MediaItem.fromUri(Uri.fromFile(clip.playableFile)), positionMs)
                it.addListener(playbackListener)
                it.prepare()
            }
    }

    private val playbackListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            binding.btnPlay.setIconResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            binding.btnPlay.setText(if (isPlaying) R.string.media_editor_pause else R.string.media_editor_play)
            playheadJob?.cancel()
            if (isPlaying) playheadJob = lifecycleScope.launch { followPlayback() }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) returnToStart()
        }
    }

    private suspend fun followPlayback() {
        while (true) {
            val current = player ?: return
            val endMs = viewModel.uiState.value.clip?.plan?.endMs ?: return
            positionMs = current.currentPosition
            if (positionMs >= endMs) {
                returnToStart()
                return
            }
            showPosition()
            delay(PLAYHEAD_INTERVAL)
        }
    }

    private fun returnToStart() {
        player?.pause()
        seekTo(viewModel.uiState.value.clip?.plan?.startMs ?: 0L)
    }

    private fun togglePlayback() {
        val current = player ?: return
        val plan = viewModel.uiState.value.clip?.plan ?: return
        if (current.isPlaying) {
            current.pause()
            return
        }
        if (positionMs !in plan.startMs until plan.endMs) seekTo(plan.startMs)
        current.play()
    }

    private fun seekTo(ms: Long) {
        positionMs = ms
        player?.seekTo(ms)
        showPosition()
    }

    private fun showPosition() {
        val clip = viewModel.uiState.value.clip ?: return
        binding.timeline.setPlayhead(positionMs.toFloat() / clip.timelineMs)
        binding.tvPosition.text = formatTime(positionMs)
    }

    override fun onStart() {
        super.onStart()
        viewModel.uiState.value.clip?.let { if (player == null) startPlayer(it) }
    }

    override fun onStop() {
        super.onStop()
        playheadJob?.cancel()
        binding.playerView.player = null
        player?.release()
        player = null
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) viewModel.deleteWorkFiles()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != android.R.id.home) return super.onOptionsItemSelected(item)
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    companion object {
        const val EXTRA_PATH = "media_editor_path"
        const val EXTRA_PERSONAL = "media_editor_personal"
        const val RESULT_NOT_EDITABLE = RESULT_FIRST_USER
        private const val EXTRA_TEAM_ID = "media_editor_team_id"
        private const val EXTRA_TITLE = "media_editor_title"
        private const val KEY_POSITION = "media_editor_position"
        private const val KEY_FORM_ONLY = "media_editor_form_only"
        private val PLAYHEAD_INTERVAL = 50.milliseconds

        fun intent(context: Context, path: String, teamId: String?, title: String?, isPersonal: Boolean = false): Intent =
            Intent(context, MediaEditorActivity::class.java)
                .putExtra(EXTRA_PATH, path)
                .putExtra(EXTRA_TEAM_ID, teamId)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_PERSONAL, isPersonal)
    }
}

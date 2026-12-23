package org.ole.planet.myplanet.ui.resources

import android.content.Context
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.model.MediaExportPlan
import org.ole.planet.myplanet.model.MediaSourceInfo
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.PersonalsRepository
import org.ole.planet.myplanet.repository.UserReadRepository
import org.ole.planet.myplanet.services.media.MediaEditPlanner
import org.ole.planet.myplanet.services.media.MediaExporter
import org.ole.planet.myplanet.services.media.MediaProbe
import org.ole.planet.myplanet.services.media.WaveformReader
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.FileUtils

data class MediaEditorUiState(
    val clip: MediaClip? = null,
    val waveform: List<Float> = emptyList(),
    val exportProgress: Int? = null,
    val outcome: MediaEditorOutcome? = null
)

data class MediaClip(val info: MediaSourceInfo, val playableFile: File, val qualities: List<Int>, val quality: Int, val plan: MediaExportPlan) {
    val timelineMs: Long get() = MediaEditPlanner.timelineMs(info.durationMs)
    val canTrim: Boolean get() = MediaEditPlanner.canTrim(info.durationMs)
}

sealed interface MediaEditorOutcome {
    data class NotEditable(val path: String) : MediaEditorOutcome
    data class Ready(val path: String) : MediaEditorOutcome
    data object SavedToPersonals : MediaEditorOutcome
    data object TitleExists : MediaEditorOutcome
    data object NoSpace : MediaEditorOutcome
    data object Failed : MediaEditorOutcome
}

@HiltViewModel
class MediaEditorViewModel @Inject constructor(
    private val savedState: SavedStateHandle, @ApplicationContext private val context: Context, private val probe: MediaProbe,
    private val waveformReader: WaveformReader, private val exporter: MediaExporter, private val personalsRepository: PersonalsRepository,
    private val userRepository: UserReadRepository, private val dispatcherProvider: DispatcherProvider
) : ViewModel() {
    private val source = File(savedState.get<String>(MediaEditorActivity.EXTRA_PATH).orEmpty())
    private val isPersonal = savedState.get<Boolean>(MediaEditorActivity.EXTRA_PERSONAL) == true
    private val workDir: File by lazy {
        File(savedState.get<String>(KEY_WORK_DIR) ?: AddResourceActivity.newStagingDir(context).absolutePath.also { savedState[KEY_WORK_DIR] = it }).apply { mkdirs() }
    }
    private var exportJob: Job? = null
    private var lastExport: Pair<MediaExportPlan, File>? = null

    private val _uiState = MutableStateFlow(MediaEditorUiState())
    val uiState: StateFlow<MediaEditorUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val playable = playableFile()
        val info = playable?.let { probe.read(it) }
        if (playable == null || info == null) {
            savedState[KEY_KEEP_SOURCE] = true
            _uiState.update { it.copy(outcome = MediaEditorOutcome.NotEditable(source.absolutePath)) }
            return
        }
        val qualities = MediaEditPlanner.qualities(info)
        val quality = savedState.get<Int>(KEY_QUALITY)?.takeIf { it in qualities } ?: MediaEditPlanner.defaultQuality(info)
        val startMs = savedState.get<Long>(KEY_START) ?: 0L
        val endMs = savedState.get<Long>(KEY_END) ?: info.durationMs
        val clip = MediaClip(info, playable, qualities, quality, MediaEditPlanner.plan(info, quality, startMs, endMs))
        _uiState.update { it.copy(clip = clip) }
        if (!info.isVideo) {
            val waveform = waveformReader.read(playable, clip.timelineMs, WAVEFORM_BARS) { partial ->
                _uiState.update { it.copy(waveform = partial) }
            }
            _uiState.update { it.copy(waveform = waveform) }
        }
    }

    private suspend fun playableFile(): File? {
        if (source.extension.lowercase(Locale.ROOT) != "aac") return source
        return try {
            val rewrapped = withContext(dispatcherProvider.io) { File(workDir, "playable.m4a") }
            exporter.rewrap(source, rewrapped)
            rewrapped
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not rewrap recording", e)
            null
        }
    }

    fun setTrim(startMs: Long, endMs: Long) {
        val clip = _uiState.value.clip ?: return
        val end = endMs.coerceAtMost(clip.info.durationMs)
        savedState[KEY_START] = startMs
        savedState[KEY_END] = end
        replan(clip, clip.quality, startMs, end)
    }

    fun setQuality(quality: Int) {
        val clip = _uiState.value.clip ?: return
        savedState[KEY_QUALITY] = quality
        replan(clip, quality, clip.plan.startMs, clip.plan.endMs)
    }

    private fun replan(clip: MediaClip, quality: Int, startMs: Long, endMs: Long) {
        val plan = MediaEditPlanner.plan(clip.info, quality, startMs, endMs)
        _uiState.update { it.copy(clip = clip.copy(quality = quality, plan = plan)) }
    }

    fun export() {
        val clip = _uiState.value.clip ?: return
        finishWith { encode(clip) }
    }

    fun saveToPersonals(title: String, description: String) {
        val clip = _uiState.value.clip ?: return
        finishWith {
            val user = userRepository.getUserModel()
            when {
                user == null -> MediaEditorOutcome.Failed
                personalsRepository.personalTitleExists(title, user.id) -> MediaEditorOutcome.TitleExists
                else -> when (val encoded = encode(clip)) {
                    is MediaEditorOutcome.Ready -> savePersonal(File(encoded.path), title, description, user)
                    else -> encoded
                }
            }
        }
    }

    private suspend fun savePersonal(file: File, title: String, description: String, user: UserEntity): MediaEditorOutcome {
        val isSource = file == source.absoluteFile
        val kept = if (isSource) file else withContext(dispatcherProvider.io) { file.copyTo(File(personalsDir(context), "${UUID.randomUUID()}/${file.name}")) }
        var isSaved = false
        try {
            personalsRepository.savePersonalResource(title, user.id, user.name, kept.absolutePath, description)
            isSaved = true
        } finally {
            if (!isSaved && !isSource) kept.parentFile?.deleteRecursively()
        }
        if (isSource) savedState[KEY_KEEP_SOURCE] = true
        return MediaEditorOutcome.SavedToPersonals
    }

    private fun finishWith(prepare: suspend () -> MediaEditorOutcome) {
        if (exportJob?.isActive == true) return
        exportJob = viewModelScope.launch {
            val outcome = try {
                prepare()
            } catch (e: CancellationException) {
                _uiState.update { it.copy(exportProgress = null) }
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Export failed", e)
                MediaEditorOutcome.Failed
            }
            _uiState.update { it.copy(exportProgress = null, outcome = outcome) }
        }
    }

    private suspend fun encode(clip: MediaClip): MediaEditorOutcome {
        if (clip.plan.keepsOriginal) return MediaEditorOutcome.Ready(source.absolutePath)
        val previous = lastExport
        val output = withContext(dispatcherProvider.io) {
            if (previous != null && previous.first == clip.plan && previous.second.exists()) return@withContext null
            val folder = File(workDir, "export").apply { mkdirs() }
            File(folder, source.nameWithoutExtension + if (clip.info.isVideo) ".mp4" else ".m4a").apply { delete() }
        } ?: return MediaEditorOutcome.Ready(previous?.second?.absolutePath.orEmpty())
        val freeBytes = withContext(dispatcherProvider.io) { workDir.usableSpace }
        if (freeBytes < clip.plan.estimatedBytes * SPACE_MARGIN) return MediaEditorOutcome.NoSpace
        lastExport = null
        _uiState.update { it.copy(exportProgress = 0) }
        exporter.export(clip.playableFile, output, clip.plan) { percent ->
            _uiState.update { it.copy(exportProgress = percent) }
        }
        lastExport = clip.plan to output
        return MediaEditorOutcome.Ready(output.absolutePath)
    }

    fun cancelExport() {
        exportJob?.cancel()
    }

    fun outcomeHandled() {
        _uiState.update { it.copy(outcome = null) }
    }

    fun deleteWorkFiles() {
        exportJob?.cancel()
        savedState.get<String>(KEY_WORK_DIR)?.let { File(it).deleteRecursively() }
        AddResourceActivity.stagedRootOf(context, source.absolutePath)?.deleteRecursively()
        if (isPersonal && savedState.get<Boolean>(KEY_KEEP_SOURCE) != true) {
            source.absoluteFile.parentFile?.takeIf { it.parentFile == personalsDir(context).absoluteFile }?.deleteRecursively()
        }
    }

    companion object {
        private const val TAG = "MediaEditorViewModel"
        private const val KEY_WORK_DIR = "media_editor_work_dir"
        private const val KEY_KEEP_SOURCE = "media_editor_keep_source"
        private const val KEY_START = "media_editor_start"
        private const val KEY_END = "media_editor_end"
        private const val KEY_QUALITY = "media_editor_quality"
        private const val WAVEFORM_BARS = 120
        private const val SPACE_MARGIN = 2.2

        fun personalsDir(context: Context): File = File(FileUtils.getOlePath(context), "personals")
    }
}

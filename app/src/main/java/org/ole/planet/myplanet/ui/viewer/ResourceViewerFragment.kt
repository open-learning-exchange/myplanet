package org.ole.planet.myplanet.ui.viewer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.AudioManager
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.TextUtils
import android.util.Log
import android.util.Rational
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.registerReceiver
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnLayout
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.PlayerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.util.regex.Pattern
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseBindingFragment
import org.ole.planet.myplanet.callback.OnAudioRecordListener
import org.ole.planet.myplanet.data.auth.AuthSessionUpdater
import org.ole.planet.myplanet.databinding.FragmentResourceViewerBinding
import org.ole.planet.myplanet.model.MyLibrary
import org.ole.planet.myplanet.services.AudioRecorder
import org.ole.planet.myplanet.services.ResourceStreamCache
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.IntentUtils
import org.ole.planet.myplanet.utils.MarkdownUtils
import org.ole.planet.myplanet.utils.NotificationUtils
import org.ole.planet.myplanet.utils.TTSManager
import org.ole.planet.myplanet.utils.UrlUtils
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.computePdfRenderSize

@AndroidEntryPoint
class ResourceViewerFragment : BaseBindingFragment<FragmentResourceViewerBinding>(FragmentResourceViewerBinding::inflate), AuthSessionUpdater.AuthCallback {

    enum class ResourceType {
        VIDEO, AUDIO, PDF, IMAGE, TEXT, MARKDOWN, CSV, UNKNOWN
    }

    private var resourceId: String? = null
    private var filePath: String? = null
    private var title: String? = null
    private var type: ResourceType = ResourceType.UNKNOWN
    private var isOnline: Boolean = false
    private var isFullPath: Boolean = false
    private var auth: String = ""

    private var exoPlayer: ExoPlayer? = null
    private var streamingHttpDataSourceFactory: DefaultHttpDataSource.Factory? = null
    private var videoLoadingOverlay: View? = null
    private var videoLoadingText: TextView? = null
    private var videoTopBar: View? = null
    private var videoPlayerView: PlayerView? = null
    private var noisyReceiverRegistered = false
    private lateinit var audioRecorder: AudioRecorder
    private lateinit var library: MyLibrary
    private var pdfText: String? = null
    private var pdfTextJob: Job? = null
    private var externalFilesDir: File? = null
    private val viewModel: ResourceViewerViewModel by viewModels()
    @Inject lateinit var dispatcherProvider: DispatcherProvider
    @Inject lateinit var ttsManager: TTSManager
    @Inject lateinit var resourceStreamCache: ResourceStreamCache
    private var authSessionUpdater: AuthSessionUpdater? = null
    private var isResourceFinished: Boolean = false
    fun isResourceFinished(): Boolean = isResourceFinished

    private val audioRecordListener = object : OnAudioRecordListener {
        override fun onRecordStarted() {
            Utilities.toast(requireContext(), getString(R.string.recording_started))
            NotificationUtils.create(requireContext(), R.drawable.ic_mic, "Recording Audio", getString(R.string.ole_is_recording_audio))
            binding.fabRecord.setImageResource(R.drawable.ic_stop)
        }

        override fun onRecordStopped(outputFile: String?) {
            Utilities.toast(requireContext(), getString(R.string.recording_stopped))
            NotificationUtils.cancel(requireContext(), NotificationUtils.RECORDING_NOTIFICATION_ID)
            if (::library.isInitialized) {
                viewModel.saveTranslationAudioPath(library.id, outputFile)
            }
            binding.fabRecord.setImageResource(R.drawable.ic_mic)
        }

        override fun onError(error: String?) {
            Utilities.toast(requireContext(), getString(R.string.recording_error, error.orEmpty()))
            NotificationUtils.cancel(requireContext(), NotificationUtils.RECORDING_NOTIFICATION_ID)
            binding.fabRecord.setImageResource(R.drawable.ic_mic)
        }
    }

    private val audioBecomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                exoPlayer?.pause()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            resourceId = it.getString(ARG_RESOURCE_ID)
            filePath = it.getString(ARG_FILE_PATH)
            title = it.getString(ARG_TITLE)
            type = ResourceType.valueOf(it.getString(ARG_TYPE) ?: ResourceType.UNKNOWN.name)
            isOnline = it.getBoolean(ARG_IS_ONLINE, false)
            isFullPath = it.getBoolean(ARG_IS_FULL_PATH, false)
            auth = it.getString(ARG_AUTH) ?: ""
        }
        audioRecorder = AudioRecorder().setAudioRecordListener(audioRecordListener)
        audioRecorder.setCaller(this, requireContext())
    }

    private var lastSavedPositionMs: Long = -1L

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        if (type == ResourceType.VIDEO || type == ResourceType.AUDIO) {
            setupPlaybackSpeedMenu()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            externalFilesDir = viewModel.getExternalFilesDir()
            resourceId?.let {
                library = viewModel.getLibraryItemById(it) ?: return@launch
            }
            setupViewer()
        }
    }

    private suspend fun setupViewer() {
        when (type) {
            ResourceType.VIDEO -> setupVideoViewer()
            ResourceType.AUDIO -> setupAudioViewer()
            ResourceType.PDF -> setupPdfViewer()
            ResourceType.IMAGE -> setupImageViewer()
            ResourceType.TEXT, ResourceType.MARKDOWN, ResourceType.CSV -> setupTextViewer()
            else -> Utilities.toast(requireContext(), getString(R.string.unsupported_file_type))
        }
    }

    private fun getMediaKey(): String = resourceId ?: filePath.orEmpty()

    private fun saveCurrentPlaybackProgress() {
        val player = exoPlayer ?: return
        val mediaKey = getMediaKey()
        if (mediaKey.isEmpty()) return
        val currentPos = player.currentPosition
        val duration = player.duration
        val effectivePosition = ResourceViewerViewModel.calculateEffectivePlaybackPosition(currentPos, duration)
        if (lastSavedPositionMs == -1L || abs(effectivePosition - lastSavedPositionMs) >= 2000L || effectivePosition == 0L) {
            lastSavedPositionMs = effectivePosition
            viewModel.savePlaybackProgress(mediaKey, effectivePosition)
        }
    }

    private fun setupPlaybackSpeedMenu() {
        val menuHost: MenuHost = requireActivity()
        menuHost.addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                val speedTitle = getString(R.string.playback_speed_format, viewModel.getPlaybackSpeed().toString())
                menu.add(Menu.NONE, R.id.action_playback_speed, Menu.NONE, speedTitle).apply {
                    setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                }
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                if (menuItem.itemId == R.id.action_playback_speed) {
                    showPlaybackSpeedDialog()
                    return true
                }
                return false
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    private fun showPlaybackSpeedDialog() {
        val speedValues = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val speedOptions = speedValues
            .map { getString(R.string.playback_speed_format, it.toString()) }
            .toTypedArray()
        val currentSpeed = viewModel.getPlaybackSpeed()
        var selectedIndex = speedValues.indexOfFirst { abs(it - currentSpeed) < 0.05f }
        if (selectedIndex == -1) selectedIndex = 1

        var pending = selectedIndex
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.playback_speed)
            .setSingleChoiceItems(speedOptions, selectedIndex) { _, which ->
                pending = which
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val chosenSpeed = speedValues[pending]
                viewModel.savePlaybackSpeed(chosenSpeed)
                exoPlayer?.setPlaybackSpeed(chosenSpeed)
                requireActivity().invalidateOptionsMenu()
            }
            .show()
    }

    private fun showVideoLoading(statusText: String) {
        videoLoadingOverlay?.visibility = View.VISIBLE
        videoLoadingText?.text = statusText
        updateVideoTopBar()
    }

    private fun hideVideoLoading() {
        videoLoadingOverlay?.visibility = View.GONE
        updateVideoTopBar()
    }

    @OptIn(UnstableApi::class)
    private fun setupVideoChrome() {
        requireActivity().window.decorView.setBackgroundColor(Color.BLACK)
        hideSystemBars()

        videoTopBar = binding.root.findViewById(R.id.video_top_bar)
        binding.root.findViewById<TextView>(R.id.video_title).text = title?.takeIf { it.isNotBlank() }
            ?: (if (::library.isInitialized) library.title?.takeIf { it.isNotBlank() } else null)
            ?: FileUtils.nameWithoutExtension(filePath)
        binding.root.findViewById<View>(R.id.video_close).setOnClickListener {
            requireActivity().onBackPressedDispatcher.onBackPressed()
        }
        videoPlayerView = binding.root.findViewById<PlayerView>(R.id.video_player).apply {
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { updateVideoTopBar() })
        }
        updateVideoTopBar()
    }

    @OptIn(UnstableApi::class)
    private fun updateVideoTopBar() {
        val topBar = videoTopBar ?: return
        val inPip = activity?.isInPictureInPictureMode == true
        val loading = videoLoadingOverlay?.visibility == View.VISIBLE
        val controlsShown = videoPlayerView?.isControllerFullyVisible == true
        topBar.visibility = if (!inPip && (loading || controlsShown)) View.VISIBLE else View.GONE
    }

    private fun hideSystemBars() {
        val window = activity?.window ?: return
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onResume() {
        super.onResume()
        if (type == ResourceType.VIDEO && videoTopBar != null) hideSystemBars()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        Log.d("PIP_DEBUG", "pipChanged pip=$isInPictureInPictureMode playing=${exoPlayer?.isPlaying}")
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        updateVideoTopBar()
    }

    private fun navigateBackWithError(message: String) {
        view?.post {
            if (!isAdded) return@post
            hideVideoLoading()
            val titleRes = if (type == ResourceType.AUDIO) R.string.unable_to_play_audio else R.string.unable_to_play_video
            AlertDialog.Builder(requireContext())
                .setTitle(getString(titleRes))
                .setMessage(message)
                .setPositiveButton(getString(R.string.go_back)) { _, _ -> requireActivity().finish() }
                .setCancelable(false)
                .show()
        }
    }

    private suspend fun startOnlineStreaming() {
        if (!::library.isInitialized) {
            navigateBackWithError(getString(R.string.video_unavailable))
            return
        }
        showVideoLoading(getString(R.string.video_loading_checking_server))
        viewModel.ensureServerUrlUpdated()
        filePath = UrlUtils.getUrl(library)
        showVideoLoading(getString(R.string.video_loading_connecting))
        authSessionUpdater = viewModel.getAuthSessionUpdater(this)
    }

    private suspend fun setupVideoViewer() {
        binding.stubVideo.visibility = View.VISIBLE
        videoLoadingOverlay = binding.root.findViewById(R.id.video_loading_overlay)
        videoLoadingText = binding.root.findViewById(R.id.video_loading_text)
        setupVideoChrome()

        if (isOnline) {
            showVideoLoading(getString(R.string.video_loading_checking_server))
            viewModel.ensureServerUrlUpdated()
            if (::library.isInitialized) {
                filePath = UrlUtils.getUrl(library)
            }
            showVideoLoading(getString(R.string.video_loading_connecting))
            authSessionUpdater = viewModel.getAuthSessionUpdater(this)
        } else {
            val resolvedPath = filePath?.let { resolveVideoPath(it) }
            val localFile = resolvedPath?.let { File(it) }

            when {
                localFile != null && localFile.exists() -> {
                    showVideoLoading(getString(R.string.video_loading_local))
                    prepareVideoPlayer(resolvedPath)
                }
                else -> {
                    startOnlineStreaming()
                }
            }
        }

        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        registerReceiver(requireContext(), audioBecomingNoisyReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        noisyReceiverRegistered = true
    }

    private fun resolveVideoPath(relativePath: String): String {
        if (isFullPath) return relativePath
        return File(requireContext().getExternalFilesDir(null), "ole/$relativePath").absolutePath
    }

    @OptIn(UnstableApi::class)
    private fun prepareVideoPlayer(resolvedPath: String) {
        val uri = File(resolvedPath).toUri()
        val dataSpec = DataSpec(uri)
        val fileDataSource = FileDataSource()
        try {
            fileDataSource.open(dataSpec)
        } catch (_: FileDataSource.FileDataSourceException) {
            navigateBackWithError(getString(R.string.video_playback_error))
            return
        }
        val factory = DataSource.Factory { fileDataSource }
        val fileUri = fileDataSource.uri
        if (fileUri == null) {
            navigateBackWithError(getString(R.string.video_playback_error))
            return
        }

        exoPlayer?.release()
        exoPlayer = null
        exoPlayer = createExoPlayer()

        val playerView = binding.root.findViewById<PlayerView>(R.id.video_player)
        playerView.player = exoPlayer
        setupDragToPipGesture(playerView)

        val audioSource = ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(fileUri))
        exoPlayer?.apply {
            setPlaybackSpeed(viewModel.getPlaybackSpeed())
            setMediaSource(audioSource)
            prepare()
            val savedProgress = viewModel.getPlaybackProgress(getMediaKey())
            if (savedProgress > 0L) {
                seekTo(savedProgress)
            }
            playWhenReady = true
        }
    }

    @OptIn(UnstableApi::class)
    private fun streamMediaFromUrl(mediaUrl: String, authCookie: String) {
        val uri = mediaUrl.toUri()
        val requestProperties = hashMapOf("Cookie" to authCookie)
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("ExoPlayer")
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(requestProperties)
        streamingHttpDataSourceFactory = httpDataSourceFactory

        val mediaSource: MediaSource = ProgressiveMediaSource.Factory(resourceStreamCache.wrap(httpDataSourceFactory))
            .createMediaSource(MediaItem.fromUri(uri))

        exoPlayer?.release()
        exoPlayer = null
        exoPlayer = createExoPlayer()

        val playerViewId = if (type == ResourceType.AUDIO) R.id.audio_player_view else R.id.video_player
        val playerView = binding.root.findViewById<PlayerView>(playerViewId)
        playerView.player = exoPlayer
        if (type == ResourceType.VIDEO) {
            setupDragToPipGesture(playerView)
        }
        exoPlayer?.apply {
            setPlaybackSpeed(viewModel.getPlaybackSpeed())
            setMediaSource(mediaSource)
            prepare()
            val savedProgress = viewModel.getPlaybackProgress(getMediaKey())
            if (savedProgress > 0L) {
                seekTo(savedProgress)
            }
            playWhenReady = true
        }
    }

    @OptIn(UnstableApi::class)
    private fun createExoPlayer(): ExoPlayer {
        val trackSelector = DefaultTrackSelector(requireContext())
        val player = ExoPlayer.Builder(requireContext())
            .setTrackSelector(trackSelector)
            .setLoadControl(DefaultLoadControl())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val messageRes = if (type == ResourceType.AUDIO) R.string.audio_playback_error else R.string.video_playback_error
                navigateBackWithError(getString(messageRes))
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying && player.playbackState != Player.STATE_BUFFERING) {
                    saveCurrentPlaybackProgress()
                }
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> showVideoLoading(getString(R.string.video_loading_buffering))
                    Player.STATE_READY -> hideVideoLoading()
                    Player.STATE_ENDED -> {
                        isResourceFinished = true
                        lastSavedPositionMs = 0L
                        viewModel.savePlaybackProgress(getMediaKey(), 0L)
                        saveStreamedMediaForOffline()
                    }
                    else -> {}
                }
            }
        })
        return player
    }

    private suspend fun setupAudioViewer() {
        binding.stubAudio.visibility = View.VISIBLE
        val trackTitle = binding.root.findViewById<TextView>(R.id.trackTitle)
        val artistName = binding.root.findViewById<TextView>(R.id.artistName)
        val backgroundImage = binding.root.findViewById<ImageView>(R.id.backgroundImage)
        val playerView = binding.root.findViewById<PlayerView>(R.id.audio_player_view)
        binding.root.findViewById<View>(R.id.audio_close).setOnClickListener {
            requireActivity().onBackPressedDispatcher.onBackPressed()
        }

        val libraryOrNull = if (::library.isInitialized) library else null
        trackTitle.text = title?.takeIf { it.isNotBlank() }
            ?: libraryOrNull?.title?.takeIf { it.isNotBlank() }
            ?: FileUtils.nameWithoutExtension(filePath)
        val author = libraryOrNull?.author?.takeIf { it.isNotBlank() }
        artistName.text = author
        artistName.visibility = if (author != null) View.VISIBLE else View.GONE

        val isDarkMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val bgRes = if (isDarkMode) R.drawable.bg_player_dark else R.drawable.bg_player_white
        Glide.with(this).load(bgRes).into(backgroundImage)

        if (isOnline) {
            viewModel.ensureServerUrlUpdated()
            if (::library.isInitialized) {
                filePath = UrlUtils.getUrl(library)
            }
            authSessionUpdater = viewModel.getAuthSessionUpdater(this)
        } else {
            initializeAudioPlayer(playerView)
        }
    }

    @OptIn(UnstableApi::class)
    private fun initializeAudioPlayer(playerView: PlayerView) {
        val fullPath = resolveAudioPath(filePath)
        exoPlayer?.release()
        exoPlayer = null
        exoPlayer = createExoPlayer().also { player ->
            playerView.player = player
            player.setPlaybackSpeed(viewModel.getPlaybackSpeed())
            player.setMediaItem(MediaItem.fromUri(fullPath))
            player.prepare()
            val savedProgress = viewModel.getPlaybackProgress(getMediaKey())
            if (savedProgress > 0L) {
                player.seekTo(savedProgress)
            }
            player.playWhenReady = true
        }
    }

    private fun resolveAudioPath(originalPath: String?): String {
        if (isFullPath) return originalPath ?: ""
        val resolved = File(externalFilesDir, "ole/$originalPath")
        if (resolved.exists() || originalPath == null) return resolved.absolutePath
        val matcher = UUID_PATTERN.matcher(originalPath)
        return if (matcher.find()) {
            File(externalFilesDir, "ole/${originalPath.substring(matcher.end())}").absolutePath
        } else {
            resolved.absolutePath
        }
    }

    private fun setupPdfViewer() {
        binding.stubPdf.visibility = View.VISIBLE
        binding.fabMenu.visibility = View.VISIBLE
        val pdfFileName = binding.root.findViewById<TextView>(R.id.pdfFileName)
        pdfFileName.text = title

        renderPdf()
        setupPdfFabActions()
    }

    private fun localFile(): File? =
        if (isFullPath) filePath?.let { File(it) } else File(externalFilesDir, "ole/$filePath")

    private fun showPdfPlaceholder(messageRes: Int) {
        binding.root.findViewById<TextView>(R.id.pdfPlaceholder)?.setText(messageRes)
    }

    private fun renderPdf() {
        val file = localFile()
        if (file == null || !file.exists()) {
            showPdfPlaceholder(R.string.resource_not_found_message)
            return
        }

        binding.root.doOnLayout { view ->
            val targetW = view.width
            viewLifecycleOwner.lifecycleScope.launch {
                val bitmap = withContext(dispatcherProvider.io) {
                    try {
                        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fileDescriptor ->
                            PdfRenderer(fileDescriptor).use { pdfRenderer ->
                                pdfRenderer.openPage(0).use { page ->
                                    val (renderW, renderH) = computePdfRenderSize(page.width, page.height, targetW)
                                    val bmp = createBitmap(renderW, renderH)
                                    bmp.eraseColor(Color.WHITE)
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    bmp
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to render PDF page", e)
                        null
                    }
                }

                if (!isAdded) return@launch
                if (bitmap == null) {
                    showPdfPlaceholder(R.string.unable_to_open_resource)
                } else {
                    isResourceFinished = true
                    val pdfPlaceholder = binding.root.findViewById<TextView>(R.id.pdfPlaceholder)
                    pdfPlaceholder.visibility = View.GONE
                    val parent = pdfPlaceholder.parent as ViewGroup
                    val imageView = ImageView(requireContext())
                    imageView.setImageBitmap(bitmap)
                    imageView.scaleType = ImageView.ScaleType.FIT_CENTER
                    parent.addView(imageView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
                    (imageView.layoutParams as LinearLayout.LayoutParams).weight = 1f
                }
            }
        }
    }

    private suspend fun loadPdfText(): String {
        pdfText?.let { return it }
        val file = localFile()
        if (file == null || !file.exists()) {
            pdfText = ""
            return ""
        }
        val extracted = viewModel.extractPdfText(file)
        pdfText = extracted
        return extracted
    }

    private fun setupPdfFabActions() {
        binding.fabRecord.setOnClickListener { audioRecorder.onRecordClicked() }
        binding.fabPlay.setOnClickListener {
            if (::library.isInitialized && !TextUtils.isEmpty(library.translationAudioPath)) {
                IntentUtils.openAudioFile(requireActivity(), library.translationAudioPath)
            }
        }
        binding.fabReadAloud.setOnClickListener {
            if (ttsManager.isSpeaking) {
                ttsManager.stop()
            } else if (pdfTextJob?.isActive == true) {
                return@setOnClickListener
            } else {
                if (pdfText == null) {
                    Utilities.toast(requireContext(), getString(R.string.pdf_extracting_text))
                }
                pdfTextJob = viewLifecycleOwner.lifecycleScope.launch {
                    val text = loadPdfText()
                    if (!viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                    if (text.isBlank()) {
                        Utilities.toast(requireContext(), getString(R.string.pdf_no_text_layer))
                        return@launch
                    }
                    ttsManager.speak(text)
                }
            }
        }
    }

    private fun setupImageViewer() {
        binding.stubImage.visibility = View.VISIBLE
        val imageToolbar = binding.root.findViewById<Toolbar>(R.id.imageToolbar)
        val imageViewer = binding.root.findViewById<ImageView>(R.id.imageViewer)
        imageToolbar.title = title
        imageToolbar.setNavigationOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }

        isResourceFinished = true

        val imageFile = if (isFullPath) filePath?.let { File(it) }
                        else File(externalFilesDir, "ole/$filePath")
        Glide.with(this)
            .load(imageFile)
            .diskCacheStrategy(DiskCacheStrategy.ALL)
            .placeholder(R.drawable.ole_logo)
            .into(imageViewer)
    }

    private suspend fun setupTextViewer() {
        binding.stubText.visibility = View.VISIBLE
        val textFileTitle = binding.root.findViewById<TextView>(R.id.textFileTitle)
        val textContent = binding.root.findViewById<TextView>(R.id.textContent)
        textFileTitle.text = title
        isResourceFinished = true

        val file = localFile() ?: return
        if (!file.exists()) return

        val (text, truncated) = withContext(dispatcherProvider.io) {
            val buf = CharArray(MAX_TEXT_VIEWER_CHARS + 1)
            var n = 0
            file.bufferedReader().use { r ->
                while (n < buf.size) {
                    val read = r.read(buf, n, buf.size - n)
                    if (read == -1) break
                    n += read
                }
            }
            val isTruncated = n > MAX_TEXT_VIEWER_CHARS
            val content = String(buf, 0, minOf(n, MAX_TEXT_VIEWER_CHARS))
            content to isTruncated
        }

        if (!isAdded) return

        if (type == ResourceType.MARKDOWN) {
            val ctx = textContent.context
            val spanned = withContext(dispatcherProvider.default) {
                MarkdownUtils.parseMarkdown(ctx, text)
            }
            if (!isAdded) return
            MarkdownUtils.setParsedMarkdown(textContent, spanned)
        } else {
            textContent.text = text
        }
        if (truncated) {
            Utilities.toast(requireContext(), getString(R.string.text_content_truncated))
        }
        setupTextReadAloud(text)
    }

    private fun setupTextReadAloud(text: String) {
        binding.fabRecord.visibility = View.GONE
        binding.fabPlay.visibility = View.GONE
        binding.fabMenu.visibility = View.VISIBLE
        binding.fabReadAloud.setOnClickListener {
            if (ttsManager.isSpeaking) {
                ttsManager.stop()
                return@setOnClickListener
            }
            viewLifecycleOwner.lifecycleScope.launch {
                val speech = withContext(dispatcherProvider.default) {
                    when (type) {
                        ResourceType.MARKDOWN -> TTSManager.stripMarkdown(text)
                        ResourceType.CSV -> runCatching { TTSManager.formatCsvTextForSpeech(text) }.getOrDefault("")
                        else -> text
                    }
                }
                if (speech.isBlank()) {
                    Utilities.toast(requireContext(), getString(R.string.tts_not_available))
                } else {
                    ttsManager.speak(speech)
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    override fun setAuthSession(responseHeader: Map<String, List<String>>) {
        val cookieHeader = responseHeader["Set-Cookie"]?.get(0)
        val headerAuth = cookieHeader?.split(";") ?: run {
            return
        }
        auth = headerAuth[0]
        viewLifecycleOwner.lifecycleScope.launch {
            val url = filePath ?: run {
                return@launch
            }
            if (exoPlayer == null) {
                resourceStreamCache.warmUp()
                streamMediaFromUrl(url, auth)
            } else {
                streamingHttpDataSourceFactory?.setDefaultRequestProperties(hashMapOf("Cookie" to auth))
            }
        }
    }

    override fun onError(s: String) {
        val messageRes = if (type == ResourceType.AUDIO) R.string.audio_unavailable else R.string.video_unavailable
        navigateBackWithError(getString(messageRes))
    }

    private fun setupDragToPipGesture(playerView: PlayerView) {
        val density = resources.displayMetrics.density
        val slopPx = DRAG_SLOP_DP * density
        val thresholdPx = DRAG_THRESHOLD_DP * density
        var startX = 0f
        var startY = 0f
        var isDragging = false

        playerView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    isDragging = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaY = event.rawY - startY
                    val deltaX = event.rawX - startX
                    if (!isDragging && deltaY > slopPx && deltaY > abs(deltaX)) {
                        isDragging = true
                    }
                    isDragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = isDragging
                    val deltaY = event.rawY - startY
                    isDragging = false
                    if (wasDragging && deltaY > thresholdPx) {
                        (activity as? ResourceViewerActivity)?.tryEnterPictureInPicture()
                    }
                    if (!wasDragging && event.actionMasked == MotionEvent.ACTION_UP) {
                        view.performClick()
                        true
                    } else {
                        wasDragging
                    }
                }
                else -> false
            }
        }
    }

    private fun saveStreamedMediaForOffline() {
        val url = filePath ?: return
        if (streamingHttpDataSourceFactory == null || !isOnline) return
        viewModel.saveStreamedResource(url, auth)
    }

    fun isPlayingVideo(): Boolean = type == ResourceType.VIDEO && exoPlayer?.isPlaying == true

    fun getVideoAspectRatio(): Rational? {
        val videoSize = exoPlayer?.videoSize ?: return null
        val width = videoSize.width
        val height = videoSize.height
        if (width <= 0 || height <= 0) return null
        val ratio = (width.toDouble() / height.toDouble()).coerceIn(MIN_PIP_ASPECT_RATIO, MAX_PIP_ASPECT_RATIO)
        return Rational((ratio * PIP_ASPECT_RATIO_DENOMINATOR).toInt(), PIP_ASPECT_RATIO_DENOMINATOR)
    }

    override fun onPause() {
        Log.d("PIP_DEBUG", "onPause pip=${activity?.isInPictureInPictureMode} playing=${exoPlayer?.isPlaying}")
        super.onPause()
        saveCurrentPlaybackProgress()
        if (activity?.isInPictureInPictureMode != true) {
            exoPlayer?.pause()
        }
        pdfTextJob?.cancel()
        ttsManager.stop()
    }

    override fun onStop() {
        super.onStop()
        exoPlayer?.pause()
        Log.d("PIP_DEBUG", "onStop pip=${activity?.isInPictureInPictureMode} playing=${exoPlayer?.isPlaying}")
    }

    override fun onDestroyView() {
        Log.d("PIP_DEBUG", "onDestroyView playing=${exoPlayer?.isPlaying}")
        if (::audioRecorder.isInitialized && audioRecorder.isRecording()) {
            audioRecorder.stopRecording()
        }
        saveCurrentPlaybackProgress()
        authSessionUpdater?.stop()
        exoPlayer?.release()
        exoPlayer = null
        if (activity?.isChangingConfigurations != true) {
            saveStreamedMediaForOffline()
        }
        streamingHttpDataSourceFactory = null
        videoTopBar = null
        videoPlayerView = null
        if (noisyReceiverRegistered) {
            requireContext().unregisterReceiver(audioBecomingNoisyReceiver)
            noisyReceiverRegistered = false
        }
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "ResourceViewerFragment"
        private val UUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/")
        private const val MIN_PIP_ASPECT_RATIO = 1.0 / 2.39
        private const val MAX_PIP_ASPECT_RATIO = 2.39 / 1.0
        private const val PIP_ASPECT_RATIO_DENOMINATOR = 1000
        private const val DRAG_SLOP_DP = 24f
        private const val DRAG_THRESHOLD_DP = 150f
        private const val MAX_TEXT_VIEWER_CHARS = 500_000
        private const val ARG_RESOURCE_ID = "resourceId"
        private const val ARG_FILE_PATH = "filePath"
        private const val ARG_TITLE = "title"
        private const val ARG_TYPE = "type"
        private const val ARG_IS_ONLINE = "isOnline"
        private const val ARG_IS_FULL_PATH = "isFullPath"
        private const val ARG_AUTH = "auth"

        fun newInstance(resourceId: String?, filePath: String?, title: String?, type: ResourceType, isOnline: Boolean = false, auth: String = "", isFullPath: Boolean = false): ResourceViewerFragment {
            return ResourceViewerFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_RESOURCE_ID, resourceId)
                    putString(ARG_FILE_PATH, filePath)
                    putString(ARG_TITLE, title)
                    putString(ARG_TYPE, type.name)
                    putBoolean(ARG_IS_ONLINE, isOnline)
                    putBoolean(ARG_IS_FULL_PATH, isFullPath)
                    putString(ARG_AUTH, auth)
                }
            }
        }
    }
}

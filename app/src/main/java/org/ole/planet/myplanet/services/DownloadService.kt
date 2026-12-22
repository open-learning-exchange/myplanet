package org.ole.planet.myplanet.services

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.AndroidEntryPoint
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.ResponseBody
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.di.ApplicationScope
import org.ole.planet.myplanet.di.DownloadPreferences
import org.ole.planet.myplanet.di.getBroadcastService
import org.ole.planet.myplanet.model.Download
import org.ole.planet.myplanet.model.DownloadResult
import org.ole.planet.myplanet.repository.DownloadRepository
import org.ole.planet.myplanet.repository.ResourcesRepository
import org.ole.planet.myplanet.utils.DownloadUtils
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.FileUtils.availableExternalMemorySize
import org.ole.planet.myplanet.utils.FileUtils.externalMemoryAvailable
import org.ole.planet.myplanet.utils.FileUtils.getFileNameFromUrl
import org.ole.planet.myplanet.utils.UrlUtils

@AndroidEntryPoint
class DownloadService : Service() {
    @Inject
    lateinit var downloadRepository: DownloadRepository

    @Inject
    lateinit var resourcesRepository: ResourcesRepository

    @Inject
    lateinit var fallbackUrlResolver: FallbackUrlResolver

    @Inject
    lateinit var storageNotifier: StorageNotifier

    private var data = ByteArray(BUFFER_SIZE)
    private var outputFile: File? = null
    private var notificationBuilder: NotificationCompat.Builder? = null
    private var notificationManager: NotificationManager? = null
    private var totalFileSize = 0

    @Inject
    @DownloadPreferences
    lateinit var preferencesProvider: Provider<SharedPreferences>
    private val preferences: SharedPreferences by lazy { preferencesProvider.get() }

    @Inject
    @ApplicationScope
    lateinit var appScope: CoroutineScope

    private var currentDownloadUrl: String = ""
    private var originalDownloadUrl: String = ""
    private var fromSync = false
    @Volatile private var lastNotificationUpdateTime = 0L
    private var lastProgressBroadcastTime = 0L
    private val notificationHandler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var pendingNotification: NotificationCompat.Builder? = null
    private val flushPendingNotification = Runnable {
        val builder = pendingNotification ?: return@Runnable
        pendingNotification = null
        if (!stopped) postOngoingNotification(builder)
    }
    private var currentFileProgress = 0
    private val processedUrls: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val completedUrls: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var sessionTotalCount = 0
    private var sessionCompletedCount = 0
    private var isCurrentDownloadPriority = false
    private var isQueueRunning = false
    private var processedSinceLastPersist = 0

    @Volatile
    private var cachedRemainingCount = 0
    private var areNotificationsEnabled = true
    private var currentJob: Job? = null

    @Volatile
    private var stopped = false

    @VisibleForTesting
    internal var unreachablePrimaryBase: String? = null

    @Volatile
    private var activeBody: ResponseBody? = null
    private lateinit var broadcastService: BroadcastService

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        broadcastService = getBroadcastService(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        DownloadUtils.createChannels(this)

        val initialNotification = DownloadUtils.buildInitialNotification(this)
        try {
            startForeground(ONGOING_NOTIFICATION_ID, initialNotification)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Not allowed to run in the foreground", e)
            continueInBackground()
            return START_NOT_STICKY
        }

        Log.d(TAG, "onStartCommand: fromSync=${intent?.getBooleanExtra("fromSync", false)} queueRunning=$isQueueRunning")

        if (!isQueueRunning) {
            isQueueRunning = true
            currentJob?.cancel()
            currentJob = appScope.launch {
                try {
                    processDownloadQueue()
                } finally {
                    isQueueRunning = false
                }
            }
        } else {
            Log.d(TAG, "Queue already running, new URLs will be picked up by current loop")
        }

        return START_STICKY
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground time limit reached, continuing downloads in the background")
        continueInBackground()
    }

    private fun continueInBackground() {
        persistProcessedUrls()
        listOf(PRIORITY_DOWNLOADS_KEY, PENDING_DOWNLOADS_KEY)
            .filter { !preferences.getStringSet(it, emptySet()).isNullOrEmpty() }
            .forEach { startDownloadWork(this, it, fromSync = false, delaySeconds = HANDOVER_DELAY_SECONDS) }
        stopSelf()
    }

    private suspend fun processDownloadQueue() {
        Log.d(TAG, "processDownloadQueue: started")
        DownloadUtils.createChannels(this)
        areNotificationsEnabled = NotificationManagerCompat.from(this).areNotificationsEnabled()
        unreachablePrimaryBase = null
        while (true) {
            val nextUrl = getNextPriorityUrl() ?: getNextPendingUrl()

            if (nextUrl == null) {
                Log.d(TAG, "processDownloadQueue: queue empty — completed=$sessionCompletedCount total=$sessionTotalCount")
                completionHadErrors(sessionCompletedCount, sessionTotalCount)?.let { showCompletionNotification(it) }
                persistProcessedUrls()
                if (sessionCompletedCount > 0) storageNotifier.checkCurrentUser()
                stopSelf()
                return
            }

            processedUrls.add(nextUrl.url)
            sessionTotalCount++
            cachedRemainingCount = getRemainingCount()
            Log.d(TAG, "processDownloadQueue: [${sessionTotalCount}] ${nextUrl.url.substringAfterLast('/')} priority=${nextUrl.isPriority} remaining=$cachedRemainingCount")

            isCurrentDownloadPriority = nextUrl.isPriority
            fromSync = isSyncOwned(preferences, nextUrl.url)
            updateNotificationForBatchDownload()
            val succeeded = initDownload(nextUrl.url, fromSync)
            Log.d(TAG, "processDownloadQueue: [${sessionTotalCount}] succeeded=$succeeded completed=$sessionCompletedCount")

            if (succeeded) sessionCompletedCount++

            cleanupProcessedUrls(nextUrl.url)
        }
    }

    internal data class QueuedUrl(val url: String, val isPriority: Boolean, val priority: Int = 0)

    internal fun getNextPriorityUrl(): QueuedUrl? {
        return getNextUrl(preferences, PRIORITY_DOWNLOADS_KEY, processedUrls, true)
    }

    internal fun getNextPendingUrl(): QueuedUrl? {
        return getNextUrl(preferences, PENDING_DOWNLOADS_KEY, processedUrls, false)
    }

    private fun getRemainingCount(priorityUrls: Set<String>? = null): Int {
        val priority = priorityUrls ?: preferences.getStringSet(PRIORITY_DOWNLOADS_KEY, emptySet()) ?: emptySet()
        val pendingUrls = preferences.getStringSet(PENDING_DOWNLOADS_KEY, emptySet()) ?: emptySet()
        return countRemaining(priority, pendingUrls, processedUrls)
    }

    private fun persistProcessedUrls() {
        val completed = completedUrls.toSet()
        val remainingPriority = preferences.getStringSet(PRIORITY_DOWNLOADS_KEY, emptySet())?.toMutableSet() ?: mutableSetOf()
        remainingPriority.removeAll(completed)
        val remainingPending = preferences.getStringSet(PENDING_DOWNLOADS_KEY, emptySet())?.toMutableSet() ?: mutableSetOf()
        remainingPending.removeAll(completed)
        val remainingSyncOwned = preferences.getStringSet(SYNC_DOWNLOADS_KEY, emptySet())?.toMutableSet() ?: mutableSetOf()
        remainingSyncOwned.removeAll(completed)
        preferences.edit {
            putStringSet(PRIORITY_DOWNLOADS_KEY, remainingPriority)
            putStringSet(PENDING_DOWNLOADS_KEY, remainingPending)
            putStringSet(SYNC_DOWNLOADS_KEY, remainingSyncOwned)
        }
        processedSinceLastPersist = 0
    }

    private fun cleanupProcessedUrls(url: String = "") {
        if (url.isNotEmpty()) {
            completedUrls.add(url)
        }
        processedSinceLastPersist++
        cachedRemainingCount = getRemainingCount()
        if (processedSinceLastPersist >= QUEUE_PERSIST_INTERVAL) {
            persistProcessedUrls()
        }
    }

    private fun updateNotificationForBatchDownload() {
        if (stopped) return
        val builder = notificationBuilder ?: NotificationCompat.Builder(this, "DownloadChannel")
            .setContentTitle(getString(R.string.downloading_files))
            .setSmallIcon(R.drawable.ic_download)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .addAction(DownloadStopReceiver.stopAction(this))
            .also { notificationBuilder = it }

        builder.setContentText(getString(R.string.starting_downloads_progress, 0, cachedRemainingCount + 1))
            .setProgress(100, 0, true)

        postOngoingNotification(builder)
    }

    private suspend fun initDownload(url: String, fromSync: Boolean): Boolean {
        currentDownloadUrl = url
        originalDownloadUrl = url
        val fileName = url.substringAfterLast('/')
        Log.d(TAG, "initDownload: $fileName fromSync=$fromSync")
        try {
            if (url.isBlank()) {
                Log.e(TAG, "initDownload: blank URL, skipping")
                downloadFailed("Invalid URL - empty or blank", fromSync)
                return false
            }

            if (FileUtils.checkFileExist(this, url)) {
                Log.d(TAG, "initDownload: $fileName already on disk, marking offline and skipping download")
                try {
                    resourcesRepository.markResourceOfflineByUrl(url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "initDownload failed", e)
                }
                onDownloadComplete(url)
                return true
            }

            val authHeader = UrlUtils.header
            if (authHeader.isBlank()) {
                Log.e(TAG, "initDownload: auth header is blank — user may not be logged in")
                downloadFailed("Authentication header not available", fromSync)
                return false
            }

            var resumeOffset = resumeOffsetFor(url)
            val ifRange = if (resumeOffset > 0) resumeValidatorFor(url) else null
            val fallback = fallbackUrlResolver.resolve(url)
            var altUrl = fallback?.alternativeUrl
            val primaryBase = fallback?.primaryBase

            if (altUrl != null && primaryBase == unreachablePrimaryBase) {
                Log.d(TAG, "initDownload: primary unreachable earlier this run, fetching $fileName from alternative")
                currentDownloadUrl = altUrl
                val altResult = downloadRepository.downloadFileResponse(altUrl, authHeader, resumeOffset, ifRange)
                if (!altResult.isNetworkError()) {
                    return tryDownloadFromResult(altResult, altUrl, fromSync, fileName, isAlternative = true, resumeOffset)
                }
                Log.w(TAG, "initDownload: alternative failed with network error too, trying primary again")
                unreachablePrimaryBase = null
                currentDownloadUrl = url
                altUrl = null
            }

            val retryPrimary = altUrl == null
            Log.d(TAG, "initDownload: fetching $fileName from primary URL${if (resumeOffset > 0) " (resuming from ${resumeOffset}B)" else ""}")
            var primaryResult = downloadRepository.downloadFileResponse(url, authHeader, resumeOffset, ifRange, retryPrimary)

            if (primaryResult is DownloadResult.Error && primaryResult.code == 416 && resumeOffset > 0) {
                Log.w(TAG, "initDownload: resume offset ${resumeOffset}B rejected (416) for $fileName, restarting from scratch")
                deleteTempFile(url)
                deleteValidatorFile(url)
                resumeOffset = 0L
                primaryResult = downloadRepository.downloadFileResponse(url, authHeader, 0L, null, retryPrimary)
            }

            if (primaryResult.isNetworkError() && altUrl != null) {
                Log.w(TAG, "initDownload: primary failed with network error, retrying with ${UrlUtils.redactForLog(altUrl)}")
                currentDownloadUrl = altUrl
                val altResult = downloadRepository.downloadFileResponse(altUrl, authHeader, resumeOffset, ifRange.takeIf { resumeOffset > 0 })
                if (!altResult.isNetworkError()) {
                    unreachablePrimaryBase = primaryBase
                }
                return tryDownloadFromResult(altResult, altUrl, fromSync, fileName, isAlternative = true, resumeOffset)
            }

            return tryDownloadFromResult(primaryResult, url, fromSync, fileName, isAlternative = false, resumeOffset)
        } catch (e: CancellationException) {
            Log.d(TAG, "initDownload: cancelled for $fileName")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "initDownload: unexpected error for $fileName", e)
            downloadFailed("Download initialization failed: ${e.localizedMessage ?: "Unknown error"}", fromSync)
            return false
        }
    }

    private suspend fun tryDownloadFromResult(
        result: DownloadResult,
        url: String,
        fromSync: Boolean,
        fileName: String,
        isAlternative: Boolean,
        resumeOffset: Long
    ): Boolean {
        val source = if (isAlternative) "alternative" else "primary"

        if (result is DownloadResult.Error) {
            if (result.code == 416 && resumeOffset > 0) {
                Log.w(TAG, "tryDownload [$source]: $fileName — resume offset ${resumeOffset}B rejected by server (416), discarding partial file")
                deleteTempFile(url)
                deleteValidatorFile(url)
            }
            Log.e(TAG, "tryDownload [$source]: $fileName — ${result.message} (code=${result.code})")
            downloadFailed(result.message, fromSync, result.code)
            return false
        }

        result as DownloadResult.Success
        val isPartial = result.code == 206
        val contentLength = result.body.contentLength()
        Log.d(TAG, "tryDownload [$source]: $fileName responded contentLength=${if (contentLength == -1L) "unknown" else "${contentLength}B"} partial=$isPartial")

        val storageError = getStorageError(contentLength)
        if (storageError != null) {
            Log.e(TAG, "tryDownload [$source]: storage check failed — $storageError")
            result.body.close()
            downloadFailed(storageError, fromSync)
            return false
        }

        if (contentLength == 0L && !isPartial) {
            Log.e(TAG, "tryDownload [$source]: server returned empty body for $fileName")
            result.body.close()
            downloadFailed("Empty file from server", fromSync)
            return false
        }

        return try {
            downloadFile(result.body, url, isPartial, result.validator)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Log.e(TAG, "tryDownload [$source]: write failed for $fileName", e)
            downloadFailed(e.localizedMessage ?: "Write failed", fromSync)
            false
        }
    }

    private fun downloadFailed(message: String, fromSync: Boolean, httpCode: Int? = null) {
        if (stopped) return
        val remaining = cachedRemainingCount
        notificationBuilder?.apply {
            setContentText(getString(R.string.error, message))
            setSubText(getString(R.string.download_counts, sessionCompletedCount, remaining))
            postOngoingNotification(this)
        }

        val download = Download().apply {
            failed = true
            this.message = message
            fileUrl = originalDownloadUrl.ifEmpty { currentDownloadUrl }
        }
        sendIntent(download, fromSync)

        if (!fromSync) {
            if (httpCode == 404) {
                val intent = Intent(RESOURCE_NOT_FOUND_ACTION)
                appScope.launch {
                    broadcastService.sendBroadcast(intent)
                }
            }
        }
    }

    private fun tempFileForUrl(url: String): File {
        val finalFile = FileUtils.getSDPathFromUrl(this@DownloadService, url)
        return File(finalFile.parentFile, "${finalFile.name}.tmp")
    }

    private fun validatorFileForUrl(url: String): File {
        val finalFile = FileUtils.getSDPathFromUrl(this@DownloadService, url)
        return File(finalFile.parentFile, "${finalFile.name}.tmp.etag")
    }

    private fun resumeOffsetFor(url: String): Long {
        val tempFile = tempFileForUrl(url)
        return if (tempFile.exists()) tempFile.length() else 0L
    }

    private fun resumeValidatorFor(url: String): String? {
        val validatorFile = validatorFileForUrl(url)
        return if (validatorFile.exists()) validatorFile.readText().takeIf { it.isNotBlank() } else null
    }

    private fun writeValidator(url: String, validator: String?) {
        val validatorFile = validatorFileForUrl(url)
        if (validator.isNullOrBlank()) {
            validatorFile.delete()
        } else {
            validatorFile.writeText(validator)
        }
    }

    private fun deleteTempFile(url: String) {
        val tempFile = tempFileForUrl(url)
        tempFile.delete()
        File(tempFile.parentFile, "${tempFile.name}$EXPECTED_SIZE_SUFFIX").delete()
    }

    private fun deleteValidatorFile(url: String) {
        validatorFileForUrl(url).delete()
    }

    @Throws(IOException::class)
    private suspend fun downloadFile(body: ResponseBody, url: String, isPartial: Boolean, validator: String? = null) {
        val finalFile = FileUtils.getSDPathFromUrl(this@DownloadService, url)
        finalFile.parentFile?.mkdirs()
        val tempFile = File(finalFile.parentFile, "${finalFile.name}.tmp")
        outputFile = finalFile
        val fileName = url.substringAfterLast('/')

        val resumeOffset = if (isPartial) tempFile.length() else 0L
        if (!isPartial) {
            tempFile.delete()
        }
        writeValidator(url, validator)

        val remoteRemaining = body.contentLength()
        val fileSize = if (remoteRemaining > 0) resumeOffset + remoteRemaining else -1L
        var total = resumeOffset
        val expectedSizeFile = File(tempFile.parentFile, "${tempFile.name}$EXPECTED_SIZE_SUFFIX")
        if (fileSize > 0) expectedSizeFile.writeText(fileSize.toString()) else expectedSizeFile.delete()
        Log.d(
            TAG,
            "downloadFile: writing $fileName to ${tempFile.absolutePath} size=${if (fileSize <= 0) "unknown" else "${fileSize}B"}" +
                if (resumeOffset > 0) " resuming from ${resumeOffset}B" else ""
        )

        activeBody = body
        try {
            BufferedInputStream(body.byteStream(), BUFFER_SIZE).use { bis ->
                FileOutputStream(tempFile, isPartial).use { output ->
                    val download = Download().apply {
                        this.fileName = getFileNameFromUrl(url)
                    }

                    if (fileSize > 0) {
                        totalFileSize = (fileSize / 1024.0).toInt()
                        download.totalFileSize = totalFileSize
                    } else {
                        download.totalFileSize = 0
                        download.progress = -1
                        currentFileProgress = -1
                    }

                    total = copyStreamWithProgress(bis, output, download, fileSize, total)
                }
            }
            if (!tempFile.renameTo(finalFile)) {
                Log.d(TAG, "downloadFile: rename failed for $fileName, falling back to copy")
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
            deleteValidatorFile(url)
            expectedSizeFile.delete()
            Log.d(TAG, "downloadFile: complete — $fileName written ${total}B to ${finalFile.absolutePath}")
        } catch (e: CancellationException) {
            Log.d(TAG, "downloadFile: stopped $fileName after ${total}B, keeping partial file for resume")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "downloadFile: failed for $fileName after ${total}B, keeping partial file for resume", e)
            throw e
        } finally {
            activeBody = null
        }
        onDownloadComplete(url)
    }

    private suspend fun copyStreamWithProgress(
        bis: BufferedInputStream,
        output: FileOutputStream,
        download: Download,
        fileSize: Long,
        initialTotal: Long
    ): Long {
        var total = initialTotal
        val context = currentCoroutineContext()
        while (true) {
            context.ensureActive()
            val readCount = bis.read(data)
            if (readCount == -1) break

            if (readCount > 0) {
                total += readCount

                if (fileSize > 0) {
                    val progress = (total * 100 / fileSize).toInt()
                    download.progress = progress
                    currentFileProgress = progress
                }

                val now = SystemClock.elapsedRealtime()
                if (now - lastProgressBroadcastTime >= NOTIFICATION_UPDATE_INTERVAL_MS) {
                    val current = (total / 1024.0).roundToInt()
                    download.currentFileSize = current
                    sendNotification(download)
                    lastProgressBroadcastTime = now
                }
                output.write(data, 0, readCount)
            }
        }
        return total
    }

    private fun getStorageError(fileSize: Long): String? {
        if (!externalMemoryAvailable()) return "Download failed: storage not available"
        val required = if (fileSize > 0) fileSize + STORAGE_HEADROOM_BYTES else STORAGE_HEADROOM_BYTES
        if (required > availableExternalMemorySize) {
            Log.e(TAG, "getStorageError: need ${required}B (file=${fileSize}B + headroom) but only ${availableExternalMemorySize}B available")
            return "Download failed: not enough storage"
        }
        return null
    }

    private fun sendNotification(download: Download) {
        if (stopped) return
        val url = currentDownloadUrl
        if (url.isBlank()) return

        val fileName = getFileNameFromUrl(url)
        download.fileName = "Downloading: $fileName"
        download.fileUrl = originalDownloadUrl.ifEmpty { url }
        sendIntent(download, fromSync)

        if (areNotificationsEnabled) {
            notificationBuilder?.apply {
                val remaining = cachedRemainingCount
                val progressText = if (currentFileProgress in 0..100) {
                    "$fileName ($currentFileProgress%)"
                } else {
                    fileName
                }

                if (currentFileProgress in 0..100) {
                    setProgress(100, currentFileProgress, false)
                    setSubText(getString(R.string.download_counts, sessionCompletedCount, remaining))
                } else {
                    setProgress(100, 0, true)
                    setSubText(getString(R.string.download_counts, sessionCompletedCount, remaining))
                }
                setContentText(progressText)
                postOngoingNotification(this)
            }
        }
    }

    private fun sendIntent(download: Download, fromSync: Boolean) {
        val intent = Intent(MESSAGE_PROGRESS).apply {
            putExtra("download", download)
            putExtra("fromSync", fromSync)
        }
        appScope.launch {
            broadcastService.sendBroadcast(intent)
        }
    }

    private suspend fun onDownloadComplete(url: String) {
        if ((outputFile?.length() ?: 0) > 0) {
            try {
                resourcesRepository.markResourceOfflineByUrl(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "onDownloadComplete failed", e)
            }
        }

        val priorityUrls = preferences.getStringSet(PRIORITY_DOWNLOADS_KEY, emptySet()) ?: emptySet()
        val remainingPriority = priorityUrls.count { it !in processedUrls }
        val remaining = getRemainingCount(priorityUrls)

        val fileName = getFileNameFromUrl(url)
        val download = Download().apply {
            this.fileName = fileName
            fileUrl = originalDownloadUrl.ifEmpty { url }
            progress = 100
            completeAll = (remaining == 0) || (isCurrentDownloadPriority && remainingPriority == 0)
        }

        sendIntent(download, fromSync)
        if (stopped) return
        notificationBuilder?.apply {
            setProgress(sessionCompletedCount + remaining, sessionCompletedCount, false)
            setContentText(getString(R.string.downloaded_file, fileName))
            setSubText(getString(R.string.download_counts, sessionCompletedCount, remaining))
            postOngoingNotification(this)
        }
    }

    private fun postOngoingNotification(builder: NotificationCompat.Builder) {
        val now = SystemClock.elapsedRealtime()
        val wait = NOTIFICATION_UPDATE_INTERVAL_MS - (now - lastNotificationUpdateTime)
        if (lastNotificationUpdateTime != 0L && wait > 0) {
            if (pendingNotification == null) notificationHandler.postDelayed(flushPendingNotification, wait)
            pendingNotification = builder
            return
        }
        lastNotificationUpdateTime = now
        notificationManager?.notify(ONGOING_NOTIFICATION_ID, builder.build())
    }

    private fun showCompletionNotification(hadErrors: Boolean) {
        val notification = DownloadUtils.buildCompletionNotification(
            this,
            sessionCompletedCount,
            sessionTotalCount,
            hadErrors,
            forWorker = false
        )

        notificationManager?.notify(COMPLETION_NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        stopped = true
        pendingNotification = null
        notificationHandler.removeCallbacks(flushPendingNotification)
        currentJob?.cancel()
        activeBody?.let { body ->
            appScope.launch { runCatching { body.close() } }
        }
        try {
            persistProcessedUrls()
        } catch (e: Exception) {
            Log.e(TAG, "Error persisting processed URLs", e)
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping foreground service", e)
        }
        notificationManager?.cancel(ONGOING_NOTIFICATION_ID)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DownloadService"
        private const val QUEUE_PERSIST_INTERVAL = 10
        private const val STORAGE_HEADROOM_BYTES = 100L * 1024 * 1024
        private const val BUFFER_SIZE = 1024 * 16
        private const val HANDOVER_DELAY_SECONDS = 10L
        const val PREFS_NAME = "MyPrefsFile"
        const val MESSAGE_PROGRESS = "message_progress"
        const val RESOURCE_NOT_FOUND_ACTION = "resource_not_found_action"
        const val ONGOING_NOTIFICATION_ID = 1
        const val COMPLETION_NOTIFICATION_ID = 2
        private const val NOTIFICATION_UPDATE_INTERVAL_MS = 500L
        const val SYNC_DOWNLOADS_KEY = "sync_downloads_queue"
        const val PENDING_DOWNLOADS_KEY = "pending_downloads_queue"
        const val PRIORITY_DOWNLOADS_KEY = "priority_downloads_queue"
        const val EXPECTED_SIZE_SUFFIX = ".size"

        @VisibleForTesting
        internal fun countRemaining(priority: Set<String>, pending: Set<String>, processed: Set<String>): Int =
            priority.count { it !in processed } + pending.count { it !in processed && it !in priority }

        internal fun getNextPriorityUrl(downloadQueue: List<QueuedUrl>): QueuedUrl? {
            if (downloadQueue.isEmpty()) return null
            return downloadQueue.maxByOrNull { it.priority } ?: downloadQueue.first()
        }

        @VisibleForTesting
        internal fun alternativeDownloadUrl(alternativeBase: String, path: String, query: String): String {
            val relative = path.removePrefix("/db").let { if (it.startsWith("/")) it else "/$it" }
            return UrlUtils.dbUrl(alternativeBase) + relative + query
        }

        /** Whether the session's summary should mention errors, or null when nothing was attempted. */
        @VisibleForTesting
        internal fun completionHadErrors(completed: Int, total: Int): Boolean? =
            if (total > 0) completed < total else null
        
        @VisibleForTesting
        internal fun isSyncOwned(preferences: SharedPreferences, url: String): Boolean =
            preferences.getStringSet(SYNC_DOWNLOADS_KEY, emptySet())?.contains(url) == true

        @VisibleForTesting
        internal fun getNextUrl(
            preferences: SharedPreferences,
            key: String,
            processedUrls: Set<String>,
            isPriority: Boolean
        ): QueuedUrl? {
            val urls = preferences.getStringSet(key, emptySet()) ?: emptySet()
            return urls
                .asSequence()
                .filter { it !in processedUrls && it.isNotBlank() }
                .minOrNull()
                ?.let { QueuedUrl(it, isPriority) }
        }

        fun startService(context: Context, urlsKey: String, fromSync: Boolean) {
            val intent = Intent(context, DownloadService::class.java).apply {
                putExtra("urls_key", urlsKey)
                putExtra("fromSync", fromSync)
            }

            val canStart = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                context is Activity || hasValidForegroundServiceContext(context)
            } else {
                true
            }

            if (canStart) {
                try {
                    ContextCompat.startForegroundService(context, intent)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start foreground service", e)
                    handleForegroundServiceError(context, urlsKey, fromSync)
                }
            } else {
                startDownloadWork(context, urlsKey, fromSync)
            }
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        private fun hasValidForegroundServiceContext(context: Context): Boolean {
            val activityManager = context.getSystemService(ACTIVITY_SERVICE) as ActivityManager
            return activityManager.isBackgroundRestricted.not()
        }

        private fun handleForegroundServiceError(context: Context, urlsKey: String, fromSync: Boolean) {
            try {
                val intent = Intent(context, DownloadService::class.java).apply {
                    putExtra("urls_key", urlsKey)
                    putExtra("fromSync", fromSync)
                }
                context.startService(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start service", e)
                startDownloadWork(context, urlsKey, fromSync)
            }
        }

        private fun startDownloadWork(context: Context, urlsKey: String, fromSync: Boolean, delaySeconds: Long = 0) {
            val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(
                    "urls_key" to urlsKey,
                    "fromSync" to fromSync
                ))
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .addTag(DownloadWorker.WORK_TAG)
                .build()

            WorkManager.getInstance(context).enqueue(workRequest)
        }
    }
}

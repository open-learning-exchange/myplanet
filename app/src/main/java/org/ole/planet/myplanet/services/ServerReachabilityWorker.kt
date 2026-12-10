package org.ole.planet.myplanet.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.ole.planet.myplanet.MainApplication
import org.ole.planet.myplanet.MainApplication.Companion.isServerReachable
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.callback.OnSuccessListener
import org.ole.planet.myplanet.repository.SubmissionsRepository
import org.ole.planet.myplanet.services.retry.RetryQueueWorker
import org.ole.planet.myplanet.services.sync.HeavyTableSyncWorker
import org.ole.planet.myplanet.services.sync.ServerUrlMapper
import org.ole.planet.myplanet.services.sync.SyncManager
import org.ole.planet.myplanet.ui.dashboard.DashboardActivity
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.NetworkUtils
import org.ole.planet.myplanet.utils.TimeProvider

@HiltWorker
class ServerReachabilityWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val sharedPrefManager: SharedPrefManager,
    private val uploadManager: UploadManager,
    private val submissionsRepository: SubmissionsRepository,
    private val serverUrlMapper: ServerUrlMapper,
    private val dispatcherProvider: DispatcherProvider,
    private val timeProvider: TimeProvider,
    private val syncManager: SyncManager
) : CoroutineWorker(context, workerParams) {

    companion object {
        private const val TAG = "ServerReachabilityWorker"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "server_reachability_channel"
        private const val LAST_NOTIFICATION_TIME_KEY = "last_server_notification_time"
        private const val NOTIFICATION_COOLDOWN_MS = 30 * 60 * 1000L
        private const val NETWORK_RECONNECTION_KEY = "network_reconnection_trigger"
    }

    override suspend fun doWork(): Result {
        return try {
            if (!NetworkUtils.isNetworkConnected) {
                return Result.success()
            }

            val isNetworkReconnection = inputData.getBoolean(NETWORK_RECONNECTION_KEY, false)
            val serverUrl = sharedPrefManager.getServerUrl()

            if (serverUrl.isEmpty()) {
                return Result.success()
            }

            val isReachable = withContext(dispatcherProvider.io) {
                isServerReachable(serverUrl)
            }

            if (!isReachable) {
                tryServerSwitch(serverUrl, isNetworkReconnection)
            }

            if (isReachable && isNetworkReconnection) {
                val lastNotificationTime = sharedPrefManager.getRawLong(LAST_NOTIFICATION_TIME_KEY)
                val currentTime = timeProvider.now()
                val timeSinceLastNotification = currentTime - lastNotificationTime
                if (timeSinceLastNotification > NOTIFICATION_COOLDOWN_MS) {
                    showServerNotification()
                    sharedPrefManager.rawPreferences.edit {
                        putLong(LAST_NOTIFICATION_TIME_KEY, currentTime)
                    }
                }
                checkAvailableServerAndUpload()
            }

            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "doWork failed", e)
            Result.retry()
        }
    }

    private suspend fun tryServerSwitch(serverUrl: String, isNetworkReconnection: Boolean) {
        try {
            val mapping = serverUrlMapper.processUrl(serverUrl)

            if (mapping.alternativeUrl != null) {
                val alternativeReachable = withContext(dispatcherProvider.io) {
                    isServerReachable(mapping.alternativeUrl)
                }

                if (alternativeReachable) {
                    serverUrlMapper.updateServerIfNecessary(mapping, sharedPrefManager.rawPreferences) { url ->
                        isServerReachable(url)
                    }

                    if (isNetworkReconnection) {
                        val lastNotificationTime = sharedPrefManager.getRawLong(LAST_NOTIFICATION_TIME_KEY)
                        val currentTime = timeProvider.now()
                        val timeSinceLastNotification = currentTime - lastNotificationTime
                        if (timeSinceLastNotification > NOTIFICATION_COOLDOWN_MS) {
                            showServerNotification()
                            sharedPrefManager.rawPreferences.edit {
                                putLong(LAST_NOTIFICATION_TIME_KEY, currentTime)
                            }
                        }
                        checkAvailableServerAndUpload()
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "tryServerSwitch failed", e)
        }
    }

    private fun showServerNotification() {
        val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel(notificationManager)

        val intent = Intent(applicationContext, DashboardActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            applicationContext, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val appName = applicationContext.getString(R.string.app_project_name)
        val serverName = getServerDisplayName()

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ole_logo)
            .setContentTitle(appName)
            .setContentText(applicationContext.getString(R.string.is_available, serverName))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        try {
            notificationManager.notify(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "showServerNotification failed", e)
        }
    }

    private suspend fun checkAvailableServerAndUpload() {
        val updateUrl = sharedPrefManager.getServerUrl()
        val mapping = serverUrlMapper.processUrl(updateUrl)

        try {
            val primaryAvailable = withTimeoutOrNull(15000.milliseconds) {
                isServerReachable(mapping.primaryUrl)
            } ?: false

            val alternativeAvailable = if (mapping.alternativeUrl != null) {
                withTimeoutOrNull(15000.milliseconds) {
                    isServerReachable(mapping.alternativeUrl)
                } ?: false
            } else {
                false
            }

            if (!primaryAvailable && alternativeAvailable) {
                mapping.alternativeUrl?.let { alternativeUrl ->
                    val uri = updateUrl.toUri()
                    val editor = sharedPrefManager.rawPreferences.edit()
                    serverUrlMapper.updateUrlPreferences(editor, uri, alternativeUrl, mapping.primaryUrl, sharedPrefManager.rawPreferences)
                }
            }
            uploadSubmissions()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "checkAvailableServerAndUpload failed", e)
            uploadSubmissions()
        }
    }

    private suspend fun uploadSubmissions() {
        try {
            val syncAlreadyRunning = MainApplication.isSyncRunning.get() || syncManager.isMainSyncActive()
            if (!syncAlreadyRunning) {
                if (submissionsRepository.hasPendingOfflineSubmissions()) {
                    withContext(dispatcherProvider.io) {
                        uploadManager.uploadSubmissions()
                    }
                }
                uploadExamResultWrapper()
            }
            HeavyTableSyncWorker.scheduleIfPending(applicationContext, sharedPrefManager)
            if (!syncAlreadyRunning) {
                RetryQueueWorker.triggerImmediateRetry(applicationContext)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "uploadSubmissions failed", e)
        }
    }

    private suspend fun uploadExamResultWrapper() {
        if (!submissionsRepository.hasPendingExamResults()) {
            return
        }

        try {
            val successListener = OnSuccessListener {
                // No UI updates required for background sync completion.
            }
            uploadManager.uploadExamResult(successListener)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "uploadExamResultWrapper failed", e)
        }
    }

    private fun createNotificationChannel(notificationManager: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, applicationContext.getString(R.string.channel_server_connectivity), NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = applicationContext.getString(R.string.channel_server_connectivity_description)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun getServerDisplayName(): String {
        return try {
            val communityName = sharedPrefManager.getCommunityName()
            val planetString = applicationContext.getString(R.string.planet)

            if (communityName.isNotEmpty()) {
                "$planetString $communityName"
            } else {
                planetString
            }
        } catch (e: Exception) {
            Log.w(TAG, "getServerDisplayName failed", e)
            "Server"
        }
    }
}

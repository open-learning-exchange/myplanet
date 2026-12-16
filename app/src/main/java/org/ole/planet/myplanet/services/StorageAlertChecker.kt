package org.ole.planet.myplanet.services

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import org.ole.planet.myplanet.repository.NotificationsRepository
import org.ole.planet.myplanet.utils.FileUtils

/** Refreshes a user's low-storage notification from the device's current free space. */
class StorageAlertChecker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val userSessionManager: UserSessionManager,
    private val notificationsRepository: NotificationsRepository
) {
    suspend fun check(userId: String) {
        try {
            val (totalBytes, availableBytes) = FileUtils.getStorageStats(context)
            notificationsRepository.updateStorageNotification(userId, availableBytes, totalBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Storage check failed", e)
        }
    }

    /** Runs [check] for the signed-in user, if any — e.g. right after downloads finish. */
    suspend fun checkCurrentUser() {
        val userId = try {
            userSessionManager.getUserModel()?.id
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Storage check could not load the user", e)
            null
        }
        if (!userId.isNullOrBlank()) check(userId)
    }

    private companion object {
        const val TAG = "StorageAlertChecker"
    }
}

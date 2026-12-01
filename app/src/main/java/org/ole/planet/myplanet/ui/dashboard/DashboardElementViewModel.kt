package org.ole.planet.myplanet.ui.dashboard

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.ActivitiesRepository
import org.ole.planet.myplanet.repository.UserReadRepository
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.services.upload.PendingUploadsCounter

@HiltViewModel
class DashboardElementViewModel @Inject constructor(
    private val userRepository: UserReadRepository,
    private val activitiesRepository: ActivitiesRepository,
    private val userSessionManager: UserSessionManager,
    private val pendingUploadsCounter: PendingUploadsCounter
) : ViewModel() {

    suspend fun currentUser(): UserEntity? {
        return userRepository.getUserModel()
    }

    suspend fun recordUserChallengeAction(userId: String) {
        activitiesRepository.recordSyncUserChallengeAction(userId)
    }

    suspend fun pendingUploadCount(userId: String?): Int = pendingUploadsCounter.count(userId)

    fun logout() {
        userSessionManager.logoutAsync()
    }
}

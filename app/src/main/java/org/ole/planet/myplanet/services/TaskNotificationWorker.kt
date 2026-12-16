package org.ole.planet.myplanet.services

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.Calendar
import org.ole.planet.myplanet.repository.NotificationsRepository
import org.ole.planet.myplanet.repository.TeamsRepository
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.NotificationUtils
import org.ole.planet.myplanet.utils.TimeProvider
import org.ole.planet.myplanet.utils.TimeUtils.formatDate

@HiltWorker
class TaskNotificationWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val userSessionManager: UserSessionManager,
    private val teamsRepository: TeamsRepository,
    private val notificationsRepository: NotificationsRepository,
    private val timeProvider: TimeProvider
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val current = Calendar.getInstance().timeInMillis
        val tomorrow = Calendar.getInstance()
        tomorrow.add(Calendar.DAY_OF_YEAR, 1)

        val user = userSessionManager.getUserModel()
        val userId = user?.id
        if (!userId.isNullOrBlank()) {
            runCatching {
                val (totalBytes, availableBytes) = FileUtils.getStorageStats(applicationContext)
                notificationsRepository.updateStorageNotification(userId, availableBytes, totalBytes)
            }

            val tasks = runCatching {
                teamsRepository.getPendingTasksForUser(userId, current, tomorrow.timeInMillis)
            }.getOrElse { emptyList() }

            val notificationManager = NotificationUtils.getInstance(applicationContext)
            if (tasks.isNotEmpty() && notificationManager.canShowNotification(NotificationUtils.TYPE_TASK)) {
                val taskIds = mutableListOf<String>()
                tasks.forEach { task ->
                    val config = NotificationUtils.createTaskNotification(
                        task.id,
                        task.title.orEmpty(),
                        formatDate(task.deadline),
                        timeProvider
                    )
                    notificationManager.showNotification(config)
                    val id = task.id
                    if (id.isNotBlank()) {
                        taskIds.add(id)
                    }
                }

                if (taskIds.isNotEmpty()) {
                    runCatching { teamsRepository.markTasksNotified(taskIds) }
                }
            }
        }
        return Result.success()
    }
}

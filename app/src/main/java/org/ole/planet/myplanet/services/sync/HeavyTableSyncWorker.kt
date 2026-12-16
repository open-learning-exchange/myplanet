package org.ole.planet.myplanet.services.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.ole.planet.myplanet.repository.ConfigurationsRepository
import org.ole.planet.myplanet.services.SharedPrefManager

@HiltWorker
class HeavyTableSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val transactionSyncManager: TransactionSyncManager,
    private val sharedPrefManager: SharedPrefManager,
    private val syncManager: SyncManager,
    private val configurationsRepository: ConfigurationsRepository
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        val table = inputData.getString(KEY_TABLE) ?: return Result.failure()
        if (syncManager.isMainSyncActive()) return Result.retry()
        configurationsRepository.ensureServerUrlUpdated()
        val result = pullLock.withLock { transactionSyncManager.syncDb(table, useCheckpoint = true) }
        if (result == TransactionSyncManager.SYNC_FAILED) {
            return if (runAttemptCount + 1 >= MAX_FAILED_ATTEMPTS) Result.success() else Result.retry()
        }
        val interrupted = sharedPrefManager.rawPreferences.getInt("heavy_sync_skip_$table", 0) > 0
        return if (interrupted) Result.retry() else Result.success()
    }

    companion object {
        private val pullLock = Mutex()

        const val KEY_TABLE = "table"
        const val CHAIN_NAME = "heavy_sync"
        const val MAX_FAILED_ATTEMPTS = 3

        val ALL_HEAVY_TABLES = listOf(
            "team_activities", "login_activities", "ratings", "submissions", "courses_progress"
        )

        fun workTag(table: String) = "heavy_sync_table_$table"

        private fun legacyUniqueWorkName(table: String) = "heavy_sync_$table"

        fun schedule(context: Context, tables: List<String> = ALL_HEAVY_TABLES) {
            val ordered = ALL_HEAVY_TABLES.filter { it in tables }
            if (ordered.isEmpty()) return
            val wm = WorkManager.getInstance(context)
            ALL_HEAVY_TABLES.forEach { wm.cancelUniqueWork(legacyUniqueWorkName(it)) }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val requests = ordered.map { table ->
                OneTimeWorkRequestBuilder<HeavyTableSyncWorker>()
                    .setConstraints(constraints)
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                    .setInputData(workDataOf(KEY_TABLE to table))
                    .addTag(workTag(table))
                    .build()
            }
            requests.drop(1)
                .fold(wm.beginUniqueWork(CHAIN_NAME, ExistingWorkPolicy.KEEP, requests.first())) { chain, next ->
                    chain.then(next)
                }
                .enqueue()
        }

        fun scheduleIfPending(context: Context, sharedPrefManager: SharedPrefManager) {
            val pending = ALL_HEAVY_TABLES.filter { table ->
                sharedPrefManager.rawPreferences.getInt("heavy_sync_skip_$table", 0) > 0
            }
            if (pending.isNotEmpty()) schedule(context, pending)
        }
    }
}

package org.ole.planet.myplanet.services.sync

import android.content.Context
import android.util.Log
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

@Singleton
class HeavyTableSyncMonitor @Inject constructor(@ApplicationContext private val context: Context) {

    fun isSyncing(table: String): Flow<Boolean> {
        val workManager = try {
            WorkManager.getInstance(context)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "WorkManager unavailable; treating $table as synced", e)
            return flowOf(false)
        }
        return workManager
            .getWorkInfosForUniqueWorkFlow(HeavyTableSyncWorker.uniqueWorkName(table))
            .map { infos -> infos.any { !it.state.isFinished } }
            .distinctUntilChanged()
    }

    private companion object {
        const val TAG = "HeavyTableSyncMonitor"
    }
}

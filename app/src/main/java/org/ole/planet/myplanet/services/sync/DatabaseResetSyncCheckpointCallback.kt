package org.ole.planet.myplanet.services.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import org.ole.planet.myplanet.utils.Constants.PREFS_NAME

class DatabaseResetSyncCheckpointCallback(private val context: Context) : RoomDatabase.Callback() {

    override fun onCreate(db: SupportSQLiteDatabase) {
        clearCheckpoints(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }

    override fun onDestructiveMigration(db: SupportSQLiteDatabase) {
        clearCheckpoints(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }

    companion object {
        const val CHECKPOINT_KEY_PREFIX = "heavy_sync_"

        // A pull position or changes cursor that outlives the rows it describes would make the
        // next pull resume, or ask only for changes, against empty tables
        fun clearCheckpoints(prefs: SharedPreferences) {
            val keys = prefs.all.keys.filter { it.startsWith(CHECKPOINT_KEY_PREFIX) }
            if (keys.isEmpty()) return
            prefs.edit { keys.forEach { remove(it) } }
        }
    }
}

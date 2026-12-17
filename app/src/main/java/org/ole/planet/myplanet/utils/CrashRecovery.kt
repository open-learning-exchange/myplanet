package org.ole.planet.myplanet.utils

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import java.lang.ref.WeakReference
import kotlin.system.exitProcess
import org.ole.planet.myplanet.R
import androidx.core.content.edit

object CrashRecovery {
    private const val TAG = "CrashRecovery"
    private const val PREFS_NAME = "crash_recovery"
    private const val KEY_NOTICE = "pending_notice"
    private const val KEY_LAST_CRASH_AT = "last_crash_at"
    @VisibleForTesting
    internal const val LOOP_GUARD_MILLIS = 10_000L
    @VisibleForTesting
    internal enum class Notice { REOPENED, CLOSED }
    private var lastResumedIntent: Intent? = null
    private var startedActivities = 0
    private var noticeLoaded = false
    private var loadedNotice: Notice? = null
    private var firstScreen: WeakReference<Activity>? = null
    private var noticeHandled = false

    fun install(application: Application) {
        val mainHandler = Handler(Looper.getMainLooper())
        Thread({
            val notice = readNotice(prefs(application))
            mainHandler.post {
                noticeLoaded = true
                loadedNotice = notice
                firstScreen?.get()?.takeIf { it.isResumedScreen() }?.let(::handleNotice)
            }
        }, "crash-recovery").start()
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
            }

            override fun onActivityResumed(activity: Activity) {
                lastResumedIntent = Intent(activity.intent).setClass(activity, activity.javaClass)
                if (noticeHandled) return
                if (noticeLoaded) handleNotice(activity) else if (firstScreen == null) firstScreen = WeakReference(activity)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    fun onCrash(context: Context, now: Long) {
        try {
            val prefs = prefs(context)
            val reopen = lastResumedIntent?.takeIf { shouldReopen(prefs.getLong(KEY_LAST_CRASH_AT, 0L), now, startedActivities > 0) }
            prefs.edit(commit = true) {
                putString(KEY_NOTICE, (if (reopen != null) Notice.REOPENED else Notice.CLOSED).name)
                    .putLong(KEY_LAST_CRASH_AT, now)
            }
            reopen?.let {
                context.startActivity(Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Crash recovery failed", t)
        } finally {
            Process.killProcess(Process.myPid())
            exitProcess(EXIT_CODE)
        }
    }

    private const val EXIT_CODE = 10

    @VisibleForTesting
    internal fun shouldReopen(lastCrashAt: Long, now: Long, inForeground: Boolean): Boolean =
        inForeground && (lastCrashAt <= 0L || now - lastCrashAt >= LOOP_GUARD_MILLIS)

    private fun Activity.isResumedScreen(): Boolean =
        !isFinishing && !isDestroyed && window?.decorView?.isShown == true

    private fun handleNotice(activity: Activity) {
        noticeHandled = true
        firstScreen = null
        loadedNotice?.let { showNotice(activity, it) }
    }

    @VisibleForTesting
    internal fun readNotice(prefs: SharedPreferences): Notice? =
        prefs.getString(KEY_NOTICE, null)?.let { runCatching { Notice.valueOf(it) }.getOrNull() }

    @VisibleForTesting
    internal fun showNotice(activity: Activity, notice: Notice) {
        prefs(activity).edit { remove(KEY_NOTICE) }
        val message = when (notice) {
            Notice.REOPENED -> R.string.crash_recovered_reopened
            Notice.CLOSED -> R.string.crash_recovered_closed
        }
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }

    @VisibleForTesting
    internal fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}

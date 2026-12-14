package org.ole.planet.myplanet.utils

import android.app.Application
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class CrashRecoveryTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        CrashRecovery.prefs(app).edit().clear().commit()
    }

    @Test
    fun `reopens the screen after a first crash while the app is in front`() {
        assertTrue(CrashRecovery.shouldReopen(lastCrashAt = 0L, now = 50_000L, inForeground = true))
        assertTrue(CrashRecovery.shouldReopen(lastCrashAt = 1_000L, now = 1_000L + CrashRecovery.LOOP_GUARD_MILLIS, inForeground = true))
    }

    @Test
    fun `does not reopen a crash in the background or a second crash straight after the first`() {
        assertFalse(CrashRecovery.shouldReopen(lastCrashAt = 0L, now = 50_000L, inForeground = false))
        assertFalse(CrashRecovery.shouldReopen(lastCrashAt = 45_000L, now = 50_000L, inForeground = true))
    }

    @Test
    fun `a waiting message is shown once and then forgotten`() {
        val prefs = CrashRecovery.prefs(app)
        prefs.edit().putString("pending_notice", CrashRecovery.Notice.REOPENED.name).commit()
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()

        val notice = CrashRecovery.readNotice(prefs)
        assertEquals(CrashRecovery.Notice.REOPENED, notice)
        CrashRecovery.showNotice(activity, notice!!)

        assertEquals(app.getString(R.string.crash_recovered_reopened), ShadowToast.getTextOfLatestToast())
        assertNull(CrashRecovery.readNotice(prefs))
    }

    @Test
    fun `a crash that was not reopened gets its own message`() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()

        CrashRecovery.showNotice(activity, CrashRecovery.Notice.CLOSED)

        assertEquals(app.getString(R.string.crash_recovered_closed), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `nothing is waiting when no crash was recorded or the value is unknown`() {
        val prefs = CrashRecovery.prefs(app)
        assertNull(CrashRecovery.readNotice(prefs))
        prefs.edit().putString("pending_notice", "SOMETHING_ELSE").commit()
        assertNull(CrashRecovery.readNotice(prefs))
    }
}

package org.ole.planet.myplanet.base

import android.app.Application
import androidx.appcompat.app.AppCompatActivity
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.utils.DialogUtils
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class BaseResourceFragmentNotFoundDialogTest {

    private lateinit var activity: AppCompatActivity

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.MyMaterialTheme)
        ShadowDialog.reset()
    }

    @After
    fun tearDown() {
        ShadowDialog.getShownDialogs().forEach { it.dismiss() }
        ShadowLooper.idleMainLooper()
        unmockkAll()
    }

    private fun startedFragment(): BaseResourceFragment {
        val fragment = spyk(object : BaseResourceFragment() {})
        fragment.prgDialog = mockk<DialogUtils.CustomProgressDialog>(relaxed = true)
        every { fragment.isAdded } returns true
        every { fragment.requireContext() } returns activity
        return fragment
    }

    private fun BaseResourceFragment.receiveNotFound() {
        val show = BaseResourceFragment::class.java.getDeclaredMethod("showResourceNotFoundDialog")
        show.isAccessible = true
        show.invoke(this)
    }

    @Test
    fun oneNotFoundEventShowsOneDialogAcrossStartedFragments() {
        val fragments = List(3) { startedFragment() }

        fragments.forEach { it.receiveNotFound() }
        ShadowLooper.idleMainLooper()

        assertEquals(1, ShadowDialog.getShownDialogs().count { it.isShowing })
        assertTrue(BaseResourceFragment.isResourceNotFoundDialogShowing())
    }

    @Test
    fun laterNotFoundEventShowsDialogAgainAfterDismissal() {
        val first = startedFragment()
        val second = startedFragment()

        first.receiveNotFound()
        ShadowLooper.idleMainLooper()
        ShadowDialog.getLatestDialog().dismiss()
        ShadowLooper.idleMainLooper()
        assertFalse(BaseResourceFragment.isResourceNotFoundDialogShowing())

        second.receiveNotFound()
        ShadowLooper.idleMainLooper()

        assertTrue(BaseResourceFragment.isResourceNotFoundDialogShowing())
        assertEquals(1, ShadowDialog.getShownDialogs().count { it.isShowing })
    }
}

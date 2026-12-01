package org.ole.planet.myplanet.ui.dashboard

import android.content.Intent
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MenuItem
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.afollestad.materialdialogs.MaterialDialog
import com.google.android.material.bottomnavigation.BottomNavigationView
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.callback.OnRatingChangeListener
import org.ole.planet.myplanet.databinding.DialogServerUrlBinding
import org.ole.planet.myplanet.ui.community.CommunityTabFragment
import org.ole.planet.myplanet.ui.components.FragmentNavigator
import org.ole.planet.myplanet.ui.courses.CoursesFragment
import org.ole.planet.myplanet.ui.feedback.FeedbackFragment
import org.ole.planet.myplanet.ui.ratings.RatingsFragment
import org.ole.planet.myplanet.ui.ratings.RatingsFragment.Companion.newInstance
import org.ole.planet.myplanet.ui.resources.ResourcesFragment
import org.ole.planet.myplanet.ui.sync.LoginActivity
import org.ole.planet.myplanet.ui.sync.SyncActivity
import org.ole.planet.myplanet.ui.teams.TeamFragment
import org.ole.planet.myplanet.utils.DialogUtils
import org.ole.planet.myplanet.utils.NotificationUtils
import org.ole.planet.myplanet.utils.SecurePrefs

abstract class DashboardElementActivity : SyncActivity(), FragmentManager.OnBackStackChangedListener {
    private val dashboardElementViewModel: DashboardElementViewModel by viewModels()
    lateinit var navigationView: BottomNavigationView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportFragmentManager.addOnBackStackChangedListener(this)
    }

    fun onClickTabItems(position: Int) {
        when (position) {
            0 -> openCallFragment(BellDashboardFragment(), "dashboard")
            1 -> openCallFragment(ResourcesFragment(), "library")
            2 -> openCallFragment(CoursesFragment(), "course")
            3 -> openCallFragment(TeamFragment(), "teams")
            4 -> openEnterpriseFragment()
            5 -> {
                openCallFragment(CommunityTabFragment(), "community")
            }
        }
    }

    fun openCallFragment(newFragment: Fragment, tag: String?) {
        val fragmentManager = supportFragmentManager
        val existing = tag?.takeIf { it.isNotEmpty() }?.let { fragmentManager.findFragmentByTag(it) }
        when {
            existing?.isVisible == true -> return
            existing != null -> FragmentNavigator.popBackStack(fragmentManager, tag, 0)
            else -> FragmentNavigator.replaceFragment(
                fragmentManager,
                R.id.fragment_container,
                newFragment,
                addToBackStack = true,
                tag = tag
            )
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_logout -> {
                confirmLogout()
            }
            R.id.action_feedback -> {
                openCallFragment(FeedbackFragment(), getString(R.string.menu_feedback))
            }
            R.id.action_sync -> {
                logSyncInSharedPrefs()
            }
        }
        return super.onOptionsItemSelected(item)
    }

    fun logSyncInSharedPrefs() {
        val protocol = prefData.getServerProtocol()
        val serverUrl = prefData.getServerUrl()
        val serverPin = prefData.getServerPin()

        val url = if (serverUrl.startsWith("http://") || serverUrl.startsWith("https://")) {
            serverUrl
        } else {
            "$protocol$serverUrl"
        }

        val dialogServerUrlBinding = DialogServerUrlBinding.inflate(LayoutInflater.from(this))
        val contextWrapper = ContextThemeWrapper(this, R.style.AlertDialogTheme)

        val builder = MaterialDialog.Builder(contextWrapper)
            .customView(dialogServerUrlBinding.root, true)

        val dialog = builder.build()
        currentDialog = dialog
        lifecycleScope.launch {
            val userModel = dashboardElementViewModel.currentUser()
            if (userModel?.id?.startsWith("guest") == true) {
                DialogUtils.guestDialog(this@DashboardElementActivity)
                return@launch
            }
            checkMinApk(url, serverPin, "DashboardActivity")
            dashboardElementViewModel.recordUserChallengeAction("${userModel?.id}")
        }
    }

    /**
     * Logs out, first warning the learner when things they made on this device haven't been
     * uploaded yet. Logging out keeps them on the device, so the warning offers a sync instead.
     */
    fun confirmLogout() {
        lifecycleScope.launch {
            val userId = dashboardElementViewModel.currentUser()?.id
            val isGuest = userId?.startsWith("guest") == true
            val pending = if (isGuest) 0 else dashboardElementViewModel.pendingUploadCount(userId)
            if (pending == 0 || isFinishing) {
                logout()
                return@launch
            }
            AlertDialog.Builder(this@DashboardElementActivity, R.style.AlertDialogTheme)
                .setTitle(R.string.logout_unsynced_title)
                .setMessage(resources.getQuantityString(R.plurals.logout_unsynced_message, pending, pending))
                .setPositiveButton(R.string.sync_now) { _, _ -> logSyncInSharedPrefs() }
                .setNegativeButton(R.string.logout_anyway) { _, _ -> logout() }
                .setNeutralButton(R.string.cancel, null)
                .show()
        }
    }

    fun logout() {
        lifecycleScope.launch {
            dashboardElementViewModel.logout()
            withContext(dispatcherProvider.io) { SecurePrefs.clearCredentials(this@DashboardElementActivity) }
            prefData.setLoggedIn(false)
            prefData.setNotificationShown(false)
            NotificationUtils.cancelAll(this@DashboardElementActivity)
            
            val loginScreen = Intent(this@DashboardElementActivity, LoginActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("fromLogout", true)
            startActivity(loginScreen)
            finish()
        }
    }

    fun showRatingDialog(type: String?, resourceId: String?, title: String?, listener: OnRatingChangeListener?) {
        val f = newInstance(type, resourceId, title)
        val host = (listener as? Fragment)?.takeIf { it.isAdded && !it.childFragmentManager.isStateSaved }
        if (host != null) {
            f.show(host.childFragmentManager, RatingsFragment.TAG)
        } else {
            f.setListener(listener)
            f.show(supportFragmentManager, "")
        }
    }

    override fun onBackStackChanged() {
        val f = supportFragmentManager.findFragmentById(R.id.fragment_container)
        val fragmentTag = f?.tag
        if (f is CoursesFragment) {
            if ("MyCoursesFragment" == fragmentTag) {
                navigationView.menu.findItem(R.id.menu_mycourses)?.isChecked = true
            } else {
                navigationView.menu.findItem(R.id.menu_courses)?.isChecked = true
            }
        } else if (f is ResourcesFragment) {
            if ("MyResourcesFragment" == fragmentTag) {
                navigationView.menu.findItem(R.id.menu_mylibrary)?.isChecked = true
            } else {
                navigationView.menu.findItem(R.id.menu_library)?.isChecked = true
            }
        }
    }

    fun openEnterpriseFragment() {
        val fragment: Fragment = TeamFragment()
        val b = Bundle()
        b.putString("type", "enterprise")
        fragment.arguments = b
        openCallFragment(fragment, "Enterprise")
    }

    override fun onDestroy() {
        supportFragmentManager.removeOnBackStackChangedListener(this)
        super.onDestroy()
    }
}

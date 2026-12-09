package org.ole.planet.myplanet.ui.teams

import android.os.Looper
import androidx.fragment.app.Fragment
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.data.room.dao.TeamLogDao
import org.ole.planet.myplanet.data.room.dao.UserDao
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.UrlUtils
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class TeamDetailFragmentVisitLogTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject lateinit var sharedPrefManager: SharedPrefManager
    @Inject lateinit var userDao: UserDao
    @Inject lateinit var teamLogDao: TeamLogDao

    @Before
    fun setUp() {
        hiltRule.inject()
        UrlUtils.init(sharedPrefManager)
        runBlocking { userDao.upsert(UserEntity(id = "user1", name = "learner")) }
        sharedPrefManager.saveUserInfo("user1", "learner", null, null, null, false, 0L)
    }

    @Test
    fun openingTheTeamPageLogsOneVisit() {
        val controller = Robolectric.buildActivity(TeamDetailHostActivity::class.java).setup()
        open(controller)

        assertEquals(1, awaitVisits(expected = 1))
    }

    @Test
    fun rotationIsTheSameVisit() {
        val controller = Robolectric.buildActivity(TeamDetailHostActivity::class.java).setup()
        open(controller)
        awaitVisits(expected = 1)

        controller.recreate()
        controller.recreate()

        assertEquals(1, awaitVisits(expected = 2))
    }

    @Test
    fun returningThroughTheBackStackIsTheSameVisit() {
        val controller = Robolectric.buildActivity(TeamDetailHostActivity::class.java).setup()
        open(controller)
        awaitVisits(expected = 1)

        val fragmentManager = controller.get().supportFragmentManager
        fragmentManager.beginTransaction()
            .replace(R.id.fragment_container, Fragment())
            .addToBackStack(null)
            .commit()
        fragmentManager.executePendingTransactions()
        fragmentManager.popBackStackImmediate()

        assertEquals(1, awaitVisits(expected = 2))
    }

    @Test
    fun openingTheTeamPageAgainIsANewVisit() {
        val controller = Robolectric.buildActivity(TeamDetailHostActivity::class.java).setup()
        open(controller)
        awaitVisits(expected = 1)

        open(controller)

        assertEquals(2, awaitVisits(expected = 2))
    }

    private fun open(controller: ActivityController<TeamDetailHostActivity>) {
        controller.get().supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, TeamDetailFragment.newInstance("team1", "Team", "local", isMyTeam = true), TAG)
            .commitNow()
    }

    /**
     * The visit is written off the main thread (user lookup, then a Room insert), so wait until [expected]
     * rows appear or a timeout passes, then report what is there. Waiting for a count that should never
     * be reached gives a would-be extra visit the full timeout to show up.
     */
    private fun awaitVisits(expected: Int): Int {
        val deadline = System.currentTimeMillis() + 2_000
        var count: Int
        do {
            shadowOf(Looper.getMainLooper()).idle()
            count = runBlocking { teamLogDao.getTeamVisitsForUsers("team1", listOf("learner")).size }
            if (count >= expected) break
            Thread.sleep(25)
        } while (System.currentTimeMillis() < deadline)
        return count
    }

    private companion object {
        const val TAG = "teamDetail"
    }
}

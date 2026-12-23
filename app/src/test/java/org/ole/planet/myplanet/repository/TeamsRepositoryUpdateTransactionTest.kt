package org.ole.planet.myplanet.repository

import android.app.Application
import android.content.SharedPreferences
import androidx.room.Room
import com.google.gson.Gson
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.data.room.AppDatabase
import org.ole.planet.myplanet.data.room.dao.CourseDao
import org.ole.planet.myplanet.data.room.dao.CourseStepDao
import org.ole.planet.myplanet.data.room.dao.MyLibraryDao
import org.ole.planet.myplanet.data.room.dao.TeamDao
import org.ole.planet.myplanet.data.room.dao.TeamLogDao
import org.ole.planet.myplanet.data.room.dao.TeamTaskDao
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.model.Transaction
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.services.UploadManager
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.services.sync.ServerUrlMapper
import org.ole.planet.myplanet.utils.TestDispatcherProvider
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [26])
class TeamsRepositoryUpdateTransactionTest {

    private lateinit var db: AppDatabase
    private lateinit var teamDao: TeamDao
    private lateinit var repository: TeamsRepositoryImpl

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()

        // Spy the real DAO so writes hit the in-memory DB inside the real transaction, while still
        // allowing a single call to be forced to throw for the rollback test.
        teamDao = spyk(db.teamDao())

        repository = TeamsRepositoryImpl(
            mockk<android.content.Context>(relaxed = true),
            mockk<UserSessionManager>(relaxed = true),
            mockk<UploadManager>(relaxed = true),
            Gson(),
            mockk<SharedPreferences>(relaxed = true),
            mockk<SharedPrefManager>(relaxed = true),
            mockk<ServerUrlMapper>(relaxed = true),
            TestDispatcherProvider(UnconfinedTestDispatcher()),
            mockk<UserRepository>(relaxed = true),
            mockk<dagger.Lazy<ResourcesRepository>>(relaxed = true),
            mockk<TeamLogDao>(relaxed = true),
            mockk<TeamTaskDao>(relaxed = true),
            mockk<MyLibraryDao>(relaxed = true),
            teamDao,
            mockk<CourseDao>(relaxed = true),
            mockk<CourseStepDao>(relaxed = true),
            db,
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun transaction(id: String, amount: Double, date: Long, type: String = "credit") = MyTeam().apply {
        _id = id
        _rev = "1-a"
        teamId = "team"
        docType = "transaction"
        status = "active"
        this.type = type
        this.amount = amount
        this.date = date
        description = id
        imageName = "$id.jpg"
    }

    @Test
    fun `editing updates the list and later balances without a new revision`() = runBlocking {
        teamDao.upsertAll(listOf(transaction("a", 100.0, 1L), transaction("b", 50.0, 2L)))
        val emissions = Channel<List<Transaction>>(Channel.UNLIMITED)
        val job = launch { repository.getTeamTransactionsWithBalance("team", sortAscending = true).collect { emissions.send(it) } }
        assertEquals(listOf(100.0, 150.0), withTimeout(5000) { emissions.receive() }.map { it.balance })

        assertTrue(repository.updateTransaction("a", "debit", "rent", 30.0, 1L).isSuccess)

        val edited = withTimeout(5000) { emissions.receive() }
        assertEquals("rent", edited.first().description)
        assertEquals(listOf(-30.0, 20.0), edited.map { it.balance })
        job.cancel()
    }

    @Test
    fun `editing marks the record for upload and keeps its receipt`() = runBlocking {
        teamDao.upsert(transaction("a", 100.0, 1L))

        repository.updateTransaction("a", "credit", "sale", 12.5, 9L)

        val saved = teamDao.getById("a")!!
        assertTrue(saved.updated)
        assertEquals("a.jpg", saved.imageName)
        assertEquals("1-a", saved._rev)
        assertEquals(9L, saved.date)
        assertEquals(12.5, saved.amount, 0.0)
    }

    @Test
    fun `editing a missing record fails`() = runBlocking {
        assertTrue(repository.updateTransaction("gone", "credit", "sale", 1.0, 1L).isFailure)
        assertTrue(repository.updateTransaction("", "credit", "sale", 1.0, 1L).isFailure)
    }
}

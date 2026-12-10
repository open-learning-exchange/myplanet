package org.ole.planet.myplanet.repository

import android.content.Context
import android.provider.Settings
import com.google.gson.JsonObject
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject as KJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.MainApplication
import org.ole.planet.myplanet.data.api.ApiInterface
import org.ole.planet.myplanet.data.room.dao.CourseActivityDao
import org.ole.planet.myplanet.data.room.dao.OfflineActivityDao
import org.ole.planet.myplanet.data.room.dao.RemovedLogDao
import org.ole.planet.myplanet.data.room.dao.ResourceActivityDao
import org.ole.planet.myplanet.data.room.dao.ResourceOpenCount
import org.ole.planet.myplanet.data.room.dao.UserChallengeActionsDao
import org.ole.planet.myplanet.model.CourseActivity
import org.ole.planet.myplanet.model.OfflineActivity
import org.ole.planet.myplanet.model.RemovedLog
import org.ole.planet.myplanet.model.ResourceActivity
import org.ole.planet.myplanet.model.UserChallengeActions
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.utils.DeviceNameProvider
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.NetworkUtils
import org.ole.planet.myplanet.utils.TestDispatcherProvider
import org.ole.planet.myplanet.utils.TimeProvider
import org.ole.planet.myplanet.utils.UrlUtils

@OptIn(ExperimentalCoroutinesApi::class)
class ActivitiesRepositoryImplTest {

    private lateinit var context: Context
    private lateinit var userRepository: UserRepository
    private lateinit var apiInterface: ApiInterface
    private lateinit var sharedPrefManager: SharedPrefManager
    private lateinit var timeProvider: TimeProvider
    private lateinit var userChallengeActionsDao: UserChallengeActionsDao
    private lateinit var courseActivityDao: CourseActivityDao
    private lateinit var resourceActivityDao: ResourceActivityDao
    private lateinit var offlineActivityDao: OfflineActivityDao
    private lateinit var removedLogDao: RemovedLogDao
    private lateinit var searchActivityDao: org.ole.planet.myplanet.data.room.dao.SearchActivityDao
    private lateinit var deviceNameProvider: DeviceNameProvider
    private lateinit var dispatcherProvider: DispatcherProvider
    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private lateinit var repository: ActivitiesRepositoryImpl

    @Before
    fun setup() {
        Logger.getLogger("io.mockk").level = Level.OFF
        mockkStatic(Settings.Secure::class)
        every { Settings.Secure.getString(any(), Settings.Secure.ANDROID_ID) } returns "mock_android_id"

        mockkObject(NetworkUtils)
        every { NetworkUtils.getUniqueIdentifier() } returns "mock_unique_id"
        every { NetworkUtils.getDeviceName() } returns "mock_device"
        every { NetworkUtils.getCustomDeviceName(any()) } returns "mock_custom_device"

        context = mockk(relaxed = true)
        MainApplication.testContext = context
        userRepository = mockk(relaxed = true)
        val lazyUserRepository = Lazy { userRepository }
        apiInterface = mockk(relaxed = true)
        sharedPrefManager = mockk(relaxed = true)
        timeProvider = mockk(relaxed = true)
        userChallengeActionsDao = mockk(relaxed = true)
        courseActivityDao = mockk(relaxed = true)
        resourceActivityDao = mockk(relaxed = true)
        offlineActivityDao = mockk(relaxed = true)
        removedLogDao = mockk(relaxed = true)
        searchActivityDao = mockk(relaxed = true)
        deviceNameProvider = mockk(relaxed = true)
        every { deviceNameProvider.getCustomDeviceName() } returns "mock_custom_device_provider"
        dispatcherProvider = TestDispatcherProvider(testDispatcher)

        UrlUtils.init(sharedPrefManager)

        repository = ActivitiesRepositoryImpl(
            context,
            dispatcherProvider,
            lazyUserRepository,
            apiInterface,
            sharedPrefManager,
            timeProvider,
            userChallengeActionsDao,
            courseActivityDao,
            resourceActivityDao,
            offlineActivityDao,
            removedLogDao,
            searchActivityDao,
            deviceNameProvider
        )
    }

    @After
    fun tearDown() {
        unmockkObject(NetworkUtils)
        unmockkStatic(Settings.Secure::class)
    }

    @Test
    fun `getOfflineVisitCount returns correct count`() = runTest {
        coEvery { offlineActivityDao.countByUserIdAndType("user1", UserSessionManager.KEY_LOGIN) } returns 5
        val result = repository.getOfflineVisitCount("user1")
        assertEquals(5, result)
    }

    @Test
    fun `getMemberVisitStats returns correct count and last visit`() = runTest {
        coEvery { offlineActivityDao.countByUserIdAndType("user1", UserSessionManager.KEY_LOGIN) } returns 5
        coEvery { offlineActivityDao.getLastVisit("john") } returns 2000L

        val result = repository.getMemberVisitStats("user1", "john")

        assertEquals(5, result.offlineVisitCount)
        assertEquals(2000L, result.lastVisit)
    }

    @Test
    fun `getMemberVisitStats handles null or empty inputs`() = runTest {
        val resultNull = repository.getMemberVisitStats(null, null)
        assertEquals(0, resultNull.offlineVisitCount)
        assertNull(resultNull.lastVisit)

        val resultEmpty = repository.getMemberVisitStats("", "")
        assertEquals(0, resultEmpty.offlineVisitCount)
        assertNull(resultEmpty.lastVisit)
    }

    @Test
    fun `getOfflineLoginCount returns correct count`() = runTest {
        coEvery { offlineActivityDao.countByUserNameAndType("john", UserSessionManager.KEY_LOGIN) } returns 3
        val result = repository.getOfflineLoginCount("john")
        assertEquals(3, result)
    }

    @Test
    fun `getOfflineLogins returns flow of activities`() = runTest {
        val mockActivities = listOf(OfflineActivity().apply { userName = "john" })
        every { offlineActivityDao.observeByUserNameAndType("john", UserSessionManager.KEY_LOGIN) } returns flowOf(mockActivities)

        repository.getOfflineLogins("john").collect {
            assertEquals(mockActivities, it)
        }
    }

    @Test
    fun `getOfflineLogins drops consecutive emissions with identical logins`() = runTest {
        val first = listOf(OfflineActivity().apply { id = "1"; userName = "john"; loginTime = 100L })
        val identical = listOf(OfflineActivity().apply { id = "1"; userName = "john"; loginTime = 100L })
        val changed = listOf(OfflineActivity().apply { id = "1"; userName = "john"; loginTime = 200L })
        every {
            offlineActivityDao.observeByUserNameAndType("john", UserSessionManager.KEY_LOGIN)
        } returns flowOf(first, identical, changed)

        val emissions = repository.getOfflineLogins("john").toList()

        assertEquals(2, emissions.size)
        assertEquals(listOf(100L), emissions[0].map { it.loginTime })
        assertEquals(listOf(200L), emissions[1].map { it.loginTime })
    }

    @Test
    fun `markResourceAdded removes from removedLogDao`() = runTest {
        repository.markResourceAdded("user1", "res1")
        coVerify { removedLogDao.deleteByTypeUserAndDoc("resources", "user1", "res1") }
    }

    @Test
    fun `markResourceRemoved inserts to removedLogDao`() = runTest {
        val slot = slot<RemovedLog>()
        repository.markResourceRemoved("user1", "res1")
        coVerify { removedLogDao.insert(capture(slot)) }
        assertEquals("res1", slot.captured.docId)
        assertEquals("user1", slot.captured.userId)
        assertEquals("resources", slot.captured.type)
    }

    @Test
    fun `logCourseVisit inserts course activity`() = runTest {
        every { timeProvider.now() } returns 123456789L
        val mockUser = UserEntity().apply {
            parentCode = "parent"
            planetCode = "planet"
        }
        coEvery { userRepository.getUserByName("user1") } returns mockUser

        val slot = slot<CourseActivity>()
        repository.logCourseVisit("course1", "Course Title", "user1")

        coVerify { courseActivityDao.insert(capture(slot)) }
        assertEquals("course1", slot.captured.courseId)
        assertEquals("Course Title", slot.captured.title)
        assertEquals("user1", slot.captured.user)
        assertEquals("visit", slot.captured.type)
        assertEquals("parent", slot.captured.parentCode)
        assertEquals("planet", slot.captured.createdOn)
        assertEquals(123456789L, slot.captured.time)
    }

    @Test
    fun `logLogin inserts offline activity`() = runTest {
        every { timeProvider.now() } returns 123456789L
        val slot = slot<OfflineActivity>()
        repository.logLogin("user1", "john", "parent", "planet")

        coVerify { offlineActivityDao.insert(capture(slot)) }
        assertEquals("user1", slot.captured.userId)
        assertEquals("john", slot.captured.userName)
        assertEquals("parent", slot.captured.parentCode)
        assertEquals("planet", slot.captured.createdOn)
        assertEquals(UserSessionManager.KEY_LOGIN, slot.captured.type)
        assertEquals("Member login on offline application", slot.captured.description)
        assertEquals(123456789L, slot.captured.loginTime)
    }

    @Test
    fun `insertLoginActivitiesFromSync keeps a logout that has not uploaded yet`() = runTest {
        val local = OfflineActivity().apply {
            id = "act1"; _id = "remote1"; _rev = "1-a"; type = "login"; userName = "john"; loginTime = 100L; logoutTime = 500L; isUpdated = true
        }
        coEvery { offlineActivityDao.getByRemoteIds(listOf("remote1")) } returns listOf(local)
        val saved = slot<List<OfflineActivity>>()
        coEvery { offlineActivityDao.upsertAll(capture(saved)) } returns Unit
        val serverDoc = JsonObject().apply {
            addProperty("_id", "remote1"); addProperty("_rev", "2-b"); addProperty("type", "login")
            addProperty("user", "john"); addProperty("loginTime", 100L); addProperty("logoutTime", 0L)
        }

        repository.insertLoginActivitiesFromSync(listOf(serverDoc))

        val activity = saved.captured.single()
        assertEquals(500L, activity.logoutTime)
        assertEquals("2-b", activity._rev)
        assertTrue(activity.isUpdated)
    }

    @Test
    fun `logLogout updates logout time`() = runTest {
        every { timeProvider.now() } returns 987654321L
        val mockActivity = OfflineActivity().apply { id = "act1" }
        coEvery { offlineActivityDao.getLatestByTypeAndUserName(UserSessionManager.KEY_LOGIN, "john") } returns mockActivity

        repository.logLogout("john")

        coVerify { offlineActivityDao.updateLogoutTime("act1", 987654321L) }
        coVerify(exactly = 0) { offlineActivityDao.getLatestByType(any()) }
    }

    @Test
    fun `getGlobalLastVisit returns correct value`() = runTest {
        coEvery { offlineActivityDao.getGlobalLastVisit() } returns 1000L
        val result = repository.getGlobalLastVisit()
        assertEquals(1000L, result)
    }

    @Test
    fun `getLastVisit returns correct value`() = runTest {
        coEvery { offlineActivityDao.getLastVisit("john") } returns 2000L
        val result = repository.getLastVisit("john")
        assertEquals(2000L, result)
    }

    @Test
    fun `getLastVisits returns map of last visits`() = runTest {
        val userNames = listOf("john", "alice")
        coEvery { offlineActivityDao.getLastVisits(userNames) } returns listOf(
            org.ole.planet.myplanet.data.room.dao.UserLastVisit("john", 1000L),
            org.ole.planet.myplanet.data.room.dao.UserLastVisit("alice", 2000L)
        )

        val result = repository.getLastVisits(userNames)

        assertEquals(2, result.size)
        assertEquals(1000L, result["john"])
        assertEquals(2000L, result["alice"])
    }

    @Test
    fun `getOfflineVisitCounts returns map of visit counts`() = runTest {
        val userIds = listOf("u1", "u2")
        coEvery {
            offlineActivityDao.countByUserIdsAndType(userIds, UserSessionManager.KEY_LOGIN)
        } returns listOf(
            org.ole.planet.myplanet.data.room.dao.UserCount("u1", 5),
            org.ole.planet.myplanet.data.room.dao.UserCount("u2", 3)
        )

        val result = repository.getOfflineVisitCounts(userIds)

        assertEquals(2, result.size)
        assertEquals(5, result["u1"])
        assertEquals(3, result["u2"])
    }

    @Test
    fun `logResourceOpen inserts resource activity`() = runTest {
        every { timeProvider.now() } returns 123456789L
        val slot = slot<ResourceActivity>()
        repository.logResourceOpen("john", "parent", "planet", "Res Title", "res1", "pdf")

        coVerify { resourceActivityDao.insert(capture(slot)) }
        assertEquals("john", slot.captured.user)
        assertEquals("parent", slot.captured.parentCode)
        assertEquals("planet", slot.captured.createdOn)
        assertEquals("Res Title", slot.captured.title)
        assertEquals("res1", slot.captured.resourceId)
        assertEquals("pdf", slot.captured.type)
        assertEquals(123456789L, slot.captured.time)
    }

    @Test
    fun `getResourceOpenCount returns correct count`() = runTest {
        coEvery { resourceActivityDao.countByUserAndType("john", "pdf") } returns 10L
        val result = repository.getResourceOpenCount("john", "pdf")
        assertEquals(10L, result)
    }

    @Test
    fun `getResourceOpenCount without type defaults to visit`() = runTest {
        coEvery { resourceActivityDao.countByUserAndType("john", UserSessionManager.KEY_RESOURCE_OPEN) } returns 7L
        val result = repository.getResourceOpenCount("john")
        assertEquals(7L, result)
    }

    @Test
    fun `getMostOpenedResource returns null when no activities`() = testScope.runTest {
        coEvery { resourceActivityDao.getMostOpenedResource("john", "pdf") } returns null
        val result = repository.getMostOpenedResource("john", "pdf")
        assertNull(result)
    }

    @Test
    fun `getMostOpenedResource returns correct pair`() = testScope.runTest {
        val countObj = ResourceOpenCount("Res 1", 2)
        coEvery { resourceActivityDao.getMostOpenedResource("john", "pdf") } returns countObj

        val result = repository.getMostOpenedResource("john", "pdf")

        assertEquals("Res 1", result?.first)
        assertEquals(2, result?.second)
    }

    @Test
    fun `getMostOpenedResource without type defaults to visit`() = testScope.runTest {
        coEvery {
            resourceActivityDao.getMostOpenedResource("john", UserSessionManager.KEY_RESOURCE_OPEN)
        } returns ResourceOpenCount("Res 1", 1)

        val result = repository.getMostOpenedResource("john")

        assertEquals("Res 1", result?.first)
        assertEquals(1, result?.second)
    }

    @Test
    fun `getProfileActivityStats aggregates mostOpened lastVisit and openCount`() = testScope.runTest {
        coEvery {
            resourceActivityDao.getMostOpenedResource("john", UserSessionManager.KEY_RESOURCE_OPEN)
        } returns ResourceOpenCount("Res 1", 1)
        coEvery { offlineActivityDao.getGlobalLastVisit() } returns 999999L
        coEvery { offlineActivityDao.getLastVisit("john") } returns 123456L
        coEvery { resourceActivityDao.countByUserAndType("john", UserSessionManager.KEY_RESOURCE_OPEN) } returns 3L

        val stats = repository.getProfileActivityStats("john")

        assertEquals("Res 1", stats.mostOpenedResource?.first)
        assertEquals(1, stats.mostOpenedResource?.second)
        assertEquals(123456L, stats.lastVisit)
        assertEquals(3L, stats.resourceOpenCount)
    }

    @Test
    fun `recordSyncUserChallengeAction inserts action`() = runTest {
        coEvery { timeProvider.now() } returns 5000L
        val slot = slot<UserChallengeActions>()

        repository.recordSyncUserChallengeAction("user1")

        coVerify { userChallengeActionsDao.insert(capture(slot)) }
        assertEquals("user1", slot.captured.userId)
        assertEquals("sync", slot.captured.actionType)
        assertNull(slot.captured.resourceId)
        assertEquals(5000L, slot.captured.time)
    }

    @Test
    fun `recordSyncActivity inserts resource activity`() = runTest {
        every { timeProvider.now() } returns 123456789L
        val mockUser = UserEntity().apply {
            id = "user1"
            name = "john"
            parentCode = "parent"
            planetCode = "planet"
        }
        coEvery { userRepository.getUserById("user1") } returns mockUser

        val slot = slot<ResourceActivity>()
        repository.recordSyncActivity("user1")

        coVerify { resourceActivityDao.insert(capture(slot)) }
        assertEquals("john", slot.captured.user)
        assertEquals("parent", slot.captured.parentCode)
        assertEquals("planet", slot.captured.createdOn)
        assertEquals("sync", slot.captured.type)
        assertEquals(123456789L, slot.captured.time)
    }

    @Test
    fun `recordSyncActivity does nothing for guest users`() = runTest {
        val mockUser = UserEntity().apply { id = "guest123" }
        coEvery { userRepository.getUserById("guest123") } returns mockUser

        repository.recordSyncActivity("guest123")

        coVerify(exactly = 0) { resourceActivityDao.insert(any()) }
    }

    @Test
    fun `hasUserSyncAction returns true when sync completed`() = runTest {
        coEvery { userChallengeActionsDao.countByUserAndType("user1", "sync") } returns 1
        val result = repository.hasUserSyncAction("user1")
        assertTrue(result)
    }

    @Test
    fun `hasUserSyncAction returns false when userId is null`() = runTest {
        val result = repository.hasUserSyncAction(null)
        assertFalse(result)
    }

    @Test
    fun `hasUserCompletedSync returns false when userId is empty`() = runTest {
        val result = repository.hasUserCompletedSync("")
        assertFalse(result)
    }

    @Test
    fun `getPendingCourseActivityUploads returns correct list`() = runTest {
        val mockList = listOf(CourseActivity())
        coEvery { courseActivityDao.getPendingUploads() } returns mockList

        val result = repository.getPendingCourseActivityUploads()
        assertEquals(mockList, result)
    }

    @Test
    fun `markCourseActivityUploaded returns true on success`() = runTest {
        coEvery { courseActivityDao.markUploaded("local1", "remote1", "rev1") } returns 1
        val result = repository.markCourseActivityUploaded("local1", "remote1", "rev1")
        assertTrue(result)
    }

    @Test
    fun `markCourseActivityUploaded returns false on failure`() = runTest {
        coEvery { courseActivityDao.markUploaded("local1", "remote1", "rev1") } returns 0
        val result = repository.markCourseActivityUploaded("local1", "remote1", "rev1")
        assertFalse(result)
    }

    private fun loginDoc(
        id: String,
        loginTime: Long,
        userName: String,
        rev: String = "rev-$id"
    ): JsonObject = JsonObject().apply {
        addProperty("_id", id)
        addProperty("_rev", rev)
        addProperty("loginTime", loginTime)
        addProperty("user", userName)
        addProperty("type", "login")
    }

    @Test
    fun `insertLoginActivitiesFromSync collects lookup keys in a single pass`() = runTest {
        val docs = listOf(
            loginDoc("a1", 100L, "alice"),
            loginDoc("a2", 200L, "bob"),
            loginDoc("a1", 100L, "alice")
        )
        coEvery { offlineActivityDao.getByRemoteIds(listOf("a1", "a2")) } returns emptyList()
        coEvery {
            offlineActivityDao.getByLoginTimesAndUserNames(listOf(100L, 200L), listOf("alice", "bob"))
        } returns emptyList()

        repository.insertLoginActivitiesFromSync(docs)

        coVerify(exactly = 1) { offlineActivityDao.getByRemoteIds(listOf("a1", "a2")) }
        coVerify(exactly = 1) {
            offlineActivityDao.getByLoginTimesAndUserNames(listOf(100L, 200L), listOf("alice", "bob"))
        }
        val slot = slot<List<OfflineActivity>>()
        coVerify(exactly = 1) { offlineActivityDao.upsertAll(capture(slot)) }
        assertEquals(3, slot.captured.size)
    }

    @Test
    fun `insertLoginActivitiesFromSync dedupes ids loginTimes and userNames`() = runTest {
        val docs = listOf(
            loginDoc("a1", 100L, "alice"),
            loginDoc("a1", 100L, "alice")
        )
        coEvery { offlineActivityDao.getByRemoteIds(listOf("a1")) } returns emptyList()
        coEvery {
            offlineActivityDao.getByLoginTimesAndUserNames(listOf(100L), listOf("alice"))
        } returns emptyList()

        repository.insertLoginActivitiesFromSync(docs)

        coVerify(exactly = 1) { offlineActivityDao.getByRemoteIds(listOf("a1")) }
        coVerify(exactly = 1) {
            offlineActivityDao.getByLoginTimesAndUserNames(listOf(100L), listOf("alice"))
        }
        val slot = slot<List<OfflineActivity>>()
        coVerify(exactly = 1) { offlineActivityDao.upsertAll(capture(slot)) }
        assertEquals(2, slot.captured.size)
    }

    @Test
    fun `insertLoginActivitiesFromSync skips design docs and empty keys`() = runTest {
        val docs = listOf(
            JsonObject().apply { addProperty("_id", "_design/someview") },
            JsonObject().apply { addProperty("_id", "") },
            loginDoc("a1", 100L, "alice")
        )
        coEvery { offlineActivityDao.getByRemoteIds(listOf("a1")) } returns emptyList()
        coEvery {
            offlineActivityDao.getByLoginTimesAndUserNames(listOf(100L), listOf("alice"))
        } returns emptyList()

        repository.insertLoginActivitiesFromSync(docs)

        coVerify(exactly = 1) { offlineActivityDao.getByRemoteIds(listOf("a1")) }
        val slot = slot<List<OfflineActivity>>()
        coVerify(exactly = 1) { offlineActivityDao.upsertAll(capture(slot)) }
        assertEquals(2, slot.captured.size)
    }

    @Test
    fun `insertLoginActivitiesFromSync returns early when only design docs`() = runTest {
        val docs = listOf(JsonObject().apply { addProperty("_id", "_design/someview") })

        repository.insertLoginActivitiesFromSync(docs)

        coVerify(exactly = 0) { offlineActivityDao.getByRemoteIds(any()) }
        coVerify(exactly = 0) { offlineActivityDao.getByLoginTimesAndUserNames(any(), any()) }
        coVerify(exactly = 0) { offlineActivityDao.upsertAll(any()) }
    }

    @Test
    fun `uploadActivities serializes customDeviceName using deviceNameProvider`() = testScope.runTest {
        val mockActivity = OfflineActivity().apply {
            id = "act1"
            userId = "user1"
            userName = "john"
            type = "login"
            loginTime = 1000L
        }
        coEvery { offlineActivityDao.getPendingLoginUploads() } returns listOf(mockActivity)

        val postedBodySlot = slot<KJsonObject>()
        val mockResponse = mockk<retrofit2.Response<KJsonObject>>()
        every { mockResponse.isSuccessful } returns true
        every { mockResponse.code() } returns 200
        every { mockResponse.body() } returns buildJsonObject { put("ok", true) }
        coEvery {
            apiInterface.postDoc(
                any(),
                eq("application/json"),
                any(),
                capture(postedBodySlot)
            )
        } returns mockResponse
        coEvery { offlineActivityDao.getByIds(listOf("act1")) } returns listOf(mockActivity)

        repository.uploadActivities()

        assertEquals(
            "mock_custom_device_provider",
            (postedBodySlot.captured["customDeviceName"] as? JsonPrimitive)?.content
        )
    }

    private fun loggedOut() = OfflineActivity().apply {
        id = "act1"; _id = "remote1"; _rev = "1-a"; userId = "user1"; userName = "john"
        type = "login"; loginTime = 1000L; logoutTime = 2000L; isUpdated = true
    }

    @Test
    fun `uploadActivities keeps a logout update pending when the server errors`() = testScope.runTest {
        val login = loggedOut()
        coEvery { offlineActivityDao.getPendingLoginUploads() } returns listOf(login)
        coEvery { offlineActivityDao.getByIds(listOf("act1")) } returns listOf(login)
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns retrofit2.Response.error(500, "".toResponseBody(null))

        repository.uploadActivities()

        coVerify(exactly = 0) { offlineActivityDao.upsertAll(any()) }
    }

    @Test
    fun `uploadActivities stops resending a logout update the server rejects for good`() = testScope.runTest {
        val login = loggedOut()
        coEvery { offlineActivityDao.getPendingLoginUploads() } returns listOf(login)
        coEvery { offlineActivityDao.getByIds(listOf("act1")) } returns listOf(login)
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns retrofit2.Response.error(400, "".toResponseBody(null))

        repository.uploadActivities()

        val saved = slot<List<OfflineActivity>>()
        coVerify { offlineActivityDao.upsertAll(capture(saved)) }
        assertFalse(saved.captured.single().isUpdated)
    }

    @Test
    fun `uploadActivities creates a new login under its local id`() = testScope.runTest {
        val login = OfflineActivity().apply { id = "local-login"; userId = "user1"; userName = "john"; type = "login"; loginTime = 1000L }
        coEvery { offlineActivityDao.getPendingLoginUploads() } returns listOf(login)
        coEvery { offlineActivityDao.getByIds(listOf("local-login")) } returns listOf(login)
        val posted = slot<KJsonObject>()
        coEvery { apiInterface.postDoc(any(), any(), any(), capture(posted)) } returns
            retrofit2.Response.success(buildJsonObject { put("id", "local-login"); put("rev", "1-a") })

        repository.uploadActivities()

        assertEquals("local-login", (posted.captured["_id"] as? JsonPrimitive)?.content)
        val saved = slot<List<OfflineActivity>>()
        coVerify { offlineActivityDao.upsertAll(capture(saved)) }
        assertEquals("1-a", saved.captured.single()._rev)
    }

    @Test
    fun `uploadActivities resend after a lost response overwrites its own login instead of duplicating it`() = testScope.runTest {
        val login = OfflineActivity().apply { id = "local-login"; userId = "user1"; userName = "john"; type = "login"; loginTime = 1000L; logoutTime = 2000L }
        coEvery { offlineActivityDao.getPendingLoginUploads() } returns listOf(login)
        coEvery { offlineActivityDao.getByIds(listOf("local-login")) } returns listOf(login)
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns
            retrofit2.Response.error(409, "".toResponseBody(null))
        coEvery { apiInterface.getJsonObject(any(), match { it.endsWith("/login_activities/local-login") }) } returns
            retrofit2.Response.success(buildJsonObject { put("_id", "local-login"); put("_rev", "1-first-send") })
        val put = slot<KJsonObject>()
        coEvery { apiInterface.putDoc(any(), any(), match { it.endsWith("/login_activities/local-login") }, capture(put)) } returns
            retrofit2.Response.success(buildJsonObject { put("id", "local-login"); put("rev", "2-b") })

        repository.uploadActivities()

        assertEquals("1-first-send", (put.captured["_rev"] as? JsonPrimitive)?.content)
        assertEquals("2000", (put.captured["logoutTime"] as? JsonPrimitive)?.content)
        val saved = slot<List<OfflineActivity>>()
        coVerify { offlineActivityDao.upsertAll(capture(saved)) }
        assertEquals("local-login", saved.captured.single()._id)
        assertEquals("2-b", saved.captured.single()._rev)
        coVerify(exactly = 1) { apiInterface.postDoc(any(), any(), any(), any()) }
    }

    @Test
    fun `uploadActivities leaves a login pending when the server copy was edited since the first send`() = testScope.runTest {
        val login = OfflineActivity().apply { id = "local-login"; userId = "user1"; userName = "john"; type = "login"; loginTime = 1000L }
        coEvery { offlineActivityDao.getPendingLoginUploads() } returns listOf(login)
        coEvery { offlineActivityDao.getByIds(listOf("local-login")) } returns listOf(login)
        coEvery { apiInterface.postDoc(any(), any(), any(), any()) } returns
            retrofit2.Response.error(409, "".toResponseBody(null))
        coEvery { apiInterface.getJsonObject(any(), match { it.endsWith("/login_activities/local-login") }) } returns
            retrofit2.Response.success(buildJsonObject { put("_id", "local-login"); put("_rev", "2-edited") })

        repository.uploadActivities()

        coVerify(exactly = 0) { apiInterface.putDoc(any(), any(), any(), any()) }
    }

    @Test
    fun `uploadMyPlanetActivities posts activities and usage stats when existing doc found`() = testScope.runTest {
        val usageStatsManager = mockk<android.app.usage.UsageStatsManager>(relaxed = true)
        every { context.getSystemService(Context.USAGE_STATS_SERVICE) } returns usageStatsManager
        every { usageStatsManager.queryUsageStats(any(), any(), any()) } returns emptyList()

        val mockResponseBody = buildJsonObject {
            putJsonArray("usages") { }
        }
        val mockResponse = mockk<retrofit2.Response<KJsonObject>>()
        every { mockResponse.body() } returns mockResponseBody
        coEvery { apiInterface.getJsonObject(any(), any()) } returns mockResponse

        val userModel = UserEntity().apply {
            parentCode = "parent"
            planetCode = "planet"
        }

        repository.uploadMyPlanetActivities(userModel)

        coVerify(exactly = 2) { apiInterface.postDoc(any(), eq("application/json"), any(), any()) }
        coVerify(exactly = 1) { apiInterface.getJsonObject(any(), any()) }
    }

    @Test
    fun `uploadMyPlanetActivities posts fallback activities when no existing doc found`() = testScope.runTest {
        val usageStatsManager = mockk<android.app.usage.UsageStatsManager>(relaxed = true)
        every { context.getSystemService(Context.USAGE_STATS_SERVICE) } returns usageStatsManager
        every { usageStatsManager.queryUsageStats(any(), any(), any()) } returns emptyList()

        val mockResponse = mockk<retrofit2.Response<KJsonObject>>()
        every { mockResponse.body() } returns null
        coEvery { apiInterface.getJsonObject(any(), any()) } returns mockResponse

        val userModel = UserEntity().apply {
            parentCode = "parent"
            planetCode = "planet"
        }

        repository.uploadMyPlanetActivities(userModel)

        coVerify(exactly = 2) { apiInterface.postDoc(any(), eq("application/json"), any(), any()) }
        coVerify(exactly = 1) { apiInterface.getJsonObject(any(), any()) }
    }

    @Test
    fun `insertLoginActivitiesFromSync skips fallback lookup when keys missing`() = runTest {
        val docs = listOf(
            JsonObject().apply {
                addProperty("_id", "a1")
                addProperty("_rev", "rev-a1")
            }
        )
        coEvery { offlineActivityDao.getByRemoteIds(listOf("a1")) } returns emptyList()

        repository.insertLoginActivitiesFromSync(docs)

        coVerify(exactly = 0) {
            offlineActivityDao.getByLoginTimesAndUserNames(any(), any())
        }
        val slot = slot<List<OfflineActivity>>()
        coVerify(exactly = 1) { offlineActivityDao.upsertAll(capture(slot)) }
        assertEquals(1, slot.captured.size)
    }
}

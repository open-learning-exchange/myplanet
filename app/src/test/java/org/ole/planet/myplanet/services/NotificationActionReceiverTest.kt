package org.ole.planet.myplanet.services

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.mockk.clearAllMocks
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.repository.NotificationsRepository
import org.ole.planet.myplanet.ui.settings.SettingsActivity
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.NotificationUtils
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationActionReceiverTest {

    private lateinit var receiver: NotificationActionReceiver
    private lateinit var mockContext: Context
    private lateinit var testDispatcher: CoroutineDispatcher
    private lateinit var testScope: TestScope

    private val mockNotificationsRepository: NotificationsRepository = mockk(relaxed = true)
    private val mockBroadcastService: BroadcastService = mockk(relaxed = true)
    private var mockDispatcherProvider: DispatcherProvider = mockk(relaxed = true)
    private lateinit var mockNotificationUtils: NotificationUtils.NotificationManager

    companion object {
        @BeforeClass
        @JvmStatic
        fun setUpClass() {
            mockkObject(NotificationUtils)
        }

        @AfterClass
        @JvmStatic
        fun tearDownClass() {
            unmockkObject(NotificationUtils)
        }
    }

    @Before
    fun setUp() {
        clearAllMocks()

        testDispatcher = StandardTestDispatcher()
        testScope = TestScope(testDispatcher)

        mockContext = spyk(ApplicationProvider.getApplicationContext())
        every { mockContext.startActivity(any()) } returns Unit

        every { mockDispatcherProvider.main } returns testDispatcher
        every { mockDispatcherProvider.io } returns testDispatcher
        every { mockDispatcherProvider.default } returns testDispatcher
        every { mockDispatcherProvider.unconfined } returns testDispatcher

        mockNotificationUtils = mockk(relaxed = true)
        every { NotificationUtils.getInstance(any()) } returns mockNotificationUtils

        receiver = spyk(NotificationActionReceiver().apply {
            notificationsRepository = mockNotificationsRepository
            broadcastService = mockBroadcastService
            dispatcherProvider = mockDispatcherProvider
            applicationScope = testScope
        })
        try {
            val injectedField = Hilt_NotificationActionReceiver::class.java.getDeclaredField("injected")
            injectedField.isAccessible = true
            injectedField.set(receiver, true)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Test
    fun `test markNotificationAsRead calls repository and clears notification`() = testScope.runTest {
        val notificationId = "test_notification_id"

        receiver.markNotificationAsRead(mockContext, notificationId)

        advanceUntilIdle()

        coVerify { mockNotificationsRepository.markNotificationsAsRead(setOf(notificationId)) }
        coVerify { mockBroadcastService.sendBroadcast(match { it.action == "org.ole.planet.myplanet.NOTIFICATION_READ_FROM_SYSTEM_LOCAL" }) }
    }

    @Test
    fun `test onReceive ACTION_MARK_AS_READ`() = testScope.runTest {
        val notificationId = "test_id"
        val mockIntent = Intent(NotificationUtils.ACTION_MARK_AS_READ)
        mockIntent.putExtra(NotificationUtils.EXTRA_NOTIFICATION_ID, notificationId)

        val pendingResult = mockk<BroadcastReceiver.PendingResult>(relaxed = true)
        every { receiver.goAsync() } returns pendingResult

        receiver.onReceive(mockContext, mockIntent)
        advanceUntilIdle()

        coVerify { mockNotificationsRepository.markNotificationsAsRead(setOf(notificationId)) }
        verify { mockNotificationUtils.clearNotification(notificationId) }
        verify { pendingResult.finish() }
    }

    @Test
    fun `test onReceive ACTION_STORAGE_SETTINGS`() = testScope.runTest {
        val notificationId = "test_id"
        val mockIntent = Intent(NotificationUtils.ACTION_STORAGE_SETTINGS)
        mockIntent.putExtra(NotificationUtils.EXTRA_NOTIFICATION_ID, notificationId)

        val pendingResult = mockk<BroadcastReceiver.PendingResult>(relaxed = true)
        every { receiver.goAsync() } returns pendingResult

        receiver.onReceive(mockContext, mockIntent)
        advanceUntilIdle()

        coVerify { mockNotificationsRepository.markNotificationsAsRead(setOf(notificationId)) }
        val intentList = mutableListOf<Intent>()
        verify { mockContext.startActivity(capture(intentList)) }
        assert(intentList.any {
            it.component?.className == SettingsActivity::class.java.name &&
                it.getBooleanExtra(SettingsActivity.EXTRA_OPEN_STORAGE_BREAKDOWN, false)
        })
        verify { mockNotificationUtils.clearNotification(notificationId) }
        verify { pendingResult.finish() }
    }

    @Test
    fun `test onReceive ACTION_OPEN_NOTIFICATION`() = testScope.runTest {
        val notificationId = "test_id"
        val notificationType = "type"
        val relatedId = "related_id"

        val mockIntent = Intent(NotificationUtils.ACTION_OPEN_NOTIFICATION)
        mockIntent.putExtra(NotificationUtils.EXTRA_NOTIFICATION_ID, notificationId)
        mockIntent.putExtra(NotificationUtils.EXTRA_NOTIFICATION_TYPE, notificationType)
        mockIntent.putExtra(NotificationUtils.EXTRA_RELATED_ID, relatedId)

        val pendingResult = mockk<BroadcastReceiver.PendingResult>(relaxed = true)
        every { receiver.goAsync() } returns pendingResult

        receiver.onReceive(mockContext, mockIntent)
        advanceUntilIdle()

        coVerify { mockNotificationsRepository.markNotificationsAsRead(setOf(notificationId)) }
        val intentList = mutableListOf<Intent>()
        verify { mockContext.startActivity(capture(intentList)) }
        val targetIntent = intentList.find { it.getStringExtra("notification_type") == notificationType }
        assert(targetIntent != null)
        assert(targetIntent?.getStringExtra("notification_type") == notificationType)
        assert(targetIntent?.getStringExtra("notification_id") == notificationId)
        assert(targetIntent?.getStringExtra("related_id") == relatedId)

        verify { mockNotificationUtils.clearNotification(notificationId) }
        verify { pendingResult.finish() }
    }

    @Test
    fun `test onReceive calls finish when notification action throws exception`() = testScope.runTest {
        val notificationId = "test_id"
        val mockIntent = Intent(NotificationUtils.ACTION_MARK_AS_READ)
        mockIntent.putExtra(NotificationUtils.EXTRA_NOTIFICATION_ID, notificationId)

        mockkStatic(android.util.Log::class)
        try {
            every { android.util.Log.e(any(), any(), any()) } returns 0

            every { mockNotificationUtils.clearNotification(notificationId) } throws RuntimeException("Clear error")

            val pendingResult = mockk<BroadcastReceiver.PendingResult>(relaxed = true)
            every { receiver.goAsync() } returns pendingResult

            receiver.onReceive(mockContext, mockIntent)
            advanceUntilIdle()

            verify { android.util.Log.e("NotificationActionReceiver", "broadcast work failed", any()) }
            verify { pendingResult.finish() }
        } finally {
            unmockkStatic(android.util.Log::class)
        }
    }

    @Test
    fun `test markNotificationAsRead dispatches system broadcast immediately without virtual time delay`() = testScope.runTest {
        val notificationId = "id"

        receiver.markNotificationAsRead(mockContext, notificationId)
        runCurrent()

        verify {
            mockContext.sendBroadcast(match {
                it.action == "org.ole.planet.myplanet.NOTIFICATION_READ_FROM_SYSTEM" &&
                        it.getStringExtra("notification_id") == notificationId
            })
        }
        assertEquals(0L, currentTime)
    }

    @Test
    fun `test markNotificationAsRead with null notificationId does not send broadcast`() = testScope.runTest {
        receiver.markNotificationAsRead(mockContext, null)
        runCurrent()

        verify(exactly = 0) { mockContext.sendBroadcast(any()) }
        assertEquals(0L, currentTime)
    }
}

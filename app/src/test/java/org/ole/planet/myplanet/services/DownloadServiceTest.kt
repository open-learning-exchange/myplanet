package org.ole.planet.myplanet.services

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkRequest
import androidx.work.impl.WorkManagerImpl
import io.mockk.clearAllMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import java.lang.reflect.Field
import java.time.Duration
import javax.inject.Provider
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.model.Download
import org.ole.planet.myplanet.utils.DownloadUtils
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DownloadServiceTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            mockkStatic(ContextCompat::class)
            mockkObject(DownloadUtils)
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() {
            unmockkStatic(ContextCompat::class)
            unmockkObject(DownloadUtils)
        }
    }

    private var originalSdkInt: Int = 0
    private lateinit var mockPreferences: SharedPreferences

    @Before
    fun setUp() {
        clearAllMocks()
        originalSdkInt = Build.VERSION.SDK_INT
        mockPreferences = mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        // Reset SDK version for other tests that might run in same VM
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", originalSdkInt)
    }

    // --- Tests for startService ---

    @Test
    fun `test startService starts foreground service when API is less than S`() {
        val mContext = mockk<Context>(relaxed = true)
        every { ContextCompat.startForegroundService(any(), any()) } returns mockk()
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.R)

        DownloadService.startService(mContext, "test_urls", false)

        verify { ContextCompat.startForegroundService(mContext, any()) }
    }

    @Test
    fun `test startService starts foreground service for Activity context on Android S and above`() {
        val mockActivity: Activity = mockk(relaxed = true)
        every { ContextCompat.startForegroundService(any(), any()) } returns mockk()
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.S)

        DownloadService.startService(mockActivity, "test_urls", false)

        verify { ContextCompat.startForegroundService(mockActivity, any()) }
    }

    @Test
    fun `test startService starts foreground service on Android 14 when background restricted is false`() {
        val applicationContext = ApplicationProvider.getApplicationContext<Context>()
        val mockActivityManager = mockk<ActivityManager>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns applicationContext
        every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns mockActivityManager
        every { mockActivityManager.isBackgroundRestricted } returns false
        every { ContextCompat.startForegroundService(any(), any()) } returns mockk()
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

        DownloadService.startService(context, "test_urls", false)

        verify { ContextCompat.startForegroundService(context, any()) }
    }

    @Test
    fun `test startService enqueues worker on Android 14 when background restricted is true`() {
        mockkStatic(WorkManagerImpl::class)
        try {
            val mockActivityManager = mockk<ActivityManager>(relaxed = true)
            val context = mockk<Context>(relaxed = true)
            val app = ApplicationProvider.getApplicationContext<Application>()

            val mockWorkManager = mockk<WorkManagerImpl>(relaxed = true)
            every { WorkManagerImpl.getInstance(any()) } returns mockWorkManager
            val slotRequest = slot<WorkRequest>()
            every { mockWorkManager.enqueue(capture(slotRequest)) } returns mockk()

            every { context.applicationContext } returns app
            every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns mockActivityManager
            every { mockActivityManager.isBackgroundRestricted } returns true

            every { ContextCompat.startForegroundService(any(), any()) } returns mockk()

            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

            DownloadService.startService(context, "test_urls_from_background", false)

            verify(exactly = 0) { ContextCompat.startForegroundService(any(), any()) }
            verify { mockWorkManager.enqueue(any<WorkRequest>()) }

            val req = slotRequest.captured as OneTimeWorkRequest
            assertEquals("test_urls_from_background", req.workSpec.input.getString("urls_key"))
        } finally {
            unmockkStatic(WorkManagerImpl::class)
        }
    }

    @Test
    fun `test startService enqueues worker if startForegroundService throws exception`() {
        mockkStatic(WorkManagerImpl::class)
        try {
            val mockActivityManager = mockk<ActivityManager>(relaxed = true)
            val context = mockk<Context>(relaxed = true)
            val app = ApplicationProvider.getApplicationContext<Application>()

            val mockWorkManager = mockk<WorkManagerImpl>(relaxed = true)
            every { WorkManagerImpl.getInstance(any()) } returns mockWorkManager
            val slotRequest = slot<WorkRequest>()
            every { mockWorkManager.enqueue(capture(slotRequest)) } returns mockk()

            every { context.applicationContext } returns app
            every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns mockActivityManager
            every { mockActivityManager.isBackgroundRestricted } returns false

            // Throw exception to trigger fallback
            every { ContextCompat.startForegroundService(any(), any()) } throws IllegalStateException("Foreground exception")
            every { context.startService(any()) } throws IllegalStateException("Service exception")

            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

            try {
                DownloadService.startService(context, "test_urls_fallback", true)
            } catch (e: Exception) {
                // expected
            }

            verify { ContextCompat.startForegroundService(any(), any()) }
            verify { mockWorkManager.enqueue(any<WorkRequest>()) }

            val req = slotRequest.captured as OneTimeWorkRequest
            assertEquals("test_urls_fallback", req.workSpec.input.getString("urls_key"))
        } finally {
            unmockkStatic(WorkManagerImpl::class)
        }
    }

    private fun handedOverWork(service: DownloadService, pending: Set<String> = emptySet(), block: () -> Unit): List<OneTimeWorkRequest> {
        mockkStatic(WorkManagerImpl::class)
        try {
            val workManager = mockk<WorkManagerImpl>(relaxed = true)
            val requests = mutableListOf<WorkRequest>()
            every { WorkManagerImpl.getInstance(any()) } returns workManager
            every { workManager.enqueue(capture(requests)) } returns mockk()
            ReflectionHelpers.setField(service, "preferencesProvider", Provider { mockPreferences })
            every { mockPreferences.getStringSet(any(), any()) } returns emptySet()
            every { mockPreferences.getStringSet(DownloadService.PRIORITY_DOWNLOADS_KEY, any()) } returns setOf("http://example.com/a.mp4")
            every { mockPreferences.getStringSet(DownloadService.PENDING_DOWNLOADS_KEY, any()) } returns pending
            every { service.stopSelf() } returns Unit
            block()
            return requests.map { it as OneTimeWorkRequest }
        } finally {
            unmockkStatic(WorkManagerImpl::class)
        }
    }

    @Test
    fun `onTimeout stops the service and hands the remaining queue to WorkManager`() {
        val service = spyk(serviceWithContext())

        val work = handedOverWork(service) { service.onTimeout(1, 1) }

        verify { service.stopSelf() }
        assertEquals("no single queue is named, so the worker covers both", null, work.single().workSpec.input.getString("urls_key"))
        assertTrue("the cancelled download needs time to let go of its file", work.single().workSpec.initialDelay > 0)
        assertTrue(DownloadWorker.WORK_TAG in work.single().tags)
    }

    @Test
    fun `onTimeout hands both queues to a single worker`() {
        val service = spyk(serviceWithContext())

        val work = handedOverWork(service, pending = setOf("http://example.com/a.mp4", "http://example.com/b.mp4")) {
            service.onTimeout(1, 1)
        }

        assertEquals(1, work.size)
    }

    @Test
    fun `onStartCommand falls back to WorkManager when the system refuses a foreground start`() {
        val service = spyk(serviceWithContext())
        every { service.getSystemService(Context.NOTIFICATION_SERVICE) } returns mockk<NotificationManager>(relaxed = true)
        every { DownloadUtils.createChannels(any()) } returns Unit
        every { DownloadUtils.buildInitialNotification(any()) } returns mockk(relaxed = true)
        every { service.startForeground(any(), any()) } throws IllegalStateException("Time limit already exhausted")

        var result = -1
        val work = handedOverWork(service) { result = service.onStartCommand(null, 0, 1) }

        assertEquals(android.app.Service.START_NOT_STICKY, result)
        verify { service.stopSelf() }
        assertEquals(1, work.size)
    }

    @Test
    fun `test queueRunning is reset when exception occurs`() = runBlocking {
        val service = spyk(serviceWithContext())

        val notificationManager = mockk<NotificationManager>(relaxed = true)
        every { service.getSystemService(Context.NOTIFICATION_SERVICE) } returns notificationManager
        every { service.startForeground(any(), any()) } returns Unit

        every { service.packageName } returns "org.ole.planet.myplanet"
        every { service.applicationInfo } returns mockk(relaxed = true)

        every { DownloadUtils.createChannels(any()) } returns Unit
        every { DownloadUtils.buildInitialNotification(any()) } returns mockk(relaxed = true)

        val job = SupervisorJob()
        val exceptionHandler = CoroutineExceptionHandler { _, _ -> }

        val testScope = CoroutineScope(job + Dispatchers.IO + exceptionHandler)

        val prefsField: Field = DownloadService::class.java.getDeclaredField("preferencesProvider")
        prefsField.isAccessible = true
        prefsField.set(service, Provider { mockPreferences })

        val appScopeField: Field = DownloadService::class.java.getDeclaredField("appScope")
        appScopeField.isAccessible = true
        appScopeField.set(service, testScope)

        every { mockPreferences.getStringSet(DownloadService.PRIORITY_DOWNLOADS_KEY, any()) } throws RuntimeException("Simulated coroutine error")

        val intent = mockk<Intent>(relaxed = true)

        // This launches the coroutine asynchronously
        service.onStartCommand(intent, 0, 1)

        // Wait for coroutines to complete
        job.children.forEach { it.join() }

        val isQueueRunningField: Field = DownloadService::class.java.getDeclaredField("isQueueRunning")
        isQueueRunningField.isAccessible = true
        val isQueueRunning = isQueueRunningField.get(service) as Boolean

        assertFalse("isQueueRunning should be false after exception", isQueueRunning)
    }

    @Test
    fun `test sendNotification uses cached count and avoids SharedPreferences and NotificationManagerCompat checks`() {
        mockkStatic(NotificationManagerCompat::class)
        try {
            val service = spyk(serviceWithContext())

            // Set up field values
            val currentDownloadUrlField = DownloadService::class.java.getDeclaredField("currentDownloadUrl")
            currentDownloadUrlField.isAccessible = true
            currentDownloadUrlField.set(service, "http://example.com/file.pdf")

            val cachedRemainingCountField = DownloadService::class.java.getDeclaredField("cachedRemainingCount")
            cachedRemainingCountField.isAccessible = true
            cachedRemainingCountField.set(service, 5)

            val areNotificationsEnabledField = DownloadService::class.java.getDeclaredField("areNotificationsEnabled")
            areNotificationsEnabledField.isAccessible = true
            areNotificationsEnabledField.set(service, true)

            val sessionCompletedCountField = DownloadService::class.java.getDeclaredField("sessionCompletedCount")
            sessionCompletedCountField.isAccessible = true
            sessionCompletedCountField.set(service, 2)

            val currentFileProgressField = DownloadService::class.java.getDeclaredField("currentFileProgress")
            currentFileProgressField.isAccessible = true
            currentFileProgressField.set(service, 50)

            val mockNotificationManager = mockk<NotificationManager>(relaxed = true)
            val notificationManagerField = DownloadService::class.java.getDeclaredField("notificationManager")
            notificationManagerField.isAccessible = true
            notificationManagerField.set(service, mockNotificationManager)

            val mockBuilder = mockk<NotificationCompat.Builder>(relaxed = true)
            every { mockBuilder.build() } returns mockk()
            val notificationBuilderField = DownloadService::class.java.getDeclaredField("notificationBuilder")
            notificationBuilderField.isAccessible = true
            notificationBuilderField.set(service, mockBuilder)

            val mockBroadcast = mockk<BroadcastService>(relaxed = true)
            val broadcastServiceField = DownloadService::class.java.getDeclaredField("broadcastService")
            broadcastServiceField.isAccessible = true
            broadcastServiceField.set(service, mockBroadcast)

            val appScopeField = DownloadService::class.java.getDeclaredField("appScope")
            appScopeField.isAccessible = true
            appScopeField.set(service, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

            val download = Download()
            val sendNotificationMethod = DownloadService::class.java.getDeclaredMethod("sendNotification", Download::class.java)
            sendNotificationMethod.isAccessible = true
            sendNotificationMethod.invoke(service, download)

            verify(exactly = 0) { mockPreferences.getStringSet(any(), any()) }
            verify(exactly = 0) { NotificationManagerCompat.from(any()) }
            verify { mockBuilder.setSubText("2 completed, 5 remaining") }
        } finally {
            unmockkStatic(NotificationManagerCompat::class)
        }
    }

    @Test
    fun `test updateNotificationForBatchDownload reuses existing notificationBuilder`() {
        val service = spyk(serviceWithContext())

        val context = ApplicationProvider.getApplicationContext<Context>()
        val mockNotificationManager = mockk<NotificationManager>(relaxed = true)
        val notificationManagerField = DownloadService::class.java.getDeclaredField("notificationManager")
        notificationManagerField.isAccessible = true
        notificationManagerField.set(service, mockNotificationManager)

        val existingBuilder = spyk(NotificationCompat.Builder(context, "DownloadChannel"))
        val notificationBuilderField = DownloadService::class.java.getDeclaredField("notificationBuilder")
        notificationBuilderField.isAccessible = true
        notificationBuilderField.set(service, existingBuilder)

        val cachedRemainingCountField = DownloadService::class.java.getDeclaredField("cachedRemainingCount")
        cachedRemainingCountField.isAccessible = true
        cachedRemainingCountField.set(service, 3)

        val updateMethod = DownloadService::class.java.getDeclaredMethod("updateNotificationForBatchDownload")
        updateMethod.isAccessible = true
        updateMethod.invoke(service)

        val resultBuilder = notificationBuilderField.get(service) as NotificationCompat.Builder
        assertSame("Existing notification builder instance should be reused", existingBuilder, resultBuilder)
        verify { existingBuilder.setContentText("Starting downloads (0/4)") }
    }

    @Test
    fun `test cleanupProcessedUrls persists only after QUEUE_PERSIST_INTERVAL calls`() {
        val service = spyk(serviceWithContext())
        val prefsField = DownloadService::class.java.getDeclaredField("preferences\$delegate")
        prefsField.isAccessible = true
        prefsField.set(service, kotlin.lazyOf(mockPreferences))

        val cleanupMethod = DownloadService::class.java.getDeclaredMethod("cleanupProcessedUrls", String::class.java)
        cleanupMethod.isAccessible = true

        repeat(9) { i ->
            cleanupMethod.invoke(service, "http://example.com/file$i.pdf")
        }
        verify(exactly = 0) { mockPreferences.edit() }

        cleanupMethod.invoke(service, "http://example.com/file9.pdf")
        verify(exactly = 1) { mockPreferences.edit() }
    }

    @Test
    fun `test onDestroy does not remove in-flight url from shared preferences`() {
        val service = spyk(serviceWithContext())
        val prefsField = DownloadService::class.java.getDeclaredField("preferences\$delegate")
        prefsField.isAccessible = true
        prefsField.set(service, kotlin.lazyOf(mockPreferences))

        val pendingSet = mutableSetOf("http://example.com/completed.pdf", "http://example.com/in-flight.pdf")
        every { mockPreferences.getStringSet(DownloadService.PENDING_DOWNLOADS_KEY, any()) } returns pendingSet
        every { mockPreferences.getStringSet(DownloadService.PRIORITY_DOWNLOADS_KEY, any()) } returns emptySet()

        val processedField = DownloadService::class.java.getDeclaredField("processedUrls")
        processedField.isAccessible = true
        val processedUrls = processedField.get(service) as MutableSet<String>
        processedUrls.add("http://example.com/completed.pdf")
        processedUrls.add("http://example.com/in-flight.pdf")

        val cleanupMethod = DownloadService::class.java.getDeclaredMethod("cleanupProcessedUrls", String::class.java)
        cleanupMethod.isAccessible = true
        cleanupMethod.invoke(service, "http://example.com/completed.pdf")

        val mockEditor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { mockPreferences.edit() } returns mockEditor

        service.onDestroy()

        val slotPending = slot<Set<String>>()
        verify { mockEditor.putStringSet(DownloadService.PENDING_DOWNLOADS_KEY, capture(slotPending)) }
        val remainingPending = slotPending.captured
        assertFalse("Completed URL should be removed from SharedPreferences", remainingPending.contains("http://example.com/completed.pdf"))
        assertTrue("In-flight URL should be retained in SharedPreferences for retry", remainingPending.contains("http://example.com/in-flight.pdf"))
    }

    @Test
    fun `test processDownloadQueue persists when queue is empty even below interval`() {
        mockkStatic(NotificationManagerCompat::class)
        try {
            val service = spyk(serviceWithContext())
            every { service.stopSelf() } returns Unit
            every { service.packageName } returns "org.ole.planet.myplanet"
            every { service.applicationInfo } returns mockk(relaxed = true)
            every { DownloadUtils.createChannels(any()) } returns Unit

            val mockCompat = mockk<NotificationManagerCompat>(relaxed = true)
            every { NotificationManagerCompat.from(any()) } returns mockCompat

            val prefsField = DownloadService::class.java.getDeclaredField("preferences\$delegate")
            prefsField.isAccessible = true
            prefsField.set(service, kotlin.lazyOf(mockPreferences))

            every { mockPreferences.getStringSet(DownloadService.PRIORITY_DOWNLOADS_KEY, any()) } returns emptySet()
            every { mockPreferences.getStringSet(DownloadService.PENDING_DOWNLOADS_KEY, any()) } returns emptySet()

            val processMethod = DownloadService::class.java.getDeclaredMethod("processDownloadQueue", Continuation::class.java)
            processMethod.isAccessible = true

            val completion = object : Continuation<Any?> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<Any?>) {}
            }
            processMethod.invoke(service, completion)

            verify(exactly = 1) { mockPreferences.edit() }
        } finally {
            unmockkStatic(NotificationManagerCompat::class)
        }
    }

    private fun failingService(broadcast: BroadcastService): DownloadService {
        val service = spyk(serviceWithContext())
        fun set(name: String, value: Any?) {
            DownloadService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(service, value)
        }
        set("broadcastService", broadcast)
        set("appScope", CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        set("notificationBuilder", null)
        return service
    }

    private fun invokeDownloadFailed(service: DownloadService, message: String, fromSync: Boolean, code: Int?) {
        DownloadService::class.java.getDeclaredMethod(
            "downloadFailed", String::class.java, Boolean::class.javaPrimitiveType, Int::class.javaObjectType
        ).apply { isAccessible = true }.invoke(service, message, fromSync, code)
    }

    private fun sentActions(broadcast: BroadcastService): List<String?> {
        val intents = mutableListOf<Intent>()
        io.mockk.coVerify(atLeast = 0) { broadcast.sendBroadcast(capture(intents)) }
        return intents.map { it.action }
    }

    @Test
    fun `a 404 from the server shows the resource not found dialog`() {
        val broadcast = mockk<BroadcastService>(relaxed = true)
        val service = failingService(broadcast)

        invokeDownloadFailed(service, "File not found", fromSync = false, code = 404)

        assertTrue(sentActions(broadcast).contains(DownloadService.RESOURCE_NOT_FOUND_ACTION))
    }

    @Test
    fun `other download failures do not show the resource not found dialog`() {
        val broadcast = mockk<BroadcastService>(relaxed = true)
        val service = failingService(broadcast)

        invokeDownloadFailed(service, "Server error", fromSync = false, code = 500)
        invokeDownloadFailed(service, "Write failed", fromSync = false, code = null)

        assertFalse(sentActions(broadcast).contains(DownloadService.RESOURCE_NOT_FOUND_ACTION))
    }

    @Test
    fun `a 404 during sync does not show the resource not found dialog`() {
        val broadcast = mockk<BroadcastService>(relaxed = true)
        val service = failingService(broadcast)

        invokeDownloadFailed(service, "File not found", fromSync = true, code = 404)

        assertFalse(sentActions(broadcast).contains(DownloadService.RESOURCE_NOT_FOUND_ACTION))
    }

    private fun serviceWithContext(): DownloadService = DownloadService().also {
        ReflectionHelpers.callInstanceMethod<Unit>(
            ContextWrapper::class.java, it, "attachBaseContext",
            ReflectionHelpers.ClassParameter.from(Context::class.java, ApplicationProvider.getApplicationContext<Context>())
        )
    }

    private fun serviceWithNotificationManager(manager: NotificationManager): DownloadService {
        val service = serviceWithContext()
        val context = ApplicationProvider.getApplicationContext<Context>()
        DownloadService::class.java.getDeclaredField("notificationManager").apply { isAccessible = true }.set(service, manager)
        DownloadService::class.java.getDeclaredField("notificationBuilder").apply { isAccessible = true }
            .set(service, NotificationCompat.Builder(context, "DownloadChannel"))
        return service
    }

    private fun postBatchUpdate(service: DownloadService) {
        DownloadService::class.java.getDeclaredMethod("updateNotificationForBatchDownload")
            .apply { isAccessible = true }.invoke(service)
    }

    @Test
    fun `back-to-back file updates post once and the latest follows after the interval`() {
        val manager = mockk<NotificationManager>(relaxed = true)
        val service = serviceWithNotificationManager(manager)

        repeat(10) { postBatchUpdate(service) }
        verify(exactly = 1) { manager.notify(any(), any()) }

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        verify(exactly = 2) { manager.notify(any(), any()) }
    }

    @Test
    fun `a held update is dropped once the service has stopped`() {
        val manager = mockk<NotificationManager>(relaxed = true)
        val service = serviceWithNotificationManager(manager)

        postBatchUpdate(service)
        postBatchUpdate(service)
        DownloadService::class.java.getDeclaredField("stopped").apply { isAccessible = true }.set(service, true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))

        verify(exactly = 1) { manager.notify(any(), any()) }
    }
}

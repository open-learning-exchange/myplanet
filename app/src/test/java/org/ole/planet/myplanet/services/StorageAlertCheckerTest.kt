package org.ole.planet.myplanet.services

import android.content.Context
import android.util.Log
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.NotificationsRepository
import org.ole.planet.myplanet.utils.FileUtils

class StorageAlertCheckerTest {
    private val context = mockk<Context>(relaxed = true)
    private val userSessionManager = mockk<UserSessionManager>()
    private val notificationsRepository = mockk<NotificationsRepository>(relaxed = true)
    private val checker = StorageAlertChecker(context, userSessionManager, notificationsRepository)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
        mockkObject(FileUtils)
        every { FileUtils.getStorageStats(context) } returns (8_000_000_000L to 600_000_000L)
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `check passes the device's free and total bytes`() = runTest {
        checker.check("user1")

        coVerify { notificationsRepository.updateStorageNotification("user1", 600_000_000L, 8_000_000_000L) }
    }

    @Test
    fun `checkCurrentUser checks the signed-in user`() = runTest {
        coEvery { userSessionManager.getUserModel() } returns UserEntity().apply { id = "user1" }

        checker.checkCurrentUser()

        coVerify { notificationsRepository.updateStorageNotification("user1", 600_000_000L, 8_000_000_000L) }
    }

    @Test
    fun `checkCurrentUser does nothing when nobody is signed in`() = runTest {
        coEvery { userSessionManager.getUserModel() } returns null

        checker.checkCurrentUser()

        coVerify(exactly = 0) { notificationsRepository.updateStorageNotification(any(), any(), any()) }
    }

    @Test
    fun `a failed storage read does not throw`() = runTest {
        every { FileUtils.getStorageStats(context) } throws IllegalStateException("no volume")

        checker.check("user1")

        coVerify(exactly = 0) { notificationsRepository.updateStorageNotification(any(), any(), any()) }
    }
}

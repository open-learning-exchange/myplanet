package org.ole.planet.myplanet.services.sync

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker.Result
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkContinuation
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import androidx.work.workDataOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.repository.ConfigurationsRepository
import org.ole.planet.myplanet.services.SharedPrefManager

class HeavyTableSyncWorkerTest {

    private val context = mockk<Context>(relaxed = true)
    private val workerParams = mockk<WorkerParameters>(relaxed = true)
    private val transactionSyncManager = mockk<TransactionSyncManager>()
    private val sharedPrefManager = mockk<SharedPrefManager>(relaxed = true)
    private val syncManager = mockk<SyncManager>()
    private val configurationsRepository = mockk<ConfigurationsRepository>(relaxed = true)
    private val workManager = mockk<WorkManagerImpl>(relaxed = true)

    private lateinit var worker: HeavyTableSyncWorker

    @Before
    fun setUp() {
        every { context.applicationContext } returns context
        every { workerParams.inputData } returns workDataOf(HeavyTableSyncWorker.KEY_TABLE to "ratings")
        every { syncManager.isMainSyncActive() } returns false
        coEvery { transactionSyncManager.syncDb("ratings", useCheckpoint = true) } returns 10
        worker = HeavyTableSyncWorker(
            context, workerParams, transactionSyncManager, sharedPrefManager, syncManager, configurationsRepository
        )
    }

    @Test
    fun doWork_switchesToReachableServerBeforePullingTable() = runTest {
        val result = worker.doWork()

        assertEquals(Result.success(), result)
        coVerifyOrder {
            configurationsRepository.ensureServerUrlUpdated()
            transactionSyncManager.syncDb("ratings", useCheckpoint = true)
        }
    }

    @Test
    fun doWork_skipsServerCheckWhileMainSyncActive() = runTest {
        every { syncManager.isMainSyncActive() } returns true

        val result = worker.doWork()

        assertEquals(Result.retry(), result)
        coVerify(exactly = 0) { configurationsRepository.ensureServerUrlUpdated() }
    }

    @Test
    fun doWork_pullsOneTableAtATime() = runTest {
        val ratingsStarted = CompletableDeferred<Unit>()
        val releaseRatings = CompletableDeferred<Unit>()
        coEvery { transactionSyncManager.syncDb("ratings", useCheckpoint = true) } coAnswers {
            ratingsStarted.complete(Unit)
            releaseRatings.await()
            10
        }
        coEvery { transactionSyncManager.syncDb("submissions", useCheckpoint = true) } returns 5
        val submissionsParams = mockk<WorkerParameters>(relaxed = true)
        every { submissionsParams.inputData } returns workDataOf(HeavyTableSyncWorker.KEY_TABLE to "submissions")
        val submissionsWorker = HeavyTableSyncWorker(
            context, submissionsParams, transactionSyncManager, sharedPrefManager, syncManager, configurationsRepository
        )

        val ratings = async { worker.doWork() }
        ratingsStarted.await()
        val submissions = async { submissionsWorker.doWork() }
        runCurrent()

        coVerify(exactly = 0) { transactionSyncManager.syncDb("submissions", any()) }

        releaseRatings.complete(Unit)
        assertEquals(Result.success(), ratings.await())
        assertEquals(Result.success(), submissions.await())
        coVerify(exactly = 1) { transactionSyncManager.syncDb("submissions", useCheckpoint = true) }
    }

    @Test
    fun doWork_failedTableReleasesTheLockForTheNext() = runTest {
        coEvery { transactionSyncManager.syncDb("ratings", useCheckpoint = true) } returns TransactionSyncManager.SYNC_FAILED

        assertEquals(Result.retry(), worker.doWork())

        coEvery { transactionSyncManager.syncDb("ratings", useCheckpoint = true) } returns 10
        assertEquals(Result.success(), worker.doWork())
    }

    @Test
    fun doWork_repeatedlyFailingTableLetsTheChainMoveOn() = runTest {
        coEvery { transactionSyncManager.syncDb("ratings", useCheckpoint = true) } returns TransactionSyncManager.SYNC_FAILED
        every { workerParams.runAttemptCount } returns HeavyTableSyncWorker.MAX_FAILED_ATTEMPTS - 2
        assertEquals(Result.retry(), worker.doWork())

        every { workerParams.runAttemptCount } returns HeavyTableSyncWorker.MAX_FAILED_ATTEMPTS - 1
        assertEquals(Result.success(), worker.doWork())
    }

    @Test
    fun allHeavyTables_runFastestFirst() {
        assertEquals(
            listOf("team_activities", "login_activities", "ratings", "submissions", "courses_progress"),
            HeavyTableSyncWorker.ALL_HEAVY_TABLES
        )
    }

    @Test
    fun schedule_chainsTablesInFastestFirstOrder() {
        val enqueued = scheduleAndCapture(HeavyTableSyncWorker.ALL_HEAVY_TABLES.reversed())

        assertEquals(HeavyTableSyncWorker.ALL_HEAVY_TABLES, enqueued.map { it.workSpec.input.getString(HeavyTableSyncWorker.KEY_TABLE) })
        enqueued.forEach { request ->
            val table = request.workSpec.input.getString(HeavyTableSyncWorker.KEY_TABLE)!!
            assertTrue(request.tags.contains(HeavyTableSyncWorker.workTag(table)))
        }
    }

    @Test
    fun schedule_pendingSubsetKeepsTheOrder() {
        val enqueued = scheduleAndCapture(listOf("courses_progress", "team_activities"))

        assertEquals(
            listOf("team_activities", "courses_progress"),
            enqueued.map { it.workSpec.input.getString(HeavyTableSyncWorker.KEY_TABLE) }
        )
    }

    @Test
    fun schedule_cancelsPerTableWorkFromOlderVersions() {
        scheduleAndCapture(HeavyTableSyncWorker.ALL_HEAVY_TABLES)

        HeavyTableSyncWorker.ALL_HEAVY_TABLES.forEach { verify { workManager.cancelUniqueWork("heavy_sync_$it") } }
    }

    private fun scheduleAndCapture(tables: List<String>): List<OneTimeWorkRequest> {
        val enqueued = mutableListOf<OneTimeWorkRequest>()
        val continuation = mockk<WorkContinuation>(relaxed = true)
        mockkStatic(WorkManagerImpl::class, WorkManager::class)
        try {
            every { WorkManagerImpl.getInstance(any()) } returns workManager
            every { WorkManager.getInstance(any()) } returns workManager
            every {
                workManager.beginUniqueWork(HeavyTableSyncWorker.CHAIN_NAME, ExistingWorkPolicy.KEEP, any<OneTimeWorkRequest>())
            } answers {
                enqueued.add(thirdArg())
                continuation
            }
            every { continuation.then(any<OneTimeWorkRequest>()) } answers {
                enqueued.add(firstArg())
                continuation
            }

            HeavyTableSyncWorker.schedule(context, tables)

            verify(exactly = 1) { continuation.enqueue() }
        } finally {
            unmockkStatic(WorkManagerImpl::class, WorkManager::class)
        }
        return enqueued
    }
}

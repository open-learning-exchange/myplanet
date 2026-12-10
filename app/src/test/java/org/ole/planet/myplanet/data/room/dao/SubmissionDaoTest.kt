package org.ole.planet.myplanet.data.room.dao

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.data.room.AppDatabase
import org.ole.planet.myplanet.model.Submission
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SubmissionDaoTest {

    private lateinit var database: AppDatabase
    private lateinit var submissionDao: SubmissionDao

    @Before
    fun initDb() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
        submissionDao = database.submissionDao()
    }

    @After
    fun closeDb() {
        database.close()
    }

    @Test
    fun getTeamIdsWithSubmissionsFor_matchesSurveyAndSuffixedIdsWithATeam() = runBlocking {
        fun sub(id: String, parentId: String, teamId: String?) =
            Submission(id = id, parentId = parentId, type = "survey").apply { this.teamId = teamId }
        submissionDao.upsertAll(
            listOf(
                sub("a", "s1", "t1"),
                sub("b", "s1", "t1"),
                sub("c", "s1@planet", "t2"),
                sub("d", "s1", null),
                sub("e", "s1", ""),
                sub("f", "s10", "t3"),
                sub("g", "other", "t4"),
            )
        )

        assertEquals(setOf("t1", "t2"), submissionDao.getTeamIdsWithSubmissionsFor("s1").toSet())
        assertEquals(2, submissionDao.getTeamIdsWithSubmissionsFor("s1").size)
    }

    @Test
    fun getPendingExamResults_returnsFinishedAttemptsAndChangedUploadsOnly() = runBlocking {
        fun exam(id: String, status: String, remoteId: String?, updated: Boolean) = Submission(
            id = id, parentId = "exam1", userId = "user1", type = "exam", status = status, _id = remoteId, isUpdated = updated
        )
        submissionDao.upsertAll(
            listOf(
                exam("inProgress", "pending", null, true),
                exam("inProgressUploaded", "pending", "remote0", true),
                exam("finished", "requires grading", null, true),
                exam("finishedAfterUpload", "requires grading", "remote1", true),
                exam("alreadyUploaded", "requires grading", "remote2", false),
            )
        )

        val ids = submissionDao.getPendingExamResults().map { it.id }.toSet()

        assertEquals(setOf("finished", "finishedAfterUpload"), ids)
    }

    @Test
    fun pendingUploadQueries_pickUpEveryFinishedExamExactlyOnce() = runBlocking {
        fun exam(id: String, parentId: String?, userId: String?) = Submission(
            id = id, parentId = parentId, userId = userId, type = "exam", status = "complete", isUpdated = true
        )
        submissionDao.upsertAll(
            listOf(
                exam("full", "exam1", "user1"),
                exam("noParent", null, "user1"),
                exam("noUser", "exam1", null),
                Submission(id = "survey", parentId = "survey1", userId = "user1", type = "survey", status = "complete", isUpdated = true),
            )
        )

        val examResults = submissionDao.getPendingExamResults().map { it.id }
        val submissions = submissionDao.getPendingSubmissions().map { it.id }

        assertEquals(listOf("full"), examResults)
        assertEquals(setOf("noParent", "noUser", "survey"), submissions.toSet())
    }

    @Test
    fun countFinishedByUserParentAndType_skipsAttemptsStillInProgress() = runBlocking {
        fun exam(id: String, status: String, parentId: String = "exam1@course1") =
            Submission(id = id, parentId = parentId, userId = "user1", type = "exam", status = status)
        submissionDao.upsertAll(listOf(exam("opened", "pending"), exam("otherExam", "complete", "exam2@course1")))

        assertEquals(0, submissionDao.countFinishedByUserParentAndType("user1", "exam1@course1", "exam"))

        submissionDao.upsertAll(listOf(exam("finished", "requires grading")))

        assertEquals(1, submissionDao.countFinishedByUserParentAndType("user1", "exam1@course1", "exam"))
    }

    @Test
    fun getPendingByUserAndParent_returnsLatestByStartTimeDescNotLastUpdateTime() = runBlocking {
        // sub1: started earliest (100), updated latest (500)
        val sub1 = Submission(id = "sub1", parentId = "parent1", userId = "user1", status = "pending", startTime = 100L, lastUpdateTime = 500L)
        // sub2: started latest (300), updated earlier (200)
        val sub2 = Submission(id = "sub2", parentId = "parent1", userId = "user1", status = "pending", startTime = 300L, lastUpdateTime = 200L)
        // sub3: started middle (200), updated middle (300)
        val sub3 = Submission(id = "sub3", parentId = "parent1", userId = "user1", status = "pending", startTime = 200L, lastUpdateTime = 300L)

        submissionDao.upsertAll(listOf(sub1, sub2, sub3))

        val result = submissionDao.getPendingByUserAndParent("parent1", "user1")

        assertNotNull(result)
        // Assert that sub2 comes back because its startTime (300L) is the highest,
        // catching any ordering change (e.g. if it were ordered by lastUpdateTime, sub1 with 500L would return).
        assertEquals("sub2", result!!.id)
    }

    @Test
    fun getPendingByUserAndParent_handlesNullUserIdAndNullParentIdWithIsSemantics() = runBlocking {
        val subNullUserAndParent = Submission(id = "sub_null_both", parentId = null, userId = null, status = "pending", startTime = 100L)
        val subNullUser = Submission(id = "sub_null_user", parentId = "parent1", userId = null, status = "pending", startTime = 200L)
        val subWithUser = Submission(id = "sub_with_user", parentId = "parent1", userId = "user1", status = "pending", startTime = 300L)

        submissionDao.upsertAll(listOf(subNullUserAndParent, subNullUser, subWithUser))

        val resultNullUser = submissionDao.getPendingByUserAndParent("parent1", null)
        assertNotNull(resultNullUser)
        assertEquals("sub_null_user", resultNullUser!!.id)

        val resultNullBoth = submissionDao.getPendingByUserAndParent(null, null)
        assertNotNull(resultNullBoth)
        assertEquals("sub_null_both", resultNullBoth!!.id)

        val resultWithUser = submissionDao.getPendingByUserAndParent("parent1", "user1")
        assertNotNull(resultWithUser)
        assertEquals("sub_with_user", resultWithUser!!.id)
    }

    @Test
    fun getPendingByUserAndParent_ignoresNonPendingOrMismatchingRows() = runBlocking {
        val completedSub = Submission(id = "sub_complete", parentId = "parent1", userId = "user1", status = "complete", startTime = 400L)
        val otherParentSub = Submission(id = "sub_other_parent", parentId = "parent2", userId = "user1", status = "pending", startTime = 500L)

        submissionDao.upsertAll(listOf(completedSub, otherParentSub))

        val result = submissionDao.getPendingByUserAndParent("parent1", "user1")
        assertNull(result)
    }

    @Test
    fun getByParentIdsAndTeamId_handlesMoreThan1000ParentIdsAndDuplicatesWithoutThrowing() = runBlocking {
        val teamId = "team1"
        val submissions = (0 until 1200).map { i ->
            Submission(id = "sub_$i", parentId = "parent_$i", teamId = teamId)
        }
        submissionDao.upsertAll(submissions)

        val parentIds = (0 until 1200).map { "parent_$it" }
        val parentIdsWithDuplicates = parentIds + parentIds.take(100)

        val result = submissionDao.getByParentIdsAndTeamId(parentIdsWithDuplicates, teamId)

        assertEquals(1200, result.size)
        assertEquals(1200, result.map { it.id }.distinct().size)

        val emptyResult = submissionDao.getByParentIdsAndTeamId(emptyList(), teamId)
        assertEquals(0, emptyResult.size)
    }

    @Test
    fun getByIds_handlesLargeInputAndDeduplicates() = runBlocking {
        val sub1 = Submission(id = "sub_0")
        val sub2 = Submission(id = "sub_1000")
        submissionDao.upsertAll(listOf(sub1, sub2))

        val queryIds = (0 until 1200).map { "sub_$it" } + listOf("sub_0", "sub_1000")
        val result = submissionDao.getByIds(queryIds)

        assertEquals(2, result.size)
        assertTrue(result.any { it.id == "sub_0" })
        assertTrue(result.any { it.id == "sub_1000" })
    }

    @Test
    fun updateRevs_updatesRevForMultipleEntries() = runBlocking {
        val s1 = Submission(id = "s1", _rev = "1-old")
        val s2 = Submission(id = "s2", _rev = "1-old")
        val s3 = Submission(id = "s3", _rev = "1-keep")
        submissionDao.upsertAll(listOf(s1, s2, s3))

        submissionDao.updateRevs(mapOf("s1" to "2-new1", "s2" to "2-new2"))

        val updated1 = submissionDao.getByIdOrRemoteId("s1")
        val updated2 = submissionDao.getByIdOrRemoteId("s2")
        val unchanged3 = submissionDao.getByIdOrRemoteId("s3")

        assertEquals("2-new1", updated1?._rev)
        assertEquals("2-new2", updated2?._rev)
        assertEquals("1-keep", unchanged3?._rev)
    }

    @Test
    fun updateRevs_emptyMap_isNoOp() = runBlocking {
        val s1 = Submission(id = "s1", _rev = "1-old")
        submissionDao.upsertAll(listOf(s1))

        submissionDao.updateRevs(emptyMap())

        val result = submissionDao.getByIdOrRemoteId("s1")
        assertEquals("1-old", result?._rev)
    }

    @Test
    fun markUploadedBatch_updatesExistingAndReturnsFailedItemsInOrder() = runBlocking {
        val s1 = Submission(id = "s1", isUpdated = true)
        val s3 = Submission(id = "s3", isUpdated = true)
        submissionDao.upsertAll(listOf(s1, s3))

        val item1 = SubmissionDao.UploadedSubmission("s1", "remote-1", "rev-1")
        val item2 = SubmissionDao.UploadedSubmission("s2", "remote-2", "rev-2") // does not exist in DB
        val item3 = SubmissionDao.UploadedSubmission("s3", "remote-3", "rev-3")
        val item4 = SubmissionDao.UploadedSubmission("s4", "remote-4", "rev-4") // does not exist in DB

        val failed = submissionDao.markUploadedBatch(listOf(item1, item2, item3, item4))

        // item2 and item4 should fail (markUploaded row count == 0) and maintain input order
        assertEquals(listOf(item2, item4), failed)

        // item1 and item3 should be successfully updated in DB
        val db1 = submissionDao.getByIdOrRemoteId("s1")
        val db3 = submissionDao.getByIdOrRemoteId("s3")

        assertNotNull(db1)
        assertEquals("remote-1", db1?._id)
        assertEquals("rev-1", db1?._rev)
        assertEquals(false, db1?.isUpdated)

        assertNotNull(db3)
        assertEquals("remote-3", db3?._id)
        assertEquals("rev-3", db3?._rev)
        assertEquals(false, db3?.isUpdated)
    }

    @Test
    fun markUploadedBatch_emptyList_returnsEmptyList() = runBlocking {
        val failed = submissionDao.markUploadedBatch(emptyList())
        assertTrue(failed.isEmpty())
    }

    @Test
    fun getFinishedParentIdsByUser_returnsFinishedExamsAndSurveysOnly() = runBlocking {
        submissionDao.upsertAll(
            listOf(
                Submission(id = "1", parentId = "exam@c1", userId = "user1", type = "exam", status = "requires grading"),
                Submission(id = "2", parentId = "survey@c1", userId = "user1", type = "survey", status = "complete"),
                Submission(id = "3", parentId = "survey2@c1", userId = "user1", type = "survey", status = "pending"),
                Submission(id = "4", parentId = "exam@c1", userId = "user2", type = "exam", status = "complete")
            )
        )

        val ids = submissionDao.getFinishedParentIdsByUser("user1").toSet()

        assertEquals(setOf("exam@c1", "survey@c1"), ids)
    }
}

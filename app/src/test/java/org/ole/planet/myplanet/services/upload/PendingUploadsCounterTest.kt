package org.ole.planet.myplanet.services.upload

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.ole.planet.myplanet.data.room.dao.FeedbackDao
import org.ole.planet.myplanet.data.room.dao.HealthExaminationDao
import org.ole.planet.myplanet.data.room.dao.MeetupDao
import org.ole.planet.myplanet.data.room.dao.MyLibraryDao
import org.ole.planet.myplanet.data.room.dao.NewsDao
import org.ole.planet.myplanet.data.room.dao.RatingDao
import org.ole.planet.myplanet.data.room.dao.SubmissionDao
import org.ole.planet.myplanet.data.room.dao.TeamTaskDao
import org.ole.planet.myplanet.model.Feedback
import org.ole.planet.myplanet.model.HealthExamination
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.model.Submission
import org.ole.planet.myplanet.services.SharedPrefManager

class PendingUploadsCounterTest {

    private val newsDao = mockk<NewsDao>()
    private val healthExaminationDao = mockk<HealthExaminationDao>()
    private val feedbackDao = mockk<FeedbackDao>()
    private val submissionDao = mockk<SubmissionDao>()
    private val ratingDao = mockk<RatingDao>()
    private val teamTaskDao = mockk<TeamTaskDao>()
    private val meetupDao = mockk<MeetupDao>()
    private val myLibraryDao = mockk<MyLibraryDao>()
    private val sharedPrefManager = mockk<SharedPrefManager>()

    private val counter = PendingUploadsCounter(
        newsDao, healthExaminationDao, feedbackDao, submissionDao, ratingDao, teamTaskDao, meetupDao, myLibraryDao,
        sharedPrefManager
    )

    private fun stubNothingPending() {
        coEvery { newsDao.getPendingUploads() } returns emptyList()
        coEvery { healthExaminationDao.getUpdated() } returns emptyList()
        coEvery { feedbackDao.getPending() } returns emptyList()
        coEvery { submissionDao.getPendingExamResults() } returns emptyList()
        coEvery { submissionDao.getPendingSubmissions() } returns emptyList()
        coEvery { ratingDao.getPendingUploads() } returns emptyList()
        coEvery { teamTaskDao.getPendingUploads() } returns emptyList()
        coEvery { meetupDao.getPendingUploads() } returns emptyList()
        coEvery { myLibraryDao.getPendingUploads() } returns emptyList()
        coEvery { sharedPrefManager.getPendingShelfChanges(USER_ID) } returns 0
    }

    @Test
    fun `nothing pending counts zero`() = runTest {
        stubNothingPending()

        assertEquals(0, counter.count(USER_ID))
    }

    @Test
    fun `adds up a new voice, a health exam, feedback and an exam answer`() = runTest {
        stubNothingPending()
        coEvery { newsDao.getPendingUploads() } returns listOf(News().apply { id = "n1"; userId = "org.couchdb.user:akash" })
        coEvery { healthExaminationDao.getUpdated() } returns listOf(HealthExamination())
        coEvery { feedbackDao.getPending() } returns listOf(Feedback())
        coEvery { submissionDao.getPendingExamResults() } returns listOf(Submission(id = "s1"))

        assertEquals(4, counter.count(USER_ID))
    }

    @Test
    fun `uploaded voices that only carry images and guest voices are not counted`() = runTest {
        stubNothingPending()
        coEvery { newsDao.getPendingUploads() } returns listOf(
            News().apply { id = "n1"; _id = "server-1"; imageUrls = listOf("""{"imageUrl":"/a.png"}""") },
            News().apply { id = "n2"; userId = "guest_123" },
            News().apply { id = "n3"; _id = "server-3"; isUpdated = true },
            News().apply { id = "n4"; _id = "server-4"; pendingReactions = "{}" }
        )

        assertEquals(2, counter.count(USER_ID))
    }

    @Test
    fun `courses and resources joined or left count until the shelf uploads`() = runTest {
        stubNothingPending()
        coEvery { sharedPrefManager.getPendingShelfChanges(USER_ID) } returns 3

        assertEquals(3, counter.count(USER_ID))
    }

    @Test
    fun `without a user only device-wide changes count`() = runTest {
        stubNothingPending()
        coEvery { feedbackDao.getPending() } returns listOf(Feedback())

        assertEquals(1, counter.count(null))
    }

    companion object {
        private const val USER_ID = "org.couchdb.user:akash"
    }
}

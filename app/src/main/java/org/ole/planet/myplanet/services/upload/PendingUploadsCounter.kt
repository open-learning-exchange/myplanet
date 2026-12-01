package org.ole.planet.myplanet.services.upload

import javax.inject.Inject
import org.ole.planet.myplanet.data.room.dao.FeedbackDao
import org.ole.planet.myplanet.data.room.dao.HealthExaminationDao
import org.ole.planet.myplanet.data.room.dao.MeetupDao
import org.ole.planet.myplanet.data.room.dao.MyLibraryDao
import org.ole.planet.myplanet.data.room.dao.NewsDao
import org.ole.planet.myplanet.data.room.dao.RatingDao
import org.ole.planet.myplanet.data.room.dao.SubmissionDao
import org.ole.planet.myplanet.data.room.dao.TeamTaskDao
import org.ole.planet.myplanet.services.SharedPrefManager

/**
 * Counts what learners made on this device that hasn't reached the server yet, using the same
 * "pending" queries the uploaders use. Only things a learner creates on purpose are counted
 * (voices, health exams, feedback, exam and survey answers, ratings, tasks, meetups, added
 * resources, and the learner's own courses and resources joined or left); course progress and
 * activity logs are left out.
 */
class PendingUploadsCounter @Inject constructor(
    private val newsDao: NewsDao,
    private val healthExaminationDao: HealthExaminationDao,
    private val feedbackDao: FeedbackDao,
    private val submissionDao: SubmissionDao,
    private val ratingDao: RatingDao,
    private val teamTaskDao: TeamTaskDao,
    private val meetupDao: MeetupDao,
    private val myLibraryDao: MyLibraryDao,
    private val sharedPrefManager: SharedPrefManager
) {
    suspend fun count(userId: String?): Int {
        // The news upload query also re-sends posts that carry images; those aren't unsaved changes.
        val voices = newsDao.getPendingUploads().count { news ->
            news.userId?.startsWith("guest") != true &&
                (news._id.isNullOrEmpty() || news.isUpdated || news.pendingReactions != null)
        }
        return voices +
            healthExaminationDao.getUpdated().size +
            feedbackDao.getPending().size +
            submissionDao.getPendingExamResults().size +
            submissionDao.getPendingSubmissions().size +
            ratingDao.getPendingUploads().size +
            teamTaskDao.getPendingUploads().size +
            meetupDao.getPendingUploads().size +
            myLibraryDao.getPendingUploads().size +
            (userId?.let { sharedPrefManager.getPendingShelfChanges(it) } ?: 0)
    }
}

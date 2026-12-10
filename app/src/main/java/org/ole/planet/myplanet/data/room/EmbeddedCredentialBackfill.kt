package org.ole.planet.myplanet.data.room

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import javax.inject.Inject
import javax.inject.Singleton
import org.ole.planet.myplanet.data.room.dao.EmbeddedUserRow
import org.ole.planet.myplanet.data.room.dao.NewsDao
import org.ole.planet.myplanet.data.room.dao.RatingDao
import org.ole.planet.myplanet.data.room.dao.SubmissionDao
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.SharedPrefManager

@Singleton
class EmbeddedCredentialBackfill @Inject constructor(
    private val newsDao: NewsDao,
    private val ratingDao: RatingDao,
    private val submissionDao: SubmissionDao,
    private val sharedPrefManager: SharedPrefManager,
) {
    suspend fun scrubOnce() {
        if (sharedPrefManager.isEmbeddedUserScrubDone()) return
        scrub(newsDao.getRowsWithEmbeddedCredentials(), newsDao::updateEmbeddedUser)
        scrub(ratingDao.getRowsWithEmbeddedCredentials(), ratingDao::updateEmbeddedUser)
        scrub(submissionDao.getRowsWithEmbeddedCredentials(), submissionDao::updateEmbeddedUser)
        sharedPrefManager.setEmbeddedUserScrubDone(true)
    }

    private suspend fun scrub(rows: List<EmbeddedUserRow>, update: suspend (String, String) -> Unit) {
        rows.forEach { row ->
            val user = runCatching { JsonParser.parseString(row.user).asJsonObject }.getOrNull() ?: JsonObject()
            update(row.id, UserEntity.stripCredentials(user).toString())
        }
    }
}

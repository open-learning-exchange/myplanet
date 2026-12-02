package org.ole.planet.myplanet.repository

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlin.math.roundToInt
import org.ole.planet.myplanet.data.room.dao.MyLibraryDao
import org.ole.planet.myplanet.data.room.dao.RatingDao
import org.ole.planet.myplanet.model.Rating
import org.ole.planet.myplanet.model.RatingPromptLog
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.utils.GsonUtils

class RatingsRepositoryImpl @Inject constructor(
    private val gson: Gson,
    private val ratingDao: RatingDao,
    private val myLibraryDao: MyLibraryDao,
) : RatingsRepository {

    override suspend fun isRatingPrompted(userId: String, resourceId: String): Boolean {
        return ratingDao.isRatingPrompted(userId = userId, item = resourceId, type = "resource")
    }

    override suspend fun setRatingPrompted(userId: String, resourceId: String) {
        ratingDao.setRatingPrompted(RatingPromptLog(userId = userId, item = resourceId, type = "resource"))
    }

    override suspend fun getRatingSummary(
        type: String,
        itemId: String,
        userId: String?,
    ): RatingSummary {
        val aggregate = ratingDao.getAggregate(type, itemId)
        val totalRatings = aggregate.totalCount
        val averageRating = aggregate.averageRate?.toFloat() ?: 0f
        val existingRating = if (userId != null) {
            ratingDao.findByTypeUserItem(type, userId, itemId)
        } else {
            null
        }
        return RatingSummary(
            existingRating = existingRating?.toRatingEntry(),
            averageRating = averageRating,
            totalRatings = totalRatings,
            userRating = existingRating?.rate,
        )
    }

    override suspend fun submitRating(
        type: String,
        itemId: String,
        title: String,
        user: UserEntity,
        rating: Float,
        comment: String,
    ): RatingSummary {
        val resolvedUserId = user.id?.takeIf { it.isNotBlank() } ?: user._id
        require(!resolvedUserId.isNullOrBlank()) { "Resolved user is missing an identifier" }

        val existingRating = ratingDao.findByTypeUserItem(type, resolvedUserId, itemId)

        if (existingRating == null || existingRating.id.isBlank()) {
            val newRating = Rating().apply {
                id = UUID.randomUUID().toString()
            }
            setRatingData(newRating, user, type, itemId, title, rating, comment)
            ratingDao.upsert(newRating)
        } else {
            val ratingObject = ratingDao.findById(existingRating.id)
            if (ratingObject != null) {
                setRatingData(ratingObject, user, type, itemId, title, rating, comment)
                ratingDao.update(ratingObject)
            }
        }

        val summary = getRatingSummary(type, itemId, resolvedUserId)

        if (type == "resource") {
            val library = myLibraryDao.getByResourceId(itemId) ?: myLibraryDao.getById(itemId)
            if (library != null) {
                library.timesRated = summary.totalRatings
                library.averageRating = String.format(Locale.getDefault(), "%.2f", summary.averageRating)
                myLibraryDao.upsert(library)
            }
        }

        return summary
    }

    override suspend fun insertRatingsFromSync(documentList: List<JsonObject>) {
        if (documentList.isEmpty()) return
        val locallyUpdatedIds = ratingDao.getUpdatedIds().toHashSet()
        val entities = documentList.filterNot { GsonUtils.getString("_id", it) in locallyUpdatedIds }.map { act ->
            val userObject = GsonUtils.getJsonObject("user", act).apply { remove("_attachments") }
            Rating().apply {
                _rev = GsonUtils.getString("_rev", act)
                _id = GsonUtils.getString("_id", act)
                id = GsonUtils.getString("_id", act)
                time = GsonUtils.getLong("time", act)
                title = GsonUtils.getString("title", act)
                type = GsonUtils.getString("type", act)
                item = GsonUtils.getString("item", act)
                rate = GsonUtils.getInt("rate", act)
                isUpdated = false
                comment = GsonUtils.getString("comment", act)
                user = GsonUtils.gson.toJson(userObject)
                userId = GsonUtils.getString("_id", userObject)
                parentCode = GsonUtils.getString("parentCode", act)
                planetCode = GsonUtils.getString("planetCode", act)
                createdOn = GsonUtils.getString("createdOn", act)
            }
        }
        ratingDao.upsertAll(entities)
        ratingDao.deleteUploadedWithoutServerId()
    }

    override suspend fun deleteRatingsFromSync(remoteIds: List<String>) {
        ratingDao.deleteSyncedByRemoteIds(remoteIds)
    }

    override suspend fun getPendingRatingUploads(): List<Rating> {
        return ratingDao.getPendingUploads()
    }

    override suspend fun markRatingUploaded(id: String, remoteId: String?, remoteRev: String?): Boolean {
        return ratingDao.markUploaded(id, remoteId, remoteRev) > 0
    }

    override suspend fun markRatingRetryUploaded(id: String, remoteRev: String?, uploadedTime: Long?): Boolean {
        return ratingDao.markRetryUploaded(id, remoteRev, uploadedTime) > 0
    }

    private fun Rating.toRatingEntry(): RatingEntry =
        RatingEntry(
            id = id,
            comment = comment,
            rate = rate,
        )

    private fun setRatingData(
        ratingObject: Rating,
        userModel: UserEntity?,
        type: String,
        itemId: String,
        title: String,
        rating: Float,
        comment: String,
    ) {
        val resolvedUser = requireNotNull(userModel) { "User data is required to save a rating" }
        val resolvedUserId =
            resolvedUser.id?.takeIf { it.isNotBlank() } ?: resolvedUser._id
        require(!resolvedUserId.isNullOrBlank()) { "User data is missing a valid identifier" }

        ratingObject.apply {
            isUpdated = true
            this.comment = comment
            rate = roundToSupportedRating(rating)
            time = Date().time
            userId = resolvedUserId
            createdOn = resolvedUser.parentCode
            parentCode = resolvedUser.parentCode
            planetCode = resolvedUser.planetCode
            user = gson.toJson(resolvedUser.serialize())
            this.type = type
            item = itemId
            this.title = title
        }
    }

    companion object {
        private const val MIN_RATING = 1
        private const val MAX_RATING = 5

        internal fun roundToSupportedRating(rating: Float): Int {
            return rating.roundToInt().coerceIn(MIN_RATING, MAX_RATING)
        }
    }
}

package org.ole.planet.myplanet.repository

import com.google.gson.JsonObject
import org.ole.planet.myplanet.model.UserEntity

interface RatingsRepository {
    suspend fun getRatingSummary(type: String, itemId: String, userId: String?): RatingSummary
    suspend fun isRatingPrompted(userId: String, resourceId: String): Boolean
    suspend fun setRatingPrompted(userId: String, resourceId: String)

    suspend fun submitRating(
        type: String,
        itemId: String,
        title: String,
        user: UserEntity,
        rating: Float,
        comment: String,
    ): RatingSummary
    suspend fun insertRatingsFromSync(documentList: List<JsonObject>)
    suspend fun deleteRatingsFromSync(remoteIds: List<String>)
    suspend fun getPendingRatingUploads(): List<org.ole.planet.myplanet.model.Rating>
    suspend fun markRatingUploaded(id: String, remoteId: String?, remoteRev: String?): Boolean
    suspend fun markRatingRetryUploaded(id: String, remoteRev: String?, uploadedTime: Long?): Boolean
}

data class RatingEntry(
    val id: String?,
    val comment: String?,
    val rate: Int,
)

data class RatingSummary(
    val existingRating: RatingEntry?,
    val averageRating: Float,
    val totalRatings: Int,
    val userRating: Int?,
)

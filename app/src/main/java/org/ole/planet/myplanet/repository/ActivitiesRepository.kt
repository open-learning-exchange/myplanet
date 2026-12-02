package org.ole.planet.myplanet.repository

import com.google.gson.JsonObject
import kotlinx.coroutines.flow.Flow
import org.ole.planet.myplanet.model.CourseActivity
import org.ole.planet.myplanet.model.OfflineActivity
import org.ole.planet.myplanet.model.ResourceActivity
import org.ole.planet.myplanet.model.SearchActivity
import org.ole.planet.myplanet.model.UserEntity

data class ProfileActivityStats(
    val mostOpenedResource: Pair<String, Int>?,
    val lastVisit: Long?,
    val resourceOpenCount: Long
)

data class MemberVisitStats(
    val offlineVisitCount: Int,
    val lastVisit: Long?
)

interface ActivitiesRepository {
    suspend fun getOfflineVisitCount(userId: String): Int
    suspend fun getMemberVisitStats(userId: String?, userName: String?): MemberVisitStats
    suspend fun getOfflineLoginCount(userName: String): Int
    fun getOfflineLogins(userName: String): Flow<List<OfflineActivity>>
    suspend fun markResourceAdded(userId: String?, resourceId: String)
    suspend fun markResourceRemoved(userId: String, resourceId: String)
    suspend fun logCourseVisit(courseId: String, title: String, userId: String)
    suspend fun logLogin(userId: String?, userName: String?, parentCode: String?, planetCode: String?)
    suspend fun logLogout(userName: String?)
    suspend fun getGlobalLastVisit(): Long?
    suspend fun getLastVisit(userName: String): Long?
    suspend fun getLastVisits(userNames: List<String>): Map<String, Long>
    suspend fun getOfflineVisitCounts(userIds: List<String>): Map<String, Int>
    suspend fun logResourceOpen(userName: String?, parentCode: String?, planetCode: String?, title: String?, resourceId: String?, type: String?)
    suspend fun getProfileActivityStats(userName: String): ProfileActivityStats
    suspend fun recordSyncActivity(userId: String)
    suspend fun recordSyncUserChallengeAction(userId: String)
    suspend fun hasUserSyncAction(userId: String?): Boolean
    suspend fun hasUserCompletedSync(userId: String): Boolean
    suspend fun insertLoginActivitiesFromSync(docs: List<JsonObject>)
    suspend fun deleteLoginActivitiesFromSync(remoteIds: List<String>)
    suspend fun uploadActivities()
    suspend fun uploadMyPlanetActivities(userModel: UserEntity)
    suspend fun getPendingCourseActivityUploads(): List<CourseActivity>
    suspend fun markCourseActivityUploaded(localId: String, remoteId: String, rev: String): Boolean
    suspend fun getPendingSearchActivityUploads(): List<SearchActivity>
    suspend fun markSearchActivityUploaded(localId: String, remoteId: String, rev: String): Boolean
    suspend fun getPendingResourceActivityUploads(): List<ResourceActivity>
    suspend fun getPendingResourceActivitySyncUploads(): List<ResourceActivity>
    suspend fun markResourceActivityUploaded(localId: String, remoteId: String, rev: String): Boolean
    suspend fun recordSearchActivity(activity: SearchActivity)
    suspend fun getRemovedDocIds(type: String, userId: String?): List<String>
}

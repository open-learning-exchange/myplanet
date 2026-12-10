package org.ole.planet.myplanet.repository

import android.content.Context
import android.util.Log
import com.google.gson.JsonObject
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import org.ole.planet.myplanet.data.api.ApiInterface
import org.ole.planet.myplanet.data.room.dao.CourseActivityDao
import org.ole.planet.myplanet.data.room.dao.OfflineActivityDao
import org.ole.planet.myplanet.data.room.dao.RemovedLogDao
import org.ole.planet.myplanet.data.room.dao.ResourceActivityDao
import org.ole.planet.myplanet.data.room.dao.SearchActivityDao
import org.ole.planet.myplanet.data.room.dao.UserChallengeActionsDao
import org.ole.planet.myplanet.model.CourseActivity
import org.ole.planet.myplanet.model.LoginActivityData
import org.ole.planet.myplanet.model.MyPlanet
import org.ole.planet.myplanet.model.OfflineActivity
import org.ole.planet.myplanet.model.RemovedLog
import org.ole.planet.myplanet.model.ResourceActivity
import org.ole.planet.myplanet.model.SearchActivity
import org.ole.planet.myplanet.model.UserChallengeActions
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.utils.DeviceNameProvider
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.NetworkUtils
import org.ole.planet.myplanet.utils.TimeProvider
import org.ole.planet.myplanet.utils.UrlUtils
import org.ole.planet.myplanet.utils.addDocumentOrigin
import org.ole.planet.myplanet.utils.distinctByContent
import org.ole.planet.myplanet.utils.toGson
import org.ole.planet.myplanet.utils.toKotlinx

class ActivitiesRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatcherProvider: DispatcherProvider,
    private val userRepository: Lazy<UserRepository>,
    private val apiInterface: ApiInterface,
    private val sharedPrefManager: SharedPrefManager,
    private val timeProvider: TimeProvider,
    private val userChallengeActionsDao: UserChallengeActionsDao,
    private val courseActivityDao: CourseActivityDao,
    private val resourceActivityDao: ResourceActivityDao,
    private val offlineActivityDao: OfflineActivityDao,
    private val removedLogDao: RemovedLogDao,
    private val searchActivityDao: SearchActivityDao,
    private val deviceNameProvider: DeviceNameProvider
) : ActivitiesRepository {
    override suspend fun getOfflineVisitCount(userId: String): Int {
        return offlineActivityDao.countByUserIdAndType(userId, UserSessionManager.KEY_LOGIN)
    }

    override suspend fun getMemberVisitStats(userId: String?, userName: String?): MemberVisitStats {
        val count = if (!userId.isNullOrEmpty()) getOfflineVisitCount(userId) else 0
        val lastVisit = if (!userName.isNullOrEmpty()) getLastVisit(userName) else null
        return MemberVisitStats(count, lastVisit)
    }

    override suspend fun getOfflineLoginCount(userName: String): Int {
        return offlineActivityDao.countByUserNameAndType(userName, UserSessionManager.KEY_LOGIN)
    }

    override fun getOfflineLogins(userName: String): Flow<List<OfflineActivity>> {
        return offlineActivityDao.observeByUserNameAndType(userName, UserSessionManager.KEY_LOGIN)
            .distinctByContent { a, b -> a.id == b.id && a.loginTime == b.loginTime }
    }

    override suspend fun markResourceAdded(userId: String?, resourceId: String) {
        removedLogDao.deleteByTypeUserAndDoc("resources", userId, resourceId)
    }

    override suspend fun markResourceRemoved(userId: String, resourceId: String) {
        removedLogDao.insert(
            RemovedLog().apply {
                id = UUID.randomUUID().toString()
                docId = resourceId
                this.userId = userId
                type = "resources"
            }
        )
    }

    override suspend fun logCourseVisit(courseId: String, title: String, userId: String) {
        val user = userRepository.get().getUserByName(userId)
        val parentCode = user?.parentCode
        val createdOn = user?.planetCode

        courseActivityDao.insert(
            CourseActivity().apply {
                id = UUID.randomUUID().toString()
                type = "visit"
                this.title = title
                this.courseId = courseId
                time = timeProvider.now()
                this.user = userId

                if (user != null) {
                    this.parentCode = parentCode
                    this.createdOn = createdOn
                }
            }
        )
    }

    override suspend fun logLogin(
        userId: String?,
        userName: String?,
        parentCode: String?,
        planetCode: String?
    ) {
        offlineActivityDao.insert(
            OfflineActivity().apply {
                id = UUID.randomUUID().toString()
                this.userId = userId
                this.userName = userName
                this.parentCode = parentCode
                createdOn = planetCode
                type = UserSessionManager.KEY_LOGIN
                _rev = null
                _id = null
                description = "Member login on offline application"
                loginTime = timeProvider.now()
            }
        )
    }

    override suspend fun logLogout(userName: String?) {
        val latestLogin = userName?.takeIf { it.isNotEmpty() }
            ?.let { offlineActivityDao.getLatestByTypeAndUserName(UserSessionManager.KEY_LOGIN, it) }
            ?: offlineActivityDao.getLatestByType(UserSessionManager.KEY_LOGIN)
        latestLogin?.let { activity ->
            offlineActivityDao.updateLogoutTime(activity.id, timeProvider.now())
        }
    }

    override suspend fun getGlobalLastVisit(): Long? {
        return offlineActivityDao.getGlobalLastVisit()
    }

    override suspend fun getLastVisit(userName: String): Long? {
        return offlineActivityDao.getLastVisit(userName)
    }

    override suspend fun getLastVisits(userNames: List<String>): Map<String, Long> {
        if (userNames.isEmpty()) return emptyMap()
        return offlineActivityDao.getLastVisits(userNames)
            .mapNotNull { visit ->
                val name = visit.userName ?: return@mapNotNull null
                val time = visit.lastVisit ?: return@mapNotNull null
                name to time
            }
            .toMap()
    }

    override suspend fun getOfflineVisitCounts(userIds: List<String>): Map<String, Int> {
        if (userIds.isEmpty()) return emptyMap()
        return offlineActivityDao.countByUserIdsAndType(userIds, UserSessionManager.KEY_LOGIN)
            .mapNotNull { userCount ->
                val userId = userCount.userId ?: return@mapNotNull null
                userId to userCount.count
            }
            .toMap()
    }

    override suspend fun logResourceOpen(
        userName: String?,
        parentCode: String?,
        planetCode: String?,
        title: String?,
        resourceId: String?,
        type: String?
    ) {
        resourceActivityDao.insert(
            ResourceActivity().apply {
                id = UUID.randomUUID().toString()
                user = userName
                this.parentCode = parentCode
                createdOn = planetCode
                this.type = type
                this.title = title
                this.resourceId = resourceId
                time = timeProvider.now()
            }
        )
    }

    suspend fun getResourceOpenCount(userName: String): Long {
        return getResourceOpenCount(userName, UserSessionManager.KEY_RESOURCE_OPEN)
    }

    suspend fun getResourceOpenCount(userName: String, type: String): Long {
        return resourceActivityDao.countByUserAndType(userName, type)
    }

    suspend fun getMostOpenedResource(userName: String): Pair<String, Int>? {
        return getMostOpenedResource(userName, UserSessionManager.KEY_RESOURCE_OPEN)
    }

    suspend fun getMostOpenedResource(userName: String, type: String): Pair<String, Int>? = withContext(dispatcherProvider.io) {
        val result = resourceActivityDao.getMostOpenedResource(userName, type)
        if (result != null) {
            Pair(result.title, result.openCount)
        } else {
            null
        }
    }

    override suspend fun getProfileActivityStats(userName: String): ProfileActivityStats = coroutineScope {
        val mostOpenedDeferred = async { getMostOpenedResource(userName) }
        val lastVisitDeferred = async { getLastVisit(userName) }
        val countDeferred = async { getResourceOpenCount(userName) }

        ProfileActivityStats(
            mostOpenedResource = mostOpenedDeferred.await(),
            lastVisit = lastVisitDeferred.await(),
            resourceOpenCount = countDeferred.await()
        )
    }

    private suspend fun getUnuploadedLoginActivities(): List<LoginActivityData> {
        return offlineActivityDao.getPendingLoginUploads().mapNotNull { activity ->
            if (activity.userId?.startsWith("guest") == true || activity.userId == null) {
                null
            } else {
                LoginActivityData(
                    activity.id,
                    activity.userId ?: return@mapNotNull null,
                    serializeLoginActivities(activity)
                )
            }
        }
    }

    private suspend fun markActivitiesUploaded(ids: Array<String>, revMap: Map<String, JsonObject?>) {
        val activities = offlineActivityDao.getByIds(ids.toList())
        activities.forEach { activity ->
            revMap[activity.id]?.let { activity.changeRev(it) }
            activity.isUpdated = false
        }
        if (activities.isNotEmpty()) {
            offlineActivityDao.upsertAll(activities)
        }
    }


    override suspend fun recordSyncUserChallengeAction(userId: String) {
        val action = UserChallengeActions().apply {
            id = UUID.randomUUID().toString()
            this.userId = userId
            actionType = "sync"
            resourceId = null
            time = timeProvider.now()
        }
        userChallengeActionsDao.insert(action)
    }

    override suspend fun recordSyncActivity(userId: String) {
        val user = userRepository.get().getUserById(userId)
        if (user == null || user.id?.startsWith("guest") == true) {
            return
        }
        val userName = user.name
        val parentCode = user.parentCode
        val createdOn = user.planetCode

        resourceActivityDao.insert(
            ResourceActivity().apply {
                id = UUID.randomUUID().toString()
                this.user = userName
                _rev = null
                _id = null
                this.parentCode = parentCode
                this.createdOn = createdOn
                type = "sync"
                time = timeProvider.now()
            }
        )
    }

    private fun activityFromJson(
        json: JsonObject,
        existingActivitiesMap: MutableMap<String, OfflineActivity>,
        fallbackActivitiesMap: MutableMap<String, OfflineActivity>
    ): OfflineActivity {
        val serverId = GsonUtils.getString("_id", json)
        val loginTime = GsonUtils.getLong("loginTime", json)
        val userName = GsonUtils.getString("user", json)

        val fallbackKey = "${loginTime}_${userName}"
        val activity = existingActivitiesMap[serverId]
            ?: fallbackActivitiesMap[fallbackKey]
            ?: OfflineActivity().apply { id = serverId }

        activity._rev = GsonUtils.getString("_rev", json)
        activity._id = serverId
        if (activity.isUpdated) {
            existingActivitiesMap[serverId] = activity
            return activity
        }
        activity.loginTime = loginTime
        activity.type = GsonUtils.getString("type", json)
        activity.userName = userName
        activity.parentCode = GsonUtils.getString("parentCode", json)
        activity.createdOn = GsonUtils.getString("createdOn", json)
        activity.logoutTime = GsonUtils.getLong("logoutTime", json)
        activity.androidId = GsonUtils.getString("androidId", json)

        existingActivitiesMap[serverId] = activity
        if (loginTime > 0 && userName.isNotEmpty()) {
            fallbackActivitiesMap.putIfAbsent(fallbackKey, activity)
        }
        return activity
    }

    override suspend fun hasUserSyncAction(userId: String?): Boolean {
        if (userId.isNullOrEmpty()) return false
        return hasUserCompletedSync(userId)
    }

    override suspend fun hasUserCompletedSync(userId: String): Boolean {
        if (userId.isEmpty()) return false
        return userChallengeActionsDao.countByUserAndType(userId, "sync") > 0
    }

    private fun serializeLoginActivities(activity: OfflineActivity): JsonObject {
        val ob = JsonObject()
        ob.addProperty("user", activity.userName)
        ob.addProperty("type", activity.type)
        ob.addProperty("loginTime", activity.loginTime)
        ob.addProperty("logoutTime", activity.logoutTime)
        ob.addProperty("createdOn", activity.createdOn)
        ob.addProperty("parentCode", activity.parentCode)
        ob.addDocumentOrigin()
        ob.addProperty("deviceName", NetworkUtils.getDeviceName())
        ob.addProperty("customDeviceName", deviceNameProvider.getCustomDeviceName())
        ob.addProperty("_id", activity._id?.takeIf { it.isNotEmpty() } ?: activity.id)
        if (!activity._rev.isNullOrEmpty()) {
            ob.addProperty("_rev", activity._rev)
        }
        return ob
    }

    private suspend fun postLoginActivity(url: String, payload: JsonObject): Pair<Int, JsonObject?> {
        val response = apiInterface.postDoc(UrlUtils.header, "application/json", url, payload.toKotlinx().jsonObject)
        if (response.isSuccessful) return response.code() to response.body()?.toGson()
        if (response.code() != 409 || payload.has("_rev")) return response.code() to null

        // 409 on a create: an earlier send was stored but its response was lost. Overwrite our own doc.
        val docUrl = "$url/${GsonUtils.getString("_id", payload)}"
        val existing = apiInterface.getJsonObject(UrlUtils.header, docUrl)
        val serverRev = existing.body()?.toGson()?.let { GsonUtils.getString("_rev", it) }.orEmpty()
        if (serverRev.isEmpty()) return existing.code() to null
        // Only overwrite an untouched first send (rev 1-); a later rev means someone edited it since.
        if (!serverRev.startsWith("1-")) return response.code() to null
        val update = payload.deepCopy().apply { addProperty("_rev", serverRev) }
        val retry = apiInterface.putDoc(UrlUtils.header, "application/json", docUrl, update.toKotlinx().jsonObject)
        return retry.code() to if (retry.isSuccessful) retry.body()?.toGson() else null
    }

    override suspend fun uploadActivities() {
        val activitiesToUpload = getUnuploadedLoginActivities()

        activitiesToUpload.chunked(50).forEach { batch ->
            val successfulUpdates = mutableMapOf<String, JsonObject?>()

            val semaphore = Semaphore(6)
            coroutineScope {
                val deferreds = batch.map { activityData ->
                    async {
                        try {
                            val (code, body) = semaphore.withPermit {
                                postLoginActivity("${UrlUtils.getUrl()}/login_activities", activityData.serialized)
                            }
                            when {
                                code in 200..299 -> activityData.id to body
                                isWorthRetrying(code) -> null
                                else -> activityData.id to null
                            }
                        } catch (e: IOException) {
                            Log.e("ActivitiesRepository", "Exception in UploadManager", e)
                            null
                        }
                    }
                }
                deferreds.awaitAll().filterNotNull().forEach { (id, obj) ->
                    successfulUpdates[id] = obj
                }
            }

            if (successfulUpdates.isNotEmpty()) {
                val idsToUpdate = successfulUpdates.keys.toTypedArray()
                markActivitiesUploaded(idsToUpdate, successfulUpdates)
            }
        }
    }

    private fun isWorthRetrying(code: Int): Boolean =
        code >= 500 || code == 401 || code == 403 || code == 408 || code == 429

    override suspend fun insertLoginActivitiesFromSync(docs: List<JsonObject>) {
        val documentList = docs.filter { jsonDoc ->
            !GsonUtils.getString("_id", jsonDoc).startsWith("_design")
        }
        if (documentList.isEmpty()) return

        val ids = LinkedHashSet<String>()
        val loginTimes = LinkedHashSet<Long>()
        val userNames = LinkedHashSet<String>()
        for (jsonDoc in documentList) {
            val id = GsonUtils.getString("_id", jsonDoc)
            if (id.isNotEmpty()) ids.add(id)
            val loginTime = GsonUtils.getLong("loginTime", jsonDoc)
            if (loginTime > 0) loginTimes.add(loginTime)
            val userName = GsonUtils.getString("user", jsonDoc)
            if (userName.isNotEmpty()) userNames.add(userName)
        }

        val existingActivitiesMap = if (ids.isNotEmpty()) {
            offlineActivityDao.getByRemoteIds(ids.toList()).associateBy { it._id ?: "" }.toMutableMap()
        } else {
            mutableMapOf()
        }

        val fallbackActivitiesMap = if (loginTimes.isNotEmpty() && userNames.isNotEmpty()) {
            offlineActivityDao.getByLoginTimesAndUserNames(loginTimes.toList(), userNames.toList())
                .associateBy { "${it.loginTime}_${it.userName}" }
                .toMutableMap()
        } else {
            mutableMapOf()
        }

        val activities = documentList.map { jsonDoc ->
            activityFromJson(jsonDoc, existingActivitiesMap, fallbackActivitiesMap)
        }
        offlineActivityDao.upsertAll(activities)
    }

    override suspend fun getPendingCourseActivityUploads(): List<CourseActivity> {
        return courseActivityDao.getPendingUploads()
    }

    override suspend fun markCourseActivityUploaded(localId: String, remoteId: String, rev: String): Boolean {
        return courseActivityDao.markUploaded(localId, remoteId, rev) != 0
    }

    override suspend fun getPendingSearchActivityUploads(): List<SearchActivity> {
        return searchActivityDao.getPendingUploads()
    }

    override suspend fun markSearchActivityUploaded(localId: String, remoteId: String, rev: String): Boolean {
        return searchActivityDao.markUploaded(localId, remoteId, rev) != 0
    }

    override suspend fun getPendingResourceActivityUploads(): List<ResourceActivity> {
        return resourceActivityDao.getPendingUploads()
    }

    override suspend fun getPendingResourceActivitySyncUploads(): List<ResourceActivity> {
        return resourceActivityDao.getPendingSyncUploads()
    }

    override suspend fun markResourceActivityUploaded(localId: String, remoteId: String, rev: String): Boolean {
        return resourceActivityDao.markUploaded(localId, remoteId, rev) != 0
    }

    override suspend fun recordSearchActivity(activity: SearchActivity) {
        searchActivityDao.insert(activity)
    }

    override suspend fun getRemovedDocIds(type: String, userId: String?): List<String> {
        return removedLogDao.getRemovedDocIds(type, userId)
    }


    override suspend fun uploadMyPlanetActivities(userModel: UserEntity) {
        apiInterface.postDoc(
            UrlUtils.header,
            "application/json",
            "${UrlUtils.getUrl()}/myplanet_activities",
            MyPlanet.getNormalMyPlanetActivities(context, sharedPrefManager, userModel).toKotlinx().jsonObject
        )

        val response = apiInterface.getJsonObject(
            UrlUtils.header,
            "${UrlUtils.getUrl()}/myplanet_activities/${org.ole.planet.myplanet.utils.VersionUtils.getAndroidId(context)}@${NetworkUtils.getUniqueIdentifier()}"
        )

        var `object` = response.body()?.toGson()

        if (`object` != null) {
            val usages = `object`.getAsJsonArray("usages")
            val tabletUsages = withContext(dispatcherProvider.io) {
                MyPlanet.getTabletUsages(context, sharedPrefManager)
            }
            usages.addAll(tabletUsages)
            `object`.add("usages", usages)
        } else {
            `object` = withContext(dispatcherProvider.io) {
                MyPlanet.getMyPlanetActivities(context, sharedPrefManager, userModel)
            }
        }

        apiInterface.postDoc(
            UrlUtils.header,
            "application/json",
            "${UrlUtils.getUrl()}/myplanet_activities",
            `object`.toKotlinx().jsonObject
        )
    }
}

internal fun serializeResourceActivities(activity: ResourceActivity): JsonObject {
    val ob = JsonObject()
    ob.addProperty("user", activity.user)
    ob.addProperty("resourceId", activity.resourceId)
    ob.addProperty("type", activity.type)
    ob.addProperty("title", activity.title)
    ob.addProperty("time", activity.time)
    ob.addProperty("createdOn", activity.createdOn)
    ob.addProperty("parentCode", activity.parentCode)
    ob.addDocumentOrigin()
    ob.addProperty("deviceName", NetworkUtils.getDeviceName())
    return ob
}

package org.ole.planet.myplanet.repository

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import dagger.Lazy
import java.util.Calendar
import java.util.Date
import java.util.LinkedHashSet
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.ole.planet.myplanet.data.room.dao.NotificationDao
import org.ole.planet.myplanet.data.room.dao.RemovedLogDao
import org.ole.planet.myplanet.data.room.dao.TeamNotificationDao
import org.ole.planet.myplanet.model.AppNotification
import org.ole.planet.myplanet.model.NotificationPayload
import org.ole.planet.myplanet.model.RemovedLog
import org.ole.planet.myplanet.model.TaskNotificationResult
import org.ole.planet.myplanet.model.TeamNotification
import org.ole.planet.myplanet.model.TeamNotificationInfo
import org.ole.planet.myplanet.utils.TaskNotificationUtils
import org.ole.planet.myplanet.utils.TimeProvider
import org.ole.planet.myplanet.utils.toSyncDocuments

private const val STORAGE_WARNING_AVAILABLE_PERCENT = 10
private const val STORAGE_WARNING_MAX_BYTES = 1_000_000_000L

class NotificationsRepositoryImpl @Inject constructor(
    private val userRepository: Lazy<UserRepository>,
    private val teamsRepository: Lazy<TeamsNotificationsRepository>,
    private val timeProvider: TimeProvider,
    private val teamNotificationDao: TeamNotificationDao,
    private val notificationDao: NotificationDao,
    private val voicesRepository: VoicesRepository,
    private val removedLogDao: RemovedLogDao
) : NotificationsRepository {
    override suspend fun refresh() = Unit

    override suspend fun markNotificationAsRead(notificationId: String, userId: String?) {
        if (notificationId.startsWith("summary_")) {
            val type = notificationId.removePrefix("summary_")
            notificationDao.markSummaryAsRead(userId, type)
        } else {
            notificationDao.markAsRead(notificationId)
        }
    }

    override suspend fun getUnreadCount(userId: String?, isAdmin: Boolean): Int {
        if (userId == null) return 0

        return notificationDao.getUnreadCount(userId, isAdmin)
    }

    override suspend fun updateResourceNotification(userId: String?, resourceCount: Int) {
        updateCountNotification(
            userId = userId,
            idSuffix = "resource:count",
            type = "resource",
            relatedId = "$resourceCount",
            parsePrevious = { it?.toIntOrNull() ?: 0 },
            formatMessage = { "$it" },
            value = resourceCount,
            isHealthy = resourceCount <= 0
        )
    }

    override suspend fun updateStorageNotification(userId: String?, availableBytes: Long, totalBytes: Long) {
        if (totalBytes <= 0) return
        val availablePercent = (availableBytes.toDouble() / totalBytes * 100).roundToInt()
        val warningBytes = minOf(totalBytes / 100 * STORAGE_WARNING_AVAILABLE_PERCENT, STORAGE_WARNING_MAX_BYTES)
        updateCountNotification(
            userId = userId,
            idSuffix = "storage",
            type = "storage",
            relatedId = "storage",
            parsePrevious = { it?.replace("%", "")?.toIntOrNull() },
            formatMessage = { "$it%" },
            value = availablePercent,
            isHealthy = availableBytes >= warningBytes,
            // Alert once when storage first runs low; later readings only refresh the number,
            // so each 1% drop doesn't bring the notification back as unread.
            markUnreadOnChange = false
        )
    }

    private suspend fun updateCountNotification(
        userId: String?,
        idSuffix: String,
        type: String,
        relatedId: String,
        parsePrevious: (String?) -> Int?,
        formatMessage: (Int) -> String,
        value: Int,
        isHealthy: Boolean,
        markUnreadOnChange: Boolean = true
    ) {
        userId ?: return

        val notificationId = "$userId:$idSuffix"
        val existingNotification = notificationDao.getById(notificationId)

        if (!isHealthy) {
            val previousValue = parsePrevious(existingNotification?.message)
            val valueChanged = markUnreadOnChange && previousValue != value

            val formattedMessage = formatMessage(value)
            if (existingNotification != null && existingNotification.message == formattedMessage && existingNotification.relatedId == relatedId) return

            val notification = existingNotification?.apply {
                message = formattedMessage
                this.relatedId = relatedId
                if (valueChanged) {
                    this.isRead = false
                    this.createdAt = Date(timeProvider.now())
                }
            } ?: AppNotification().apply {
                this.id = notificationId
                this.userId = userId
                this.type = type
                this.message = formattedMessage
                this.relatedId = relatedId
                this.createdAt = Date(timeProvider.now())
            }
            notificationDao.upsert(notification)
        } else {
            existingNotification?.let { notificationDao.deleteById(it.id) }
        }
    }

    override suspend fun markNotificationsAsRead(notificationIds: Set<String>): Set<String> {
        if (notificationIds.isEmpty()) return emptySet()
        return notificationDao.markExistingAsRead(notificationIds.toList()).toSet()
    }

    override suspend fun markAllUnreadAsRead(userId: String?, isAdmin: Boolean): Set<String> {
        val actualUserId = userId ?: return emptySet()
        return notificationDao.markAllUnreadAsReadReturningIds(actualUserId, isAdmin).toSet()
    }

    suspend fun getNotifications(userId: String, filter: String, isAdmin: Boolean = false): List<NotificationPayload> {
        val normalizedFilter = when (filter) {
            "read", "unread" -> filter
            else -> ""
        }
        return notificationDao.getNotifications(userId, normalizedFilter, isAdmin)
    }

    override suspend fun getEnrichedNotifications(userId: String, filter: String, isAdmin: Boolean): EnrichedNotifications {
        val payloadNotifications = getNotifications(userId, filter, isAdmin)

        val taskNotifications = mutableListOf<NotificationPayload>()
        val joinRequestNotifications = mutableListOf<NotificationPayload>()
        for (notification in payloadNotifications) {
            if (notification.type.equals("task", ignoreCase = true)) {
                taskNotifications.add(notification)
            } else if (notification.type.equals("join_request", ignoreCase = true)) {
                joinRequestNotifications.add(notification)
            }
        }

        val taskIds = taskNotifications
            .mapNotNull { it.relatedId }
            .distinct()

        val parsedTaskDates: Map<String, Pair<String, String>?> =
            taskNotifications.associateBy({ it.id }, { TaskNotificationUtils.splitTitleAndDate(it.message) })

        val taskTitles = taskNotifications
            .mapNotNull { parsedTaskDates[it.id]?.first }
            .distinct()

        val joinRequestIds = joinRequestNotifications
            .mapNotNull { it.relatedId }
            .distinct()

        val joinRequestsWithoutRelatedId = joinRequestNotifications
            .filter { it.relatedId.isNullOrEmpty() }

        val (taskTeamNames, joinRequestDetails, unreadCount) = coroutineScope {
            val taskTeamNamesByIdsDeferred = async {
                getTaskTeamNamesByTaskIds(taskIds)
            }

            val taskTeamNamesByTitlesDeferred = async {
                if (taskTitles.isNotEmpty()) {
                    getTaskTeamNamesByTaskTitles(taskTitles)
                } else {
                    emptyMap()
                }
            }

            val joinRequestDetailsDeferred = async {
                val details = getJoinRequestDetailsBatch(joinRequestIds).toMutableMap()
                if (joinRequestsWithoutRelatedId.isNotEmpty()) {
                    val fallbackDetail = getJoinRequestDetails(null)
                    details[""] = fallbackDetail
                }
                details
            }

            val unreadCountDeferred = async {
                getUnreadCount(userId, isAdmin)
            }

            val combinedTaskTeamNames = taskTeamNamesByTitlesDeferred.await().toMutableMap().apply {
                putAll(taskTeamNamesByIdsDeferred.await())
            }

            Triple(
                combinedTaskTeamNames,
                joinRequestDetailsDeferred.await(),
                unreadCountDeferred.await()
            )
        }

        return EnrichedNotifications(
            payloads = payloadNotifications,
            taskTeamNames = taskTeamNames,
            joinRequestDetails = joinRequestDetails,
            parsedTaskDates = parsedTaskDates,
            unreadCount = unreadCount
        )
    }

    override suspend fun getTaskDetails(relatedId: String?): TaskNotificationResult? {
        return relatedId?.let {
            val task = teamsRepository.get().getTaskById(it)
            val linkJson = org.json.JSONObject(task?.link ?: "{}")
            val teamId = linkJson.optString("teams")
            if (teamId.isNotEmpty()) {
                val teamObject = teamsRepository.get().getTeamLabelInfo(teamId)
                TaskNotificationResult(teamId, teamObject?.name, teamObject?.type)
            } else {
                null
            }
        }
    }

    override suspend fun getJoinRequestTeamId(relatedId: String?): String? {
        return relatedId?.let {
            val actualJoinRequestId = if (it.startsWith("join_request_")) {
                it.removePrefix("join_request_")
            } else {
                it
            }
            teamsRepository.get().getJoinRequestInfo(actualJoinRequestId)?.teamId
        }
    }

    private suspend fun getJoinRequestDetails(relatedId: String?): Pair<String, String> {
        val joinRequest = teamsRepository.get().getJoinRequestInfo(relatedId)
        val teamName = joinRequest?.teamId?.let { tid ->
            teamsRepository.get().getTeamLabelInfo(tid)?.name
        } ?: "Unknown Team"
        val uid = joinRequest?.userId

        val requester = uid?.let { userRepository.get().getUserById(it) }
        return Pair(requester?.name ?: "Unknown User", teamName)
    }

    private suspend fun getTaskTeamNamesByTaskIds(taskIds: List<String>): Map<String, String> {
        if (taskIds.isEmpty()) return emptyMap()
        val map = mutableMapOf<String, String>()

        val tasks = teamsRepository.get().getTasksByIds(taskIds)

        val teamIds = LinkedHashSet<String>()
        tasks.forEach { task -> task.teamId?.takeIf { it.isNotEmpty() }?.let { teamIds.add(it) } }
        if (teamIds.isNotEmpty()) {
            val teamMap = teamsRepository.get().getTeamNamesByIds(teamIds.toList())

            tasks.forEach { task ->
                val taskId = task.id
                val teamId = task.teamId
                if (!taskId.isNullOrEmpty() && !teamId.isNullOrEmpty()) {
                    teamMap[teamId]?.let { teamName ->
                        map[taskId] = teamName
                    }
                }
            }
        }
        return map
    }

    private suspend fun getJoinRequestDetailsBatch(relatedIds: List<String>): Map<String, Pair<String, String>> {
        if (relatedIds.isEmpty()) return emptyMap()

        val joinRequests = teamsRepository.get().getJoinRequestsInfo(relatedIds)

        val teamIds = LinkedHashSet<String>()
        val userIds = LinkedHashSet<String>()

        for (jr in joinRequests) {
            if (jr.teamId.isNotEmpty()) {
                teamIds.add(jr.teamId)
            }
            if (jr.id.isNotEmpty() && jr.userId.isNotEmpty()) {
                userIds.add(jr.userId)
            }
        }

        val teamMap = teamsRepository.get().getTeamNamesByIds(teamIds.toList())

        val userMap = mutableMapOf<String, String>()
        if (userIds.isNotEmpty()) {
            val users = userRepository.get().getUsersByIds(userIds.toList())
            for (user in users) {
                userMap[user.id] = user.name ?: "Unknown User"
            }
        }

        val map = mutableMapOf<String, Pair<String, String>>()
        for (jr in joinRequests) {
            val id = jr.id
            if (id.isEmpty()) continue
            val teamName = teamMap[jr.teamId] ?: "Unknown Team"
            val userName = if (jr.userId.isNotEmpty()) userMap[jr.userId] ?: "Unknown User" else "Unknown User"
            map[id] = Pair(userName, teamName)
        }

        return map
    }

    private suspend fun getTaskTeamNamesByTaskTitles(taskTitles: List<String>): Map<String, String> {
        if (taskTitles.isEmpty()) return emptyMap()
        val map = mutableMapOf<String, String>()

        val tasks = teamsRepository.get().getTasksByTitles(taskTitles)

        val teamIds = LinkedHashSet<String>()
        tasks.forEach { task -> task.teamId?.takeIf { it.isNotEmpty() }?.let { teamIds.add(it) } }
        if (teamIds.isNotEmpty()) {
            val teamMap = teamsRepository.get().getTeamNamesByIds(teamIds.toList())

            tasks.forEach { task ->
                val taskTitle = task.title
                val teamId = task.teamId
                if (!taskTitle.isNullOrEmpty() && !teamId.isNullOrEmpty()) {
                    teamMap[teamId]?.let { teamName ->
                        map[taskTitle] = teamName
                    }
                }
            }
        }
        return map
    }

    override suspend fun updateTeamNotification(teamId: String, count: Int) {
        if (teamNotificationDao.updateCount(teamId, "chat", count) == 0) {
            teamNotificationDao.insert(TeamNotification().apply {
                id = UUID.randomUUID().toString()
                parentId = teamId
                type = "chat"
                lastCount = count
            })
        }
    }

    override suspend fun getTeamNotifications(teamIds: List<String>, userId: String): Map<String, TeamNotificationInfo> {
        if (teamIds.isEmpty()) {
            return emptyMap()
        }
        val notificationMap = mutableMapOf<String, TeamNotificationInfo>()

        val notificationsResult = teamNotificationDao.getByTypeAndParentIds("chat", teamIds)
        val notificationsById = mutableMapOf<String, TeamNotification>()
        notificationsResult.forEach {
            it.parentId?.let { parentId ->
                notificationsById[parentId] = it
            }
        }

        val chatCountsById = voicesRepository.countTopLevelByTeams(notificationsById.keys.toList(), userId)

        val current = timeProvider.now()
        val tomorrow = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }
        val tasks = teamsRepository.get().getTasksForUserBetween(userId, current, tomorrow.timeInMillis)
        val taskTeamIds = tasks.mapNotNull { it.teamId }.toSet()

        for (teamId in teamIds) {
            val notification = notificationsById[teamId]
            val chatCount = chatCountsById[teamId] ?: 0L
            val hasChat = notification != null && notification.lastCount < chatCount
            notificationMap[teamId] = TeamNotificationInfo(teamId in taskTeamIds, hasChat)
        }
        return notificationMap
    }

    override suspend fun getPendingSyncNotifications(): List<AppNotification> {
        return notificationDao.getPendingSyncNotifications()
    }

    override suspend fun markNotificationsSynced(syncResults: List<Pair<String, String?>>) {
        if (syncResults.isEmpty()) return
        notificationDao.markSynced(syncResults)
    }

    override fun resolveType(type: String, message: String, subType: String?): String {
        val lowerType = type.lowercase(Locale.ROOT)
        if (lowerType in NotificationsRepository.KNOWN_TYPES) return lowerType
        val lower = message.lowercase(Locale.ROOT)
        if (lowerType == "team") {
            if (subType != null) return subType.lowercase(Locale.ROOT)
            return when {
                lower.contains("requested to join") || lower.contains("wants to join") ||
                    lower.contains("solicitado unirse") -> "join_request"
                lower.contains("posted a message on") || lower.contains("posted a new voice") ||
                    lower.contains("new voice in") || lower.contains("posted in") -> "chat"
                else -> "team_join"
            }
        }
        if (lowerType == "newtask") return "task"
        if (lowerType == "newresource") return "resource"
        return when {
            lower.contains("requested to join") || lower.contains("wants to join") -> "join_request"
            lower.contains("added you to") || lower.contains("you've been added") || lower.contains("you have been added") -> "team_join"
            lower.contains("replied to your") || lower.contains("replied on your") || lower.contains("new reply to") -> "voice_reply"
            lower.contains("posted a new voice") || lower.contains("new voice in") || lower.contains("posted in") -> "chat"
            lower.contains("is due") || lower.contains("due:") -> "task"
            lower.contains("storage") -> "storage"
            lower.contains("resource") -> "resource"
            else -> "notification"
        }
    }

    private fun parseNotification(doc: JsonObject): AppNotification? {
        val id = doc.get("_id")?.asString ?: return null
        val rawType = doc.get("type")?.asString ?: ""
        val message = doc.get("message")?.asString ?: ""
        val link = doc.get("link")?.asString
        return AppNotification().apply {
            this.id = id
            userId = doc.get("user")?.asString ?: ""
            this.message = message
            type = rawType
            subType = extractTeamSubtype(rawType, doc)
            relatedId = extractRelatedId(rawType, link, doc)
            this.link = link
            priority = doc.get("priority")?.asInt ?: 0
            rev = doc.get("_rev")?.asString
            isRead = doc.get("status")?.asString != "unread"
            createdAt = doc.get("time")?.let { Date(it.asLong) } ?: Date(timeProvider.now())
            isFromServer = true
        }
    }

    private fun extractTeamSubtype(rawType: String, doc: JsonObject): String? {
        if (rawType != "team") return null
        val activeTab = doc.getAsJsonObject("linkParams")?.get("activeTab")?.asString
        return if (activeTab == "applicantTab") "join_request" else null
    }

    private fun extractRelatedId(rawType: String, link: String?, doc: JsonObject): String? {
        return when (rawType) {
            "team" -> doc.get("item")?.asString
            "replyMessage" -> doc.get("replyTo")?.asString
            "newTask" -> extractIdFromLink(link)
            else -> null
        }
    }

    private fun extractIdFromLink(link: String?): String? {
        if (link.isNullOrBlank()) return null
        val segments = link.trim('/').split('/')
        val viewIndex = segments.indexOf("view")
        return if (viewIndex in 0 until segments.lastIndex) segments[viewIndex + 1] else null
    }

    override suspend fun insert(doc: JsonObject) {
        val parsed = parseNotification(doc) ?: return
        notificationDao.upsertPreservingPendingRead(parsed)
    }

    override suspend fun deleteNotifications(ids: Set<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        val serverIds = notificationDao.getByIds(ids.toList()).filter { it.isFromServer }.map { it.id }
        if (serverIds.isNotEmpty()) {
            removedLogDao.insertAll(serverIds.map { serverId ->
                RemovedLog().apply {
                    id = UUID.randomUUID().toString()
                    type = DELETED_NOTIFICATION_TYPE
                    docId = serverId
                }
            })
        }
        return notificationDao.deleteExisting(ids.toList()).toSet()
    }

    override suspend fun bulkInsertFromSync(jsonArray: JsonArray) {
        val deletedIds = removedLogDao.getRemovedDocIds(DELETED_NOTIFICATION_TYPE, null).toHashSet()
        val documentList = jsonArray.toSyncDocuments().map { it.second }
        val parsedList = documentList.mapNotNull { parseNotification(it) }.filterNot { it.id in deletedIds }
        notificationDao.upsertAllPreservingPendingRead(parsedList)
    }

    private companion object {
        const val DELETED_NOTIFICATION_TYPE = "notification"
    }
}

package org.ole.planet.myplanet.repository

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.text.TextUtils
import android.util.Log
import androidx.core.net.toUri
import androidx.room.withTransaction
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Calendar
import java.util.Date
import java.util.LinkedHashSet
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.MainApplication
import org.ole.planet.myplanet.data.room.AppDatabase
import org.ole.planet.myplanet.data.room.dao.CourseDao
import org.ole.planet.myplanet.data.room.dao.CourseStepDao
import org.ole.planet.myplanet.data.room.dao.MyLibraryDao
import org.ole.planet.myplanet.data.room.dao.TeamDao
import org.ole.planet.myplanet.data.room.dao.TeamLogDao
import org.ole.planet.myplanet.data.room.dao.TeamTaskDao
import org.ole.planet.myplanet.di.AppPreferences
import org.ole.planet.myplanet.model.CreateTeamRequest
import org.ole.planet.myplanet.model.JoinedMemberData
import org.ole.planet.myplanet.model.MyLibrary
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.model.TaskStatus
import org.ole.planet.myplanet.model.TeamDetails
import org.ole.planet.myplanet.model.TeamLog
import org.ole.planet.myplanet.model.TeamResourceDto
import org.ole.planet.myplanet.model.TeamStatus
import org.ole.planet.myplanet.model.TeamSummary
import org.ole.planet.myplanet.model.TeamTask
import org.ole.planet.myplanet.model.Transaction
import org.ole.planet.myplanet.model.User
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.services.UploadManager
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.services.sync.ServerUrlMapper
import org.ole.planet.myplanet.utils.AndroidDecrypter
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.DownloadUtils
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.NetworkUtils
import org.ole.planet.myplanet.utils.UriAttachment
import org.ole.planet.myplanet.utils.UrlUtils
import org.ole.planet.myplanet.utils.addDocumentOrigin
import org.ole.planet.myplanet.utils.toSyncDocuments

@Singleton
class TeamsRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val userSessionManager: UserSessionManager,
    private val uploadManager: UploadManager,
    private val gson: Gson,
    @param:AppPreferences private val preferences: SharedPreferences,
    private val sharedPrefManager: SharedPrefManager,
    private val serverUrlMapper: ServerUrlMapper,
    private val dispatcherProvider: DispatcherProvider,
    private val userRepository: UserRepository,
    private val resourcesRepositoryLazy: dagger.Lazy<ResourcesRepository>,
    private val teamLogDao: TeamLogDao,
    private val teamTaskDao: TeamTaskDao,
    private val myLibraryDao: MyLibraryDao,
    private val teamDao: TeamDao,
    private val courseDao: CourseDao,
    private val courseStepDao: CourseStepDao,
    private val appDatabase: AppDatabase,
) : TeamsRepository, TeamsSyncRepository {
    override fun getTasksFlow(userId: String?): Flow<List<TeamTask>> {
        return teamTaskDao.getOpenTasksForUser(userId).flowOn(dispatcherProvider.default)
    }

    override suspend fun getTeamsForUpload(): List<TeamUploadData> {
        refileMisfiledRequests()
        val teams = teamDao.getUpdatedTeams()
        val courseIds = teams.flatMap { it.courses.orEmpty() }.filter { it.isNotBlank() }.distinct()
        val courses = getCoursesForSerialization(courseIds)
        val coursesResourcesMap = if (courseIds.isNotEmpty()) {
            myLibraryDao.getByCourseIds(courseIds)
                .groupBy { it.courseId ?: "" }
                .mapValues { (_, items) -> items.groupBy { it.stepId } }
        } else {
            emptyMap()
        }

        return teams.map { team ->
            TeamUploadData(
                teamId = team._id,
                serialized = MyTeam.serialize(team, courses, coursesResourcesMap),
                isDeletePending = team.isDeletePending,
                imageName = team.imageName,
                imageNames = if (team.docType == "transaction") team.receiptNames() else emptyList(),
                removedImageNames = team.removedImageNames.orEmpty()
            )
        }
    }

    private suspend fun refileMisfiledRequests() {
        val requests = teamDao.getMisfiledRequests()
        val teamIds = requests.mapNotNull { it.teamId }.filter { it.isNotBlank() }.distinct()
        if (teamIds.isEmpty()) return
        val teams = teamIds.chunked(500).flatMap { teamDao.getByIds(it) }.associateBy { it._id }
        val refiled = requests.mapNotNull { request ->
            val team = teams[request.teamId] ?: return@mapNotNull null
            if (team.teamPlanetCode.isNullOrBlank() || request.teamPlanetCode == team.teamPlanetCode) return@mapNotNull null
            request.apply {
                teamPlanetCode = team.teamPlanetCode
                teamType = team.teamType
                updated = true
            }
        }
        if (refiled.isNotEmpty()) teamDao.upsertAll(refiled)
    }

    override suspend fun deleteLocalTeamRecord(teamId: String?) {
        if (teamId.isNullOrBlank()) return
        teamDao.deleteById(teamId)
    }

    override suspend fun deleteLocalTeamRecords(teamIds: List<String>) {
        if (teamIds.isEmpty()) return
        val validIds = teamIds.filter { it.isNotBlank() }.distinct()
        if (validIds.isNotEmpty()) {
            teamDao.deleteByIds(validIds)
        }
    }

    override suspend fun markTeamUploaded(teamId: String?, rev: String) {
        if (teamId.isNullOrBlank()) return
        updateTeamEntityById(teamId) {
            it._rev = rev
            it.updated = false
        }
    }

    override suspend fun markTeamsUploaded(uploadedTeams: Map<String, String>) {
        if (uploadedTeams.isEmpty()) return
        val teamsToUpdate = uploadedTeams.keys.toList().chunked(500)
            .flatMap { chunk -> teamDao.getByIds(chunk) }
            .distinctBy { it._id }
            .map { entity ->
                entity.apply {
                    _rev = uploadedTeams[_id]
                    updated = false
                    removedImageNames = null
                }
            }.toList()
        if (teamsToUpdate.isNotEmpty()) {
            teamDao.upsertAll(teamsToUpdate)
        }
    }

    override suspend fun saveTeamRevisions(revisions: Map<String, String>) {
        revisions.forEach { (id, rev) -> updateTeamEntityById(id) { it._rev = rev } }
    }

    override suspend fun createTeamAndAddMember(request: CreateTeamRequest, user: UserEntity): Result<String> {
        return runCatching {
            val teamId = AndroidDecrypter.generateIv()
            val team = MyTeam().apply {
                _id = teamId
                status = "active"
                createdDate = Date().time
                if (request.category == "enterprise") {
                    type = "enterprise"
                    services = request.services
                    rules = request.rules
                } else {
                    type = "team"
                    teamType = request.teamType
                }
                name = request.name
                description = request.description
                createdBy = user._id
                this.teamId = ""
                isPublic = request.isPublic
                userId = user._id
                parentCode = user.parentCode
                teamPlanetCode = user.planetCode
                limit = MyTeam.DEFAULT_MEMBER_LIMIT
                updated = true
            }
            writeCover(teamId, request.cover)?.let { team.imageName = it }
            val membership = MyTeam().apply {
                _id = AndroidDecrypter.generateIv()
                userId = user._id
                this.teamId = teamId
                teamPlanetCode = user.planetCode
                userPlanetCode = user.planetCode
                docType = "membership"
                isLeader = true
                teamType = request.teamType
                updated = true
            }
            teamDao.upsertAll(listOf(team, membership))
            teamId
        }
    }

    override suspend fun getAllActiveTeams(): List<MyTeam> {
        return teamDao.getActiveRootTeams()
    }

    override suspend fun getMyTeamsFlow(userId: String): Flow<List<MyTeam>> {
        return teamDao.observeMemberTeams(userId).map { teams ->
            teams.filter {
                it.status != "archived" &&
                    !it.isDeletePending &&
                    it.isRootTeam() &&
                    (it.type == "team" || it.type.isNullOrBlank())
            }
        }.flowOn(dispatcherProvider.default)
    }

    private suspend fun getMemberTeamIds(userId: String): Set<String> {
        return teamDao.getByUserId(userId)
            .filter { it.docType == "membership" }
            .mapNotNull { it.teamId }
            .toHashSet()
    }

    private suspend fun getShareableRootTeams(type: String, userId: String?): List<MyTeam> {
        if (userId.isNullOrBlank()) {
            return teamDao.getRootTeamsByType(type)
        }
        val memberIds = getMemberTeamIds(userId)
        if (memberIds.isEmpty()) {
            return emptyList()
        }
        return teamDao.getRootTeamsByTypeAndIds(type, memberIds)
    }

    override suspend fun getTeamSummaries(userId: String?): List<TeamSummary> {
        return getShareableRootTeams("team", userId).map { it.toSummary() }
    }

    private suspend fun mapToTeamDetails(teams: List<MyTeam>, userId: String?): List<TeamDetails> {
        val validTeams = teams.filter { it._id.isNotBlank() && it.status != "archived" }
        if (validTeams.isEmpty()) return emptyList()

        val teamIds = validTeams.map { it._id }
        val visitCounts = getRecentVisitCounts(teamIds)
        val memberStatuses = getTeamMemberStatuses(userId, teamIds)

        return validTeams.map { team ->
            val teamId = team._id
            val status = memberStatuses[teamId]
            TeamDetails(
                _id = team._id,
                name = team.name ?: "",
                teamType = team.teamType,
                createdDate = team.createdDate,
                type = team.type,
                status = team.status,
                visitCount = visitCounts[teamId] ?: 0L,
                teamStatus = status?.let {
                    TeamStatus(
                        isMember = it.isMember,
                        isLeader = it.isLeader,
                        hasPendingRequest = it.hasPendingRequest
                    )
                },
                description = team.description,
                services = team.services,
                rules = team.rules,
                imageName = team.imageName,
                rev = team._rev,
                teamId = team.teamId
            )
        }.sortedWith(
            compareByDescending<TeamDetails> {
                when {
                    it.teamStatus?.isLeader == true -> 3
                    it.teamStatus?.isMember == true -> 2
                    else -> 1
                }
            }.thenByDescending { it.visitCount }
        )
    }

    override fun getMyTeamDetailsFlow(userId: String, type: String?): Flow<List<TeamDetails>> {
        val targetType = type ?: "team"
        return teamDao.observeMemberTeams(userId).map { memberTeams ->
            val teams = memberTeams.filter {
                it.isRootTeam() &&
                    it.status != "archived" &&
                    !it.isDeletePending &&
                    (if (targetType == "enterprise") it.type == "enterprise" else (it.type == "team" || it.type.isNullOrBlank()))
            }
            mapToTeamDetails(teams, userId)
        }.flowOn(dispatcherProvider.default).distinctUntilChanged()
    }

    override suspend fun getShareableEnterpriseDetails(userId: String?): List<TeamDetails> {
        val all = teamDao.getRootTeamsByType("enterprise")
        return mapToTeamDetails(all, userId)
    }

    override suspend fun getTeamDetails(userId: String?): List<TeamDetails> {
        val all = teamDao.getRootTeamsByType("team")
        return mapToTeamDetails(all, userId)
    }

    override suspend fun getShareableEnterpriseSummaries(userId: String?): List<TeamSummary> {
        return getShareableRootTeams("enterprise", userId).map { it.toSummary() }
    }

    override suspend fun getTeamResources(teamId: String): List<MyLibrary> {
        val resourceIds = getResourceIds(teamId)
        val linkedResources = resourcesRepositoryLazy.get().getLibraryItemsByResourceIds(resourceIds)
        val privateResources = resourcesRepositoryLazy.get().getTeamPrivateResources(teamId)
        return (linkedResources + privateResources).distinctBy { it.id }
    }

    override suspend fun getTeamCourseIds(teamId: String): List<String> {
        return getTeamEntityByAnyId(teamId)?.courses.orEmpty()
    }

    override suspend fun addCoursesToTeam(teamId: String, courseIds: List<String>): Result<Unit> {
        return runCatching {
            if (courseIds.isEmpty()) return@runCatching
            updateTeamEntityById(teamId) { team ->
                val merged = (team.courses.orEmpty() + courseIds).filter { it.isNotBlank() }.distinct()
                team.courses = merged.toMutableList()
                team.updated = true
            }
        }
    }

    override suspend fun removeCourseFromTeam(teamId: String, courseId: String): Result<Unit> {
        return runCatching {
            updateTeamEntityById(teamId) { team ->
                team.courses = team.courses.orEmpty().filterNot { it == courseId }.toMutableList()
                team.updated = true
            }
        }
    }

    override suspend fun getTeamByIdOrTeamId(id: String): MyTeam? {
        if (id.isBlank()) return null
        return getTeamEntityByAnyId(id)
    }

    override suspend fun getTeamLinks(): List<MyTeam> {
        return teamDao.getByDocType("link").map { it }
    }

    override suspend fun getTeamById(teamId: String): MyTeam? {
        if (teamId.isBlank()) return null
        return teamDao.getById(teamId)
    }

    override suspend fun getTeamSummaryById(teamId: String): TeamSummary? {
        return getTeamById(teamId)?.toSummary()
    }

    override suspend fun getTaskTeamInfo(taskId: String): Triple<String, String, String>? {
        val task = teamTaskDao.getById(taskId) ?: return null
        val linkJson = org.json.JSONObject(task.link ?: "{}")
        val teamId = linkJson.optString("teams")
        if (teamId.isEmpty()) return null
        val teamObject = teamDao.getById(teamId) ?: return null
        return Triple(teamId, teamObject.name ?: "", teamObject.type ?: "")
    }

    override suspend fun getTeamLabelInfo(teamId: String): TeamLabelInfo? {
        val team = teamDao.getById(teamId) ?: return null
        return TeamLabelInfo(
            teamId = team._id,
            name = team.name ?: "",
            type = team.type ?: ""
        )
    }

    override suspend fun getJoinRequestInfo(requestId: String?): JoinRequestInfo? {
        if (requestId.isNullOrEmpty()) return null
        val req = teamDao.getById(requestId) ?: return null
        return JoinRequestInfo(
            id = req._id,
            teamId = req.teamId ?: "",
            userId = req.userId ?: ""
        )
    }

    override suspend fun getJoinRequestsInfo(requestIds: List<String>): List<JoinRequestInfo> {
        if (requestIds.isEmpty()) return emptyList()
        return requestIds.chunked(500)
            .flatMap { chunk -> teamDao.getByIds(chunk) }
            .distinctBy { it._id }
            .map { entity ->
                JoinRequestInfo(
                    id = entity._id,
                    teamId = entity.teamId ?: "",
                    userId = entity.userId ?: ""
                )
            }
    }

    override fun getTeamNameFromPrefs(): String? {
        return sharedPrefManager.getTeamName()
    }

    override suspend fun getTeamNamesByIds(ids: List<String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        return ids.chunked(500)
            .flatMap { chunk -> teamDao.getByIds(chunk) }
            .distinctBy { it._id }
            .associateBy({ it._id }, { it.name ?: "Unknown Team" })
    }

    override suspend fun getTaskById(taskId: String): TeamTask? {
        return teamTaskDao.getById(taskId)
    }

    override suspend fun getTasksByIds(taskIds: List<String>): List<TeamTask> {
        return teamTaskDao.getByIds(taskIds)
    }

    override suspend fun getTasksByTitles(titles: List<String>): List<TeamTask> {
        return teamTaskDao.getByTitles(titles)
    }

    override suspend fun getTasksForUserBetween(userId: String, start: Long, end: Long): List<TeamTask> {
        return teamTaskDao.getTasksForUserBetween(userId, start, end)
    }

    override suspend fun getJoinRequestTeamId(requestId: String): String? {
        val request = teamDao.getById(requestId) ?: return null
        return if (request.docType == "request") request.teamId else null
    }

    override suspend fun getTeamTransactionsWithBalance(
        teamId: String,
        startDate: Long?,
        endDate: Long?,
        sortAscending: Boolean,
    ): Flow<List<Transaction>> {
        return queryTransactions(teamId, startDate, endDate, true).map { transactions ->
            val transactionDataList = mapTransactionsToPresentationModel(transactions)
            if (!sortAscending) transactionDataList.reversed() else transactionDataList
        }.distinctUntilChanged()
    }

    private fun queryTransactions(
        teamId: String,
        startDate: Long?,
        endDate: Long?,
        sortAscending: Boolean,
    ): Flow<List<MyTeam>> {
        return teamDao.observeByTeamIdAndDocType(teamId, "transaction")
            .map { entities ->
                entities.filter {
                    it.status != "archived" &&
                        (startDate == null || it.date >= startDate) &&
                        (endDate == null || it.date <= endDate)
                }.sortedByWithDirection(sortAscending) { it.date }
            }
            .flowOn(dispatcherProvider.default)
    }

    private fun mapTransactionsToPresentationModel(transactions: List<MyTeam>): List<Transaction> {
        val transactionDataList = mutableListOf<Transaction>()
        var balance = 0.0
        for (team in transactions) {
            val id = team._id
            balance += if ("debit".equals(team.type, ignoreCase = true)) -team.amount else team.amount
            transactionDataList.add(
                Transaction(
                    id = id,
                    date = team.date,
                    description = team.description,
                    type = team.type,
                    amount = team.amount,
                    balance = balance,
                    imageNames = team.receiptNames()
                )
            )
        }
        return transactionDataList
    }

    override suspend fun createTransaction(
        teamId: String,
        type: String,
        note: String,
        amount: Double,
        date: Long,
        parentCode: String?,
        planetCode: String?,
        images: List<UriAttachment>,
    ): Result<Unit> {
        if (teamId.isBlank()) {
            return Result.failure(IllegalArgumentException("teamId cannot be blank"))
        }
        return runCatching {
            val transactionId = UUID.randomUUID().toString()
            val receipts = writeReceipts(transactionId, images, emptyList())
            val transaction = MyTeam().apply {
                _id = transactionId
                status = "active"
                this.date = date
                this.type = type
                description = note
                this.teamId = teamId
                this.amount = amount
                this.parentCode = parentCode
                teamPlanetCode = planetCode
                teamType = "sync"
                docType = "transaction"
                updated = true
                imageNames = receipts
                imageName = receipts.firstOrNull()
            }
            teamDao.upsert(transaction)
        }
    }

    override suspend fun updateTransaction(
        transactionId: String,
        type: String,
        note: String,
        amount: Double,
        date: Long,
        keptImageNames: List<String>,
        newImages: List<UriAttachment>,
    ): Result<Unit> {
        if (transactionId.isBlank()) {
            return Result.failure(IllegalArgumentException("transactionId cannot be blank"))
        }
        return runCatching {
            val current = teamDao.getById(transactionId)?.takeIf { it.docType == "transaction" }
            checkNotNull(current) { "Transaction not found" }
            val added = writeReceipts(transactionId, newImages, current.receiptNames() + current.removedImageNames.orEmpty())
            val saved = appDatabase.withTransaction {
                updateTeamEntityById(transactionId) { transaction ->
                    val (kept, removed) = transaction.receiptNames().partition { it in keptImageNames }
                    transaction.type = type
                    transaction.description = note
                    transaction.amount = amount
                    transaction.date = date
                    transaction.imageNames = kept + added
                    transaction.imageName = transaction.imageNames?.firstOrNull()
                    transaction.removedImageNames = (transaction.removedImageNames.orEmpty() + removed).distinct()
                    transaction.updated = true
                }
            }
            check(saved) { "Transaction not found" }
        }
    }

    private suspend fun writeReceipts(transactionId: String, images: List<UriAttachment>, takenNames: List<String>): List<String> {
        val saved = mutableListOf<String>()
        for (image in images) {
            val bytes = checkNotNull(image.bytes) { "Image could not be read" }
            val name = uniqueReceiptName(image.name, takenNames + saved)
            check(writeTeamAttachment(transactionId, name, bytes)) { "Image could not be saved" }
            saved += name
        }
        return saved
    }

    private fun uniqueReceiptName(original: String?, takenNames: List<String>): String {
        val name = original.orEmpty().substringAfterLast('/').trimStart('_').ifBlank { "receipt.jpg" }
        val stem = name.substringBeforeLast('.')
        val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        return generateSequence(0) { it + 1 }
            .map { if (it == 0) name else "${stem}_$it$extension" }
            .first { candidate -> takenNames.none { it.equals(candidate, ignoreCase = true) } }
    }

    private suspend fun writeCover(teamId: String, cover: UriAttachment?): String? {
        val name = cover?.name?.takeIf { it.isNotBlank() } ?: return null
        val bytes = cover.bytes ?: return null
        if (!writeTeamAttachment(teamId, name, bytes)) return null
        return name
    }

    private suspend fun writeTeamAttachment(teamId: String, imageName: String, imageData: ByteArray): Boolean {
        if (teamId.isBlank()) return false
        val destFile = MyTeam.getAttachmentFile(MainApplication.context, teamId, imageName) ?: return false
        withContext(dispatcherProvider.io) {
            destFile.parentFile?.mkdirs()
            destFile.writeBytes(imageData)
        }
        return true
    }

    private suspend fun attachTeamImage(teamId: String, imageName: String, imageData: ByteArray) {
        if (!writeTeamAttachment(teamId, imageName, imageData)) return
        updateTeamEntityById(teamId) { team ->
            team.imageName = imageName
            team.updated = true
        }
    }

    override suspend fun isMember(userId: String?, teamId: String): Boolean {
        userId ?: return false
        return teamDao.getByTeamIdAndDocType(teamId, "membership")
            .any { it.userId == userId && !it.isDeletePending }
    }

    override suspend fun isTeamLeader(teamId: String, userId: String?): Boolean {
        if (teamId.isBlank() || userId.isNullOrBlank()) return false
        return teamDao.getByTeamIdAndDocType(teamId, "membership")
            .any { it.userId == userId && it.isLeader && !it.isDeletePending }
    }

    override suspend fun hasPendingRequest(teamId: String, userId: String?): Boolean {
        if (teamId.isBlank() || userId.isNullOrBlank()) return false
        return findPendingRequest(teamId, userId) != null
    }

    private suspend fun findPendingRequest(teamId: String, userId: String): MyTeam? {
        return teamDao.getByTeamIdAndDocType(teamId, "request")
            .firstOrNull { it.userId == userId && !it.isDeletePending }
    }

    private suspend fun getTeamMemberStatuses(
        userId: String?,
        teamIds: Collection<String>,
    ): Map<String, TeamMemberStatus> {
        if (userId.isNullOrBlank() || teamIds.isEmpty()) return emptyMap()

        val validIds = teamIds.filter { it.isNotBlank() }.distinct()
        if (validIds.isEmpty()) return emptyMap()

        val validIdsSet = validIds.toSet()
        val userEntries = teamDao.getByUserId(userId)

        val membershipSet = mutableSetOf<String>()
        val leaderSet = mutableSetOf<String>()
        val pendingRequestSet = mutableSetOf<String>()

        for (entry in userEntries) {
            val teamId = entry.teamId ?: continue
            if (teamId !in validIdsSet) continue

            if (entry.docType == "membership") {
                if (!entry.isDeletePending) {
                    membershipSet.add(teamId)
                    if (entry.isLeader) {
                        leaderSet.add(teamId)
                    }
                }
            } else if (entry.docType == "request" && !entry.isDeletePending) {
                pendingRequestSet.add(teamId)
            }
        }

        return validIds.associateWith { teamId ->
            TeamMemberStatus(
                isMember = teamId in membershipSet,
                isLeader = teamId in leaderSet,
                hasPendingRequest = teamId in pendingRequestSet
            )
        }
    }

    private suspend fun getRecentVisitCounts(teamIds: Collection<String>): Map<String, Long> {
        if (teamIds.isEmpty()) return emptyMap()

        val validIds = teamIds.filter { it.isNotBlank() }.distinct()
        if (validIds.isEmpty()) return emptyMap()

        val cutoff = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -30) }.timeInMillis
        return teamLogDao.countRecentTeamVisits(cutoff, validIds).associate { it.teamId to it.visits }
    }

    override suspend fun requestToJoin(teamId: String, userId: String?, userPlanetCode: String?, teamType: String?) {
        if (teamId.isBlank() || userId.isNullOrBlank()) return
        val membership = teamDao.getByTeamIdUserIdAndDocType(teamId, userId, "membership")
        if (membership?.isDeletePending == true) {
            val updatedMembership = membership.apply {
                isDeletePending = false
                updated = false
            }
            teamDao.upsert(updatedMembership)
            return
        }
        if (hasPendingRequest(teamId, userId)) return

        val team = teamDao.getById(teamId)
        val request = MyTeam().apply {
            _id = AndroidDecrypter.generateIv()
            docType = "request"
            createdDate = Date().time
            this.teamType = team?.teamType ?: teamType
            this.userId = userId
            this.teamId = teamId
            updated = true
            teamPlanetCode = team?.teamPlanetCode ?: userPlanetCode
            this.userPlanetCode = userPlanetCode
        }
        teamDao.upsert(request)
    }

    override suspend fun respondToMemberRequest(
        teamId: String,
        userId: String,
        accept: Boolean,
    ): Result<Unit> {
        if (teamId.isBlank() || userId.isBlank()) {
            return Result.failure(IllegalArgumentException("teamId and userId cannot be blank"))
        }

        return runCatching {
            appDatabase.withTransaction {
                val request = findPendingRequest(teamId, userId)
                    ?: throw IllegalStateException("Request not found for user $userId")

                if (accept) {
                    val limit = getTeamMemberLimit(teamId)
                    if (limit > 0 && getMemberCountTowardLimit(teamId) >= limit) {
                        throw IllegalStateException("Team $teamId is full")
                    }
                    val accepted = request.apply {
                        docType = "membership"
                        updated = true
                    }
                    teamDao.upsert(accepted)
                } else if (request._rev.isNullOrBlank()) {
                    teamDao.deleteById(request._id)
                } else {
                    teamDao.upsert(request.apply {
                        isDeletePending = true
                        updated = true
                    })
                }
            }
        }
    }

    override suspend fun leaveTeam(teamId: String, userId: String?) {
        if (teamId.isBlank() || userId.isNullOrBlank()) return
        if (isTeamLeader(teamId, userId)) {
            getNextLeaderCandidate(teamId, userId)?.id?.let { updateTeamLeader(teamId, it) }
        }
        markMembershipsForLeave(teamId, userId)
    }

    override suspend fun removeMember(teamId: String, userId: String) {
        if (teamId.isBlank() || userId.isBlank()) return
        markMembershipsForLeave(teamId, userId)
    }

    override suspend fun addResourceLinks(
        teamId: String,
        resources: List<TeamResourceDto>,
        userId: String?,
    ) {
        if (teamId.isBlank() || resources.isEmpty() || userId.isNullOrBlank()) return

        val user = userRepository.getUserById(userId) ?: return
        val team = teamDao.getById(teamId)
        val teamResources = resources.map { resource ->
            MyTeam().apply {
                _id = UUID.randomUUID().toString()
                this.teamId = teamId
                title = resource.title
                status = user.parentCode
                resourceId = resource.resourceId
                docType = "resourceLink"
                updated = true
                teamType = team?.teamType ?: "local"
                teamPlanetCode = team?.teamPlanetCode ?: user.planetCode
                userPlanetCode = user.planetCode
            }
        }

        if (teamResources.isNotEmpty()) {
            teamDao.upsertAll(teamResources)
        }
    }

    override suspend fun removeResourceLink(teamId: String, resourceId: String) {
        if (teamId.isBlank() || resourceId.isBlank()) return
        val teamResource = teamDao.getResourceLink(teamId, resourceId) ?: return
        val updatedResource = teamResource.apply {
            this.resourceId = ""
            updated = true
        }
        teamDao.upsert(updatedResource)
    }

    override suspend fun createLocalResourceLink(
        teamId: String,
        resourceId: String,
        title: String?,
        planetCode: String?
    ) {
        if (teamId.isBlank() || resourceId.isBlank()) return
        val resolvedPlanetCode = planetCode?.takeIf { it.isNotBlank() }
            ?: sharedPrefManager.getPlanetCode()
        val resourceLink = MyTeam().apply {
            _id = UUID.randomUUID().toString()
            this.teamId = teamId
            this.title = title
            this.resourceId = resourceId
            sourcePlanet = resolvedPlanetCode
            teamType = "local"
            teamPlanetCode = resolvedPlanetCode
            docType = "resourceLink"
            updated = true
        }
        teamDao.upsert(resourceLink)
    }

    override suspend fun getPendingTasksForUser(
        userId: String,
        start: Long,
        end: Long,
    ): List<TeamTask> {
        if (userId.isBlank() || start > end) return emptyList()
        return teamTaskDao.getPendingTasksForUser(userId, start, end)
    }

    override suspend fun markTasksNotified(taskIds: Collection<String>) {
        if (taskIds.isEmpty()) return
        val validIds = taskIds.mapNotNull { it.takeIf(String::isNotBlank) }.distinct()
        if (validIds.isEmpty()) return
        teamTaskDao.markTasksNotified(validIds)
    }

    override suspend fun getTasksByTeamId(teamId: String): Flow<List<TeamTask>> {
        return teamTaskDao.getTasksByTeamId(teamId)
    }

    override suspend fun deleteTask(taskId: String) {
        val task = teamTaskDao.getById(taskId) ?: return
        if (task._id.isNullOrBlank()) {
            teamTaskDao.deleteById(taskId)
            return
        }
        task.status = "archived"
        task.isUpdated = true
        teamTaskDao.upsert(task)
    }

    private suspend fun upsertTask(task: TeamTask) {
        if (task.link.isNullOrBlank()) {
            val linkObj = JsonObject().apply { addProperty("teams", task.teamId) }
            task.link = gson.toJson(linkObj)
        }
        if (task.sync.isNullOrBlank()) {
            val syncObj = JsonObject().apply {
                addProperty("type", "local")
                addProperty("planetCode", userSessionManager.getUserModel()?.planetCode)
            }
            task.sync = gson.toJson(syncObj)
        }
        teamTaskDao.upsert(task)
    }

    override suspend fun createTask(
        title: String,
        description: String,
        deadline: Long,
        teamId: String,
        assigneeId: String?,
    ) {
        val teamTask = TeamTask().apply {
            id = UUID.randomUUID().toString()
            this.title = title
            this.description = description
            this.deadline = deadline
            this.teamId = teamId
            assignee = assigneeId
            isUpdated = true
            status = "active"
        }
        upsertTask(teamTask)
    }

    override suspend fun updateTask(
        taskId: String,
        title: String,
        description: String,
        deadline: Long,
        assigneeId: String?,
    ) {
        teamTaskDao.getById(taskId)?.let { task ->
            task.title = title
            task.description = description
            task.deadline = deadline
            task.assignee = assigneeId
            task.isUpdated = true
            teamTaskDao.upsert(task)
        }
    }

    override suspend fun assignTask(taskId: String, assigneeId: String?) {
        teamTaskDao.getById(taskId)?.let { task ->
            task.assignee = assigneeId
            task.isUpdated = true
            teamTaskDao.upsert(task)
        }
    }

    override suspend fun setTaskStatus(taskId: String, status: String) {
        teamTaskDao.getById(taskId)?.let { task ->
            task.status = status
            task.completed = (status == TaskStatus.COMPLETED.value)
            task.completedTime = if (task.completed) Date().time else 0
            task.isUpdated = true
            teamTaskDao.upsert(task)
        }
    }

    override suspend fun logTeamVisit(
        teamId: String,
        userName: String?,
        userPlanetCode: String?,
        userParentCode: String?,
        teamType: String?,
    ) {
        if (teamId.isBlank() || userName.isNullOrBlank()) return
        val log = TeamLog().apply {
            id = UUID.randomUUID().toString()
            this.teamId = teamId
            user = userName
            createdOn = userPlanetCode
            type = "teamVisit"
            this.teamType = teamType
            parentCode = userParentCode
            time = Date().time
        }
        teamLogDao.insert(log)
    }

    override suspend fun updateTeam(
        teamId: String,
        name: String,
        description: String,
        services: String,
        rules: String,
        cover: UriAttachment?,
    ): Result<Boolean> {
        return runCatching {
            val team = getTeamEntityByAnyId(teamId) ?: return@runCatching false
            writeCover(team._id, cover)?.let { team.imageName = it }
            team.name = name
            team.services = services
            team.rules = rules
            team.description = description
            team.updated = true
            teamDao.upsert(team)
            true
        }
    }

    override suspend fun updateTeamDetails(
        teamId: String,
        name: String,
        description: String,
        services: String,
        rules: String,
        teamType: String,
        isPublic: Boolean,
        createdBy: String,
        cover: UriAttachment?,
    ): Boolean {
        if (teamId.isBlank()) return false
        val team = getTeamEntityByAnyId(teamId) ?: return false
        writeCover(team._id, cover)?.let { team.imageName = it }
        team.name = name
        team.description = description
        team.services = services
        team.rules = rules
        team.teamType = teamType
        team.isPublic = isPublic
        team.createdBy = createdBy.takeIf { it.isNotBlank() } ?: team.createdBy
        team.updated = true
        teamDao.upsert(team)
        return true
    }

    override suspend fun recordTeamActivity() {
        syncTeamActivities()
    }

    override suspend fun syncTeamActivities() {
        val updateUrl = sharedPrefManager.getServerUrl()
        val mapping = serverUrlMapper.processUrl(updateUrl)

        val primaryAvailable = MainApplication.isServerReachable(mapping.primaryUrl)
        val alternativeAvailable =
            mapping.alternativeUrl?.let { MainApplication.isServerReachable(it) } == true

        if (!primaryAvailable && alternativeAvailable) {
            mapping.alternativeUrl.let { alternativeUrl ->
                val uri = updateUrl.toUri()
                val editor = preferences.edit()
                serverUrlMapper.updateUrlPreferences(editor, uri, alternativeUrl, mapping.primaryUrl, preferences)
            }
        }

        uploadTeamActivities()
    }

    private suspend fun uploadTeamActivities() {
        try {
            withContext(dispatcherProvider.io) {
                uploadManager.uploadResource(null)
                uploadManager.uploadTeams()
                uploadManager.uploadTeamActivities()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "uploadTeamActivities failed", e)
        }
    }

    private suspend fun getResourceIds(teamId: String): List<String> {
        return teamDao.getResourceIdsByTeamId(teamId)
    }

    override suspend fun getTeamType(teamId: String): String? {
        if (teamId.isBlank()) return null
        return teamDao.getById(teamId)?.type
    }

    override suspend fun refreshJoinedMembersForLogin(teamId: String): List<UserEntity> = withContext(dispatcherProvider.io) {
        val teamMembers = getJoinedMembers(teamId)
        val userList = teamMembers.map {
            User(it.name ?: "", it.name ?: "", "", it.userImage ?: "", "team")
        }

        val existingUsers = sharedPrefManager.getSavedUsers().toMutableList()
        val filteredExistingUsers = existingUsers.filter { it.source != "team" }
        val existingNames = filteredExistingUsers.mapTo(HashSet()) { it.name }
        val updatedUserList = userList.filterNot { user -> user.name in existingNames } + filteredExistingUsers
        sharedPrefManager.setSavedUsers(updatedUserList)

        teamMembers
    }

    override suspend fun getJoinedMembers(teamId: String): List<UserEntity> {
        val teamMembers = teamDao.getByTeamIdAndDocType(teamId, "membership")
            .filter { !it.isDeletePending }
            .mapNotNull { it.userId }
            .distinct()
        return mapUsersByAnyId(teamMembers)
    }
    
    private suspend fun mapUsersByAnyId(ids: List<String>): List<UserEntity> {
        if (ids.isEmpty()) return emptyList()
        val users = userRepository.getUsersByIds(ids)
        val userMap = HashMap<String, UserEntity>(users.size * 2)
        users.forEach { user ->
            userMap[user.id] = user
            user._id?.let { userMap[it] = user }
        }
        return ids.mapNotNull { userMap[it] }
    }

    override suspend fun getJoinedMembersWithVisitInfo(teamId: String): List<JoinedMemberData> {
        val members = getJoinedMembers(teamId).toMutableList()
        val communityLeadersJson = sharedPrefManager.getCommunityLeaders()

        if (communityLeadersJson.isNotEmpty()) {
            val adminUsers = UserEntity.parseLeadersJson(communityLeadersJson)
            val teamUserIds = teamDao.getAllByTeamId(teamId).mapNotNull { it.userId }.toSet()
            val memberNames = members.mapTo(HashSet()) { it.name }
            val validAdmins = adminUsers.filter { admin ->
                val adminFullId = "org.couchdb.user:${admin.name}"
                adminFullId in teamUserIds && admin.name !in memberNames && !admin.name.isNullOrBlank()
            }

            if (validAdmins.isNotEmpty()) {
                val adminFromRoomMap = validAdmins.mapNotNull { admin ->
                    admin.name?.let { name -> userRepository.getUserByName(name)?.let { name to it } }
                }.toMap()

                for (admin in validAdmins) {
                    members.add(adminFromRoomMap[admin.name] ?: admin)
                }
            }
        }

        val leaderIds = teamDao.getByTeamIdAndDocType(teamId, "membership")
            .filter { it.isLeader }
            .mapNotNull { it.userId }
            .toSet()

        val leaders = mutableListOf<UserEntity>()
        val nonLeaders = mutableListOf<UserEntity>()
        members.forEach { member ->
            if (member.id in leaderIds) {
                leaders.add(member)
            } else {
                nonLeaders.add(member)
            }
        }

        val orderedMembers = leaders + nonLeaders
        val userNames = orderedMembers.mapNotNull { it.name }.distinct()
        val logs = if (userNames.isNotEmpty()) {
            teamLogDao.getTeamVisitsForUsers(teamId, userNames)
        } else {
            emptyList()
        }

        data class VisitStats(
            var count: Long = 0L,
            var latestVisit: Long? = null,
        )

        val visitStatsMap = HashMap<String?, VisitStats>()
        for (log in logs) {
            val stats = visitStatsMap.getOrPut(log.user) { VisitStats() }
            stats.count++
            val logTime = log.time ?: 0L
            stats.latestVisit = stats.latestVisit?.let { maxOf(it, logTime) } ?: logTime
        }

        return orderedMembers.map { member ->
            val stats = visitStatsMap[member.name]
            JoinedMemberData(
                user = member,
                visitCount = stats?.count ?: 0L,
                lastVisitDate = stats?.latestVisit,
                isLeader = member.id in leaderIds
            )
        }
    }

    override suspend fun getTeamMemberLimit(teamId: String): Int {
        if (teamId.isBlank()) return 0
        return teamDao.getById(teamId)?.limit ?: 0
    }

    override suspend fun getJoinedMemberCount(teamId: String): Int {
        return teamDao.countByTeamIdAndDocType(teamId, "membership")
    }

    override suspend fun getMemberCountTowardLimit(teamId: String): Int {
        if (teamId.isBlank()) return 0
        return teamDao.countActiveMembershipsByTeamId(teamId)
    }

    override suspend fun getRequestedMembers(teamId: String): List<UserEntity> {
        val requestedMemberIds = teamDao.getByTeamIdAndDocType(teamId, "request")
            .filterNot { it.isDeletePending }
            .mapNotNull { it.userId }
            .distinct()
        return mapUsersByAnyId(requestedMemberIds)
    }

    override suspend fun isTeamNameExists(name: String, type: String, excludeTeamId: String?): Boolean {
        if (name.isBlank()) return false
        return teamDao.teamNameExists(name, type, excludeTeamId)
    }

    override suspend fun updateTeamLeader(teamId: String, newLeaderId: String): Boolean {
        val memberships = teamDao.getByTeamIdAndDocType(teamId, "membership")
        val newLeader = memberships.firstOrNull { it.userId == newLeaderId } ?: return false

        val updatedMemberships = memberships.map { membership ->
            membership.apply {
                val shouldBeLeader = membership.userId == newLeader.userId
                if (isLeader != shouldBeLeader) {
                    isLeader = shouldBeLeader
                    updated = true
                }
            }
        }
        teamDao.upsertAll(updatedMemberships)
        return true
    }

    override suspend fun getNextLeaderCandidate(teamId: String, excludeUserId: String?): UserEntity? {
        val members = teamDao.getEligibleNextLeaderCandidates(teamId, excludeUserId)
        if (members.isEmpty()) return null

        val userIds = members.mapNotNull { it.userId }
        val users = if (userIds.isNotEmpty()) {
            userRepository.getUsersByIds(userIds)
        } else {
            emptyList()
        }
        if (users.isEmpty()) return null

        val userMap = users.associateBy { it.id }
        val userNames = users.mapNotNull { it.name }.distinct()
        val logs = if (userNames.isNotEmpty()) {
            teamLogDao.getTeamVisitsForUsers(teamId, userNames)
        } else {
            emptyList()
        }
        val visitCounts = logs.groupingBy { it.user }.eachCount()

        val successorMember = members.maxByOrNull { member ->
            userMap[member.userId]?.name?.let { name -> visitCounts[name]?.toLong() ?: 0L } ?: 0L
        }
        return successorMember?.userId?.let { userMap[it] }
    }

    override suspend fun getTeamCreator(teamId: String): String? {
        if (teamId.isBlank()) return null
        return teamDao.getById(teamId)?.userId
    }

    override suspend fun getAvailableResourcesToAdd(teamId: String): List<MyLibrary> {
        val existing = getTeamResources(teamId)
        val existingIds = existing.mapNotNull { it._id }
        val allLibraryItems = resourcesRepositoryLazy.get().getPublicLibraryItems()
        return allLibraryItems.filter { it._id !in existingIds }
    }

    override suspend fun insertTeamLog(json: JsonObject) {
        teamLogDao.upsertAll(listOf(teamLogFromJson(json)))
    }

    override suspend fun insertTeamLogs(logs: List<JsonObject>) {
        val teamLogs = logs.map(::teamLogFromJson)
        appDatabase.withTransaction {
            val localIdByRemoteId = teamLogDao.getByRemoteIds(teamLogs.mapNotNull { it._id?.takeIf(String::isNotBlank) })
                .filter { it._id != null && it.id != it._id }
                .associate { it._id!! to it.id }
            val duplicateIds = mutableListOf<String>()
            teamLogs.forEach { log ->
                localIdByRemoteId[log._id]?.let { localId ->
                    duplicateIds += log.id
                    log.id = localId
                }
            }
            teamLogDao.deleteByIds(duplicateIds)
            teamLogDao.upsertAll(teamLogs)
        }
    }

    override suspend fun getLastVisit(userName: String?, teamId: String?): Long? {
        return teamLogDao.getLastVisit(userName, teamId)
    }

    private fun teamLogFromJson(json: JsonObject): TeamLog {
        val remoteId = GsonUtils.getString("_id", json)
        return TeamLog().apply {
            id = remoteId
            _rev = GsonUtils.getString("_rev", json)
            _id = remoteId
            type = GsonUtils.getString("type", json)
            user = GsonUtils.getString("user", json)
            createdOn = GsonUtils.getString("createdOn", json)
            parentCode = GsonUtils.getString("parentCode", json)
            time = GsonUtils.getLong("time", json)
            teamId = GsonUtils.getString("teamId", json)
            teamType = GsonUtils.getString("teamType", json)
        }
    }

    override fun serializeTeamActivities(log: TeamLog): JsonObject {
        val ob = JsonObject()
        ob.addProperty("user", log.user)
        ob.addProperty("type", log.type)
        ob.addProperty("createdOn", log.createdOn)
        ob.addProperty("parentCode", log.parentCode)
        ob.addProperty("teamType", log.teamType)
        ob.addProperty("time", log.time)
        ob.addProperty("teamId", log.teamId)
        ob.addDocumentOrigin()
        ob.addProperty("deviceName", NetworkUtils.getDeviceName())
        ob.addProperty("customDeviceName", NetworkUtils.getCustomDeviceName(context))
        if (!TextUtils.isEmpty(log._rev)) {
            ob.addProperty("_rev", log._rev)
            ob.addProperty("_id", log._id)
        }
        return ob
    }

    private fun collectDescriptionLinks(description: String?, into: MutableSet<String>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val links = DownloadUtils.extractLinks(description ?: "")
        if (links.isEmpty()) return
        val baseUrl = UrlUtils.getUrl()
        links.mapTo(into) { "$baseUrl/$it" }
    }
    
    private fun startTeamDescriptionDownloads(links: Set<String>) {
        if (links.isEmpty()) return
        DownloadUtils.openDownloadService(MainApplication.context, ArrayList(links), true)
    }

    override suspend fun batchInsertMyTeams(documents: List<JsonObject>): Int {
        var processedCount = 0
        try {
            val validDocuments = documents.filter { doc ->
                val id = GsonUtils.getString("_id", doc)
                id.isNotEmpty() && !id.startsWith("_design")
            }
            if (validDocuments.isEmpty()) return 0
            val ids = validDocuments.map { GsonUtils.getString("_id", it) }
            val existingTeams = ids.chunked(500)
                .flatMap { chunk -> teamDao.getByIds(chunk) }
                .distinctBy { it._id }
                .associateBy { it._id }
                .toMutableMap()

            val descriptionLinks = LinkedHashSet<String>()
            validDocuments.forEach { doc ->
                try {
                    insertMyTeam(doc, existingTeams, descriptionLinks)
                    processedCount++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to insert team document", e)
                }
            }
            startTeamDescriptionDownloads(descriptionLinks)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "batchInsertMyTeams failed", e)
        }
        return processedCount
    }

    override suspend fun insertMyTeam(doc: JsonObject) {
        val descriptionLinks = LinkedHashSet<String>()
        insertMyTeam(doc, null, descriptionLinks)
        startTeamDescriptionDownloads(descriptionLinks)
    }

    private suspend fun insertMyTeam(
        doc: JsonObject,
        existingTeams: MutableMap<String, MyTeam>?,
        descriptionLinks: MutableSet<String>
    ) {
        val teamId = GsonUtils.getString("_id", doc)
        if (teamId.isBlank()) return

        if (GsonUtils.getString("status", doc) == "archived") {
            val archivedTeam = existingTeams?.get(teamId) ?: teamDao.getById(teamId) ?: return
            if (archivedTeam.updated || archivedTeam.isDeletePending) {
                archivedTeam._rev = GsonUtils.getString("_rev", doc)
                teamDao.upsert(archivedTeam)
            } else {
                teamDao.deleteById(teamId)
                existingTeams?.remove(teamId)
            }
            return
        }

        val docType = GsonUtils.getString("docType", doc)
        val userId = GsonUtils.getString("userId", doc)
        val teamIdField = GsonUtils.getString("teamId", doc)

        if (docType == "membership" && userId.isNotBlank() && teamIdField.isNotBlank()) {
            teamDao.deleteByTeamIdUserIdAndDocType(teamIdField, userId, "request")
        } else if (docType == "request" && userId.isNotBlank() && teamIdField.isNotBlank()) {
            val alreadyMember = teamDao.countByTeamIdUserIdAndDocType(teamIdField, userId, "membership") > 0
            if (alreadyMember) return
        }

        val existingTeam = existingTeams?.get(teamId) ?: teamDao.getById(teamId)
        if (existingTeam != null && (existingTeam.updated || existingTeam.isDeletePending)) {
            existingTeam._rev = GsonUtils.getString("_rev", doc)
            teamDao.upsert(existingTeam)
            existingTeams?.put(teamId, existingTeam)
            return
        }
        val model = existingTeam ?: MyTeam().apply { _id = teamId }
        MyTeam.populateTeamFields(doc, model)
        collectDescriptionLinks(model.description, descriptionLinks)
        teamDao.upsert(model)
        existingTeams?.put(teamId, model)
    }

    override suspend fun bulkInsertFromSync(jsonArray: JsonArray) {
        val syncDocs = jsonArray.toSyncDocuments()
        if (syncDocs.isEmpty()) return
        val ids = syncDocs.map { it.first }
        val existingTeams = ids.chunked(500)
            .flatMap { chunk -> teamDao.getByIds(chunk) }
            .distinctBy { it._id }
            .associateBy { it._id }
            .toMutableMap()
        val descriptionLinks = LinkedHashSet<String>()
        appDatabase.withTransaction {
            syncDocs.forEach { (_, jsonDoc) ->
                insertMyTeam(jsonDoc, existingTeams, descriptionLinks)
            }
        }
        startTeamDescriptionDownloads(descriptionLinks)
    }

    override suspend fun bulkInsertTasksFromSync(jsonArray: JsonArray) {
        val tasks = jsonArray.toSyncDocuments().map { (_, doc) -> TeamTask.fromJson(doc) }
        appDatabase.withTransaction {
            val localIdByRemoteId = teamTaskDao.getByRemoteIds(tasks.mapNotNull { it._id?.takeIf(String::isNotBlank) })
                .filter { it._id != null && it.id != it._id }
                .associate { it._id!! to it.id }
            val duplicateIds = mutableListOf<String>()
            tasks.forEach { task ->
                localIdByRemoteId[task._id]?.let { localId ->
                    duplicateIds += task.id
                    task.id = localId
                }
            }
            val existingById = teamTaskDao.getByIds(tasks.map { it.id }).associateBy { it.id }
            val toSave = tasks.map { task ->
                val existing = existingById[task.id] ?: return@map task
                if (existing.isUpdated) {
                    existing.apply { _rev = task._rev }
                } else {
                    task.apply { isNotified = existing.isNotified && existing.deadline == deadline }
                }
            }
            teamTaskDao.deleteByIds(duplicateIds)
            teamTaskDao.upsertAll(toSave)
        }
    }

    override suspend fun bulkInsertTeamActivitiesFromSync(jsonArray: JsonArray) {
        val documentList = jsonArray.toSyncDocuments().map { it.second }
        insertTeamLogs(documentList)
    }

    private suspend fun getCoursesForSerialization(courseIds: List<String>): List<org.ole.planet.myplanet.model.MyCourse> {
        if (courseIds.isEmpty()) return emptyList()
        val stepsByCourseId = courseStepDao.getByCourseIds(courseIds)
            .groupBy { it.courseId }
            .mapValues { (_, steps) -> steps.map { it } }
        return courseDao.getByCourseIds(courseIds).map { courseEntity ->
            courseEntity.apply { val steps = stepsByCourseId[courseId].orEmpty(); courseSteps = steps.toMutableList(); setNumberOfSteps(steps.size) }
        }
    }

    private suspend fun getTeamEntityByAnyId(id: String): MyTeam? {
        return teamDao.getById(id) ?: teamDao.getByTeamId(id)
    }

    private suspend fun updateTeamEntityById(id: String, updater: (MyTeam) -> Unit): Boolean {
        val entity = teamDao.getById(id) ?: return false
        updater(entity)
        teamDao.upsert(entity)
        return true
    }

    private suspend fun markMembershipsForLeave(teamId: String, userId: String) {
        val memberships = teamDao.getByTeamIdAndDocType(teamId, "membership")
            .filter { it.userId == userId }
        memberships.forEach { membership ->
            if (membership._rev.isNullOrBlank()) {
                teamDao.deleteById(membership._id)
            } else {
                val updatedMembership = membership.apply {
                    isDeletePending = true
                    updated = true
                }
                teamDao.upsert(updatedMembership)
            }
        }
    }

    private fun MyTeam.toSummary(): TeamSummary {
        val id = _id
        return TeamSummary(
            _id = id,
            name = name ?: "",
            teamType = teamType,
            teamPlanetCode = teamPlanetCode,
            createdDate = createdDate,
            type = type,
            status = status,
            teamId = teamId,
            description = description,
            services = services,
            rules = rules
        )
    }

    private fun MyTeam.isRootTeam(): Boolean = teamId.isNullOrBlank()

    private fun <T : Comparable<T>> List<MyTeam>.sortedByWithDirection(
        ascending: Boolean,
        selector: (MyTeam) -> T,
    ): List<MyTeam> {
        return if (ascending) sortedBy(selector) else sortedByDescending(selector)
    }

    override suspend fun getPendingTaskUploads(): List<TeamTask> {
        return teamTaskDao.getPendingUploads()
    }

    override suspend fun markTaskUploaded(localId: String, remoteId: String?, remoteRev: String?): Boolean {
        return teamTaskDao.markUploaded(localId, remoteId, remoteRev) != 0
    }

    override suspend fun getPendingTeamLogUploads(): List<TeamLog> {
        return teamLogDao.getPendingUploads()
    }

    override suspend fun markTeamLogUploaded(localId: String, remoteId: String, rev: String): Boolean {
        return teamLogDao.markUploaded(localId, remoteId, rev) != 0
    }

    companion object {
        private const val TAG = "TeamsRepository"
    }
}

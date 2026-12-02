package org.ole.planet.myplanet.services.sync

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.ole.planet.myplanet.data.api.ApiInterface
import org.ole.planet.myplanet.model.Achievement
import org.ole.planet.myplanet.model.ApkLog
import org.ole.planet.myplanet.model.MyCourse
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.ActivitiesRepository
import org.ole.planet.myplanet.repository.ChatSyncWriter
import org.ole.planet.myplanet.repository.CoursesRepository
import org.ole.planet.myplanet.repository.DiagnosticsRepository
import org.ole.planet.myplanet.repository.EventsSyncWriter
import org.ole.planet.myplanet.repository.FeedbackSyncWriter
import org.ole.planet.myplanet.repository.HealthRepository
import org.ole.planet.myplanet.repository.NotificationsRepository
import org.ole.planet.myplanet.repository.ProgressRepository
import org.ole.planet.myplanet.repository.RatingsRepository
import org.ole.planet.myplanet.repository.SubmissionsRepository
import org.ole.planet.myplanet.repository.SurveysRepository
import org.ole.planet.myplanet.repository.TagsRepository
import org.ole.planet.myplanet.repository.TeamsSyncRepository
import org.ole.planet.myplanet.repository.UserRepository
import org.ole.planet.myplanet.repository.UserSyncRepository
import org.ole.planet.myplanet.repository.VoicesRepository
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.GsonUtils.getBoolean
import org.ole.planet.myplanet.utils.GsonUtils.getJsonArray
import org.ole.planet.myplanet.utils.GsonUtils.getJsonObject
import org.ole.planet.myplanet.utils.GsonUtils.getString
import org.ole.planet.myplanet.utils.JsonUtils
import org.ole.planet.myplanet.utils.SecurePrefs
import org.ole.planet.myplanet.utils.StringUtils
import org.ole.planet.myplanet.utils.SyncTimeLogger
import org.ole.planet.myplanet.utils.TimeProvider
import org.ole.planet.myplanet.utils.UrlUtils
import org.ole.planet.myplanet.utils.toGson
import org.ole.planet.myplanet.utils.toKotlinx

@Singleton
class TransactionSyncManager @Inject constructor(
    private val apiInterface: ApiInterface,
    @param:ApplicationContext private val context: Context,
    private val voicesRepository: VoicesRepository,
    private val chatRepository: ChatSyncWriter,
    private val feedbackRepository: FeedbackSyncWriter,
    private val sharedPrefManager: SharedPrefManager,
    private val userRepository: UserRepository,
    private val userSyncRepository: UserSyncRepository,
    private val activitiesRepository: ActivitiesRepository,
    private val teamsSyncRepository: Lazy<TeamsSyncRepository>,
    private val notificationsRepository: NotificationsRepository,
    private val tagsRepository: TagsRepository,
    private val ratingsRepository: RatingsRepository,
    private val submissionsRepository: SubmissionsRepository,
    private val coursesRepository: CoursesRepository,
    private val eventsSyncWriter: EventsSyncWriter,
    private val healthRepository: HealthRepository,
    private val progressRepository: ProgressRepository,
    private val surveysRepository: SurveysRepository,
    private val dispatcherProvider: DispatcherProvider,
    private val userSessionManager: UserSessionManager,
    private val syncTimeLogger: SyncTimeLogger,
    private val diagnosticsRepository: DiagnosticsRepository,
    private val timeProvider: TimeProvider
) {
    // The heavy tables are fetched in parallel (see SyncManager), but SQLite has a single
    // writer, so running ~14 batch inserts concurrently just thrashes the write lock/WAL — the
    // same inserts that take ~1ms/doc uncontended balloon to >100ms/doc under contention. This
    // mutex serializes only the DB-write portion of each batch; network fetches still overlap.
    private val dbWriteMutex = Mutex()

    companion object {
        private const val TAG = "TransactionSyncManager"
        private const val MAX_CONCURRENT_ATTACHMENT_DOWNLOADS = 6
        private const val MAX_FAILURE_TRACE_CHARS = 4000
        const val SYNC_FAILED = -1

        // HeavyTableSyncWorker takes this key's presence to mean a pull was cut off and must resume
        fun lastIdKey(table: String) = "${DatabaseResetSyncCheckpointCallback.CHECKPOINT_KEY_PREFIX}last_id_$table"
        private fun snapshotKey(table: String) = "${DatabaseResetSyncCheckpointCallback.CHECKPOINT_KEY_PREFIX}snapshot_$table"
        private fun sinceKey(table: String) = "${DatabaseResetSyncCheckpointCallback.CHECKPOINT_KEY_PREFIX}since_$table"
        private fun sourceKey(table: String) = "${DatabaseResetSyncCheckpointCallback.CHECKPOINT_KEY_PREFIX}source_$table"
    }
    
    private val tableSyncHandlers: Map<String, suspend (JsonArray) -> Unit> = mapOf(
        "news" to { arr -> voicesRepository.insertNewsList(extractDocs(arr)) },
        "feedback" to { arr -> feedbackRepository.insertFeedbackList(extractDocs(arr)) },
        "chat_history" to { arr -> chatRepository.insertChatHistoryFromSync(arr.map { it.asJsonObject }) },
        "tablet_users" to { arr -> userSyncRepository.insertUsersFromSync(arr.map { it.asJsonObject }) },
        "meetups" to { arr -> eventsSyncWriter.insertMeetupsFromSync(extractDocs(arr)) },
        "login_activities" to { arr -> activitiesRepository.insertLoginActivitiesFromSync(extractDocs(arr)) },
        "courses_progress" to { arr -> progressRepository.insertCourseProgressFromSync(extractDocs(arr)) },
        "ratings" to { arr -> ratingsRepository.insertRatingsFromSync(extractDocs(arr)) },
        "certifications" to { arr -> coursesRepository.insertCertificationsFromSync(arr) },
        "tags" to { arr -> tagsRepository.insert(extractDocs(arr)) },
        "team_activities" to { arr -> teamsSyncRepository.get().bulkInsertTeamActivitiesFromSync(arr) },
        "tasks" to { arr -> teamsSyncRepository.get().bulkInsertTasksFromSync(arr) },
        "notifications" to { arr -> notificationsRepository.bulkInsertFromSync(arr) },
        "achievements" to { arr -> userSyncRepository.bulkInsertAchievementsFromSync(arr) },
        "health" to { arr -> healthRepository.bulkInsertFromSync(arr) },
        "courses" to { arr ->
            val insertStartTime = SystemClock.elapsedRealtime()
            coursesRepository.bulkInsertFromSync(arr)
            val insertDuration = SystemClock.elapsedRealtime() - insertStartTime
            Log.d("SyncPerf", "    courses insertDuration: ${insertDuration}ms for ${arr.size()} items")
        },
        "exams" to { arr -> surveysRepository.bulkInsertExamsFromSync(arr) },
        "submissions" to { arr -> submissionsRepository.bulkInsertFromSync(arr) },
        "teams" to { arr -> teamsSyncRepository.get().bulkInsertFromSync(arr) }
    )

    private val tableSyncDeleters: Map<String, suspend (List<String>) -> Unit> = mapOf(
        "courses_progress" to { ids -> progressRepository.deleteCourseProgressFromSync(ids) },
        "ratings" to { ids -> ratingsRepository.deleteRatingsFromSync(ids) },
        "submissions" to { ids -> submissionsRepository.deleteFromSync(ids) },
        "login_activities" to { ids -> activitiesRepository.deleteLoginActivitiesFromSync(ids) },
        "team_activities" to { ids -> teamsSyncRepository.get().deleteTeamActivitiesFromSync(ids) }
    )

    suspend fun authenticate(): Boolean {
        try {
            val targetUrl = "${UrlUtils.getUrl()}/tablet_users/_all_docs"
            val response = apiInterface.getDocuments(UrlUtils.header, targetUrl)
            return response.code() == 200 && response.body() != null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "authenticate failed", e)
        }
        return false
    }


    suspend fun syncDashboardKeyId(role: String?) {
        val settings = sharedPrefManager.rawPreferences
        if (role?.contains("health") == true) {
            syncAllHealthData(settings)
        } else {
            syncKeyIv(settings, userSessionManager)
        }
    }

    private suspend fun syncAllHealthData(settings: SharedPreferences) {
        val userName = SecurePrefs.getUserName(context, settings) ?: ""
        val password = SecurePrefs.getPassword(context, settings) ?: ""
        val header = UrlUtils.basicAuthHeader(userName, password)

        withContext(dispatcherProvider.io) {
            val usersToSync = userRepository.getUsersForHealthSync()
            usersToSync.forEach { userModel ->
                syncHealthData(userModel, header)
            }
        }
    }

    private suspend fun syncHealthData(userModel: UserEntity, header: String) {
        val table =
            "userdb-${userModel.planetCode?.let { StringUtils.toHex(it) }}-${userModel.name?.let { StringUtils.toHex(it) }}"
        try {
            val response =
                apiInterface.getDocuments(header, "${UrlUtils.getUrl()}/$table/_all_docs")
            val ob = response.body()
            if (ob != null && ob.rows?.isNotEmpty() == true) {
                val r = ob.rows?.firstOrNull()
                r?.id?.let { id ->
                    val jsonDoc = apiInterface.getJsonObject(header, "${UrlUtils.getUrl()}/$table/$id").body()?.toGson()
                    val key = getString("key", jsonDoc)
                    val iv = getString("iv", jsonDoc)

                    if (key.isNotEmpty() || iv.isNotEmpty()) {
                        userModel.id?.let {
                            userRepository.markUserKeyIvSaved(it, key, iv)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "syncHealthData failed", e)
        }
    }

    private suspend fun syncKeyIv(
        settings: SharedPreferences,
        userSessionManager: UserSessionManager
    ) {
        val userName = SecurePrefs.getUserName(context, settings) ?: ""
        val password = SecurePrefs.getPassword(context, settings) ?: ""
        val header = UrlUtils.basicAuthHeader(userName, password)

        withContext(dispatcherProvider.io) {
            val model = userSessionManager.getUserModel()
            val id = model?.id
            val userModel = id?.let { userRepository.getUserById(it) }
            if (userModel != null) {
                syncHealthData(userModel, header)
            }
        }
    }

    suspend fun syncDb(table: String, useCheckpoint: Boolean = false): Int = withContext(dispatcherProvider.io) {
        val syncStartTime = SystemClock.elapsedRealtime()
        val prefs = sharedPrefManager.rawPreferences
        val url = UrlUtils.getUrl()
        val pullsChanges = useCheckpoint && table in HeavyTableSyncWorker.ALL_HEAVY_TABLES
        // A Pi and its cloud clone are separate databases that the worker can switch between from
        // one run to the next: a seq means nothing on the other, and a lagging clone may lack rows
        // the saved positions already count as pulled
        if (pullsChanges && prefs.getString(sourceKey(table), null) != url) {
            prefs.edit().remove(lastIdKey(table)).remove(snapshotKey(table)).remove(sinceKey(table))
                .putString(sourceKey(table), url).apply()
        }
        var since = if (pullsChanges) prefs.getString(sinceKey(table), null) else null
        val pullingChanges = since != null
        var lastId = if (useCheckpoint && !pullingChanges) prefs.getString(lastIdKey(table), null) else null
        Log.d("SyncPerf", "  ▶ Starting $table sync")
        // Where the pull stood when it broke, kept outside the try so the catch can report it
        var position = "before the first batch"
        var docsSynced = 0
        try {
            val pageSize = when (table) {
                "ratings" -> 20
                "submissions" -> 100
                // tablet_users and notifications pages of 1000 full documents could take close to a
                // minute each on a slow link, long enough for a network change to cut them mid-read
                "courses_progress", "login_activities", "team_activities", "tablet_users", "notifications" -> 200
                else -> 1000
            }
            var totalDocs = 0
            var batchNumber = 0
            var syncCompletedFully = false
            var syncFailed = false
            val authHeader = UrlUtils.header
            // Read before the first page, so whatever is written during the pull is still in the
            // changes after it
            val snapshot = if (pullsChanges && !pullingChanges) {
                prefs.getString(snapshotKey(table), null) ?: run {
                    // A seq read mid-pull would miss changes to the pages already passed, so start over
                    lastId = null
                    fetchUpdateSeq(url, authHeader, table)?.also { prefs.edit().putString(snapshotKey(table), it).apply() }
                }
            } else null
            if (lastId != null) Log.d("SyncPerf", "  ↻ Resuming $table after $lastId")
            val feed = if (pullingChanges) "_changes" else "_all_docs"

            while (true) {
                // Bail out cleanly if the worker was stopped (e.g. network constraint lost)
                // so we propagate cancellation instead of hammering the server mid-shutdown.
                currentCoroutineContext().ensureActive()
                batchNumber++
                val cursor = if (pullingChanges) "since=$since" else "after=${lastId ?: "start"}"
                position = "batch $batchNumber ($cursor, pageSize=$pageSize)"
                val requestUrl = if (pullingChanges) {
                    "$url/$table/_changes?include_docs=true&limit=$pageSize&since=${Uri.encode(since)}"
                } else {
                    "$url/$table/_all_docs?include_docs=true&limit=$pageSize" +
                        (lastId?.let { "&startkey=${Uri.encode(JsonPrimitive(it).toString())}" } ?: "")
                }
                val batchStartTime = SystemClock.elapsedRealtime()
                val batchApiStartTime = SystemClock.elapsedRealtime()
                val response = apiInterface.postDoc(
                    authHeader,
                    "application/json",
                    requestUrl,
                    JsonObject().toKotlinx().jsonObject // Empty body for GET-style query
                )
                val batchApiDuration = SystemClock.elapsedRealtime() - batchApiStartTime
                if (response.body() == null || !response.isSuccessful) {
                    Log.d("SyncPerf", "  ✗ Failed $table batch $batchNumber: HTTP ${response.code()}")
                    // Older servers may not have this table; nothing to pull is not a failure. A table
                    // that had a snapshot did exist, so its pull can't be counted as finished.
                    if (response.code() == 404 && snapshot == null) {
                        syncCompletedFully = true
                    } else {
                        syncFailed = true
                        recordSyncFailure(table, useCheckpoint, syncStartTime, docsSynced, position, "HTTP ${response.code()}", null)
                    }
                    break
                }
                val body = response.body()?.toGson()
                val rows = getJsonArray(if (pullingChanges) "results" else "rows", body)
                if (rows.isEmpty()) {
                    syncCompletedFully = true
                    break
                }
                syncTimeLogger.logApiCall(
                    "$url/$table/$feed (batch $batchNumber)",
                    batchApiDuration,
                    response.isSuccessful,
                    rows.size()
                )
                val docs = JsonArray()
                val deletedIds = ArrayList<String>()
                for (row in rows) {
                    val rowObject = row.asJsonObject
                    val id = getString("id", rowObject)
                    when {
                        // startkey is inclusive, so each page after the first repeats the row it starts from
                        id == lastId -> Unit
                        getBoolean("deleted", rowObject) -> deletedIds.add(id)
                        else -> docs.add(rowObject)
                    }
                }
                val handler = tableSyncHandlers[table]
                if (handler != null) {
                    timedBatchInsert(table, docs.size()) {
                        if (!docs.isEmpty()) handler(docs)
                        if (deletedIds.isNotEmpty()) tableSyncDeleters[table]?.invoke(deletedIds)
                    }
                } else {
                    Log.e("SyncPerf", "Unknown table: $table")
                }

                if (table == "achievements") {
                    downloadCvAttachmentsFromBatch(docs)
                }
                if (table == "teams") {
                    downloadTeamAttachmentsFromBatch(docs)
                }
                if (table == "courses") {
                    downloadCourseCoversFromBatch(docs)
                    // Resources embedded in course steps were queued during course upserts;
                    // persist them to the Room library table now.
                    coursesRepository.flushPendingCourseResources()
                }
                totalDocs += docs.size()
                docsSynced = totalDocs
                // clearAllData can wipe the rows and these positions while a page is in flight; saving
                // them again would point the next pull past rows the tablet no longer has
                val positionCleared = if (pullingChanges) {
                    prefs.getString(sinceKey(table), null) != since
                } else {
                    snapshot != null && prefs.getString(snapshotKey(table), null) != snapshot
                }
                if (positionCleared) {
                    Log.d("SyncPerf", "  ✗ Stopped $table sync: local data was cleared during the pull")
                    break
                }
                // Persist progress immediately after a batch is committed so an interruption
                // resumes past it rather than re-processing the just-inserted page.
                if (pullingChanges) {
                    since = body?.get("last_seq")?.asString
                    prefs.edit().putString(sinceKey(table), since).apply()
                } else {
                    lastId = getString("id", rows.last().asJsonObject)
                    if (useCheckpoint) prefs.edit().putString(lastIdKey(table), lastId).apply()
                }
                val batchDuration = SystemClock.elapsedRealtime() - batchStartTime
                Log.d("SyncPerf", "    $table batch $batchNumber: ${docs.size()} docs, ${deletedIds.size} deleted in ${batchDuration}ms (total: $totalDocs)")
                // Show progress for slow syncs
                if (table in listOf("ratings", "submissions")) {
                    syncTimeLogger.logDetail(table, "Progress: $totalDocs documents synced so far...")
                }
                // If we got less than pageSize, we're done
                if (rows.size() < pageSize) {
                    syncCompletedFully = true
                    break
                }
            }
            if (useCheckpoint && syncCompletedFully && !pullingChanges) {
                val handover = prefs.edit().remove(lastIdKey(table))
                if (snapshot != null) handover.putString(sinceKey(table), snapshot).remove(snapshotKey(table))
                handover.apply()
            }
            val totalDuration = SystemClock.elapsedRealtime() - syncStartTime
            if (syncFailed) return@withContext SYNC_FAILED
            Log.d("SyncPerf", "  ✓ Completed $table sync: $totalDocs docs in ${totalDuration}ms")
            totalDocs
        } catch (e: CancellationException) {
            // Worker was stopped (network lost / process shutdown). Progress is checkpointed;
            // let cancellation propagate so WorkManager reschedules cleanly.
            val stopDuration = SystemClock.elapsedRealtime() - syncStartTime
            Log.d("SyncPerf", "  ⏸ Interrupted $table sync after ${stopDuration}ms; will resume from checkpoint")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "syncDb $table failed", e)
            val failDuration = SystemClock.elapsedRealtime() - syncStartTime
            Log.d("SyncPerf", "  ✗ Failed $table sync after ${failDuration}ms: ${e.message}")
            recordSyncFailure(table, useCheckpoint, syncStartTime, docsSynced, position, "${e.javaClass.simpleName}: ${e.message}", e)
            SYNC_FAILED
        }
    }

    private suspend fun fetchUpdateSeq(url: String, authHeader: String, table: String): String? {
        val response = apiInterface.getJsonObject(authHeader, "$url/$table")
        return response.body()?.toGson()?.get("update_seq")?.asString
    }

    // Persisted to apk_log (uploaded with crash/ANR logs) so a "Some data could not be downloaded"
    // report from the field says why the table failed, not just which one
    private suspend fun recordSyncFailure(
        table: String,
        checkpointed: Boolean,
        syncStartTime: Long,
        docsSynced: Int,
        position: String,
        cause: String,
        error: Throwable?
    ) {
        val elapsed = SystemClock.elapsedRealtime() - syncStartTime
        val detail = buildString {
            append("Sync of table '").append(table).append("' failed")
            append(if (checkpointed && table in HeavyTableSyncWorker.ALL_HEAVY_TABLES) " (background heavy-table sync)" else " (full sync)")
            append("\nCause: ").append(cause)
            append("\nAt: ").append(position)
            append("\nDocs synced before failure: ").append(docsSynced)
            append("\nElapsed: ").append(elapsed).append("ms")
            error?.let { append("\n").append(it.stackTraceToString().take(MAX_FAILURE_TRACE_CHARS)) }
        }
        diagnosticsRepository.saveLogToRoom(ApkLog.ERROR_TYPE_SYNC_TABLE, detail, "${timeProvider.now()}")
    }

    fun clearCheckpoint(table: String) {
        sharedPrefManager.rawPreferences.edit().remove(lastIdKey(table)).apply()
    }

    private suspend fun timedBatchInsert(table: String, batchSize: Int, insert: suspend () -> Unit) {
        val insertStartTime = SystemClock.elapsedRealtime()
        dbWriteMutex.withLock { insert() }
        val insertDuration = SystemClock.elapsedRealtime() - insertStartTime
        syncTimeLogger.logDbOperation(
            "insert_batch",
            table,
            insertDuration,
            batchSize
        )
    }

    private fun extractDocs(arr: JsonArray): List<JsonObject> {
        val docs = ArrayList<JsonObject>(arr.size())
        for (j in arr) {
            val jsonDoc = getJsonObject("doc", j.asJsonObject)
            if (!getString("_id", jsonDoc).startsWith("_design")) {
                docs.add(jsonDoc)
            }
        }
        return docs
    }

    private suspend fun downloadCvAttachmentsFromBatch(arr: JsonArray) = coroutineScope {
        val inProgress = mutableSetOf<String>()
        val semaphore = Semaphore(MAX_CONCURRENT_ATTACHMENT_DOWNLOADS)
        for (j in arr) {
            val jsonDoc = getJsonObject("doc", j.asJsonObject)
            val docId = getString("_id", jsonDoc)
            if (docId.startsWith("_design")) continue
            val resumeFileName = getString("resumeFileName", jsonDoc)
            val hasAttachment = jsonDoc.getAsJsonObject("_attachments")?.has("resume.pdf") == true
            if (resumeFileName.isNotEmpty() && hasAttachment) {
                val cvPath = Achievement.cvRelativePath(docId, resumeFileName)
                val destFile = File(FileUtils.getOlePath(context) + cvPath)
                if (!destFile.exists() && inProgress.add(cvPath)) {
                    launch { semaphore.withPermit { downloadCvAttachment(docId, destFile) } }
                }
            }
        }
    }

    private suspend fun downloadTeamAttachmentsFromBatch(arr: JsonArray) = coroutineScope {
        val semaphore = Semaphore(MAX_CONCURRENT_ATTACHMENT_DOWNLOADS)
        for (j in arr) {
            val jsonDoc = getJsonObject("doc", j.asJsonObject)
            val docId = getString("_id", jsonDoc)
            if (docId.startsWith("_design")) continue
            val attachmentName = MyTeam
                .getFirstAttachmentName(jsonDoc) ?: continue
            val destFile = MyTeam
                .getAttachmentFile(context, docId, attachmentName) ?: continue
            if (!destFile.exists()) {
                launch { semaphore.withPermit { downloadTeamAttachment(docId, attachmentName, destFile) } }
            }
        }
    }

    private suspend fun downloadCourseCoversFromBatch(arr: JsonArray) = coroutineScope {
        val semaphore = Semaphore(MAX_CONCURRENT_ATTACHMENT_DOWNLOADS)
        for (j in arr) {
            val jsonDoc = getJsonObject("doc", j.asJsonObject)
            val docId = getString("_id", jsonDoc)
            if (docId.startsWith("_design")) continue
            val coverFileName = getString("coverFileName", jsonDoc)
            val hasAttachment = jsonDoc.getAsJsonObject("_attachments")?.has(coverFileName) == true
            if (coverFileName.isNotEmpty() && hasAttachment) {
                val destFile = MyCourse
                    .getCoverImageFile(context, docId, coverFileName) ?: continue
                if (!destFile.exists()) {
                    launch { semaphore.withPermit { downloadCourseCover(docId, coverFileName, destFile) } }
                }
            }
        }
    }

    private suspend fun downloadCourseCover(docId: String, coverFileName: String, destFile: File) {
        val encodedName = Uri.encode(coverFileName)
        downloadAttachment("${UrlUtils.getUrl()}/courses/$docId/$encodedName", destFile)
    }

    private suspend fun downloadTeamAttachment(docId: String, attachmentName: String, destFile: File) {
        val encodedName = Uri.encode(attachmentName)
        downloadAttachment("${UrlUtils.getUrl()}/teams/$docId/$encodedName", destFile)
    }

    private suspend fun downloadCvAttachment(docId: String, destFile: File) {
        downloadAttachment("${UrlUtils.getUrl()}/achievements/$docId/resume.pdf", destFile)
    }

    // Writes to a side file and moves it into place only once complete, so an interrupted download never
    // leaves a truncated file that the destFile.exists() checks would skip on every later sync
    internal suspend fun downloadAttachment(url: String, destFile: File) {
        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        try {
            val response = apiInterface.downloadFile(UrlUtils.header, url)
            if (response.isSuccessful) {
                response.body()?.let { body ->
                    destFile.parentFile?.mkdirs()
                    val bytes = partFile.outputStream().use { out ->
                        body.byteStream().use { it.copyTo(out) }
                    }
                    if (body.contentLength() > 0 && bytes != body.contentLength()) return
                    if (!partFile.renameTo(destFile)) {
                        partFile.copyTo(destFile, overwrite = true)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        } finally {
            partFile.delete()
        }
    }

    suspend fun syncNotificationReads() = withContext(dispatcherProvider.io) {
        val pending = notificationsRepository.getPendingSyncNotifications()
        if (pending.isEmpty()) return@withContext

        val successfulSyncs = pending.map { notification ->
            async {
                if (notification.rev == null) return@async null
                val url = "${UrlUtils.getUrl()}/notifications/${notification.id}"
                try {
                    val current = apiInterface.getJsonObject(UrlUtils.header, url)
                    if (current.code() == 404) return@async Pair(notification.id, null)
                    val serverDoc = current.body()?.takeIf { current.isSuccessful } ?: return@async null
                    val body = buildJsonObject {
                        serverDoc.forEach { (key, value) -> put(key, value) }
                        put("status", "read")
                    }
                    val response = apiInterface.putDoc(UrlUtils.header, "application/json", url, body)
                    if (response.isSuccessful) {
                        val newRev = JsonUtils.getString("rev", response.body()).takeIf { it.isNotEmpty() }
                        Pair(notification.id, newRev)
                    } else null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "syncNotificationReads failed", e)
                    null
                }
            }
        }.awaitAll().filterNotNull()

        if (successfulSyncs.isNotEmpty()) {
            notificationsRepository.markNotificationsSynced(successfulSyncs)
        }
    }
}

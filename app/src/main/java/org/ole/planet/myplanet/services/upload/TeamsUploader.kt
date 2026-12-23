package org.ole.planet.myplanet.services.upload

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.gson.JsonObject
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.asRequestBody
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.repository.TeamUploadData
import org.ole.planet.myplanet.repository.TeamsSyncRepository
import org.ole.planet.myplanet.repository.UploadRepository
import org.ole.planet.myplanet.services.FileUploader
import org.ole.planet.myplanet.services.retry.RetryQueue
import org.ole.planet.myplanet.services.upload.UploadConstants.BATCH_SIZE
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.GsonUtils.getString
import org.ole.planet.myplanet.utils.UrlUtils

private inline fun <T> Iterable<T>.processInBatches(action: (List<T>) -> Unit) {
    chunked(BATCH_SIZE).forEach(action)
}

class TeamsUploader @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val teamsSyncRepository: Lazy<TeamsSyncRepository>,
    private val uploadRepository: UploadRepository,
    private val retryQueue: RetryQueue,
    private val dispatcherProvider: DispatcherProvider
) {

    suspend fun uploadTeams() {
        val teamsToUpload = teamsSyncRepository.get().getTeamsForUpload()

        withContext(dispatcherProvider.io) {
            teamsToUpload.processInBatches { teams ->
                val deletedIds = mutableListOf<String>()
                val uploadedTeams = mutableMapOf<String, String>()
                val incompleteTeams = mutableMapOf<String, String>()

                val payloads = teams.mapNotNull { team -> buildPayload(team)?.let { team to it } }.toMap()
                val batch = payloads.keys.toList()
                if (batch.isEmpty()) return@processInBatches
                BulkDocsUploader.upload(uploadRepository, "${UrlUtils.getUrl()}/teams/_bulk_docs", batch.map { it to payloads.getValue(it) }) { teamData, outcome ->
                    when (outcome) {
                        is BulkDocsUploader.Outcome.Accepted -> {
                            val id = getString("id", outcome.element)
                            var rev = getString("rev", outcome.element)
                            if (teamData.isDeletePending) {
                                deletedIds.add(id)
                            } else {
                                var isComplete = true
                                if (isTransaction(teamData)) {
                                    for (name in pendingReceipts(teamData, payloads.getValue(teamData))) {
                                        val newRev = uploadTeamImageAttachment(id, rev, name)
                                        if (newRev == rev) isComplete = false
                                        rev = newRev
                                    }
                                } else if (!teamData.imageName.isNullOrEmpty() && rev.isNotEmpty()) {
                                    rev = uploadTeamImageAttachment(id, rev, teamData.imageName)
                                }
                                val target = if (isComplete) uploadedTeams else incompleteTeams
                                target[teamData.teamId ?: id] = rev
                            }
                        }
                        is BulkDocsUploader.Outcome.Rejected -> {
                            val id = getString("id", outcome.element)
                            queueTeamRetry(teamData, payloads.getValue(teamData), outcome.httpCode, if (teamData.isDeletePending) "PUT" else "POST", id)
                        }
                        is BulkDocsUploader.Outcome.RequestFailed -> {
                            queueTeamRetry(teamData, payloads.getValue(teamData), outcome.httpCode, if (teamData.isDeletePending) "PUT" else "POST", teamData.teamId, outcome.exception)
                        }
                    }
                }

                if (deletedIds.isNotEmpty()) {
                    teamsSyncRepository.get().deleteLocalTeamRecords(deletedIds)
                }
                if (uploadedTeams.isNotEmpty()) {
                    teamsSyncRepository.get().markTeamsUploaded(uploadedTeams)
                }
                if (incompleteTeams.isNotEmpty()) {
                    teamsSyncRepository.get().saveTeamRevisions(incompleteTeams)
                }
            }
        }
    }

    private suspend fun queueTeamRetry(
        teamData: TeamUploadData,
        payload: JsonObject,
        httpCode: Int?,
        httpMethod: String,
        dbId: String?,
        exception: Exception? = null
    ) {
        val retryable = exception != null || (httpCode != null && httpCode >= 500)
        if (!retryable) return
        retryQueue.queueFailedOperation(
            uploadType = "MyTeam",
            error = UploadError(
                itemId = teamData.teamId ?: "",
                exception = exception ?: Exception("Upload failed: HTTP $httpCode"),
                retryable = true,
                httpCode = httpCode
            ),
            payload = payload,
            endpoint = "teams",
            httpMethod = httpMethod,
            dbId = dbId,
            modelClassName = "MyTeam"
        )
    }

    private fun isTransaction(teamData: TeamUploadData) = getString("docType", teamData.serialized) == "transaction"

    private fun pendingReceipts(teamData: TeamUploadData, payload: JsonObject): List<String> {
        val onServer = MyTeam.getAttachmentNames(payload)
        return teamData.imageNames.filter { it !in onServer && MyTeam.getAttachmentFile(context, teamData.teamId, it)?.exists() == true }
    }

    private suspend fun buildPayload(teamData: TeamUploadData): JsonObject? {
        if (!isTransaction(teamData)) return withAttachmentStub(teamData)
        val serialized = teamData.serialized
        val hasReceipts = teamData.imageNames.isNotEmpty() || teamData.removedImageNames.isNotEmpty()
        if (teamData.isDeletePending || !serialized.has("_rev") || !hasReceipts) return serialized
        val serverDoc = fetchServerDoc(getString("_id", serialized)) ?: return null
        if (getString("_rev", serverDoc) != getString("_rev", serialized)) return null
        val kept = MyTeam.getAttachmentNames(serverDoc) - teamData.removedImageNames.toSet()
        if (kept.isEmpty()) return serialized
        val stubs = JsonObject()
        kept.forEach { name -> stubs.add(name, JsonObject().apply { addProperty("stub", true) }) }
        return serialized.deepCopy().apply { add("_attachments", stubs) }
    }

    private suspend fun fetchServerDoc(id: String): JsonObject? {
        return try {
            uploadRepository.fetchExistingDoc("${UrlUtils.getUrl()}/teams/$id").body()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read transaction attachments", e)
            null
        }
    }

    private fun withAttachmentStub(teamData: TeamUploadData): JsonObject {
        val imageName = teamData.imageName
        val serialized = teamData.serialized
        if (teamData.isDeletePending || imageName.isNullOrEmpty() || !serialized.has("_rev")) return serialized
        if (MyTeam.getAttachmentFile(context, teamData.teamId, imageName)?.exists() == true) return serialized
        return serialized.deepCopy().apply {
            add("_attachments", JsonObject().apply {
                add(imageName, JsonObject().apply { addProperty("stub", true) })
            })
        }
    }

    private suspend fun uploadTeamImageAttachment(teamId: String, rev: String, imageName: String): String {
        val imageFile = MyTeam
            .getAttachmentFile(context, teamId, imageName) ?: return rev
        if (!imageFile.exists()) return rev
        return try {
            val mimeType = FileUtils.getMimeType(imageName) ?: "image/*"
            val body = imageFile.asRequestBody(mimeType.toMediaTypeOrNull())
            val encodedName = Uri.encode(imageName)
            val url = "${UrlUtils.getUrl()}/teams/$teamId/$encodedName"
            val response = uploadRepository.uploadResource(FileUploader.getHeaderMap(mimeType, rev), url, body)
            val newRev = response.body()?.get("rev")?.asString
            if (!newRev.isNullOrEmpty()) {
                newRev
            } else {
                rev
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to upload team image attachment", e)
            rev
        }
    }

    companion object {
        private const val TAG = "UploadManager"
    }
}

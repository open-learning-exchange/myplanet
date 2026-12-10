package org.ole.planet.myplanet.services.upload

import android.util.Log
import com.google.gson.JsonObject
import java.io.IOException
import java.util.concurrent.CancellationException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.repository.UploadRepository
import org.ole.planet.myplanet.repository.UploadedItemResult
import org.ole.planet.myplanet.services.retry.RetryQueue
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.GsonUtils.getString
import org.ole.planet.myplanet.utils.UrlUtils

@Singleton
class UploadCoordinator @Inject constructor(
    private val uploadRepository: UploadRepository,
    private val retryQueue: RetryQueue,
    private val dispatcherProvider: DispatcherProvider
) {

    companion object {
        private const val TAG = "UploadCoordinator"
        private const val MAX_CONCURRENT_UPLOADS = 6
    }

    suspend fun <T : Any> upload(config: UploadConfig<T>): UploadResult<Int> = runPipeline(config)

    suspend fun <T : Any> uploadRoom(config: RoomUploadConfig<T>): UploadResult<Int> = runPipeline(config)

    private suspend fun <T : Any> runPipeline(
        config: UploadPipelineConfig<T>
    ): UploadResult<Int> = UploadSerializer.withLock("${config.endpoint}:${config.modelLabel}") {
        runPipelineLocked(config)
    }

    private suspend fun <T : Any> runPipelineLocked(
        config: UploadPipelineConfig<T>
    ): UploadResult<Int> = withContext(dispatcherProvider.io) {
        try {
            val pendingItems = config.fetchPendingItems.invoke()

            if (pendingItems.isEmpty()) {
                return@withContext UploadResult.Empty
            }

            Log.d(TAG, "Uploading ${pendingItems.size} ${config.modelLabel} items")

            val allSucceeded = mutableListOf<UploadedItem>()
            val allFailed = mutableListOf<UploadError>()

            pendingItems.chunked(config.batchSize).forEachIndexed { batchIndex, rawBatch ->
                Log.d(TAG, "Processing batch ${batchIndex + 1} with ${rawBatch.size} items")

                val batch = queryItemsToUpload(rawBatch, config)

                val (succeeded, failed) = uploadBatch(batch, config)

                var dbFailedErrors = emptyList<UploadError>()
                if (succeeded.isNotEmpty()) {
                    val dbFailed = updateDatabaseBatch(succeeded, config)
                    val (actuallySucceeded, dbErrors) = reconcileDbFailures(succeeded, dbFailed)
                    dbFailedErrors = dbErrors
                    allSucceeded.addAll(actuallySucceeded)
                }

                val batchFailed = failed + dbFailedErrors
                allFailed.addAll(batchFailed)

                if (batchFailed.isNotEmpty()) {
                    queueRetryableFailures(config, batchFailed, batch)
                }
            }

            Log.d(TAG, "Upload complete: ${allSucceeded.size} succeeded, ${allFailed.size} failed")
            when {
                allFailed.isEmpty() -> UploadResult.Success(
                    data = allSucceeded.size,
                    items = allSucceeded
                )
                allSucceeded.isEmpty() -> UploadResult.Failure(allFailed)
                else -> UploadResult.PartialSuccess(allSucceeded, allFailed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Critical error during upload", e)
            UploadResult.Failure(
                listOf(UploadError("", e, retryable = true))
            )
        }
    }

    private suspend fun <T : Any> queryItemsToUpload(
        items: List<T>,
        config: UploadPipelineConfig<T>
    ): List<PreparedUpload<T>> {
        return items.mapNotNull { item ->
            if (config.shouldFilter(item)) {
                Log.d(TAG, "Filtering out item from upload")
                return@mapNotNull null
            }

            val serialized = try {
                when (val serializer = config.serializer) {
                    is PayloadSerializer.Simple -> serializer.serialize(item)
                    is PayloadSerializer.Async -> serializer.serialize(item)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Serialization failed for item", e)
                return@mapNotNull null
            }

            val localId = config.idExtractor(item) ?: ""
            val dbId = config.dbIdExtractor?.invoke(item)
            val ownsDocId = config.clientDocId && dbId.isNullOrEmpty() && localId.isNotBlank() &&
                getString("_id", serialized).isEmpty()
            if (ownsDocId) {
                serialized.addProperty("_id", localId)
            }

            PreparedUpload(
                item = item,
                localId = localId,
                dbId = dbId,
                serialized = serialized,
                ownsDocId = ownsDocId
            )
        }
    }

    private suspend fun <T : Any> uploadBatch(
        batch: List<PreparedUpload<T>>,
        config: UploadPipelineConfig<T>
    ): Pair<List<UploadedItem>, List<UploadError>> {
        val baseUrl = UrlUtils.getUrl()
        val semaphore = Semaphore(MAX_CONCURRENT_UPLOADS)

        val batchResults = coroutineScope {
            batch.map { preparedItem ->
                async {
                    coroutineContext.ensureActive()
                    try {
                        config.beforeUpload?.invoke(preparedItem.item)

                        val requestUrl = if (preparedItem.dbId.isNullOrEmpty()) {
                            "$baseUrl/${config.endpoint}"
                        } else {
                            "$baseUrl/${config.endpoint}/${preparedItem.dbId}"
                        }

                        val response = semaphore.withPermit {
                            if (preparedItem.dbId.isNullOrEmpty()) {
                                uploadRepository.postUpload(requestUrl, preparedItem.serialized)
                            } else {
                                uploadRepository.putUpload(requestUrl, preparedItem.serialized)
                            }
                        }

                        val responseBody = response.body()
                        if (response.isSuccessful && responseBody != null) {
                            uploadSucceeded(preparedItem, config, responseBody)
                        } else if (response.code() == 409) {
                            resolveConflict(preparedItem, config, baseUrl, semaphore)
                        } else {
                            val errorMsg = "Upload failed: HTTP ${response.code()}"
                            Log.w(TAG, "$errorMsg for item ${preparedItem.localId}")
                            BatchItemResult.Error(UploadError(
                                preparedItem.localId,
                                Exception(errorMsg),
                                retryable = response.code() >= 500,
                                httpCode = response.code()
                            ))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        Log.w(TAG, "Network error uploading item ${preparedItem.localId}", e)
                        BatchItemResult.Error(UploadError(preparedItem.localId, e, retryable = true))
                    } catch (e: Exception) {
                        Log.e(TAG, "Unexpected error uploading item ${preparedItem.localId}", e)
                        BatchItemResult.Error(UploadError(preparedItem.localId, e, retryable = false))
                    }
                }
            }.awaitAll()
        }

        val succeeded = mutableListOf<UploadedItem>()
        val failed = mutableListOf<UploadError>()

        batchResults.forEach { result ->
            when (result) {
                is BatchItemResult.Success -> succeeded.add(result.item)
                is BatchItemResult.Error -> failed.add(result.error)
            }
        }

        return succeeded to failed
    }

    private suspend fun <T : Any> uploadSucceeded(
        preparedItem: PreparedUpload<T>,
        config: UploadPipelineConfig<T>,
        responseBody: JsonObject
    ): BatchItemResult {
        val (idField, revField) = when (val responseHandler = config.responseHandler) {
            is ResponseHandler.Standard -> "id" to "rev"
            is ResponseHandler.Custom -> responseHandler.idField to responseHandler.revField
        }
        val uploadedItem = normalizeUploadResult(preparedItem.localId, responseBody, idField, revField)
        config.afterUpload?.invoke(preparedItem.item, uploadedItem)
        return BatchItemResult.Success(uploadedItem)
    }

    private suspend fun <T : Any> resolveConflict(
        preparedItem: PreparedUpload<T>,
        config: UploadPipelineConfig<T>,
        baseUrl: String,
        semaphore: Semaphore
    ): BatchItemResult {
        if (!preparedItem.ownsDocId && config.mergeConflict == null) {
            return conflictError(preparedItem, "Conflict (409): server holds a newer revision; left pending")
        }
        val docId = preparedItem.dbId?.takeIf { it.isNotEmpty() }
            ?: getString("_id", preparedItem.serialized).ifEmpty { preparedItem.localId }
        val docUrl = "$baseUrl/${config.endpoint}/$docId"
        return try {
            val getResponse = semaphore.withPermit { uploadRepository.fetchExistingDoc(docUrl) }
            val serverDoc = getResponse.body()
            val serverRev = serverDoc?.let { getString("_rev", it) }.orEmpty()
            if (!getResponse.isSuccessful || serverDoc == null || serverRev.isEmpty()) {
                return conflictError(preparedItem, "Document exists (409) but couldn't fetch revision")
            }

            val merge = (if (preparedItem.ownsDocId && serverRev.startsWith("1-")) { local: JsonObject, _: JsonObject -> local } else config.mergeConflict)
                ?: return conflictError(preparedItem, "Conflict (409): server copy was edited since our first send; left pending")
            val merged = merge(preparedItem.serialized.deepCopy(), serverDoc.deepCopy())
                ?: return conflictError(preparedItem, "Conflict (409): local and server copies can't be merged; left pending")
            merged.addProperty("_id", docId)
            merged.addProperty("_rev", serverRev)
            val retryResponse = semaphore.withPermit { uploadRepository.putUpload(docUrl, merged) }
            val retryBody = retryResponse.body()
            if (retryResponse.isSuccessful && retryBody != null) {
                uploadSucceeded(preparedItem, config, retryBody)
            } else {
                conflictError(preparedItem, "Conflict merge upload failed: HTTP ${retryResponse.code()}", retryResponse.code())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Network error resolving 409 for item ${preparedItem.localId}", e)
            BatchItemResult.Error(UploadError(preparedItem.localId, e, retryable = true, httpCode = 409))
        } catch (e: Exception) {
            conflictError(preparedItem, "Document exists (409) but resolution failed: ${e.message}")
        }
    }

    private fun conflictError(preparedItem: PreparedUpload<*>, message: String, httpCode: Int = 409): BatchItemResult {
        Log.w(TAG, "$message for item ${preparedItem.localId}")
        return BatchItemResult.Error(UploadError(
            preparedItem.localId,
            Exception(message),
            retryable = httpCode >= 500,
            httpCode = httpCode
        ))
    }

    private suspend fun <T : Any> updateDatabaseBatch(
        succeeded: List<UploadedItem>,
        config: UploadPipelineConfig<T>
    ): List<UploadedItem> {
        val itemResults = succeeded.map {
            UploadedItemResult(it.localId, it.remoteId, it.remoteRev, it.response)
        }

        val failedResults = config.persistUploaded(uploadRepository, itemResults)

        if (failedResults.isEmpty()) return emptyList()

        val succeededMap = succeeded.associateBy { it.localId }
        return failedResults.mapNotNull { failedResult ->
            succeededMap[failedResult.localId]
        }
    }

    private suspend fun <T : Any> queueRetryableFailures(
        config: UploadPipelineConfig<T>,
        errors: List<UploadError>,
        preparedUploads: List<PreparedUpload<T>>
    ) {
        val retryableErrors = errors.filter { it.retryable }
        if (retryableErrors.isEmpty()) return

        val payloadMap = preparedUploads.associateBy { it.localId }

        retryableErrors.forEach { error ->
            val preparedUpload = payloadMap[error.itemId] ?: return@forEach
            retryQueue.queueFailedOperation(
                uploadType = config.modelLabel,
                error = error,
                payload = preparedUpload.serialized,
                endpoint = config.endpoint,
                httpMethod = if (preparedUpload.dbId.isNullOrEmpty()) "POST" else "PUT",
                dbId = preparedUpload.dbId,
                modelClassName = config.modelLabel
            )
        }
    }

    private fun reconcileDbFailures(
        succeeded: List<UploadedItem>,
        dbFailed: List<UploadedItem>
    ): Pair<List<UploadedItem>, List<UploadError>> {
        val dbFailedErrors = dbFailed.map { failedItem ->
            UploadError(
                itemId = failedItem.localId,
                exception = Exception("Local DB update failed"),
                retryable = false
            )
        }

        val actuallySucceeded = if (dbFailed.isEmpty()) {
            succeeded
        } else {
            val dbFailedIds = dbFailed.map { it.localId }.toHashSet()
            succeeded.filter { it.localId !in dbFailedIds }
        }

        return actuallySucceeded to dbFailedErrors
    }

    private fun normalizeUploadResult(localId: String, responseBody: JsonObject, idField: String, revField: String): UploadedItem {
        return UploadedItem(
            localId = localId,
            remoteId = getString(idField, responseBody),
            remoteRev = getString(revField, responseBody),
            response = responseBody
        )
    }
}

private data class PreparedUpload<T : Any>(
    val item: T,
    val localId: String,
    val dbId: String?,
    val serialized: JsonObject,
    val ownsDocId: Boolean = false
)

private sealed class BatchItemResult {
    data class Success(val item: UploadedItem) : BatchItemResult()
    data class Error(val error: UploadError) : BatchItemResult()
}

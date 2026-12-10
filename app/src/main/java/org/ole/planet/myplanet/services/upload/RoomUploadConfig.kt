package org.ole.planet.myplanet.services.upload

import com.google.gson.JsonObject
import org.ole.planet.myplanet.repository.UploadRepository
import org.ole.planet.myplanet.repository.UploadedItemResult

/**
 * Database-agnostic upload configuration for models that have been migrated to Room.
 *
 * It mirrors [UploadConfig]: results are persisted through [markUploaded] (a DAO-backed suspend lambda).
 * Both configs implement [UploadPipelineConfig], so [UploadCoordinator] runs them through the same
 * batch/HTTP/retry pipeline.
 */
data class RoomUploadConfig<T : Any>(
    override val endpoint: String,
    val modelClassName: String,

    override val fetchPendingItems: suspend () -> List<T>,

    override val serializer: PayloadSerializer<T>,

    override val idExtractor: (T) -> String?,
    override val dbIdExtractor: ((T) -> String?)? = null,

    override val responseHandler: ResponseHandler = ResponseHandler.Standard,

    override val batchSize: Int = 50,

    override val beforeUpload: (suspend (T) -> Unit)? = null,
    override val afterUpload: (suspend (T, UploadedItem) -> Unit)? = null,

    override val mergeConflict: ((local: JsonObject, server: JsonObject) -> JsonObject?)? = null,

    override val clientDocId: Boolean = false,

    /**
     * Persists the results of successful uploads (typically setting `_id`/`_rev` via a DAO) and
     * returns the subset that could not be persisted locally (treated as failures).
     */
    val markUploaded: suspend (List<UploadedItemResult>) -> List<UploadedItemResult>,
) : UploadPipelineConfig<T> {

    override val modelLabel: String
        get() = modelClassName

    override suspend fun persistUploaded(
        uploadRepository: UploadRepository,
        results: List<UploadedItemResult>
    ): List<UploadedItemResult> = markUploaded(results)
}

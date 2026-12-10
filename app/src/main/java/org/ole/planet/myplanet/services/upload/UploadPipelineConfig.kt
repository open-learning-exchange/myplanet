package org.ole.planet.myplanet.services.upload

import com.google.gson.JsonObject
import org.ole.planet.myplanet.repository.UploadRepository
import org.ole.planet.myplanet.repository.UploadedItemResult

interface UploadPipelineConfig<T : Any> {
    val endpoint: String
    val modelLabel: String

    val fetchPendingItems: suspend () -> List<T>
    val serializer: PayloadSerializer<T>

    val idExtractor: (T) -> String?
    val dbIdExtractor: ((T) -> String?)?

    val responseHandler: ResponseHandler
    val batchSize: Int

    val beforeUpload: (suspend (T) -> Unit)?
    val afterUpload: (suspend (T, UploadedItem) -> Unit)?
    
    val mergeConflict: ((local: JsonObject, server: JsonObject) -> JsonObject?)?
    val clientDocId: Boolean

    fun shouldFilter(item: T): Boolean = false

    suspend fun persistUploaded(
        uploadRepository: UploadRepository,
        results: List<UploadedItemResult>
    ): List<UploadedItemResult>
}

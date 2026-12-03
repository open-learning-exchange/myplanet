package org.ole.planet.myplanet.repository

import androidx.annotation.VisibleForTesting
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.ole.planet.myplanet.data.api.ChatApiService
import org.ole.planet.myplanet.data.room.dao.ChatDao
import org.ole.planet.myplanet.di.PlainGson
import org.ole.planet.myplanet.model.AiProvider
import org.ole.planet.myplanet.model.ChatContext
import org.ole.planet.myplanet.model.ChatHistory
import org.ole.planet.myplanet.model.ChatRequest
import org.ole.planet.myplanet.model.ChatResponse
import org.ole.planet.myplanet.model.ContentData
import org.ole.planet.myplanet.model.ContinueChatRequest
import org.ole.planet.myplanet.model.Conversation
import org.ole.planet.myplanet.model.Data
import org.ole.planet.myplanet.model.NewsShare
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.services.sync.ServerUrlMapper
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.ServerReachabilityProvider
import retrofit2.Response

@Singleton
class ChatRepositoryImpl @Inject constructor(
    private val chatDao: ChatDao,
    private val chatApiService: ChatApiService,
    private val serverUrlMapper: ServerUrlMapper,
    private val sharedPrefManager: SharedPrefManager,
    private val serverReachabilityProvider: ServerReachabilityProvider,
    @PlainGson private val gson: Gson
) : ChatRepository, ChatSyncWriter {

    @VisibleForTesting
    internal var reachabilityCheck: suspend (String) -> Boolean = { url ->
        serverReachabilityProvider.isServerReachable(url)
    }

    override suspend fun sendNewChatRequest(
        query: String,
        user: String?,
        aiProvider: AiProvider,
        context: String?
    ): ChatResult {
        return try {
            val chatContext = context?.takeIf { it.isNotBlank() }?.let { ChatContext(it) }
            val chatData = ChatRequest(data = ContentData(user ?: "", query, aiProvider, chatContext), save = true)
            val jsonContent = gson.toJson(chatData)
            val requestBody = jsonContent.toRequestBody("application/json".toMediaTypeOrNull())
            val response = chatApiService.sendChatRequest(requestBody)
            val responseBody = response.body()
            if (response.isSuccessful && responseBody != null && responseBody.status == "Success") {
                val chatResponse = responseBody.chat ?: ""
                val id = responseBody.couchDBResponse?.id ?: ""
                val rev = responseBody.couchDBResponse?.rev ?: ""
                val jsonObject = JsonObject().apply {
                    addProperty("_rev", rev)
                    addProperty("_id", id)
                    addProperty("aiProvider", aiProvider.name)
                    addProperty("user", user)
                    addProperty("title", query)
                    addProperty("createdDate", Date().time)
                    addProperty("updatedDate", Date().time)
                    val conversationsArray = JsonArray()
                    val conversationObject = JsonObject().apply {
                        addProperty("query", query)
                        addProperty("response", chatResponse)
                    }
                    conversationsArray.add(conversationObject)
                    add("conversations", conversationsArray)
                }
                saveNewChat(jsonObject)
                ChatResult.Success(chatResponse, id, rev)
            } else {
                ChatResult.Error(errorMessageOf(response))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ChatResult.Error(e.message?.takeIf { it.isNotBlank() } ?: REQUEST_FAILED)
        }
    }

    override suspend fun sendContinueChatRequest(
        message: String,
        user: String?,
        aiProvider: AiProvider,
        id: String,
        rev: String
    ): ChatResult {
        return try {
            val continueChatData = ContinueChatRequest(data = Data(user ?: "", message, aiProvider, id, rev), save = true)
            val jsonContent = gson.toJson(continueChatData)
            val requestBody = jsonContent.toRequestBody("application/json".toMediaTypeOrNull())
            val response = chatApiService.sendChatRequest(requestBody)
            val responseBody = response.body()
            if (response.isSuccessful && responseBody != null && responseBody.status == "Success") {
                val chatResponse = responseBody.chat ?: ""
                val newRev = responseBody.couchDBResponse?.rev ?: rev
                continueConversation(id, message, chatResponse, newRev)
                ChatResult.Success(chatResponse, id, newRev)
            } else {
                ChatResult.Error(errorMessageOf(response))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ChatResult.Error(e.message?.takeIf { it.isNotBlank() } ?: REQUEST_FAILED)
        }
    }

    private fun errorMessageOf(response: Response<ChatResponse>): String {
        val body = response.body() ?: try {
            response.errorBody()?.string()?.let { gson.fromJson(it, ChatResponse::class.java) }
        } catch (_: Exception) {
            null
        }
        return listOf(body?.message, body?.error, response.message())
            .firstOrNull { !it.isNullOrBlank() } ?: REQUEST_FAILED
    }

    override suspend fun fetchAiProviders(serverUrl: String): Map<String, Boolean>? {
        val mapping = serverUrlMapper.processUrl(serverUrl)
        serverUrlMapper.updateServerIfNecessary(mapping, sharedPrefManager.rawPreferences) { url ->
            reachabilityCheck(url)
        }
        return chatApiService.fetchAiProviders()
    }

    override suspend fun getChatHistoryForUser(userName: String?): List<ChatHistory> {
        if (userName.isNullOrEmpty()) {
            return emptyList()
        }
        val chats = chatDao.getByUser(userName)
        return sortChats(chats)
    }

    private fun sortChats(chats: List<ChatHistory>): List<ChatHistory> {
        return chats
            .map { chat ->
                maxOf(chat.createdDate?.toLongOrNull() ?: 0L, chat.updatedDate?.toLongOrNull() ?: 0L) to chat
            }
            .sortedByDescending { it.first }
            .map { it.second }
    }

    override suspend fun getLatestRev(id: String): String? {
        return chatDao.getRevsByDocId(id)
            .maxByOrNull { rev -> rev?.split("-")?.get(0)?.toIntOrNull() ?: 0 }
    }

    private suspend fun saveNewChat(chat: JsonObject) {
        insertChatsBatchInternal(listOf(chat))
    }

    private suspend fun continueConversation(id: String, query: String, response: String, rev: String) {
        addConversation(id, query, response, rev)
    }

    override suspend fun insertChatHistoryList(chats: List<JsonObject>) {
        insertChatsBatchInternal(chats)
    }

    override suspend fun insertChatHistoryFromSync(docs: List<JsonObject>) {
        val unwrappedDocs = mutableListOf<JsonObject>()
        for (j in docs) {
            val jsonDoc = GsonUtils.getJsonObject("doc", j)
            val id = GsonUtils.getString("_id", jsonDoc)
            if (!id.startsWith("_design")) {
                unwrappedDocs.add(jsonDoc)
            }
        }
        insertChatsBatchInternal(unwrappedDocs)
    }

    private suspend fun insertChatsBatchInternal(chats: List<JsonObject>) {
        if (chats.isEmpty()) return
        // @Insert(REPLACE) upserts by primary key, replacing the whole row (including the embedded
        // conversations JSON), which subsumes the old "delete orphaned conversations" step.
        val entities = chats.map { json ->
            val chatHistoryId = GsonUtils.getString("_id", json)
            ChatHistory().apply {
                id = chatHistoryId
                _id = chatHistoryId
                _rev = GsonUtils.getString("_rev", json)
                title = GsonUtils.getString("title", json)
                createdDate = "${GsonUtils.getLong("createdDate", json)}"
                updatedDate = "${GsonUtils.getLong("updatedDate", json)}"
                user = GsonUtils.getString("user", json)
                aiProvider = GsonUtils.getString("aiProvider", json)
                val conversationsArray = GsonUtils.getJsonArray("conversations", json)
                conversations = conversationsArray.map {
                    gson.fromJson(it, Conversation::class.java)
                }
                lastUsed = Date().time
            }
        }
        chatDao.upsertAll(entities)
    }

    private suspend fun addConversation(chatHistoryId: String?, query: String?, response: String?, newRev: String?) {
        if (chatHistoryId == null) return
        val chatHistory = chatDao.findByDocId(chatHistoryId) ?: return
        val conversation = Conversation().apply {
            this.query = query
            this.response = response
        }
        chatHistory.conversations = (chatHistory.conversations ?: emptyList()) + conversation
        chatHistory.updatedDate = "${Date().time}"
        chatHistory.lastUsed = Date().time
        if (!newRev.isNullOrEmpty()) {
            chatHistory._rev = newRev
        }
        chatDao.update(chatHistory)
    }

    override fun extractSharedViewInIds(sharedNews: List<NewsShare>): Map<String, Set<String>> {
        if (sharedNews.isEmpty()) return emptyMap()
        return sharedNews
            .groupBy { it.newsId }
            .mapNotNull { (newsId, newsEntries) ->
                if (newsId == null) null
                else {
                    val ids = newsEntries.flatMap { news ->
                        try {
                            val array = gson.fromJson(news.viewIn, JsonArray::class.java)
                            val list = mutableListOf<String>()
                            for (i in 0 until array.size()) {
                                val elem = array.get(i) as JsonElement
                                if (elem.isJsonObject) {
                                    val id = elem.asJsonObject.get("_id")?.asString
                                    if (id != null) list.add(id)
                                }
                            }
                            list
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }.toSet()
                    newsId to ids
                }
            }
            .toMap()
    }

    private companion object {
        const val REQUEST_FAILED = "Request failed"
    }
}

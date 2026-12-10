package org.ole.planet.myplanet.repository

import com.google.gson.JsonObject
import org.ole.planet.myplanet.model.AiProvider
import org.ole.planet.myplanet.model.ChatHistory
import org.ole.planet.myplanet.model.NewsShare

sealed class ChatResult {
    data class Success(val response: String, val id: String, val rev: String) : ChatResult()
    data class Error(val message: String) : ChatResult()
}

enum class ChatSearchMode {
    TITLE,
    QUESTION,
    RESPONSE
}

interface ChatRepository {
    suspend fun sendNewChatRequest(query: String, user: String?, aiProvider: AiProvider, context: String? = null, onText: (String) -> Unit = {}): ChatResult
    suspend fun sendContinueChatRequest(message: String, user: String?, aiProvider: AiProvider, id: String, rev: String, onText: (String) -> Unit = {}): ChatResult
    suspend fun fetchAiProviders(serverUrl: String): Map<String, Boolean>?
    fun getCachedAiProviders(): Map<String, Boolean>?
    suspend fun getChatHistoryForUser(userName: String?): List<ChatHistory>
    suspend fun getLatestRev(id: String): String?
    suspend fun insertChatHistoryList(chats: List<JsonObject>)
    fun extractSharedViewInIds(sharedNews: List<NewsShare>): Map<String, Set<String>>
}
